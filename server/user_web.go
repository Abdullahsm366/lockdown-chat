package main

import (
	"cmp"
	"context"
	"crypto/hmac"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"io/fs"
	"log"
	"net"
	"net/http"
	"net/url"
	"os"
	"slices"
	"strings"
	"sync"
	"time"

	"github.com/coder/websocket"
	qrcode "github.com/skip2/go-qrcode"

	"lockdownchat/server/releases"
)

// The page of a person on this computer. Only a browser that this program opened itself gets in: other people who are
// signed in on the same computer can reach the port too.

const (
	userPort   = 7490
	ticketFor  = time.Minute
	maxPages   = 10
	headerUser = "X-LDC-User"
	headerGate = "X-LDC-Gate"
)

type UserApp struct {
	dir     string
	port    int
	exe     string
	version string // of the file on the disk at the start
	secret  string // what a second start of the program shows
	stop    func()
	spawn   func(args ...string) error
	ctx     context.Context
	hot     Hotspot

	mu      sync.Mutex
	u       *User
	erasing sync.Mutex
	engine  context.CancelFunc
	running sync.WaitGroup
	lock    *App // only the parts that the lock uses
	tickets map[string]time.Time
	pages   []string // hashes of the sessions; they end with the program
	role    string   // "both" while the server program has the messages of 0.11 next to its server, or empty
	subs    map[*userSub]bool
	wiped   bool // this computer was removed from its account
	wifi    wifiList
	wifiErr string
	radarAt time.Time
	scanned time.Time
	scan    bool
	news    userUpdates
	browse  func(url string) // opens the browser
	browsed time.Time
}

type userSub struct {
	wake chan struct{}
	what map[string]bool
}

func hash(s string) string { h := sha256.Sum256([]byte(s)); return hex.EncodeToString(h[:]) }

func newUserApp(ctx context.Context, dir string) *UserApp {
	a := &UserApp{ctx: ctx, dir: dir, secret: randomHex(32), tickets: map[string]time.Time{}, subs: map[*userSub]bool{}, role: oldRole(dir), news: userUpdates{up: newUpdates(userUpdatesDir(dir), nil)}}
	return a
}

// begin takes over an opened account and starts everything that keeps it connected.
func (a *UserApp) begin(u *User) {
	ctx, cancel := context.WithCancel(a.ctx)
	st := &Store{db: u.db}
	st.set.CodeSeen = u.set.Saved
	a.mu.Lock()
	a.u, a.engine, a.lock = u, cancel, &App{lock: newLock(st, nil), st: st}
	a.lock.lock.code = u.sign.Seed()
	u.changed = func(what string) {
		if what == "gone" {
			if u.own.Out { // the caller holds the account
				go a.erase(u, true)
			}
			what = "state"
		}
		a.changed(what)
	}
	u.calls.tell, u.calls.open, u.calls.sound = a.changed, a.ringable, systemSound
	a.mu.Unlock()
	a.running.Go(func() { a.RunUpdates(ctx, u) })
	for _, f := range []func(context.Context){func(ctx context.Context) { u.RunBeside(ctx, serverPortFile(a.dir)) }, u.RunServer, u.Look, u.RunLan, u.RunRadio, u.RunSweep, u.RunHist, u.RunReports, u.RunCalls} {
		a.running.Go(func() { f(ctx) })
	}
}

// erase removes the account from this computer: an attempt to link that was given up, or a device that was removed.
func (a *UserApp) erase(u *User, removed bool) error {
	a.erasing.Lock() // a new account waits until the old one is gone
	defer a.erasing.Unlock()
	a.mu.Lock()
	if a.u != u {
		a.mu.Unlock()
		return nil
	}
	cancel := a.engine
	a.u, a.lock, a.wiped = nil, nil, removed
	a.mu.Unlock()
	a.hot.Stop()
	cancel()
	done := make(chan struct{})
	go func() { a.running.Wait(); close(done) }()
	select {
	case <-done:
	case <-time.After(10 * time.Second):
		log.Print("erasing: something still runs")
	}
	u.mu.Lock()
	if u.link != nil && u.link.stop != nil {
		u.link.stop()
	}
	u.Close()
	u.mu.Unlock()
	err := eraseUser(a.dir)
	forgetProblems()
	eraseLogs(a.dir, userLog)
	if err != nil {
		log.Print("erasing: ", err)
		problem("error", "erase.files", err)
	}
	a.changed("state")
	return err
}

// end closes the account's data once nothing works on it any more.
func (a *UserApp) end() {
	a.hot.Stop()
	a.mu.Lock()
	u, cancel := a.u, a.engine
	a.mu.Unlock()
	if u == nil {
		return
	}
	cancel()
	done := make(chan struct{})
	go func() { a.running.Wait(); close(done) }()
	select {
	case <-done:
	case <-time.After(5 * time.Second):
	}
	u.mu.Lock() // whatever still runs waits here until the program is gone
	u.Close()
}

func (u *User) RunSweep(ctx context.Context) {
	for t := time.NewTicker(10 * time.Minute); ; {
		select {
		case <-ctx.Done():
			t.Stop()
			return
		case <-t.C:
			u.sweep()
		}
	}
}

// changed tells the open pages what to load again. It never waits, because the caller holds the account.
func (a *UserApp) changed(what string) {
	a.mu.Lock()
	defer a.mu.Unlock()
	for s := range a.subs {
		if len(s.what) < 200 {
			s.what[what] = true
		}
		signal1(s.wake)
	}
}

// ringable tells whether a page can ring for a call. If none is open, it opens one, at most every half minute.
func (a *UserApp) ringable() bool {
	a.mu.Lock()
	defer a.mu.Unlock()
	if len(a.subs) > 0 {
		return true
	}
	if a.browse != nil && time.Since(a.browsed) > 30*time.Second {
		a.browsed = time.Now()
		go func() { a.browse(a.Ticket()) }()
	}
	return false
}

// ---- who may use the page ----

// Ticket gives an address that opens the page once.
func (a *UserApp) Ticket() string {
	a.mu.Lock()
	defer a.mu.Unlock()
	for k, at := range a.tickets {
		if time.Since(at) > ticketFor {
			delete(a.tickets, k)
		}
	}
	k := randomHex(32)
	a.tickets[k] = time.Now()
	return "http://localhost:" + itoa(a.port) + "/#k=" + k
}

