package main

import (
	"bytes"
	"embed"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"html"
	"io"
	"io/fs"
	"log"
	"mime"
	"net"
	"net/http"
	"net/url"
	"os"
	"regexp"
	"runtime"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"

	qrcode "github.com/skip2/go-qrcode"
)

//go:embed web
var webFS embed.FS

// caps lists what this server can carry. "live" moves call audio and video between phone apps.
const caps = "chat,file,live"

type App struct {
	exe       string // this program
	apkBeside string // an app.apk next to the program, used when the data folder has none
	always    Always
	st        *Store
	hub       *Hub
	mesh      *Mesh
	httpPort  int
	tlsPort   int
	port80    bool
	certFP    string
	apk       string // optional Android app file that phones can download without internet
	mdns      *Discovery
	announce  bool // false when discovery is turned off on the command line
	beacon    *Beacon
	local     *LocalName
	bridge    *Bridge
	hotspot   *Hotspot
	lock      *Lock
	stop      func()
	upMu      sync.Mutex
	uploads   map[string]*blobPut // file id -> the PUT in progress
}

func (a *App) base(ip string) string {
	if a.port80 {
		return "http://" + ip
	}
	return "http://" + net.JoinHostPort(ip, strconv.Itoa(a.httpPort))
}

func (a *App) joinURL(ip string) string {
	s := a.st.Settings()
	q := url.Values{"id": {a.st.id}, "tls": {strconv.Itoa(a.tlsPort)}, "fp": {a.certFP}}
	if s.Join == "code" {
		q.Set("c", s.JoinCode)
	}
	if name, pass := a.wifiFor(ip); name != "" {
		q.Set("w", name)
		q.Set("p", pass)
	}
	return a.base(ip) + "/#" + strings.ReplaceAll(q.Encode(), "+", "%20")
}

// wifiFor returns the network a phone must join to reach this address.
func (a *App) wifiFor(ip string) (name, pass string) {
	if name, pass, on := a.hotspot.Creds(); on && isHotspotIP(ip) {
		return name, pass
	}
	s := a.st.Settings()
	return s.WifiName, s.WifiPass
}

// wifiQR is the common format that phone cameras read to join a Wi-Fi network.
func wifiQR(name, pass string) string {
	esc := strings.NewReplacer(`\`, `\\`, `;`, `\;`, `,`, `\,`, `"`, `\"`, `:`, `\:`)
	if pass == "" {
		return "WIFI:T:nopass;S:" + esc.Replace(name) + ";;"
	}
	return "WIFI:T:WPA;S:" + esc.Replace(name) + ";P:" + esc.Replace(pass) + ";;"
}

// Windows can have wrong file types in its registry, which would stop the pages from loading.
func init() {
	for ext, t := range map[string]string{".js": "text/javascript; charset=utf-8", ".css": "text/css; charset=utf-8", ".html": "text/html; charset=utf-8", ".svg": "image/svg+xml", ".woff2": "font/woff2"} {
		mime.AddExtensionType(ext, t)
	}
}

func reply(w http.ResponseWriter, v any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	json.NewEncoder(w).Encode(v)
}

func headers(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		h := w.Header()
		h.Set("X-Content-Type-Options", "nosniff")
		h.Set("X-Frame-Options", "DENY")
		h.Set("Referrer-Policy", "no-referrer")
		h.Set("Cache-Control", "no-store")
		h.Set("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' blob:; media-src blob:; font-src 'self'; connect-src 'self' ws: wss:; base-uri 'none'; form-action 'none'; frame-ancestors 'none'")
		defer func() { // Go goes on after a fault in here, so it is noted and nothing else changes
			if x := recover(); x != nil {
				if x != http.ErrAbortHandler {
					err, _ := x.(error)
					problem("error", "page.fault", err)
				}
				panic(x)
			}
		}()
		next.ServeHTTP(w, r)
	})
}

// brandLink matches a link to a file whose look can change between versions.
var brandLink = regexp.MustCompile(`"/(brand|art)/[^"]+`)

