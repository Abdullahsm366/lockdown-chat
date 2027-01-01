package main

import (
	"bytes"
	"context"
	"crypto/ed25519"
	"crypto/sha256"
	"crypto/tls"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"net/url"
	"runtime"
	"slices"
	"strconv"
	"strings"
	"sync/atomic"
	"time"

	"github.com/coder/websocket"
	"github.com/libp2p/zeroconf/v2"
	"golang.org/x/crypto/chacha20poly1305"
)

// place is a server that this person joined.
type place struct {
	ID      string   `json:"id"`
	Name    string   `json:"name"`
	Addrs   []string `json:"addrs"`
	FP      string   `json:"fp"`
	Code    string   `json:"code,omitempty"`
	Room    uint64   `json:"room"`
	Members uint64   `json:"members"`
	Devs    uint64   `json:"devs,omitempty"`
	LogV    int      `json:"logV,omitempty"` // the terms of its record that I agreed to
	LogDays int      `json:"logDays,omitempty"`
}

type nearServer struct {
	beacon
	at time.Time
}

// server is one connection to a server.
type server struct {
	u      *User
	id     string
	fp     string
	addr   string
	name   string
	ready  bool
	skew   int64 // its clock minus mine
	log    *logTerms
	dev    bool         // it knows several devices of one account
	rep    *reportTerms // nil when it does not take problem reports
	repID  string       // the report that it has to answer
	repAt  time.Time
	online map[string]bool
	area   map[string]bool
	others int
	out    chan any
	queue  []*cargo
	proofs []string // keys that it has to hear about
	wake   chan struct{}
	wait   time.Duration // after slow_down
	hold   time.Time
	ticket map[string]chan serverMsg
	stop   context.CancelCauseFunc

	vSent, vGot atomic.Int64 // bytes of video
	vHere       int64        // that came, counted by the reader alone
}

type serverMsg struct {
	T        string          `json:"t"`
	V        int             `json:"v"`
	ServerID string          `json:"serverId"`
	Name     string          `json:"name"`
	Nonce    string          `json:"nonce"`
	Join     string          `json:"join"`
	Now      int64           `json:"now"`
	Auth     int             `json:"auth"`
	Hide     int             `json:"hide"`
	Req      any             `json:"req"`
	Log      *logTerms       `json:"log"`
	Rep      *reportTerms    `json:"rep"`
	Seq      uint64          `json:"seq"`
	Env      string          `json:"env"`
	List     json.RawMessage `json:"list"`
	Dev      int             `json:"dev"`
	Online   []string        `json:"online"`
	ID       string          `json:"id"`
	On       any             `json:"on"`
	Off      []string        `json:"off"`
	Servers  any             `json:"servers"`
	Code     string          `json:"code"`
	Error    string          `json:"error"`
	Link     int             `json:"link"`
	R        string          `json:"r"`
	Met      bool            `json:"met"`
	Data     string          `json:"data"`
	Why      string          `json:"why"`
	N        uint64          `json:"n"`
	P        int             `json:"p"`
	From     string          `json:"from"`
	To       string          `json:"to"`
}

func text64(b []byte) string { return base64.StdEncoding.EncodeToString(b) }

func (s *server) tell(v any) {
	select {
	case s.out <- v:
	default:
		s.stop(errors.New("the server does not read"))
	}
}

// proof lets the server hear that an envelope arrived. They wait in a list, because there can be many at once.
func (s *server) proof(key string) {
	if len(s.proofs) < proofsMax+proofsNew {
		s.proofs = append(s.proofs, key)
		signal1(s.wake)
	}
}

func (s *server) submit(c *cargo) {
	if slices.Contains(s.queue, c) {
		return
	}
	if c.Own {
		i := slices.IndexFunc(s.queue, func(x *cargo) bool { return !x.Own })
		if i < 0 {
			i = len(s.queue)
		}
		s.queue = slices.Insert(s.queue, i, c)
	} else {
		s.queue = append(s.queue, c)
	}
	signal1(s.wake)
}

func (u *User) on(way string) bool {
	return !u.set.Stopped && !u.set.Off[way] && !u.own.Gone && (!u.set.Linking || way == "server")
}

// addrsOf lists where a server may be, and its certificate. What it signed itself goes first. The caller holds mu.
func (u *User) addrsOf(id string) (addrs []string, fp string) {
	p := u.places[id]
	if p == nil {
		return nil, ""
	}
	if f := u.found[id]; f != nil && time.Since(f.at) < 2*time.Minute {
		addrs = f.addrs()
		if f.FP != p.FP {
			p.FP = f.FP
			u.put(bPlaces, []byte(p.ID), p)
		}
	}
	for _, a := range p.Addrs {
		if !slices.Contains(addrs, a) {
			addrs = append(addrs, a)
		}
	}
	return addrs, p.FP
}