func (a *UserApp) enter(ticket string) (string, error) {
	a.mu.Lock()
	defer a.mu.Unlock()
	at, ok := a.tickets[ticket]
	delete(a.tickets, ticket)
	if !ok || time.Since(at) > ticketFor {
		return "", errors.New("no_ticket")
	}
	k := randomHex(32)
	a.pages = append(a.pages, hash(k))
	a.pages = a.pages[max(0, len(a.pages)-maxPages):]
	return k, nil
}

// alive proves to an open page that this is still the program that let it in. When this one has ended, another user of
// the computer could listen on its port, so the page sends its session only after this. Every session answers, and
// only the page that has it can tell.
func (a *UserApp) alive(w http.ResponseWriter, r *http.Request) {
	nonce := r.URL.Query().Get("n")
	if !hexID(nonce, 32) {
		http.Error(w, "bad_request", http.StatusBadRequest)
		return
	}
	a.mu.Lock()
	defer a.mu.Unlock()
	out := []string{}
	for _, p := range a.pages {
		m := hmac.New(sha256.New, []byte(p))
		m.Write([]byte("LDC1-alive\n" + nonce))
		out = append(out, hex.EncodeToString(m.Sum(nil)))
	}
	reply(w, out)
}

func (a *UserApp) knows(session string) bool {
	a.mu.Lock()
	defer a.mu.Unlock()
	h := hash(session)
	return len(session) == 64 && slices.ContainsFunc(a.pages, func(p string) bool { return subtle.ConstantTimeCompare([]byte(p), []byte(h)) == 1 })
}

func (a *UserApp) open() (*User, *App) { a.mu.Lock(); defer a.mu.Unlock(); return a.u, a.lock }

// near lets in only this computer, under the name that the page has.
func (a *UserApp) near(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		ip, _, _ := net.SplitHostPort(r.RemoteAddr)
		host, _, err := net.SplitHostPort(r.Host)
		if p := net.ParseIP(ip); err != nil || p == nil || !p.IsLoopback() || host != "localhost" && host != "127.0.0.1" {
			http.NotFound(w, r)
			return
		}
		next(w, r)
	}
}

// page is for a browser that has a session.
func (a *UserApp) page(next http.HandlerFunc) http.HandlerFunc {
	return a.near(func(w http.ResponseWriter, r *http.Request) {
		if !a.knows(r.Header.Get(headerUser)) {
			http.Error(w, "session", http.StatusForbidden)
			return
		}
		next(w, r)
	})
}

// full is for everything that shows or changes something: the lock has to be open too.
func (a *UserApp) full(next http.HandlerFunc) http.HandlerFunc {
	return a.page(func(w http.ResponseWriter, r *http.Request) {
		if _, l := a.open(); l != nil && !l.lock.Pass(lockToken(r), r.Header.Get("X-LDC-Used") == "1") {
			http.Error(w, errLocked.Error(), http.StatusUnauthorized)
			return
		}
		next(w, r)
	})
}

func (a *UserApp) routes() http.Handler {
	mux := http.NewServeMux()
	sub, err := fs.Sub(webFS, "web")
	if err != nil {
		panic(err)
	}
	langs, err := loadLanguages(sub)
	if err != nil {
		panic(err)
	}
	style, err := fs.ReadFile(sub, "user.css")
	if err != nil {
		panic(err)
	}
	style = stamp(style)
	page := (&App{}).html("user.html")
	mux.HandleFunc("GET /{$}", a.near(func(w http.ResponseWriter, r *http.Request) {
		if !strings.HasPrefix(r.Host, "localhost:") { // a face or fingerprint works only there, and a session belongs to one name
			http.Redirect(w, r, "http://localhost:"+itoa(a.port)+"/", http.StatusFound)
			return
		}
		page(w, r)
	}))
	mux.HandleFunc("GET /user.css", a.near(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/css; charset=utf-8")
		w.Write(style)
	}))
	mux.HandleFunc("GET /lang.js", a.near(langScript(sub, langs)))
	files := a.near(func(w http.ResponseWriter, r *http.Request) {
		if strings.HasSuffix(r.URL.Path, "/") {
			http.NotFound(w, r)
			return
		}
		http.FileServerFS(sub).ServeHTTP(w, r)
	})
	for _, p := range []string{"user.js", "link.js", "media.js", "call.js", "mic-worklet.js", "play-worklet.js", "i18n.js", "need.js", "ogg.js", "brand/", "art/", "legal/"} {
		mux.HandleFunc("GET /"+p, files)
	}
	mux.HandleFunc("POST /u/ticket", a.near(func(w http.ResponseWriter, r *http.Request) {
		if subtle.ConstantTimeCompare([]byte(r.Header.Get(headerGate)), []byte(a.secret)) != 1 {
			http.NotFound(w, r)
			return
		}
		reply(w, obj{"url": a.Ticket()})
	}))
	mux.HandleFunc("POST /u/leave", a.near(func(w http.ResponseWriter, r *http.Request) { // a program that takes the place of this one
		if subtle.ConstantTimeCompare([]byte(r.Header.Get(headerGate)), []byte(a.secret)) != 1 {
			http.NotFound(w, r)
			return
		}
		reply(w, obj{"ok": true})
		go a.stop()
	}))
	mux.HandleFunc("GET /u/alive", a.near(a.alive))
	mux.HandleFunc("POST /u/open", a.near(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get(headerUser) == "" { // makes other pages ask first, and they are refused
			http.Error(w, "forbidden", http.StatusForbidden)
			return
		}
		k, err := a.enter(r.Header.Get(headerGate))
		if err != nil {
			http.Error(w, err.Error(), http.StatusForbidden)
			return
		}
		reply(w, obj{"key": k})
	}))
	mux.HandleFunc("GET /u/lock", a.page(func(w http.ResponseWriter, r *http.Request) {
		u, l := a.open()
		if u == nil {
			reply(w, obj{"on": false, "open": true})
			return
		}
		v := l.lock.View(lockToken(r))
		u.mu.Lock()
		v["name"] = u.set.Name
		u.mu.Unlock()
		reply(w, v)
	}))
	mux.HandleFunc("POST /u/lock/{action}", a.page(func(w http.ResponseWriter, r *http.Request) {
		if _, l := a.open(); l != nil {
			l.lockAction(w, r)
			return
		}
		http.NotFound(w, r)
	}))
	mux.HandleFunc("GET /u/events", a.near(a.events))
	mux.HandleFunc("GET /u/call", a.near(a.call))
	mux.HandleFunc("POST /u/file", a.full(a.upload))
	mux.HandleFunc("POST /u/voice", a.full(a.voice))
	mux.HandleFunc("POST /u/api/{action}", a.full(a.action))
	return headers(mux)
}