// stamp adds the version to such links, so that an update never shows a browser's stored copy of the old look.
func stamp(raw []byte) []byte { return brandLink.ReplaceAll(raw, []byte("$0?v="+version)) }

// html serves a page with the author's name filled in.
func (a *App) html(name string) http.HandlerFunc {
	raw, err := webFS.ReadFile("web/" + name)
	if err != nil {
		panic(err)
	}
	raw = bytes.ReplaceAll(stamp(raw), []byte("%AUTHOR%"), []byte(html.EscapeString(author)))
	return func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		w.Write(raw)
	}
}

// public serves phones: the protocol and the browser client. It has no admin routes.
func (a *App) public() *http.ServeMux {
	mux := http.NewServeMux()
	sub, err := fs.Sub(webFS, "web")
	if err != nil {
		panic(err)
	}
	style, err := fs.ReadFile(sub, "style.css")
	if err != nil {
		panic(err)
	}
	style = stamp(style)
	page := func(name string) http.HandlerFunc {
		if strings.HasSuffix(name, ".html") {
			return a.html(name)
		}
		return func(w http.ResponseWriter, r *http.Request) { http.ServeFileFS(w, r, sub, name) }
	}
	mux.HandleFunc("GET /style.css", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/css; charset=utf-8")
		w.Write(style)
	})
	mux.HandleFunc("GET /{$}", page("client.html"))
	for _, f := range []string{"client.js", "crypto.js", "ogg.js", "i18n.js", "need.js", "help.js"} {
		mux.HandleFunc("GET /"+f, page(f))
	}
	// The legal pages, with those of another language in a folder of their own when the build has them.
	for _, pattern := range []string{"legal/*.*", "legal/*/*.*"} {
		files, _ := fs.Glob(sub, pattern)
		for _, f := range files {
			mux.HandleFunc("GET /"+f, page(f))
		}
	}
	langs, err := loadLanguages(sub)
	if err != nil {
		panic(err) // the files are part of the program
	}
	mux.HandleFunc("GET /lang.js", langScript(sub, langs))
	files := http.FileServerFS(sub)
	look := func(w http.ResponseWriter, r *http.Request) {
		if strings.HasSuffix(r.URL.Path, "/") {
			http.NotFound(w, r)
			return
		}
		// Fonts are heavy on a weak link and do not change. Other files are kept only under a link with this version.
		if strings.HasSuffix(r.URL.Path, ".woff2") || r.URL.Query().Get("v") == version {
			w.Header().Set("Cache-Control", "max-age=2592000")
		}
		files.ServeHTTP(w, r)
	}
	mux.HandleFunc("GET /brand/", look)
	mux.HandleFunc("GET /art/", look)
	mux.HandleFunc("GET /v1/info", func(w http.ResponseWriter, r *http.Request) {
		s := a.st.Settings()
		reply(w, obj{"app": "lockdownchat", "v": protoVersion, "serverId": a.st.id, "name": s.PublicName(), "caps": caps, "tlsPort": a.tlsPort, "fp": a.certFP})
	})
	// Lockdown Chat on the same computer asks this, because the two share one Bluetooth.
	mux.HandleFunc("GET /v1/here", a.localOnly(func(w http.ResponseWriter, r *http.Request) {
		reply(w, obj{"bluetooth": radioSupported && a.st.Settings().Bluetooth})
	}))
	mux.HandleFunc("GET /v1/ws", a.hub.ServeWS)
	a.mesh.up.routes(mux)
	mux.HandleFunc("GET /app.apk", func(w http.ResponseWriter, r *http.Request) {
		path := a.apkFile()
		if path == "" {
			http.NotFound(w, r)
			return
		}
		w.Header().Set("Content-Type", "application/vnd.android.package-archive")
		w.Header().Set("Content-Disposition", `attachment; filename="lockdown-chat.apk"`)
		http.ServeFile(w, r, path)
	})
	mux.HandleFunc("PUT /v1/blob/{id}", a.putBlob)
	mux.HandleFunc("GET /v1/blob/{id}", a.getBlob)
	mux.HandleFunc("GET /v1/blob/{id}/have", a.blobHave)
	return mux
}