// reconnect closes the connection, so that the loop starts again with what changed. The caller holds mu.
func (u *User) reconnect() {
	if u.srv != nil {
		u.srv.stop(errAgain)
	}
	signal1(u.kick)
}

var errAgain = errors.New("again")

// stay errors are not cured by trying again.
var stay = []string{"bad_code", "join_closed", "blocked", "replaced", "bad_card", "bad_version", "bad_request", "bad_signature", "log", "old_server", "old_login", "other_server", "device_removed", "bad_devs"}

// RunServer keeps the connection to the chosen server.
func (u *User) RunServer(ctx context.Context) {
	wait := time.Second
	for ctx.Err() == nil {
		u.mu.Lock()
		p := u.places[u.set.Server]
		var addrs []string
		fp := ""
		if p != nil && u.on("server") && !u.set.Linking {
			addrs, fp = u.addrsOf(p.ID)
		}
		u.mu.Unlock()
		err := errors.New("off")
		for _, a := range addrs {
			start := time.Now()
			if err = u.connect(ctx, p.ID, a, fp); time.Since(start) > 30*time.Second {
				wait = time.Second
			}
			if err == errAgain || slices.Contains(stay, err.Error()) || ctx.Err() != nil {
				break
			}
		}
		u.mu.Lock()
		last := u.srvErr
		if u.srvErr = ""; len(addrs) > 0 && err != errAgain {
			u.srvErr = "away"
			if code := err.Error(); slices.Contains(stay, code) || code == "rate_limited" || code == "server_full" || code == "server_error" {
				u.srvErr = code
			}
		}
		if last != u.srvErr {
			u.changed("state")
		}
		sleep := wait
		if len(addrs) == 0 || slices.Contains(stay, u.srvErr) {
			sleep = time.Hour
			if r := u.merges[u.id]; r != nil && u.srvErr == "bad_devs" && r.Done != "" { // the server has not joined the accounts yet
				sleep = 10 * time.Minute
			}
		} else if err == errAgain {
			sleep = 0
		}
		u.mu.Unlock()
		wait = min(wait*2, 30*time.Second)
		select {
		case <-ctx.Done():
		case <-u.kick:
			wait = time.Second
		case <-time.After(sleep):
		}
	}
}

func (b *beacon) addrs() (out []string) {
	for _, ip := range b.IPs {
		out = append(out, net.JoinHostPort(ip, strconv.Itoa(b.TLS)))
	}
	return
}