// voice takes a recording of the page and sends it.
func (a *UserApp) voice(w http.ResponseWriter, r *http.Request) {
	u, _ := a.open()
	raw, err := io.ReadAll(http.MaxBytesReader(w, r.Body, voiceMax))
	if err != nil || u == nil {
		http.Error(w, "bad_request", http.StatusBadRequest)
		return
	}
	if err := u.sendVoice(r.Context(), r.URL.Query().Get("chat"), raw); err != nil {
		http.Error(w, err.Error(), http.StatusBadRequest)
		return
	}
	a.changed("chat")
	reply(w, obj{"ok": true})
}

// events tells a page that something changed. What it is, the page asks for with its own rights.
func (a *UserApp) events(w http.ResponseWriter, r *http.Request) {
	ws, err := websocket.Accept(w, r, nil) // refuses the pages of other sites
	if err != nil {
		return
	}
	defer ws.CloseNow()
	ctx, cancel := context.WithTimeout(r.Context(), 10*time.Second)
	_, raw, err := ws.Read(ctx)
	cancel()
	var in struct{ Session, Key string }
	if err != nil || json.Unmarshal(raw, &in) != nil || !a.knows(in.Session) {
		return
	}
	s := &userSub{wake: make(chan struct{}, 1), what: map[string]bool{}}
	a.mu.Lock()
	if len(a.subs) >= 30 {
		a.mu.Unlock()
		return
	}
	a.subs[s] = true
	a.mu.Unlock()
	defer func() { a.mu.Lock(); delete(a.subs, s); a.mu.Unlock() }()
	ctx = ws.CloseRead(r.Context())
	for {
		select {
		case <-ctx.Done():
			return
		case <-a.ctx.Done():
			ws.Close(websocket.StatusGoingAway, "")
			return
		case <-s.wake:
		}
		a.mu.Lock()
		var list []string
		for k := range s.what {
			list = append(list, k)
		}
		clear(s.what)
		l := a.lock
		a.mu.Unlock()
		if l != nil && !l.lock.Pass(in.Key, false) { // a locked page only learns that somebody calls for help
			ring := slices.ContainsFunc(list, func(k string) bool { return strings.HasPrefix(k, "alarm:") || strings.HasPrefix(k, "offer:") })
			call := slices.Contains(list, "ring")
			if list = nil; ring {
				list = []string{"alarm"}
			}
			if call {
				list = append(list, "ring")
			}
		}
		if len(list) > 0 && writeJSON(ctx, ws, list) != nil {
			return
		}
		select { // many changes at once become one
		case <-ctx.Done():
			return
		case <-time.After(150 * time.Millisecond):
		}
	}
}

func (a *UserApp) upload(w http.ResponseWriter, r *http.Request) {
	u, _ := a.open()
	q := r.URL.Query()
	raw, err := io.ReadAll(http.MaxBytesReader(w, r.Body, fileMax+1))
	switch {
	case u == nil:
		http.NotFound(w, r)
		return
	case err != nil:
		err = errors.New("too_large")
	default:
		err = u.sendFile(r.Context(), q.Get("chat"), q.Get("name"), q.Get("mime"), raw)
	}
	if err != nil {
		http.Error(w, err.Error(), http.StatusBadRequest)
		return
	}
	reply(w, obj{"ok": true})
}

type userIn struct {
	V, Days                                                                                      int
	ID, Name, Text, Code, Chat, Way, Key, C, S, Place, Details, SSID, Pass, Sec, Dev, Role, Page string
	N, Eta                                                                                       int
	Seq                                                                                          uint64
	On                                                                                           bool
}

var errIn = errors.New("bad_request")

func (a *UserApp) action(w http.ResponseWriter, r *http.Request) {
	var in userIn
	if json.NewDecoder(http.MaxBytesReader(w, r.Body, 256<<10)).Decode(&in) != nil {
		http.Error(w, "bad json", http.StatusBadRequest)
		return
	}
	u, _ := a.open()
	name := r.PathValue("action")
	out, err := any(nil), error(nil)
	if do := userFirst[name]; do != nil && (u == nil || name == "state" || name == "quit" || name == "restart") {
		out, err = do(a, &in, r)
	} else if u == nil {
		err = errors.New("no_account")
	} else if do := userSlow[name]; do != nil { // these wait for the network and lock the account themselves
		out, err = do(a, u, &in, r)
	} else if do := userDo[name]; do != nil {
		u.mu.Lock()
		out, err = do(u, &in)
		u.mu.Unlock()
		if err == nil && name != "chat" && name != "people" && name != "needs" {
			a.changed("state")
		}
	} else {
		http.NotFound(w, r)
		return
	}
	if err != nil {
		http.Error(w, err.Error(), http.StatusBadRequest)
		return
	}
	switch v := out.(type) {
	case []byte:
		w.Header().Set("Content-Type", "application/octet-stream")
		w.Write(v)
	case nil:
		reply(w, obj{"ok": true})
	default:
		reply(w, v)
	}
}

// ---- before there is an account ----

var userFirst = map[string]func(*UserApp, *userIn, *http.Request) (any, error){
	"state": func(a *UserApp, _ *userIn, r *http.Request) (any, error) { return a.state(lockToken(r)), nil },
	"make": func(a *UserApp, in *userIn, _ *http.Request) (any, error) {
		return nil, a.start(in.Name, nil, nil, 0, nil)
	},
	"make.link": func(a *UserApp, _ *userIn, _ *http.Request) (any, error) { // a device that will belong to an account elsewhere
		return nil, a.start(placeholder, nil, nil, -1, nil)
	},
	"restore": func(a *UserApp, in *userIn, _ *http.Request) (any, error) {
		if seed := parseRecovery(strings.ToUpper(plainPin(in.Code))); seed != nil {
			return nil, a.start(cmp.Or(strings.TrimSpace(in.Name), placeholder), seed, nil, 0, nil)
		}
		old, err := readAccount(in.Code)
		if err != nil {
			return nil, errCode
		}
		return nil, a.start(old.name, old.seed, old.keys, old.ts, old)
	},
	"quit": func(a *UserApp, _ *userIn, _ *http.Request) (any, error) { go a.stop(); return nil, nil },
	"restart": func(a *UserApp, _ *userIn, _ *http.Request) (any, error) {
		userNext = func() error { return a.spawn(userArgs()...) }
		go a.stop()
		return nil, nil
	},
}