// apkFile finds the Android app that this server offers to phones, or gives "".
func (a *App) apkFile() string {
	own := ""
	for _, p := range []string{a.apk, a.apkBeside} {
		if s, err := os.Stat(p); p != "" && err == nil && s.Mode().IsRegular() {
			own = p
			break
		}
	}
	if a.mesh == nil {
		return own
	}
	// Anyone can bring a signed app, also an old one. It replaces the owner's file only when it is surely newer.
	p, code := a.mesh.up.APK()
	if mine := apkCode(own); p != "" && (own == "" || mine > 0 && mine < code) {
		return p
	}
	return own
}

// appRoutes serves the TLS port: phone apps and neighbouring servers.
func (a *App) appRoutes() http.Handler {
	mux := a.public()
	mux.HandleFunc("GET /v1/peer", a.mesh.ServeWS)
	return mux
}

const partExt = ".part"

// blobPut is one PUT in progress. A phone that lost its link comes back before the old request
// has noticed, so the new request stops the old one instead of waiting for it to time out.
type blobPut struct {
	stop func()
	done chan struct{}
}

func (a *App) beginUpload(id string, stop func()) func() {
	mine := &blobPut{stop, make(chan struct{})}
	for {
		a.upMu.Lock()
		old := a.uploads[id]
		if old == nil {
			if a.uploads == nil {
				a.uploads = map[string]*blobPut{}
			}
			a.uploads[id] = mine
			a.upMu.Unlock()
			return func() {
				a.upMu.Lock()
				delete(a.uploads, id)
				a.upMu.Unlock()
				close(mine.done)
			}
		}
		old.stop() // under the lock, so it cannot touch a request that has already ended
		a.upMu.Unlock()
		<-old.done
	}
}