// pinned talks to a server whose certificate is known by its fingerprint.
func pinned(fp string) *http.Client {
	return &http.Client{Transport: &http.Transport{Proxy: nil, DisableKeepAlives: true, DialContext: (&net.Dialer{Timeout: 6 * time.Second}).DialContext, TLSHandshakeTimeout: 10 * time.Second,
		TLSClientConfig: &tls.Config{InsecureSkipVerify: true, MinVersion: tls.VersionTLS12, VerifyConnection: func(cs tls.ConnectionState) error {
			h := sha256.Sum256(cs.PeerCertificates[0].Raw)
			if hex.EncodeToString(h[:]) != fp {
				return errors.New("another certificate")
			}
			return nil
		}}}, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
}

// greet opens a connection and reads the first word of the server.
func greet(ctx context.Context, id, addr, fp string) (_ *websocket.Conn, hello serverMsg, err error) {
	ws, _, err := websocket.Dial(ctx, "wss://"+addr+"/v1/ws", &websocket.DialOptions{HTTPClient: pinned(fp)})
	if err != nil {
		return nil, hello, err
	}
	ws.SetReadLimit(4 << 20)
	_, raw, err := ws.Read(ctx)
	if err == nil {
		err = json.Unmarshal(raw, &hello)
	}
	switch {
	case err != nil:
	case hello.T == "error":
		err = errors.New(hello.Code)
	case hello.T != "hello" || hello.ServerID != id:
		err = errors.New("other_server")
	case hello.Auth < 2: // my signature has to name its certificate, or somebody in between could use it; every server since 0.4.3 can
		err = errors.New("old_login")
	}
	if err != nil {
		ws.CloseNow()
		return nil, hello, err
	}
	return ws, hello, nil
}

func (u *User) connect(ctx context.Context, id, addr, fp string) error {
	ctx, cancel := context.WithCancelCause(ctx)
	defer cancel(nil)
	hctx, hcancel := context.WithTimeout(ctx, 20*time.Second)
	defer hcancel()
	ws, hello, err := greet(hctx, id, addr, fp)
	if err != nil {
		return err
	}
	defer ws.CloseNow()
	read := func(ctx context.Context) (m serverMsg, err error) {
		_, raw, err := ws.Read(ctx)
		if err == nil {
			err = json.Unmarshal(raw, &m)
		}
		return
	}
	if u.oldOnly {
		hello.Dev = 0
	}
	s := &server{u: u, id: id, fp: fp, addr: addr, online: map[string]bool{}, area: map[string]bool{}, out: make(chan any, 2000), wake: make(chan struct{}, 1), ticket: map[string]chan serverMsg{}, stop: cancel, log: hello.Log, dev: hello.Dev > 0, rep: hello.Rep, skew: hello.Now - now()}

	u.mu.Lock()
	p := u.places[id]
	if p == nil || u.set.Server != id || !u.on("server") || u.set.Linking {
		u.mu.Unlock()
		return errAgain
	}
	if hello.Log != nil && (p.LogV != hello.Log.V || p.LogDays < hello.Log.Days) {
		u.logAsk = hello.Log
		u.mu.Unlock()
		return errors.New("log")
	}
	if u.set.Hidden && hello.Hide == 0 {
		u.mu.Unlock()
		return errors.New("old_server")
	}
	auth := obj{"t": "auth", "v": protoVersion, "card": u.card, "roomAfter": p.Room, "membersAfter": p.Members}
	auth["fp"], auth["sig"] = fp, text64(ed25519.Sign(u.sign, authPayloadTLS(id, hello.Nonce, fp)))
	if hello.Req != nil {
		auth["req"] = 1
	}
	if hello.Dev > 0 {
		auth["dev"], auth["devsAfter"] = 1, p.Devs
		if u.own.List != nil {
			auth["devs"] = obj{"list": u.own.List, "cards": u.myCards()}
		}
	}
	if hello.Join == "code" && p.Code != "" {
		auth["joinProof"] = joinProof(hello.Nonce, p.Code, u.card.SignKey)
	}
	if u.set.Hidden {
		auth["hide"] = true
	}
	if hello.Log != nil {
		auth["log"], auth["device"] = hello.Log, userDevice()
	}
	u.mu.Unlock()
	if err := writeJSON(hctx, ws, auth); err != nil {
		return err
	}
	first, err := read(hctx)
	if err != nil {
		return err
	}
	if first.T != "ready" {
		if first.Code == "" {
			first.Code = "server_error"
		}
		return errors.New(first.Code)
	}

	u.mu.Lock()
	s.ready, s.name = true, plainLine(cutUTF8(cmpOr(first.Name, hello.Name), 200))
	u.srv, u.srvErr, u.logAsk = s, "", nil
	u.calls.srv.Store(s)
	p.Name = s.name
	p.Addrs = append([]string{addr}, slices.DeleteFunc(p.Addrs, func(a string) bool { return a == addr })...)
	p.Addrs = p.Addrs[:min(len(p.Addrs), 8)]
	u.put(bPlaces, []byte(id), p)
	for _, own := range []bool{true, false} {
		var list []*cargo
		for _, c := range u.cargo {
			if c.Own == own && c.Srv != id {
				list = append(list, c)
			}
		}
		slices.SortFunc(list, func(a, b *cargo) int { return int(a.At - b.At) })
		for _, c := range list {
			s.submit(c)
		}
	}
	for k, x := range u.proofs {
		if now()-x.At < dayMS {
			s.proof(k)
		}
	}
	s.proxy()
	u.tellMerges()
	if err := u.dropStopped(); err != nil {
		log.Print("devices: ", err)
		problem("error", "devices.list", err)
	}
	u.publish1()
	u.fetchOwn()
	if id := u.histAsk; id != "" { // the two sides give each other what they have
		u.histAsk = ""
		time.AfterFunc(5*time.Second, func() { u.mu.Lock(); u.sendHist(context.Background(), id, 0); u.mu.Unlock() })
	}
	if was := u.set.Seen; was > 0 && now()-was > gapAfter {
		u.askGap(was)
	}
	u.set.Seen = now()
	u.saveSet()
	signal1(u.histIn)
	signal1(u.reportNow)
	u.changed("state")
	u.mu.Unlock()
	defer func() {
		u.mu.Lock()
		if u.link != nil && !u.link.new {
			u.link.send = nil
			u.endLink("away")
		}
		u.set.Seen = now()
		u.saveSet()
		if u.srv == s {
			u.srv = nil
			u.calls.srv.CompareAndSwap(s, nil)
		}
		for _, c := range s.ticket {
			close(c)
		}
		clear(s.ticket)
		u.changed("state")
		u.mu.Unlock()
	}()

	go s.write(ctx, ws)
	in := make(chan serverMsg, 256)
	go func() {
		defer close(in)
		for {
			m, err := read(ctx)
			if err != nil {
				cancel(err)
				return
			}
			if m.T == "live" || m.T == "got" || m.T == "error" && m.Code == "not_online" && m.ID == "" {
				u.calls.live(s, m)
				continue
			}
			select {
			case in <- m:
			case <-ctx.Done():
				return
			}
		}
	}()
	code := ""
	for m := range in {
		list := []serverMsg{m}
	more:
		for len(list) < 200 {
			select {
			case m, ok := <-in:
				if !ok {
					break more
				}
				list = append(list, m)
			default:
				break more
			}
		}
		var acks []any
		u.mu.Lock()
		err := u.batch(func() {
			for _, m := range list {
				if m.T == "error" && m.ID == "" && slices.Contains(stay, m.Code) {
					code = m.Code
				}
				s.take(m, &acks)
			}
		})
		u.mu.Unlock()
		if err != nil { // nothing of it is confirmed
			log.Print("data: ", err)
			problem("error", "store.batch", err)
			cancel(err)
			return err
		}
		for _, a := range acks {
			s.tell(a)
		}
	}
	if code != "" {
		return errors.New(code)
	}
	if err := context.Cause(ctx); err != nil {
		return err
	}
	return errors.New("closed")
}

func cmpOr(a, b string) string {
	if a != "" {
		return a
	}
	return b
}

func (s *server) write(ctx context.Context, ws *websocket.Conn) {
	pace := newBucket(100, 0.9)
	tick := time.NewTicker(500 * time.Millisecond)
	defer tick.Stop()
	put := func(v any) bool {
		if err := writeJSON(ctx, ws, v); err != nil {
			s.stop(err)
			return false
		}
		return true
	}
	for {
		select {
		case <-ctx.Done():
			return
		case v := <-s.out:
			if !put(v) {
				return
			}
			continue
		case <-s.wake:
		case <-tick.C:
			s.u.mu.Lock()
			if s.u.srv == s && s.ready {
				s.u.putList()
			}
			s.u.mu.Unlock()
		}
		for len(s.out) == 0 {
			s.u.mu.Lock()
			var c *cargo
			if len(s.proofs) > 0 {
				k := s.proofs[0]
				s.proofs = s.proofs[1:]
				x, ok := s.u.proofs[k]
				s.u.mu.Unlock()
				if ok && !put(obj{"t": "ack.for", "key": k, "sig": x.Sig}) {
					return
				}
				continue
			}
			if len(s.queue) > 0 && time.Now().After(s.hold) && pace.take() {
				c, s.queue = s.queue[0], s.queue[1:]
			}
			s.u.mu.Unlock()
			if c == nil {
				break
			}
			if !put(obj{"t": "send", "env": text64(c.Raw)}) {
				return
			}
		}
	}
}

func words(v any) (out []string) {
	l, _ := v.([]any)
	for _, x := range l {
		if t, ok := x.(string); ok {
			out = append(out, t)
		}
	}
	return
}

func (s *server) take(m serverMsg, acks *[]any) {
	u := s.u
	env := func() bool {
		raw, err := base64.StdEncoding.DecodeString(m.Env)
		return err != nil || u.receive(raw, linkHops, "server", nil)
	}
	switch m.T {
	case "env":
		if env() {
			*acks = append(*acks, obj{"t": "ack", "seq": m.Seq})
		}
	case "room":
		if p := u.places[s.id]; env() && p != nil && m.Seq > p.Room {
			p.Room = m.Seq
			u.put(bPlaces, []byte(p.ID), p)
		}
	case "urgent":
		env()
	case "relay": // mail of somebody who is linked to me directly
		if raw, err := base64.StdEncoding.DecodeString(m.Env); err == nil {
			u.receive(raw, linkHops, "relay", nil)
		}
	case "members":
		var list []Card
		json.Unmarshal(m.List, &list)
		for i := range list {
			u.learn(&list[i], "")
		}
		if p := u.places[s.id]; m.Seq > 0 && p != nil {
			p.Members = m.Seq
			u.put(bPlaces, []byte(p.ID), p)
			for _, c := range u.cargo { // somebody unknown before may be known now
				if c.Own && c.tried == s {
					c.tried = nil
					s.submit(c)
				}
			}
		}
		u.changed("people")
	case "devs":
		var list []struct {
			List   *devList    `json:"list"`
			Cards  []Card      `json:"cards"`
			Merges []mergeItem `json:"merges"`
		}
		json.Unmarshal(m.List, &list)
		for _, x := range list {
			for i := range x.Merges { // before the list, which may already name the account that goes
				u.takeMerge(&x.Merges[i])
			}
			u.learnDevices(x.List, x.Cards)
		}
		if err := u.dropStopped(); err != nil {
			log.Print("devices: ", err)
			problem("error", "devices.list", err)
		}
		u.carryOut()
		if p := u.places[s.id]; m.Seq > 0 && p != nil {
			p.Devs = m.Seq
			u.put(bPlaces, []byte(p.ID), p)
		}
		if m.ID == u.id && len(list) == 0 && u.own.List == nil {
			if u.noList = true; !u.set.Back { // an empty list says that this app understands devices
				if err := u.signList(nil); err != nil {
					log.Print("devices: ", err)
					problem("error", "devices.list", err)
				}
			}
			u.changed("devices")
		}
	case "report.ok", "report.no":
		u.reported(s, m)
	case "devs.ok":
		u.listTold(m.N, true)
	case "link", "link.open", "link.end":
		if u.link != nil && !u.link.new {
			u.takeLink(m, "")
		}
	case "presence":
		for _, id := range m.Online {
			note(s.online, id)
		}
		if on, ok := m.On.(bool); ok && on {
			note(s.online, m.ID)
		} else if ok {
			delete(s.online, m.ID)
		}
		u.changed("people")
	case "area":
		for _, id := range m.Off {
			delete(s.area, id)
		}
		for _, id := range words(m.On) {
			note(s.area, id)
		}
		l, _ := m.Servers.([]any)
		s.others = len(l)
		u.changed("people")
	case "stored":
		s.answer(m.ID, "")
	case "error":
		if m.ID == "" && u.link != nil && !u.link.new && u.link.step == "open" && slices.Contains(linkErrors, m.Code) {
			u.takeLink(m, "")
			return
		}
		if m.Code == "is_account" || m.Code == "bad_merge" || m.Code == "no_devs" || m.Code == "merge_circle" || m.Code == "is_merged" || m.Code == "hidden" && m.ID == "" || m.Code == "unknown_merge" || m.Code == "merge_stopped" || m.Code == "bad_devs" || m.Code == "old_devs" {
			log.Print("devices: ", m.Code)
			if m.Code == "is_account" || m.Code == "bad_devs" || m.Code == "old_devs" { // the answers to a list
				u.listTold(0, false)
			}
		}
		s.answer(m.ID, m.Code)
	case "reach":
		n, _ := m.Servers.(float64)
		for _, q := range u.needs {
			if q.From == u.id && q.ID == m.ID && n >= 1 {
				q.Reach = int(n)
				u.saveNeed(q)
				u.changed("needs")
			}
		}
	case "log":
		s.log = m.Log
		if p := u.places[s.id]; m.Log != nil && p != nil {
			if p.LogV == m.Log.V && p.LogDays >= m.Log.Days {
				s.tell(obj{"t": "log.ok", "log": m.Log, "device": userDevice()})
			} else {
				u.logAsk = m.Log
				s.stop(errors.New("log"))
			}
		}
		u.changed("state")
	case "blob.ticket":
		if r, _ := m.Req.(string); s.ticket[r] != nil {
			s.ticket[r] <- m
			delete(s.ticket, r)
		}
	}
}

// note keeps what a server says about who is there within bounds.
func note(list map[string]bool, id string) {
	if hexID(id, 32) && len(list) < maxPeople {
		list[id] = true
	}
}

func userDevice() obj { return obj{"os": userSystem(), "app": version} }

// answer is what the server says about an envelope that it got from here.
func (s *server) answer(id, code string) {
	u := s.u
	if id == "" {
		return
	}
	var c *cargo
	for _, x := range u.cargo {
		if hex.EncodeToString(x.env.ID[:]) == id {
			c = x
		}
	}
	if code == "slow_down" {
		s.wait = min(max(2*s.wait, 8*time.Second), 5*time.Minute)
		s.hold = time.Now().Add(s.wait)
		if c != nil {
			s.submit(c)
		}
		return
	}
	if c != nil {
		if code == "" {
			c.Srv = s.id
			k := envTag(c.env)
			u.put(bCargo, k[:], c)
			s.wait = 0
		} else {
			c.tried = s
		}
	}
	if m := u.mineBy(id); m != nil && m.Need == "" && m.St != "got" {
		switch {
		case code == "":
			m.St, m.Why = "stored", ""
		case code == "unknown_recipient" || code == "not_online": // another way may still reach them
			m.Why = code
		default:
			m.St, m.Why = "fail", code
		}
		u.saveMsg(m)
		u.changed("chat")
	}
	u.needAnswer(id, code, now()+s.skew)
}

// proxy asks the server for the mail of those who are linked to me and allowed it.
func (s *server) proxy() {
	list := []obj{}
	for l := range s.u.links {
		if g, ok := s.u.grants[l.peer]; ok && g.Until > now() && len(list) < 8 {
			list = append(list, obj{"card": g.Card, "until": g.Until, "sig": g.Sig})
		}
	}
	s.tell(obj{"t": "proxy", "list": list})
}

// ---- looking for servers ----

// Look asks the network for servers, often while none is connected.
func (u *User) Look(ctx context.Context) {
	for {
		u.mu.Lock()
		on, calm := u.on("server"), u.srv != nil && !u.looking()
		u.mu.Unlock()
		if on {
			u.askAround(ctx)
		}
		wait := 5 * time.Second
		if calm || !on {
			wait = time.Minute
		}
		select {
		case <-ctx.Done():
			return
		case <-u.look:
		case <-time.After(wait):
		}
	}
}

func (u *User) looking() bool { return time.Since(u.wanted) < 30*time.Second }

func (u *User) askAround(ctx context.Context) {
	ctx, cancel := context.WithTimeout(ctx, 3*time.Second)
	defer cancel()
	c, err := net.ListenUDP("udp4", nil)
	if err != nil {
		return
	}
	defer c.Close()
	ask := make([]byte, beaconAskMin+300)
	copy(ask, beaconAsk)
	copy(ask[len(beaconAsk):], randomBytes(16))
	nonce := hex.EncodeToString(ask[len(beaconAsk) : len(beaconAsk)+16])
	to := []net.IP{net.IPv4bcast, net.IPv4(127, 0, 0, 1)}
	for _, n := range broadcastNets() {
		to = append(to, lastIP(n))
	}
	u.mu.Lock()
	for _, p := range u.places {
		for _, a := range p.Addrs {
			if h, _, err := net.SplitHostPort(a); err == nil && net.ParseIP(h) != nil {
				to = append(to, net.ParseIP(h))
			}
		}
	}
	u.mu.Unlock()
	for _, ip := range to {
		c.WriteToUDP(ask, &net.UDPAddr{IP: ip, Port: beaconPort})
	}
	go u.browse(ctx)
	end, _ := ctx.Deadline()
	c.SetReadDeadline(end)
	buf := make([]byte, 4096)
	for ctx.Err() == nil {
		n, _, err := c.ReadFromUDP(buf)
		if err != nil {
			if e, ok := err.(net.Error); ok && e.Timeout() {
				return
			}
			time.Sleep(10 * time.Millisecond) // Windows reports here that an address does not answer
			continue
		}
		var b beacon
		if json.Unmarshal(buf[:n], &b) == nil && b.App == "lockdownchat" && b.N == nonce && b.valid() {
			u.heard(b)
		}
	}
	<-ctx.Done()
}

func (u *User) browse(ctx context.Context) {
	ch := make(chan *zeroconf.ServiceEntry, 16)
	go zeroconf.Browse(ctx, serviceType, "local.", ch, zeroconf.SelectIPTraffic(zeroconf.IPv4))
	for e := range ch {
		f := map[string]string{}
		for _, t := range e.Text {
			k, v, _ := strings.Cut(t, "=")
			f[k] = v
		}
		h, _ := strconv.Atoi(f["http"])
		b := beacon{App: "lockdownchat", V: 1, ID: f["id"], Name: f["name"], TLS: e.Port, HTTP: h, FP: f["fp"], Join: f["join"], Host: f["host"], Sig: f["sig"]}
		if f["ip"] != "" {
			b.IPs = strings.Split(f["ip"], ",")
		}
		if b.valid() {
			u.heard(b)
		}
	}
}

func (u *User) heard(b beacon) {
	b.Name = plainLine(cutUTF8(b.Name, 200))
	u.mu.Lock()
	defer u.mu.Unlock()
	was := u.found[b.ID]
	if was == nil && len(u.found) >= 200 {
		return
	}
	u.found[b.ID] = &nearServer{b, time.Now()}
	if u.srv == nil && u.set.Server == b.ID && (was == nil || time.Since(was.at) > time.Minute || was.FP != b.FP) {
		signal1(u.kick)
	}
	if was == nil {
		u.changed("state")
	}
}

// invite is what a server's QR code, link or typed address says.
type invite struct {
	ID, FP, Name, Code string
	Addrs              []string
	Sure               bool // the fingerprint came with the invitation, not from the network
}

var errAddress = errors.New("bad_address")

func (u *User) readInvite(ctx context.Context, text string) (v invite, err error) {
	text = strings.TrimSpace(text)
	if !strings.Contains(text, "://") {
		text = "http://" + text
	}
	a, err := url.Parse(text)
	if err != nil || a.Hostname() == "" || a.User != nil {
		return v, errAddress
	}
	q, _ := url.ParseQuery(a.Fragment)
	v.Code = cleanCode(q.Get("c"))
	if id, fp := q.Get("id"), q.Get("fp"); hexID(id, 32) && hexID(fp, 32) {
		port, err := strconv.Atoi(q.Get("tls"))
		if err != nil || port < 1 || port > 65535 {
			return v, errAddress
		}
		v.ID, v.FP, v.Addrs, v.Sure = id, fp, []string{net.JoinHostPort(a.Hostname(), strconv.Itoa(port))}, true
		return v, nil
	}
	ports := []string{a.Port()}
	if a.Port() == "" {
		ports = []string{"7480", "80"}
	}
	ctx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	hc := &http.Client{Transport: &http.Transport{Proxy: nil, DisableKeepAlives: true}, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	for _, port := range ports {
		req, rerr := http.NewRequestWithContext(ctx, "GET", "http://"+net.JoinHostPort(a.Hostname(), port)+"/v1/info", nil)
		if rerr != nil {
			return v, errAddress
		}
		res, rerr := hc.Do(req)
		if rerr != nil {
			err = errors.New("away")
			continue
		}
		var info struct {
			App, ServerID, Name, FP string
			TLSPort                 int
		}
		rerr = json.NewDecoder(io.LimitReader(res.Body, 64<<10)).Decode(&info)
		res.Body.Close()
		if rerr != nil || info.App != "lockdownchat" || !hexID(info.ServerID, 32) || !hexID(info.FP, 32) || info.TLSPort < 1 || info.TLSPort > 65535 {
			err = errors.New("no_server")
			continue
		}
		v.ID, v.FP, v.Name, v.Addrs = info.ServerID, info.FP, plainLine(cutUTF8(info.Name, 200)), []string{net.JoinHostPort(a.Hostname(), strconv.Itoa(info.TLSPort))}
		return v, nil
	}
	return v, err
}

// join makes a server the one that is used. A known server with another certificate must have signed that itself.
func (u *User) join(v invite) error {
	p := u.places[v.ID]
	if p == nil {
		if len(u.places) >= 100 {
			return errors.New("bad_request")
		}
		p = &place{ID: v.ID, Name: v.Name}
	} else if f := u.found[v.ID]; p.FP != v.FP && !v.Sure && (f == nil || f.FP != v.FP) {
		return errors.New("other_cert")
	}
	next := *p
	next.FP = v.FP
	if v.Code != "" {
		next.Code = v.Code
	}
	for _, a := range v.Addrs {
		if !slices.Contains(next.Addrs, a) {
			next.Addrs = append([]string{a}, next.Addrs...)
		}
	}
	if err := u.put(bPlaces, []byte(v.ID), &next); err != nil {
		return err
	}
	u.places[v.ID] = &next
	u.set.Server, u.logAsk = v.ID, nil
	if err := u.saveSet(); err != nil {
		return err
	}
	u.srvErr = ""
	u.reconnect()
	return nil
}

// ---- files ----

const (
	fileMax   = 25<<20 - 16
	voiceEach = 8 << 10 // a longer sound goes to further devices as a file
)

func (u *User) sendFile(ctx context.Context, chat, name, mime string, data []byte) error {
	blob, key, err := u.upload(ctx, data)
	if err != nil {
		return err
	}
	f := &fileRef{Name: cutUTF8(plainLine(name), 200), Mime: cutUTF8(mime, 100), Size: int64(len(data)), Blob: blob, Key: key}
	u.mu.Lock()
	defer u.mu.Unlock()
	return u.say(chat, obj{"k": "file", "name": f.Name, "mime": f.Mime, "size": f.Size, "blob": f.Blob, "key": f.Key}, message{File: f})
}

// sendVoice sends a recording: Opus packets, each after its length in two bytes.
func (u *User) sendVoice(ctx context.Context, chat string, data []byte) error {
	ms := voiceTime(data)
	if ms == 0 || chat == "room" || isPerson(u, chat) != nil {
		return errIn
	}
	body := obj{"k": "voice", "id": randomHex(16), "ms": ms, "data": text64(data)}
	m := message{Voice: int64(len(data)), MS: ms, clip: data}
	u.mu.Lock()
	many := len(u.others()) > 0
	if l := u.theirs(chat); l != nil {
		many = many || len(u.devsOf(l)) > 0
	}
	many = many && len(data) > voiceEach && !(u.linked() && u.theirs(chat) == nil)
	u.mu.Unlock()
	if many { // one file for all further devices, instead of the whole sound for each
		if blob, key, err := u.upload(ctx, data); err == nil {
			m.other = obj{"k": "voice", "id": body["id"], "ms": ms, "blob": blob, "key": key, "size": len(data)}
		}
	}
	u.mu.Lock()
	defer u.mu.Unlock()
	return u.say(chat, body, m)
}

// voiceTime checks a recording and gives its length. Zero means that it is not one.
func voiceTime(data []byte) (ms int64) {
	if len(data) == 0 || len(data) > voiceMax {
		return 0
	}
	for len(data) > 0 {
		if len(data) < 3 {
			return 0
		}
		n := int(data[0])<<8 | int(data[1])
		if n == 0 || len(data) < 2+n {
			return 0
		}
		if ms += 20; ms > 31_000 {
			return 0
		}
		data = data[2+n:]
	}
	return
}

// upload gives the server a file that only the holder of the key can read.
func (u *User) upload(ctx context.Context, data []byte) (blob, key64 string, err error) {
	if len(data) == 0 || len(data) > fileMax {
		return "", "", errors.New("too_large")
	}
	u.mu.Lock()
	s := u.srv
	if s == nil || !s.ready {
		u.mu.Unlock()
		return "", "", errors.New("no_server_now")
	}
	req, got := randomHex(8), make(chan serverMsg, 1)
	key := randomBytes(32)
	aead, err := chacha20poly1305.New(key)
	if err != nil {
		u.mu.Unlock()
		return "", "", err
	}
	s.ticket[req] = got
	s.tell(obj{"t": "blob.new", "req": req, "size": len(data) + 16})
	u.mu.Unlock()
	sealed := aead.Seal(nil, make([]byte, 12), data, nil)
	var t serverMsg
	select {
	case t = <-got:
	case <-time.After(20 * time.Second):
	case <-ctx.Done():
	}
	if t.ID == "" || !hexID(t.ID, 16) {
		return "", "", errors.New(cmpOr(t.Error, "upload"))
	}
	hc, base := pinned(s.fp), "https://"+s.addr+"/v1/blob/"+t.ID
	for from, tries := 0, 0; ; tries++ {
		r, err := http.NewRequestWithContext(ctx, "PUT", fmt.Sprintf("%s?from=%d", base, from), bytes.NewReader(sealed[from:]))
		if err != nil {
			return "", "", err
		}
		if res, err := hc.Do(r); err == nil {
			res.Body.Close()
			if res.StatusCode == http.StatusNoContent {
				break
			}
		}
		if tries == 6 || ctx.Err() != nil {
			return "", "", errors.New("upload")
		}
		time.Sleep(time.Duration(tries+1) * time.Second)
		if r, err = http.NewRequestWithContext(ctx, "GET", base+"/have", nil); err != nil {
			return "", "", err
		}
		res, err := hc.Do(r)
		if err != nil {
			continue
		}
		var h struct {
			Have int
			Done bool
		}
		err = json.NewDecoder(io.LimitReader(res.Body, 4096)).Decode(&h)
		res.Body.Close()
		if err != nil || res.StatusCode != http.StatusOK || h.Have < 0 || h.Have > len(sealed) {
			return "", "", errors.New("upload")
		}
		if h.Done {
			break
		}
		from = h.Have
	}
	return t.ID, text64(key), nil
}

func (u *User) getFile(ctx context.Context, f *fileRef) ([]byte, error) {
	u.mu.Lock()
	s := u.srv
	u.mu.Unlock()
	if s == nil {
		return nil, errors.New("no_server_now")
	}
	r, err := http.NewRequestWithContext(ctx, "GET", "https://"+s.addr+"/v1/blob/"+f.Blob, nil)
	if err != nil {
		return nil, err
	}
	res, err := pinned(s.fp).Do(r)
	if err != nil {
		return nil, errors.New("no_file")
	}
	defer res.Body.Close()
	raw, err := io.ReadAll(io.LimitReader(res.Body, fileMax+17))
	if err != nil || res.StatusCode != http.StatusOK {
		return nil, errors.New("no_file")
	}
	aead, err := chacha20poly1305.New(decodeKey(f.Key, 32))
	if err != nil {
		return nil, err
	}
	out, err := aead.Open(nil, make([]byte, 12), raw, nil)
	if err != nil {
		return nil, errors.New("bad_file")
	}
	return out, nil
}

// userSystem is the name of the system that a server's owner may see, if I agreed to its record.
func userSystem() string {
	return cmpOr(map[string]string{"windows": "Windows", "darwin": "macOS", "linux": "Linux"}[runtime.GOOS], runtime.GOOS)
}

// agree accepts the record of the chosen server, whose terms the page showed.
func (u *User) agree() error {
	p := u.places[u.set.Server]
	if p == nil || u.logAsk == nil {
		return errors.New("bad_request")
	}
	p.LogV, p.LogDays, u.logAsk = u.logAsk.V, u.logAsk.Days, nil
	if err := u.put(bPlaces, []byte(p.ID), p); err != nil {
		return err
	}
	u.reconnect()
	return nil
}