// oldAccount is an account that was moved out of the chat page of a browser.
type oldAccount struct {
	name     string
	seed     []byte
	keys     []boxSeed
	ts       int64
	accepted []string
	barred   map[string]string
}

func readAccount(text string) (*oldAccount, error) {
	text = strings.Join(strings.Fields(text), "")
	raw, err := base64.StdEncoding.DecodeString(strings.TrimPrefix(text, "LDC-ACCOUNT-"))
	var in struct {
		Sign, Name string
		TS         int64
		Keys       []struct {
			Seed         string
			Since, Until int64
		}
		Accepted []string
		Barred   map[string]string
	}
	if err != nil || len(raw) > 200<<10 || json.Unmarshal(raw, &in) != nil || !hexID(in.Sign, 32) || len(in.Keys) > 20 {
		return nil, errIn
	}
	o := &oldAccount{ts: min(in.TS, now()), accepted: in.Accepted[:min(len(in.Accepted), 1000)], barred: in.Barred}
	o.seed, _ = hex.DecodeString(in.Sign)
	if o.name, err = url.PathUnescape(in.Name); err != nil {
		return nil, errIn
	}
	for _, k := range in.Keys {
		if !hexID(k.Seed, 32) {
			return nil, errIn
		}
		b, _ := hex.DecodeString(k.Seed)
		o.keys = append(o.keys, boxSeed{b, k.Since, k.Until})
	}
	return o, nil
}

func (a *UserApp) start(name string, seed []byte, keys []boxSeed, ts int64, old *oldAccount) error {
	a.erasing.Lock()
	defer a.erasing.Unlock()
	a.mu.Lock()
	busy := a.u != nil
	a.mu.Unlock()
	if busy {
		return errors.New("exists")
	}
	linking := ts < 0
	u, err := makeUser(a.dir, name, seed, keys, max(ts, 0))
	if err != nil {
		return err
	}
	if linking {
		u.set.Linking = true
		if err := u.saveSet(); err != nil {
			return err
		}
	}
	if old != nil {
		for _, id := range old.accepted {
			if hexID(id, 32) && id != u.id {
				u.who(id).OK = true
				u.savePerson(id)
			}
		}
		for id, how := range old.barred {
			if hexID(id, 32) && (how == "blocked" || how == "refused") && len(u.people) < maxPeople {
				u.who(id).Bar = how
				u.savePerson(id)
			}
		}
	}
	a.mu.Lock()
	a.wiped = false
	a.mu.Unlock()
	a.begin(u)
	if err := setUserStart(true, a.exe); err != nil { // the messages should arrive while the browser is closed; the page can turn it off
		log.Print("start with the computer: ", err)
		problem("error", "start.line", err)
	}
	return nil
}

func (a *UserApp) setRole(role string) error {
	if err := writeRole(a.dir, role); err != nil {
		return err
	}
	a.mu.Lock()
	a.role = role
	a.mu.Unlock()
	return nil
}

func oldRole(dir string) string {
	if product != releases.Messages && readRole(dir) == "both" {
		return "both"
	}
	return ""
}

// ---- what the page shows ----

func (a *UserApp) state(token string) obj {
	a.mu.Lock()
	u, l, wiped := a.u, a.lock, a.wiped
	out := obj{"version": version, "old": product != releases.Messages, "both": a.role == "both", "system": userSystem(), "newer": a.newer(time.Now()), "update": a.news.view(), "now": now(), "can": wifiCan()}
	a.mu.Unlock()
	if u == nil {
		out["account"], out["wiped"] = false, wiped
		return out
	}
	out["account"], out["lock"], out["hotspot"], out["start"] = true, l.lock.View(token), a.hot.View(), userStarts()
	u.mu.Lock()
	defer u.mu.Unlock()
	s := &u.set
	out["me"] = obj{"id": u.acct(), "name": s.Name, "who": s.Who, "hidden": s.Hidden, "saved": s.Saved, "noName": s.Name == placeholder}
	out["linking"], out["link"], out["devices"] = s.Linking, u.linkView(), u.devicesView()
	out["stopped"], out["off"], out["quiet"], out["dropped"], out["beside"] = s.Stopped, s.Off, s.Quiet, s.Dropped, u.beside
	out["call"], out["report"] = u.calls.view(), u.reportsView()
	srv := obj{"id": s.Server, "err": u.srvErr}
	if p := u.places[s.Server]; p != nil {
		srv["name"], srv["log"] = p.Name, p.LogDays
	}
	if u.srv != nil {
		srv["on"], srv["others"] = u.srv.ready, u.srv.others
		if u.srv.log == nil {
			srv["log"] = 0
		}
	}
	if u.logAsk != nil {
		srv["ask"] = u.logAsk
	}
	out["server"] = srv
	saved := []obj{}
	for _, p := range u.places {
		_, near := u.found[p.ID]
		saved = append(saved, obj{"id": p.ID, "name": p.Name, "near": near})
	}
	slices.SortFunc(saved, func(a, b obj) int { return cmp.Compare(a["name"].(string), b["name"].(string)) })
	out["places"] = saved
	links := map[string]int{"bt": 0, "lan": 0}
	for x := range u.links {
		if x.peer != "" {
			links[x.via]++
		}
	}
	out["links"], out["radio"] = links, u.radio.State
	open, waiting := 0, 0
	for _, q := range u.needs {
		if !u.isMe(q.From) && !q.Hid && u.bar(u.person(q.From)) != "blocked" && q.urgent() && !q.gone() && !q.stale() && (q.S == "open" || q.late()) {
			open++
		}
	}
	for _, m := range u.msgs {
		if m.Mine && m.St == "wait" {
			waiting++
		}
	}
	out["urgent"], out["waiting"], out["asks"], out["unread"] = open, waiting, len(u.asks), u.unread
	return out
}