// putBlob keeps what arrived when the link breaks. ?from=n continues at byte n; without it the upload starts over.
func (a *App) putBlob(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	if _, ok := a.st.Blob(id); !blobRe.MatchString(id) || !ok {
		http.NotFound(w, r)
		return
	}
	rc := http.NewResponseController(w)
	defer a.beginUpload(id, func() { rc.SetReadDeadline(time.Now()) })()
	m, ok := a.st.Blob(id) // read again: an earlier request may have finished it
	if !ok || m.Done || now()-m.At > blobTicketTT.Milliseconds() {
		http.Error(w, "ticket used or expired", http.StatusConflict)
		return
	}
	part := a.st.blobPath(id) + partExt
	f, err := os.OpenFile(part, os.O_CREATE|os.O_WRONLY, 0o600)
	if err != nil {
		http.Error(w, "storage", http.StatusInternalServerError)
		return
	}
	defer f.Close()
	have, err := f.Seek(0, io.SeekEnd)
	from := int64(0)
	if q := r.URL.Query().Get("from"); err == nil && q != "" {
		if from, err = strconv.ParseInt(q, 10, 64); err != nil || from < 0 || from > have {
			http.Error(w, "nothing stored up to that byte", http.StatusRequestedRangeNotSatisfiable)
			return
		}
	}
	if err == nil {
		err = f.Truncate(from)
	}
	if err == nil {
		_, err = f.Seek(from, io.SeekStart)
	}
	if err != nil {
		http.Error(w, "storage", http.StatusInternalServerError)
		return
	}
	fresh, src, n := a.st.Newcomer(m.Owner), addrKey(r), int64(0)
	body := http.MaxBytesReader(w, r.Body, m.Size-from)
	for err == nil {
		const step = 4 << 20
		if a.st.blobBytes()+step > maxBlobTotal+maxBlobSize || fresh && !a.hub.takeN(a.hub.sizes, "files "+src, float64(min(step, m.Size-from-n)), newFilesBurst, newFilesSec) {
			http.Error(w, "storage", http.StatusInsufficientStorage)
			return
		}
		var k int64
		k, err = io.CopyN(f, body, step)
		n += k
	}
	if err == io.EOF {
		err = nil
	}
	if big := new(http.MaxBytesError); errors.As(err, &big) {
		f.Truncate(0)
	}
	if err != nil || from+n != m.Size {
		http.Error(w, "size mismatch or interrupted", http.StatusBadRequest)
		return
	}
	if err = f.Sync(); err == nil {
		err = f.Close() // Windows does not rename an open file
	}
	if err == nil {
		err = os.Rename(part, a.st.blobPath(id))
	}
	if err == nil {
		var fx Effects
		fx, err = a.st.FinishBlob(id, m, true)
		a.hub.Notify(fx)
	}
	if err != nil {
		log.Print("blob: ", err)
		problem("error", "store.blob", err)
		http.Error(w, "storage", http.StatusInternalServerError)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// blobHave tells an uploader where to continue. Only this server's own uploads are known here.
func (a *App) blobHave(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	m, ok := a.st.Blob(id)
	if !blobRe.MatchString(id) || !ok {
		http.NotFound(w, r)
		return
	}
	have := m.Size
	if !m.Done {
		have = 0
		if fi, err := os.Stat(a.st.blobPath(id) + partExt); err == nil {
			have = fi.Size()
		}
	}
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	json.NewEncoder(w).Encode(obj{"have": have, "size": m.Size, "done": m.Done})
}

// getBlob needs no login: the 128-bit random id travels only inside encrypted messages, and the content is encrypted.
func (a *App) getBlob(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	if !blobRe.MatchString(id) || a.mesh.Fetch(r.Context(), id, nil) != nil {
		http.NotFound(w, r)
		return
	}
	w.Header().Set("Content-Type", "application/octet-stream")
	http.ServeFile(w, r, a.st.blobPath(id))
}

// localOnly limits admin to this computer. The Host check stops DNS rebinding, and the
// custom header stops other web pages from sending commands (it forces a refused preflight).
func (a *App) localOnly(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		ip, _, _ := net.SplitHostPort(r.RemoteAddr)
		host, _, err := net.SplitHostPort(r.Host)
		if err != nil {
			host = r.Host
		}
		p := net.ParseIP(ip)
		if p == nil || !p.IsLoopback() || (host != "127.0.0.1" && host != "localhost") {
			http.NotFound(w, r)
			return
		}
		if r.Method != http.MethodGet && r.Header.Get("X-LDC-Admin") != "1" {
			http.Error(w, "forbidden", http.StatusForbidden)
			return
		}
		next(w, r)
	}
}

func (a *App) routes() http.Handler {
	mux := a.public()
	page := func(name string) http.HandlerFunc {
		return a.localOnly(func(w http.ResponseWriter, r *http.Request) {
			http.ServeFileFS(w, r, webFS, "web/"+name)
		})
	}
	mux.HandleFunc("GET /admin", a.localOnly(a.html("admin.html")))
	mux.HandleFunc("GET /admin/admin.js", page("admin.js"))
	mux.HandleFunc("GET /admin/api/state", a.unlocked(a.adminState))
	mux.HandleFunc("GET /admin/api/qr", a.unlocked(func(w http.ResponseWriter, r *http.Request) {
		text := ""
		if r.URL.Query().Get("wifi") != "" {
			if name, pass := a.wifiFor(r.URL.Query().Get("ip")); name != "" {
				text = wifiQR(name, pass)
			}
		} else if ip := net.ParseIP(r.URL.Query().Get("ip")); ip != nil {
			text = a.joinURL(ip.String())
		}
		png, err := qrcode.Encode(text, qrcode.Medium, 640)
		if err != nil {
			http.Error(w, "bad request", http.StatusBadRequest)
			return
		}
		w.Header().Set("Content-Type", "image/png")
		w.Write(png)
	}))
	mux.HandleFunc("POST /admin/update", a.unlocked(a.mesh.up.takeBundle))
	mux.HandleFunc("POST /admin/api/{action}", a.unlocked(a.adminAction))
	mux.HandleFunc("POST /admin/reports/{action}", a.unlocked(a.reportAction))
	mux.HandleFunc("GET /admin/lock", a.localOnly(a.lockView))
	mux.HandleFunc("POST /admin/lock/{action}", a.localOnly(a.lockAction))
	return headers(mux)
}

func (a *App) adminState(w http.ResponseWriter, r *http.Request) {
	s := a.st.Settings()
	online := a.hub.People()
	members := []obj{}
	for _, m := range a.st.AllMembers(0) {
		id := hex.EncodeToString(decodeKey(m.SignKey, 32))
		devices := 1
		if e, ok := a.st.Devs(id); ok {
			devices += len(e.List.Devs)
		}
		members = append(members, obj{"id": id, "name": m.Name, "online": online[id], "seen": m.Seen, "hidden": m.Hidden, "devices": devices})
	}
	blocked := []obj{}
	for _, m := range a.st.BlockedList() {
		blocked = append(blocked, obj{"id": m.SignKey, "name": m.Name})
	}
	addrs := []obj{}
	list := localAddrs()
	reachable := slices.ContainsFunc(list, func(x Addr) bool { return !x.Virtual })
	for _, x := range list {
		if x.Virtual && reachable {
			continue // no phone can reach it
		}
		addrs = append(addrs, obj{"ip": x.IP, "iface": x.Iface, "kind": x.Kind, "wifi": first(a.wifiFor(x.IP)), "url": a.base(x.IP), "peer": net.JoinHostPort(x.IP, strconv.Itoa(a.tlsPort))})
	}
	links, manual := a.mesh.View()
	area, _, known := a.mesh.Area()
	waiting, bytes := a.st.Stats()
	needs, open := a.needList()
	reply(w, obj{"requests": needs, "requestsOpen": open, "id": a.st.id, "name": s.Name, "hideName": s.HideName, "joinCode": s.JoinCode, "join": s.Join, "netKey": s.NetKey, "wifiName": s.WifiName, "wifiPass": s.WifiPass,
		"addrs": addrs, "mdns": a.mdns.On(), "members": members, "blocked": blocked, "links": links, "running": len(area) + 1, "known": known, "manual": manual, "apk": a.apkFile() != "", "apkPath": a.apk,
		"cards": netCards(), "bluetooth": a.bridge.State(), "radios": a.hub.radios.View(), "hotspot": a.hotspot.View(), "can": wifiCan(), "system": runtime.GOOS,
		"signal": a.signalView(), "always": s.Always, "messages": oldMessages(), "oldIP": s.OldIP, "inviteIP": s.InviteIP, "copyAt": a.mesh.CopyAt(), "clockOdd": a.hub.clockOdd(), "now": now(),
		"waiting": waiting, "blobBytes": bytes, "keepDays": int(a.st.keep.Hours() / 24), "version": version, "record": s.Record, "recordDays": recordDays, "guard": keyGuard, "codeSeen": s.CodeSeen, "lock": a.lock.View(lockToken(r)), "updates": a.mesh.up.View(), "reports": a.hub.reports.View()})
}

// needList shows the owner the requests that have not ended, and how many there are.
func (a *App) needList() ([]obj, int) {
	out, open := []obj{}, 0
	for _, q := range a.st.Requests() {
		if q.ended() {
			continue
		}
		if open++; len(out) == 100 {
			continue
		}
		raw, _ := base64.StdEncoding.DecodeString(q.D)
		env, err := parseEnvelope(raw)
		if err != nil {
			continue
		}
		_, place, details, _ := parseNeed(env)
		m, _ := a.st.Member(q.From)
		out = append(out, obj{"id": q.id(), "from": q.From, "name": m.Name, "c": q.C, "s": q.S, "e": q.E, "n": q.N, "place": place, "details": details,
			"at": q.at(), "stale": q.stale(), "hidden": q.Hidden, "newcomer": a.st.Newcomer(q.From)})
	}
	return out, open
}

func (a *App) reportAction(w http.ResponseWriter, r *http.Request) {
	var in struct {
		ID   string `json:"id"`
		Note string `json:"note"`
		On   bool   `json:"on"`
		Line int    `json:"line"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 32<<10)).Decode(&in); err != nil {
		http.Error(w, "bad json", http.StatusBadRequest)
		return
	}
	if r.PathValue("action") == "page" { // an error in the control page itself: its class, file and line
		pageProblem("page.admin", in.ID, in.Note, in.Line)
		reply(w, obj{})
		return
	}
	out, err := a.hub.reports.act(r.PathValue("action"), in.ID, in.Note, in.On)
	if err != nil {
		if _, ok := err.(codeErr); !ok {
			log.Print("reports: ", err)
			problem("error", "reports.store", err)
			err = errors.New("server_error")
		}
		http.Error(w, err.Error(), http.StatusBadRequest)
		return
	}
	if out == nil {
		out = obj{}
	}
	reply(w, out)
}

func (a *App) adminAction(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Name string   `json:"name"`
		ID   string   `json:"id"`
		Mode string   `json:"mode"`
		Key  string   `json:"key"`
		Addr string   `json:"addr"`
		Pass string   `json:"pass"`
		On   bool     `json:"on"`
		Join wifiJoin `json:"join"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&in); err != nil {
		http.Error(w, "bad json", http.StatusBadRequest)
		return
	}
	bad := func(code string) { http.Error(w, code, http.StatusBadRequest) }
	var err error
	switch r.PathValue("action") {
	case "name":
		name := cleanName(in.Name)
		if name == "" {
			bad("bad_name")
			return
		}
		err = a.st.UpdateSettings(func(s *Settings) { s.Name, s.HideName = name, in.On })
		a.signalChanged(false)
	case "announce":
		err = a.st.UpdateSettings(func(s *Settings) { s.Quiet = !in.On })
		a.signalChanged(true)
	case "rotate":
		err = a.st.UpdateSettings(func(s *Settings) { s.JoinCode = newCode(12) })
		a.hub.record.Add(Line{Kind: "code_changed"})
	case "join":
		if in.Mode != "open" && in.Mode != "code" && in.Mode != "closed" {
			bad("bad_mode")
			return
		}
		err = a.st.UpdateSettings(func(s *Settings) { s.Join = in.Mode })
		a.hub.record.Add(Line{Kind: "join_rule", Note: in.Mode})
		a.signalChanged(false)
	case "wifi":
		if len(in.Name) > 32 || len(in.Pass) > 63 {
			bad("too_long")
			return
		}
		err = a.st.UpdateSettings(func(s *Settings) { s.WifiName, s.WifiPass = in.Name, in.Pass })
	case "netkey":
		key := cleanCode(in.Key)
		if len(key) != 16 {
			bad("bad_key")
			return
		}
		err = a.st.UpdateSettings(func(s *Settings) { s.NetKey = key })
		a.hub.record.Add(Line{Kind: "netkey_changed"})
		a.mdns.Update()
		a.mesh.Reset()
	case "peer.add":
		addr, ok := cleanPeerAddr(strings.TrimSpace(in.Addr))
		if !ok {
			bad("bad_addr")
			return
		}
		err = a.st.UpdateSettings(func(s *Settings) {
			if !slices.Contains(s.Peers, addr) && len(s.Peers) < 50 {
				s.Peers = append(s.Peers, addr)
			}
		})
		a.mesh.Redial()
	case "peer.del":
		err = a.st.UpdateSettings(func(s *Settings) {
			s.Peers = slices.DeleteFunc(s.Peers, func(x string) bool { return x == in.Addr })
		})
	case "block":
		if _, ok := a.st.Member(in.ID); !ok && !a.st.Asked(in.ID) {
			bad("unknown")
			return
		}
		err = a.hub.Block(in.ID)
	case "request.hide":
		q, fx, bug := a.st.HideRequest(in.ID, in.On)
		if bug != nil {
			bad("unknown")
			return
		}
		m, _ := a.st.Member(q.From)
		kind := "request_shown"
		if in.On {
			kind = "request_hidden"
		}
		a.hub.record.Add(Line{Kind: kind, ID: q.From, Name: m.Name, Note: q.C})
		a.hub.Notify(fx)
	case "unblock":
		name := ""
		for _, m := range a.st.BlockedList() {
			if m.SignKey == in.ID {
				name = m.Name
			}
		}
		if err = a.st.SetBlocked(in.ID, false); err == nil {
			a.hub.record.Add(Line{Kind: "unblocked", ID: in.ID, Name: name})
		}
	case "lines":
		list := map[string][]byte{"events": bEvents, "calls": bCalls, "devices": bDevices}[in.Mode]
		if list == nil {
			bad("bad_mode")
			return
		}
		a.hub.record.Flush()
		reply(w, a.st.Lines(list, 500))
		return
	case "lines.clear":
		err = a.hub.record.Clear(in.Mode)
	case "record":
		if in.On != a.st.Settings().Record {
			if err = a.hub.SetRecord(in.On); err == nil {
				kind := "record_off"
				if in.On {
					kind = "record_on"
				}
				a.hub.record.Add(Line{Kind: kind})
			}
		}
	case "recovery":
		if err := a.lock.Sure(lockToken(r)); err != nil { // the code opens the lock for good
			bad(err.Error())
			return
		}
		if err = a.st.UpdateSettings(func(s *Settings) { s.CodeSeen = true }); err == nil {
			a.hub.record.Add(Line{Kind: "code_shown"})
			reply(w, obj{"code": recoveryCode(a.st.db.v.key)})
			return
		}
	case "radio.ports":
		reply(w, radioPorts())
		return
	case "radio.add":
		if code := a.hub.radios.Add(RadioSet{Mode: in.Mode, Addr: in.Addr, Call: in.Name}); code != "" {
			bad(code)
			return
		}
	case "radio.del":
		err = a.hub.radios.Remove(in.Addr)
	case "bluetooth":
		err = a.bridge.Switch(in.On)
	case "wifi.scan":
		l, err := wifiScan(r.Context())
		if err != nil {
			log.Print("wifi scan: ", err)
			problem("error", "wifi.scan", err)
			bad(wifiErr(err))
			return
		}
		reply(w, l)
		return
	case "wifi.join":
		if code := in.Join.check(); code != "" {
			bad(code)
			return
		}
		if err := wifiConnect(r.Context(), in.Join); err != nil {
			log.Print("wifi join: ", err)
			bad(wifiErr(err))
			return
		}
	case "hotspot":
		if !in.On {
			a.hotspot.Stop()
			break
		}
		if code := (wifiJoin{SSID: in.Name, Pass: in.Pass, Sec: "psk"}).check(); code != "" {
			bad(code)
			return
		}
		a.hotspot.Start(in.Name, in.Pass)
	case "always":
		if err = a.always.Switch(in.On); err != nil {
			log.Print("start with the computer: ", err)
			problem("error", "system.start", err)
			bad("denied")
			return
		}
		err = a.st.UpdateSettings(func(s *Settings) { s.Always = in.On })
	case "messages":
		if !oldMessages() {
			bad("unknown")
			return
		}
		if err = spawnSelf("-mode", "user"); err != nil {
			log.Print("messages: ", err)
			problem("error", "program.messages", err)
			bad("denied")
			return
		}
	case "address.ok":
		err = a.st.UpdateSettings(func(s *Settings) { s.OldIP = "" })
	case "settings":
		openSettings(in.Mode)
	case "update":
		s, err := a.mesh.up.Prepare(r.Context(), a.exe)
		if err != nil {
			log.Print("updates: ", err)
			problem("error", "update.start", err)
			bad(updateErr(err))
			return
		}
		next = s
		reply(w, obj{"ok": true})
		go a.stop()
		return
	case "stop":
		reply(w, obj{"ok": true})
		go a.stop()
		return
	default:
		http.NotFound(w, r)
		return
	}
	if err != nil {
		bad(publicErr(err))
		return
	}
	reply(w, obj{"ok": true})
}

func first(a, _ string) string { return a }

func isVirtual(name string) bool {
	n := strings.ToLower(name)
	for _, p := range []string{"docker", "loopback", "veth", "br-", "virbr", "vmnet", "vethernet", "wsl", "virtualbox", "vbox", "parallels", "vmware", "hyper-v", "utun", "tun", "tap", "tailscale", "zerotier", "bridge"} {
		if strings.Contains(n, p) {
			return true
		}
	}
	return false
}