func (u *User) nearBy(id string) (via []string) {
	for l := range u.links {
		if l.peer == id && !slices.Contains(via, l.via) {
			via = append(via, l.via)
		}
	}
	slices.Sort(via)
	return
}

func (u *User) personView(id string) obj {
	o := obj{"id": id, "name": u.nameOf(id), "near": u.nearBy(id)}
	if p := u.people[id]; p != nil {
		o["ok"], o["bar"], o["new"] = p.OK && p.Bar == "", p.Bar, u.isNew(id)
	}
	if u.srv != nil {
		o["on"], o["area"] = u.srv.online[id], u.srv.area[id]
	}
	return o
}

// peek says what a request contains, without taking anything of it.
func (u *User) peek(raw []byte) obj {
	env, err := parseEnvelope(raw)
	if err != nil {
		return obj{"kind": "broken"}
	}
	o := obj{"at": min(int64(env.Created), now()), "kind": "broken"}
	if p := u.unseal(env, raw); p != nil {
		m := &message{Chat: hex.EncodeToString(env.From[:])}
		fillMsg(m, p)
		switch {
		case m.Kind != "":
			o["kind"] = m.Kind
		case m.File != nil:
			o["kind"], o["size"] = "file", m.File.Size
		case m.Voice > 0:
			o["kind"], o["size"] = "voice", m.Voice
		case m.Wifi != nil:
			o["kind"] = "wifi"
		default:
			o["kind"], o["text"] = "text", m.Text
		}
	}
	return o
}

func itoa(n int) string { b, _ := json.Marshal(n); return string(b) }

func (u *User) needView(q *need) obj {
	o := obj{"key": q.key(), "from": u.person(q.From), "name": u.nameOf(q.From), "mine": q.From == u.id, "own": u.isMe(q.From) && q.From != u.id, "r": q.R, "c": q.C, "s": q.S, "n": q.N, "e": q.E, "g": q.G, "place": q.Place, "details": q.Details, "at": q.born(), "stale": q.stale(), "late": q.late(),
		"st": q.St, "reach": q.Reach, "shown": q.Shown, "hid": q.Hid, "known": u.known(u.person(q.From)), "blocked": u.bar(u.person(q.From)) == "blocked", "again": q.From == u.id && !q.ended() && now() > q.born()+q.life()*3/4, "my": q.My}
	list := []obj{}
	for id, x := range q.Offers {
		if u.bar(id) != "blocked" {
			list = append(list, obj{"id": id, "name": u.nameOf(id), "at": x.At, "off": x.Off, "eta": x.Eta, "text": x.Text, "known": u.known(id)})
		}
	}
	slices.SortFunc(list, func(a, b obj) int { return cmp.Compare(a["at"].(int64), b["at"].(int64)) })
	o["offers"] = list
	met := []obj{}
	for _, id := range q.Met {
		if u.isOK(id) {
			met = append(met, obj{"id": id, "name": u.nameOf(id)})
		}
	}
	o["met"] = met
	return o
}

// ---- what the page does ----

func (u *User) mineOpen() (out []*need) {
	for _, q := range u.needs {
		if q.From == u.id && !q.ended() && !q.gone() {
			out = append(out, q)
		}
	}
	return
}

func isPerson(u *User, id string) error {
	if !hexID(id, 32) || u.isMe(id) {
		return errIn
	}
	return nil
}

var userDo = map[string]func(*User, *userIn) (any, error){
	"people": func(u *User, _ *userIn) (any, error) {
		last := map[string]*message{}
		for _, m := range u.msgs {
			last[m.Chat] = m
		}
		people := []obj{}
		for id, p := range u.people {
			if p.Card == nil && p.Bar == "" && last[id] == nil && !p.OK {
				continue
			}
			o := u.personView(id)
			if m := last[id]; m != nil {
				o["last"] = m
			}
			o["unread"] = u.unread[id]
			people = append(people, o)
		}
		asks := []obj{}
		for id, x := range u.asks {
			o := u.personView(id)
			list := []obj{}
			for _, raw := range x.List {
				list = append(list, u.peek(raw))
			}
			o["at"], o["list"] = x.At, list
			asks = append(asks, o)
		}
		slices.SortFunc(asks, func(a, b obj) int { return cmp.Compare(b["at"].(int64), a["at"].(int64)) })
		return obj{"people": people, "asks": asks, "room": last["room"]}, nil
	},
	"chat": func(u *User, in *userIn) (any, error) {
		list := []obj{}
		for i := len(u.msgs) - 1; i >= 0 && len(list) < 300; i-- {
			m := u.msgs[i]
			if m.Chat != in.ID || in.Seq > 0 && m.Seq >= in.Seq || in.ID == "room" && u.bar(m.From) == "blocked" {
				continue
			}
			o := obj{"seq": m.Seq, "m": m}
			if in.ID == "room" && !m.Mine {
				o["name"] = u.nameOf(m.From)
			}
			list = append(list, o)
		}
		slices.Reverse(list)
		out := obj{"list": list}
		if in.ID != "room" && isPerson(u, in.ID) == nil {
			out["person"] = u.personView(in.ID)
			a, _ := hex.DecodeString(u.acct())
			b, _ := hex.DecodeString(in.ID)
			out["safety"] = safetyNumber(a, b)
		}
		return out, nil
	},
	"read": func(u *User, in *userIn) (any, error) {
		if u.unread[in.ID] == 0 {
			return nil, nil
		}
		delete(u.unread, in.ID)
		u.tellMine(obj{"op": "read", "to": in.ID})
		return nil, u.put(bMeta, []byte("unread"), u.unread)
	},
	"say": func(u *User, in *userIn) (any, error) {
		text := strings.TrimSpace(in.Text)
		if text == "" || in.Chat != "room" && isPerson(u, in.Chat) != nil {
			return nil, errIn
		}
		return nil, u.say(in.Chat, obj{"k": "text", "text": text}, message{Text: text})
	},
	"accept": func(u *User, in *userIn) (any, error) {
		if err := isPerson(u, in.ID); err != nil {
			return nil, err
		}
		u.accept(in.ID)
		u.shareWho(in.ID)
		u.decided(in.ID)
		return nil, nil
	},
	"refuse": func(u *User, in *userIn) (any, error) {
		if err := isPerson(u, in.ID); err != nil {
			return nil, err
		}
		u.refuse(in.ID, "refused")
		u.shareWho(in.ID)
		return nil, nil
	},
	"call.no": func(u *User, _ *userIn) (any, error) {
		u.calls.mu.Lock()
		defer u.calls.mu.Unlock()
		u.calls.hangUp(u)
		return nil, nil
	},
	"block": func(u *User, in *userIn) (any, error) {
		if err := isPerson(u, in.ID); err != nil {
			return nil, err
		}
		u.calls.mu.Lock()
		if c := u.calls.now; c != nil && c.who == in.ID {
			u.calls.hangUp(u)
		}
		u.calls.mu.Unlock()
		u.refuse(in.ID, "blocked")
		u.shareWho(in.ID)
		return nil, nil
	},
	"unbar": func(u *User, in *userIn) (any, error) {
		if err := isPerson(u, in.ID); err != nil {
			return nil, err
		}
		u.decided(in.ID)
		u.who(in.ID).Bar = ""
		u.shareWho(in.ID)
		return nil, nil
	},
	"link.type": func(u *User, in *userIn) (any, error) { return nil, u.typeLink(in.Code) },
	"link.yes":  func(u *User, _ *userIn) (any, error) { return nil, u.agreeLink() },
	"link.stop": func(u *User, _ *userIn) (any, error) {
		u.endLink("stopped")
		u.link = nil
		return nil, nil
	},
	"merge.stop": func(u *User, in *userIn) (any, error) { return nil, u.stopMerge(in.ID) },
	"device.seen": func(u *User, in *userIn) (any, error) {
		if at := u.own.New[in.ID]; at == 0 || now()-at <= noticeFor {
			return nil, errIn
		}
		delete(u.own.New, in.ID)
		return nil, u.saveOwn()
	},
	"dropped": func(u *User, _ *userIn) (any, error) { u.set.Dropped = 0; return nil, u.saveSet() },
	"stop": func(u *User, in *userIn) (any, error) {
		u.set.Stopped = in.On
		if in.On {
			u.dropLinks("")
		}
		err := u.saveSet()
		u.reconnect()
		signal1(u.look)
		return nil, err
	},
	"way": func(u *User, in *userIn) (any, error) {
		if !slices.Contains([]string{"server", "wifi", "lan", "bt"}, in.Way) {
			return nil, errIn
		}
		if in.On {
			delete(u.set.Off, in.Way)
		} else {
			u.set.Off[in.Way] = true
			u.dropLinks(in.Way)
		}
		err := u.saveSet()
		if in.Way == "server" {
			u.reconnect()
			signal1(u.look)
		}
		return nil, err
	},
	"who": func(u *User, in *userIn) (any, error) {
		if !slices.Contains([]string{"everyone", "ask", "nobody"}, in.S) {
			return nil, errIn
		}
		u.set.Who = in.S
		u.shareSet()
		return nil, u.saveSet()
	},
	"hidden": func(u *User, in *userIn) (any, error) {
		if in.On && len(u.mineOpen()) > 0 { // it still shows my name and place to everyone
			return nil, errors.New("open_need")
		}
		u.set.Hidden = in.On
		if in.On {
			u.dropLinks("")
		}
		u.shareSet()
		err := u.saveSet()
		u.reconnect()
		return nil, err
	},
	"name": func(u *User, in *userIn) (any, error) {
		n := cleanName(in.Name)
		if n == "" {
			return nil, errors.New("bad_name")
		}
		if n == u.set.Name {
			return nil, nil
		}
		u.set.Name, u.set.TS = n, max(now(), u.set.TS+1)
		u.makeCard()
		u.shareSet()
		err := u.saveSet()
		u.dropLinks("") // the next one brings the new card
		u.reconnect()
		return nil, err
	},
	"agree": func(u *User, in *userIn) (any, error) {
		if q := u.logAsk; q == nil || in.ID != u.set.Server || in.V != q.V || in.Days != q.Days { // not what the page showed
			return nil, errIn
		}
		return nil, u.agree()
	},
	"use": func(u *User, in *userIn) (any, error) {
		if in.ID != "" && u.places[in.ID] == nil {
			return nil, errIn
		}
		u.set.Server, u.logAsk, u.srvErr = in.ID, nil, ""
		err := u.saveSet()
		u.reconnect()
		return nil, err
	},
	"forget": func(u *User, in *userIn) (any, error) {
		if u.places[in.ID] == nil {
			return nil, errIn
		}
		delete(u.places, in.ID)
		if u.set.Server == in.ID {
			u.set.Server, u.logAsk, u.srvErr = "", nil, ""
			u.saveSet()
			u.reconnect()
		}
		return nil, u.put(bPlaces, []byte(in.ID), nil)
	},
	"look": func(u *User, _ *userIn) (any, error) {
		if !u.looking() {
			signal1(u.look)
		}
		u.wanted = time.Now()
		return u.nearServers(), nil
	},
	"needs": func(u *User, _ *userIn) (any, error) {
		list := []obj{}
		for _, q := range u.needs {
			if !q.gone() && !(u.bar(q.From) == "blocked" && (!q.urgent() || q.ended())) {
				list = append(list, u.needView(q))
			}
		}
		return list, nil
	},
	"need.hide": func(u *User, in *userIn) (any, error) {
		for _, q := range u.needs {
			if q.key() == in.Key && q.From != u.id || in.Key == "" && !in.On {
				q.Hid = in.On
				u.saveNeed(q)
			}
		}
		return nil, nil
	},
	"offer": func(u *User, in *userIn) (any, error) { return nil, u.offerHelp(in.Key, in.On, in.Eta, in.Text) },
	"part": func(u *User, in *userIn) (any, error) { // those whom I met only through a request
		if err := isPerson(u, in.ID); err != nil {
			return nil, err
		}
		u.who(in.ID).OK = false
		return nil, u.savePerson(in.ID)
	},
	"quiet": func(u *User, in *userIn) (any, error) {
		if reqLife[in.C] == 0 {
			return nil, errIn
		}
		if u.set.Quiet[in.C] = in.On; !in.On {
			delete(u.set.Quiet, in.C)
		}
		return nil, u.saveSet()
	},
}

func (u *User) nearServers() []obj {
	list := []obj{}
	for _, f := range u.found {
		if time.Since(f.at) > 3*time.Minute {
			continue
		}
		p := u.places[f.ID]
		o := obj{"id": f.ID, "name": f.Name, "join": f.Join, "check": checkNumber(f.ID, f.FP), "known": p != nil, "ip": strings.Join(f.IPs, ", ")}
		for _, x := range u.places { // a name that looks like that of another server
			if x.ID != f.ID && plainLook(x.Name) == plainLook(f.Name) {
				o["twin"] = true
			}
		}
		list = append(list, o)
	}
	slices.SortFunc(list, func(a, b obj) int {
		return cmp.Or(cmp.Compare(a["name"].(string), b["name"].(string)), cmp.Compare(a["id"].(string), b["id"].(string)))
	})
	return list
}

func plainLook(s string) string { return strings.ToLower(strings.Join(strings.Fields(s), "")) }

// langWords gives the words that a request carries for apps that do not know requests, in the language of the page.
func langWords(r *http.Request) func(string) string {
	sub, _ := fs.Sub(webFS, "web")
	list, err := loadLanguages(sub)
	if err != nil {
		return func(s string) string { return s }
	}
	l := pickLanguage(list, r)
	return func(s string) string { return cmp.Or(l.Text[s], s) }
}

func (u *User) held(f func() error) (any, error) { u.mu.Lock(); defer u.mu.Unlock(); return nil, f() }

// sureOf asks for the lock again, if one is on.
func (a *UserApp) sureOf(r *http.Request) error {
	if _, l := a.open(); l != nil {
		return l.lock.Sure(lockToken(r))
	}
	return errIn
}

var userSlow = map[string]func(*UserApp, *User, *userIn, *http.Request) (any, error){
	"link": func(a *UserApp, u *User, in *userIn, r *http.Request) (any, error) {
		return u.held(func() error {
			if !u.set.Linking { // whoever has this page for a minute must not be able to read along for good
				if err := a.sureOf(r); err != nil {
					return err
				}
			}
			if in.S == mergeUse {
				return u.startLink(a.ctx, mergeUse, in.On, in.Text)
			}
			return u.startLink(a.ctx, linkUse, u.set.Linking, in.Text)
		})
	},
	"link.qr": func(a *UserApp, u *User, _ *userIn, _ *http.Request) (any, error) {
		u.mu.Lock()
		text := ""
		if l := u.link; l != nil && l.shown && l.step == "open" {
			text = l.text(l.srv, u.id)
		}
		u.mu.Unlock()
		if text == "" {
			return nil, errIn
		}
		return qrcode.Encode(text, qrcode.Medium, 440)
	},
	"unlink": func(a *UserApp, u *User, in *userIn, r *http.Request) (any, error) {
		if err := a.sureOf(r); err != nil {
			return nil, err
		}
		return u.held(func() error { return u.removeDevice(in.ID) })
	},
	"hist": func(a *UserApp, u *User, in *userIn, r *http.Request) (any, error) {
		if err := a.sureOf(r); err != nil {
			return nil, err
		}
		return u.held(func() error { return u.sendHist(a.ctx, in.ID, max(0, in.Days)) })
	},
	"wipe": func(a *UserApp, u *User, _ *userIn, r *http.Request) (any, error) {
		u.mu.Lock()
		can := u.set.Linking || u.own.Gone || u.srvErr == "device_removed"
		u.mu.Unlock()
		if !can {
			return nil, errIn
		}
		return nil, a.erase(u, false)
	},
	"radar": func(a *UserApp, u *User, _ *userIn, _ *http.Request) (any, error) { return a.radar(u), nil },
	"peek": func(_ *UserApp, u *User, in *userIn, r *http.Request) (any, error) {
		v, err := u.readInvite(r.Context(), in.Text)
		if err != nil {
			return nil, err
		}
		u.mu.Lock()
		defer u.mu.Unlock()
		p := u.places[v.ID]
		if p != nil && p.FP != v.FP && !v.Sure {
			return nil, errors.New("other_cert")
		}
		return obj{"id": v.ID, "name": v.Name, "check": checkNumber(v.ID, v.FP), "sure": v.Sure, "code": v.Code, "known": p != nil, "fp": v.FP, "addr": v.Addrs[0]}, nil
	},
	"join": func(_ *UserApp, u *User, in *userIn, r *http.Request) (any, error) {
		if in.ID != "" { // one that was found by its signed signal
			return u.held(func() error {
				f := u.found[in.ID]
				if f == nil {
					return errors.New("away")
				}
				if in.S != checkNumber(f.ID, f.FP) { // it must be the one whose number was shown
					return errors.New("other_cert")
				}
				return u.join(invite{ID: f.ID, FP: f.FP, Name: f.Name, Code: cleanCode(in.Code), Addrs: f.addrs()})
			})
		}
		v, err := u.readInvite(r.Context(), in.Text)
		if err != nil {
			return nil, err
		}
		if in.S != checkNumber(v.ID, v.FP) {
			return nil, errors.New("other_cert")
		}
		v.Code = cmp.Or(cleanCode(in.Code), v.Code)
		return u.held(func() error { return u.join(v) })
	},
	"clip": func(_ *UserApp, u *User, in *userIn, r *http.Request) (any, error) {
		var f *fileRef
		u.mu.Lock()
		b := u.clip(in.Seq)
		for _, m := range u.msgs {
			if m.Seq == in.Seq && m.Voice > 0 {
				f = m.File
			}
		}
		u.mu.Unlock()
		if b != nil {
			return b, nil
		}
		if f == nil {
			return nil, errIn
		}
		b, err := u.getFile(r.Context(), f) // a long one for a device that is not the first of the person
		if err == nil && len(b) <= voiceMax {
			u.mu.Lock()
			u.write(func(tx *Tx) error { return tx.Bucket(bClips).Put(key64(in.Seq), b) })
			u.mu.Unlock()
		}
		return b, err
	},
	"file": func(_ *UserApp, u *User, in *userIn, r *http.Request) (any, error) {
		var f *fileRef
		u.held(func() error {
			for _, m := range u.msgs {
				if m.Seq == in.Seq {
					f = m.File
				}
			}
			return nil
		})
		if f == nil {
			return nil, errIn
		}
		return u.getFile(r.Context(), f)
	},
	"need": func(_ *UserApp, u *User, in *userIn, r *http.Request) (any, error) {
		w := langWords(r)
		u.mu.Lock()
		defer u.mu.Unlock()
		if u.set.Hidden && in.On { // the page said so on its button
			u.set.Hidden = false
			u.saveSet()
			u.reconnect()
		}
		key, err := u.newNeed(in.C, in.Place, in.Details, in.N, w)
		return obj{"key": key}, err
	},
	"need.set": func(_ *UserApp, u *User, in *userIn, r *http.Request) (any, error) {
		w := langWords(r)
		return u.held(func() error {
			q := u.needs[in.Key]
			if q == nil || q.From != u.id || q.ended() || !slices.Contains([]string{"open", "helped", "done", "cancelled"}, in.S) {
				return errIn
			}
			if q.S = in.S; q.ended() {
				q.Met = nil
			}
			if q.E = nil; in.S == "helped" {
				e := min(max(in.Eta, 1), 240)
				q.E = &e
			}
			return u.publish(q, w)
		})
	},
	"code": func(a *UserApp, u *User, _ *userIn, r *http.Request) (any, error) {
		_, l := a.open()
		if err := l.lock.Sure(lockToken(r)); err != nil {
			return nil, err
		}
		u.mu.Lock()
		defer u.mu.Unlock()
		return obj{"code": recoveryCode(u.sign.Seed())}, nil
	},
	"code.seen": func(a *UserApp, u *User, _ *userIn, _ *http.Request) (any, error) {
		_, l := a.open()
		l.st.mu.Lock()
		l.st.set.CodeSeen = true
		l.st.mu.Unlock()
		return u.held(func() error { u.set.Saved = true; return u.saveSet() })
	},
	"start": func(a *UserApp, _ *User, in *userIn, _ *http.Request) (any, error) {
		return nil, setUserStart(in.On, a.exe)
	},
	"server": func(a *UserApp, _ *User, in *userIn, _ *http.Request) (any, error) {
		if product == releases.Messages || !in.On {
			return nil, errIn
		}
		a.hot.Stop()
		if err := a.setRole("both"); err != nil {
			return nil, err
		}
		return nil, a.spawn("-mode", "server")
	},
	"hotspot": func(a *UserApp, u *User, in *userIn, _ *http.Request) (any, error) {
		if !in.On {
			a.hot.Stop()
			return nil, nil
		}
		if a.beside(u) {
			return nil, errors.New("server_has_it")
		}
		if code := (wifiJoin{SSID: in.SSID, Pass: in.Pass, Sec: "psk"}).check(); code != "" {
			return nil, errors.New(code)
		}
		a.hot.Start(in.SSID, in.Pass)
		return nil, nil
	},
	"wifi.join": func(a *UserApp, u *User, in *userIn, r *http.Request) (any, error) {
		if a.beside(u) {
			return nil, errors.New("server_has_it")
		}
		j := wifiJoin{Dev: in.Dev, SSID: in.SSID, Pass: in.Pass, Sec: in.Sec, Known: in.On}
		if code := j.check(); code != "" {
			return nil, errors.New(code)
		}
		if err := wifiConnect(r.Context(), j); err != nil {
			log.Print("wifi join: ", err)
			if wifiErr(err) == "wifi_failed" {
				problem("error", "wifi.join", err)
			}
			return nil, errors.New(wifiErr(err))
		}
		return nil, nil
	},
	"settings": func(_ *UserApp, _ *User, in *userIn, _ *http.Request) (any, error) {
		openSettings(in.Page)
		return nil, nil
	},
}

func (a *UserApp) beside(u *User) bool { u.mu.Lock(); defer u.mu.Unlock(); return u.here }

// radar gives everything near. The search for Wi-Fi networks goes on only while a page shows the radar.
func (a *UserApp) radar(u *User) obj {
	u.mu.Lock()
	wifi, bt := u.on("wifi"), u.radio.List
	if !u.on("bt") {
		bt = nil
	}
	near := []obj{}
	seen := map[string]bool{}
	heard := map[string]nearSeen{}
	for _, d := range bt {
		heard[d.Key] = d
	}
	for l := range u.links {
		if l.peer != "" && !seen[l.peer] {
			seen[l.peer] = true
			o := u.personView(l.peer)
			for x := range u.links {
				if d, ok := heard[x.key]; ok && x.peer == l.peer && x.via == "bt" {
					o["rssi"] = d.RSSI
					delete(heard, x.key)
				}
			}
			near = append(near, o)
		}
	}
	devices := []nearSeen{}
	for _, d := range bt {
		if _, ok := heard[d.Key]; ok {
			devices = append(devices, d)
		}
	}
	servers := []obj{}
	if u.on("server") {
		servers = u.nearServers()
	}
	far := []obj{}
	if u.srv != nil {
		for _, m := range []map[string]bool{u.srv.online, u.srv.area} {
			for id := range m {
				if !seen[id] && !u.isMe(id) && u.devOf[id] == "" && u.nameOf(id) != "" && u.bar(id) != "blocked" && len(far) < 300 {
					seen[id] = true
					far = append(far, u.personView(id))
				}
			}
		}
	}
	u.wanted = time.Now()
	u.mu.Unlock()
	slices.SortFunc(far, func(a, b obj) int { return cmp.Compare(a["name"].(string), b["name"].(string)) })

	a.mu.Lock()
	defer a.mu.Unlock()
	if wifi && wifiCan().Scan && !a.scan && time.Since(a.scanned) > 12*time.Second {
		a.scan = true
		go func() {
			ctx, cancel := context.WithTimeout(a.ctx, 30*time.Second)
			defer cancel()
			l, err := wifiScan(ctx)
			a.mu.Lock()
			a.scan, a.scanned, a.wifi, a.wifiErr = false, time.Now(), l, ""
			if err != nil {
				a.wifiErr = wifiErr(err)
			}
			a.mu.Unlock()
			a.changed("near")
		}()
	}
	out := obj{"near": near, "devices": devices, "servers": servers, "far": far, "wifi": []wifiNet{}, "wifiErr": ""}
	if wifi {
		out["wifiErr"] = a.wifiErr
		if a.wifi.Nets != nil {
			out["wifi"] = a.wifi.Nets
		}
	}
	if !wifiCan().Scan {
		out["wifiErr"] = "unsupported"
	}
	return out
}

// fileMark tells whether another program took the place of this one on the disk.
func fileMark(path string) string {
	s, err := os.Stat(path)
	if err != nil {
		return ""
	}
	return s.ModTime().UTC().String() + " " + itoa(int(s.Size()))
}
