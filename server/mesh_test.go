package main

import (
	"bytes"
	"context"
	"crypto/ed25519"
	"crypto/hpke"
	"crypto/tls"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"math/rand/v2"
	"net"
	"net/http"
	"os"
	"strings"
	"testing"
	"time"

	"github.com/coder/websocket"
)

type tnode struct {
	*App
	dir    string
	addr   string // TLS
	http   string
	cancel context.CancelFunc
}

func startNode(t testing.TB, dir, addr, key string, peers ...string) *tnode {
	t.Helper()
	st, err := openStore(dir, 7*24*time.Hour)
	if err != nil {
		t.Fatal(err)
	}
	st.db.NoSync = true
	st.UpdateSettings(func(s *Settings) { s.NetKey, s.Peers = key, peers })
	cert, fp, err := loadCert(st)
	if err != nil {
		t.Fatal(err)
	}
	if addr == "" {
		addr = "127.0.0.1:0"
	}
	tl, err := net.Listen("tcp", addr)
	if err != nil {
		t.Fatal(err)
	}
	l, _ := net.Listen("tcp", "127.0.0.1:0")
	hub := newHub(st)
	hub.radios = newRadios(hub)
	mesh := newMesh(st, hub, fp)
	ctx, cancel := context.WithCancel(context.Background())
	b0, err := newBridge(hub)
	if err != nil {
		t.Fatal(err)
	}
	hub.bridge = b0
	n := &tnode{App: &App{bridge: b0, hotspot: &Hotspot{}, lock: newLock(st, hub.record), st: st, hub: hub, mesh: mesh, certFP: fp, apk: dir + "/app.apk"}, dir: dir, addr: tl.Addr().String(), http: l.Addr().String()}
	n.mdns = &Discovery{app: n.App}
	srv := &http.Server{Handler: n.routes()}
	ssrv := &http.Server{Handler: headers(n.appRoutes()), TLSConfig: &tls.Config{Certificates: []tls.Certificate{cert}, NextProtos: []string{"http/1.1"}}}
	go srv.Serve(smallBuffer{l})
	go ssrv.ServeTLS(smallBuffer{tl}, "", "")
	go mesh.Run(ctx)
	n.cancel = func() {
		cancel()
		srv.Close()
		ssrv.Close()
		mesh.mu.Lock()
		for _, p := range mesh.peers {
			p.cancel()
		}
		mesh.mu.Unlock()
		hub.mu.Lock()
		for _, c := range hub.conns {
			c.cancel()
		}
		hub.mu.Unlock()
		time.Sleep(50 * time.Millisecond)
		st.Close()
	}
	return n
}

type phone struct {
	t    testing.TB
	name string
	sign ed25519.PrivateKey
	box  hpke.PrivateKey
	card Card
	ws   *websocket.Conn
	got  chan map[string]any
}

func newPhone(t testing.TB, name string) *phone {
	_, sk, _ := ed25519.GenerateKey(nil)
	bk, _ := boxKEM.GenerateKey()
	p := &phone{t: t, name: name, sign: sk, box: bk}
	p.card = Card{SignKey: b64(sk.Public().(ed25519.PublicKey)), BoxKey: b64(bk.PublicKey().Bytes()), Name: name, TS: now()}
	p.card.Sig = b64(ed25519.Sign(sk, cardPayload(p.card)))
	return p
}

func b64(b []byte) string { return base64.StdEncoding.EncodeToString(b) }

func (p *phone) id() string { return hex.EncodeToString(p.sign.Public().(ed25519.PublicKey)) }

func (p *phone) read() map[string]any {
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	_, raw, err := p.ws.Read(ctx)
	if err != nil {
		p.t.Fatalf("%s: %v", p.name, err)
	}
	m := map[string]any{}
	json.Unmarshal(raw, &m)
	return m
}

// login returns the server's answer: ready or an error.
func (p *phone) login(n *tnode, edit func(hello, auth map[string]any)) map[string]any {
	ws, _, err := websocket.Dial(context.Background(), "ws://"+n.http+"/v1/ws", nil)
	if err != nil {
		p.t.Fatal(err)
	}
	return p.loginOn(ws, edit)
}

func (p *phone) loginOn(ws *websocket.Conn, edit func(hello, auth map[string]any)) map[string]any {
	ws.SetReadLimit(1 << 20)
	p.ws = ws
	h := p.read()
	if h["t"] != "hello" {
		return h
	}
	auth := map[string]any{"t": "auth", "v": 1, "card": p.card, "sig": b64(ed25519.Sign(p.sign, authPayload(h["serverId"].(string), h["nonce"].(string))))}
	if edit != nil {
		edit(h, auth)
	}
	writeJSON(context.Background(), ws, auth)
	r := p.read()
	if r["t"] == "ready" {
		got := make(chan map[string]any, 10000)
		p.got = got
		go func() {
			defer close(got)
			heavy := 0
			for {
				_, raw, err := ws.Read(context.Background())
				if err != nil {
					return
				}
				m := map[string]any{}
				json.Unmarshal(raw, &m)
				if m["t"] == "live" && m["p"] == float64(liveVideo) {
					d, _ := base64.StdEncoding.DecodeString(m["data"].(string))
					heavy += len(d)
					writeJSON(context.Background(), ws, map[string]any{"t": "got", "n": heavy})
				}
				got <- m
			}
		}()
	}
	return r
}

func (p *phone) wait(what string, ok func(map[string]any) bool) map[string]any {
	p.t.Helper()
	timeout := time.After(60 * time.Second)
	for {
		select {
		case m, open := <-p.got:
			if !open {
				p.t.Fatalf("%s: connection closed while waiting for %s", p.name, what)
			}
			if ok(m) {
				return m
			}
		case <-timeout:
			p.t.Fatalf("%s: timeout waiting for %s", p.name, what)
		}
	}
}

func (p *phone) make(typ byte, to *phone, text string) (string, []byte) {
	e := Envelope{Type: typ, Created: uint64(now()), TTL: 604800}
	copy(e.ID[:], randomBytes(16))
	var pub hpke.PublicKey
	if to != nil {
		copy(e.To[:], to.sign.Public().(ed25519.PublicKey))
		pub = to.box.PublicKey()
	}
	raw, err := seal(e, p.sign, pub, []byte(text))
	if err != nil {
		p.t.Fatal(err)
	}
	return hex.EncodeToString(e.ID[:]), raw
}

func (p *phone) tell(v any) { writeJSON(context.Background(), p.ws, v) }

func (p *phone) send(raw []byte) { p.tell(map[string]any{"t": "send", "env": b64(raw)}) }

func is(t, id string) func(map[string]any) bool {
	return func(m map[string]any) bool { return m["t"] == t && (id == "" || m["id"] == id) }
}

// text waits for a private message, checks its content and acknowledges it.
func (p *phone) text(want string) {
	p.t.Helper()
	m := p.wait("message "+want, func(m map[string]any) bool {
		if m["t"] != "env" {
			return false
		}
		raw, _ := base64.StdEncoding.DecodeString(m["env"].(string))
		got, err := open(raw, p.box)
		return err == nil && string(got) == want
	})
	p.tell(map[string]any{"t": "ack", "seq": m["seq"]})
}

func eventually(t testing.TB, what string, f func() bool) time.Duration {
	t.Helper()
	start := time.Now()
	for !f() {
		if time.Since(start) > 90*time.Second {
			t.Fatal("never happened: ", what)
		}
		time.Sleep(20 * time.Millisecond)
	}
	return time.Since(start)
}

func knows(n *tnode, p *phone) func() bool {
	return func() bool { _, ok := n.st.Member(p.id()); return ok }
}

const testKey = "ABCDEFGHJKMNPQRS"

func TestOneServer(t *testing.T) {
	n := startNode(t, t.TempDir(), "", testKey)
	a, b := newPhone(t, "A"), newPhone(t, "B")
	a.login(n, nil)
	b.login(n, nil)
	b.ws.CloseNow() // B is away
	id, raw := a.make(envPrivate, b, "hello")
	a.send(raw)
	a.send(raw) // a retry must not duplicate
	a.wait("stored", is("stored", id))
	a.wait("stored", is("stored", id))

	// A restart must not lose the message.
	n.cancel()
	if raw, _ := os.ReadFile(n.dir + "/server.db"); bytes.Contains(raw, []byte("hello")) {
		t.Fatal("the server stored readable text")
	}
	n = startNode(t, n.dir, "", testKey)
	defer n.cancel()
	b.login(n, nil)
	b.text("hello")
	eventually(t, "queue empties", func() bool { w, _ := n.st.Stats(); return w == 0 })
	if got, _ := n.st.Pending(b.id(), 0, 10); len(got) != 0 {
		t.Fatal("duplicate delivery")
	}
}

func TestAccess(t *testing.T) {
	n := startNode(t, t.TempDir(), "", testKey)
	defer n.cancel()
	want := func(got map[string]any, code string) {
		t.Helper()
		if got["code"] != code {
			t.Fatalf("got %v, want %s", got, code)
		}
	}
	a, b := newPhone(t, "A"), newPhone(t, "B")
	want(a.login(n, func(_, m map[string]any) { m["sig"] = b64(make([]byte, 64)) }), "bad_signature")
	want(a.login(n, func(_, m map[string]any) { c := a.card; c.Name = "Boss"; m["card"] = c }), "bad_card")
	n.st.UpdateSettings(func(s *Settings) { s.Join = "code" })
	want(a.login(n, nil), "bad_code")
	r := a.login(n, func(h, m map[string]any) {
		m["joinProof"] = joinProof(h["nonce"].(string), n.st.Settings().JoinCode, a.card.SignKey)
	})
	if r["t"] != "ready" {
		t.Fatal(r)
	}
	n.st.UpdateSettings(func(s *Settings) { s.Join = "closed" })
	want(b.login(n, nil), "join_closed")
	n.st.UpdateSettings(func(s *Settings) { s.Join = "open" })
	b.login(n, nil)

	// Someone else's envelope is accepted only if that person signed it.
	_, raw := a.make(envPrivate, b, "carried")
	raw[len(raw)-1] ^= 1
	b.send(raw)
	b.wait("bad_envelope", func(m map[string]any) bool { return m["code"] == "bad_envelope" })
	raw[len(raw)-1] ^= 1
	b.send(raw)
	b.text("carried")
	_, raw = a.make(envPrivate, newPhone(t, "X"), "x")
	a.send(raw)
	a.wait("unknown", func(m map[string]any) bool { return m["code"] == "unknown_recipient" })

	for i := 0; i < 15; i++ {
		_, raw := a.make(envRoom, nil, "spam")
		a.send(raw)
	}
	a.wait("slow_down", func(m map[string]any) bool { return m["code"] == "slow_down" })

	old := n.st.Settings().JoinCode
	n.hub.Block(a.id())
	a.wait("blocked", func(m map[string]any) bool { return m["code"] == "blocked" })
	want(a.login(n, nil), "blocked")
	if n.st.Settings().JoinCode == old {
		t.Fatal("the join code did not change")
	}
	member := newPhone(t, "M")
	n.st.UpdateSettings(func(s *Settings) { s.Join = "open" })
	if m := member.login(n, nil); m["t"] != "ready" {
		t.Fatal(m)
	}
	n.st.UpdateSettings(func(s *Settings) { s.Join = "code" })
	for range 65 { // one address can hide many phones, so the limit is 60 wrong codes a minute
		newPhone(t, "Z").login(n, nil)
	}
	want(newPhone(t, "Z").login(n, nil), "rate_limited")
	if m := member.login(n, nil); m["t"] != "ready" {
		t.Fatal(m)
	}
}

func TestAdminIsLocalOnly(t *testing.T) {
	n := startNode(t, t.TempDir(), "", testKey)
	defer n.cancel()
	do := func(method, path, host, header, body string) int {
		r, _ := http.NewRequest(method, "http://"+n.http+path, strings.NewReader(body))
		if host != "" {
			r.Host = host
		}
		if header != "" {
			r.Header.Set("X-LDC-Admin", header)
		}
		res, err := http.DefaultClient.Do(r)
		if err != nil {
			t.Fatal(err)
		}
		res.Body.Close()
		return res.StatusCode
	}
	for _, c := range []struct {
		method, path, host, header string
		want                       int
	}{
		{"GET", "/admin/api/state", "", "", 200},
		{"GET", "/admin/api/state", "evil.example", "", 404},
		{"POST", "/admin/api/rotate", "", "", 403},
		{"POST", "/admin/api/rotate", "", "1", 200},
	} {
		if got := do(c.method, c.path, c.host, c.header, "{}"); got != c.want {
			t.Fatal(c, got)
		}
	}
	r, _ := http.NewRequest("GET", "/admin/api/state", nil)
	r.RemoteAddr, r.Host = "192.168.1.9:5000", "127.0.0.1"
	w := &recorder{h: http.Header{}}
	n.routes().ServeHTTP(w, r)
	if w.code != 404 {
		t.Fatal("admin is open to the network", w.code)
	}
}

type recorder struct {
	h    http.Header
	code int
}

func (r *recorder) Header() http.Header         { return r.h }
func (r *recorder) Write(b []byte) (int, error) { return len(b), nil }
func (r *recorder) WriteHeader(c int)           { r.code = c }

func upload(t testing.TB, n *tnode, p *phone, data []byte) string {
	p.tell(map[string]any{"t": "blob.new", "req": "1", "size": len(data)})
	id := p.wait("ticket", is("blob.ticket", ""))["id"].(string)
	r, _ := http.NewRequest("PUT", "http://"+n.http+"/v1/blob/"+id, bytes.NewReader(data))
	res, err := http.DefaultClient.Do(r)
	if err != nil || res.StatusCode != 204 {
		t.Fatal("upload", err, res)
	}
	r, _ = http.NewRequest("PUT", "http://"+n.http+"/v1/blob/"+id, bytes.NewReader(data))
	if res, _ = http.DefaultClient.Do(r); res.StatusCode != 409 {
		t.Fatal("a file was replaced", res.StatusCode)
	}
	return id
}

func download(n *tnode, id string) (int, []byte) {
	res, err := http.Get("http://" + n.http + "/v1/blob/" + id)
	if err != nil {
		return 0, nil
	}
	defer res.Body.Close()
	b, _ := io.ReadAll(res.Body)
	return res.StatusCode, b
}

func TestWrongNetKey(t *testing.T) {
	a := startNode(t, t.TempDir(), "", testKey)
	defer a.cancel()
	b := startNode(t, t.TempDir(), "", "ZZZZZZZZZZZZZZZZ", a.addr)
	defer b.cancel()
	eventually(t, "refusal", func() bool { _, m := b.mesh.View(); return m[0]["error"] == "wrong_net_key" })
	if l, _ := a.mesh.View(); len(l) != 0 {
		t.Fatal("linked with a wrong key")
	}
}

// TestLine: 6 servers where each one reaches only the next. Covers roaming, the split and the files.
func TestLine(t *testing.T) {
	var ns []*tnode
	for i := 0; i < 6; i++ {
		var peers []string
		if i > 0 {
			peers = []string{ns[i-1].addr}
		}
		ns = append(ns, startNode(t, t.TempDir(), "", testKey, peers...))
	}
	defer func() {
		for _, n := range ns {
			n.cancel()
		}
	}()
	a, b := newPhone(t, "A"), newPhone(t, "B")
	a.login(ns[0], nil)
	b.login(ns[5], nil)
	eventually(t, "A learns about B", knows(ns[0], b))
	eventually(t, "B learns about A", knows(ns[5], a))
	_, raw := a.make(envPrivate, b, "six hops")
	a.send(raw)
	b.text("six hops")
	_, raw = b.make(envReceipt, a, "receipt")
	b.send(raw)
	a.text("receipt")
	eventually(t, "all queues empty", func() bool {
		for _, n := range ns {
			if w, _ := n.st.Stats(); w != 0 {
				return false
			}
		}
		return true
	})

	data := randomBytes(3 << 20)
	id := upload(t, ns[0], a, data)
	eventually(t, "the file is known", func() bool { _, ok := ns[5].st.BlobHome(id); return ok })
	if code, got := download(ns[5], id); code != 200 || !bytes.Equal(got, data) {
		t.Fatal("file over 5 hops", code, len(got))
	}
	if code, _ := download(ns[5], randomHex(16)); code != 404 {
		t.Fatal("missing file", code)
	}

	// The network splits in the middle, both sides keep working, then it heals.
	mid := ns[3]
	mid.cancel()
	_, raw = a.make(envPrivate, b, "during the split")
	a.send(raw)
	a.wait("stored", is("stored", ""))
	b.ws.CloseNow()
	ns[3] = startNode(t, mid.dir, mid.addr, testKey, ns[2].addr)
	b.login(ns[2], nil) // B walked to another server, without joining again
	b.text("during the split")
	b.ws.CloseNow()
	time.Sleep(time.Second)
	b.login(ns[5], nil)
	eventually(t, "server 6 caught up", func() bool { return fmt.Sprint(ns[5].st.Vector()) == fmt.Sprint(ns[0].st.Vector()) })
	if got, _ := ns[5].st.Pending(b.id(), 0, 10); len(got) != 0 {
		t.Fatal("delivered twice after roaming")
	}
}

// TestFifty: 50 servers and 500 phones, links as the ring rule picks them, 5 servers switched off.
func TestFifty(t *testing.T) {
	if testing.Short() {
		t.Skip()
	}
	const N, P = 50, 500
	ns := make([]*tnode, N)
	for i := range ns {
		ns[i] = startNode(t, t.TempDir(), "", testKey)
	}
	defer func() {
		for _, n := range ns {
			n.cancel()
		}
	}()
	seeAll := func() {
		for _, n := range ns {
			for _, o := range ns {
				n.mesh.Found(o.st.id, []string{o.addr})
			}
		}
	}
	seeAll()
	total := 0
	eventually(t, "links", func() bool {
		total = 0
		for _, n := range ns {
			l, _ := n.mesh.View()
			if len(l) < 4 {
				return false
			}
			total += len(l)
		}
		return true
	})
	t.Logf("links: %d of %d possible, %.1f per server", total/2, N*(N-1)/2, float64(total)/N)

	ps := make([]*phone, P)
	start := time.Now()
	for i := range ps {
		ps[i] = newPhone(t, fmt.Sprint("P", i))
		if r := ps[i].login(ns[i%N], nil); r["t"] != "ready" {
			t.Fatal(r)
		}
	}
	logins := time.Since(start).Round(time.Millisecond)
	for _, n := range ns {
		eventually(t, "every server knows everyone", func() bool { return len(n.st.Members(0)) == P })
	}
	t.Logf("logins took %v", logins)
	t.Logf("%d people known on all %d servers after %v", P, N, time.Since(start).Round(time.Millisecond))

	var worst, sum time.Duration
	const M = 200
	for i := 0; i < M; i++ {
		x, y := rand.IntN(P), rand.IntN(P)
		if x%N == y%N {
			y = (y + 1) % P
		}
		text := fmt.Sprint("m", i)
		_, raw := ps[x].make(envPrivate, ps[y], text)
		s := time.Now()
		ps[x].send(raw)
		ps[y].text(text)
		d := time.Since(s)
		sum += d
		worst = max(worst, d)
	}
	t.Logf("%d messages between different servers: average %v, worst %v", M, (sum / M).Round(time.Millisecond), worst.Round(time.Millisecond))

	off := map[int]bool{}
	for len(off) < 5 {
		off[rand.IntN(N)] = true
	}
	for i := range off {
		ns[i].cancel()
	}
	_, raw := func() (string, []byte) {
		for i := range ps {
			if !off[i%N] {
				id, raw := ps[i].make(envRoom, nil, "to all")
				ps[i].send(raw)
				return id, raw
			}
		}
		panic("none")
	}()
	want := b64(raw)
	for i, p := range ps {
		if !off[i%N] {
			p.wait("room message", func(m map[string]any) bool { return m["t"] == "room" && m["env"] == want })
		}
	}
	t.Logf("a room message reached every phone on the 45 servers left after 5 were switched off")
	for i := range off {
		ns[i] = startNode(t, ns[i].dir, ns[i].addr, testKey)
	}
	seeAll()
	for i := range off {
		eventually(t, "the returned server catches up", func() bool { got, _ := ns[i].st.Pending("", 0, 10); return len(got) == 1 && got[0].Env == want })
	}
	t.Log("the 5 servers came back and received what they missed")
}

// TestCarrier: C is out of Wi-Fi reach and reaches the server only through B's phone.
func TestCarrier(t *testing.T) {
	n := startNode(t, t.TempDir(), "", testKey)
	defer n.cancel()
	a, b, c := newPhone(t, "A"), newPhone(t, "B"), newPhone(t, "C")
	a.login(n, nil)
	b.login(n, nil)
	consent := func(signer *phone, until int64) map[string]any {
		return map[string]any{"t": "proxy", "list": []any{map[string]any{"card": c.card, "until": until, "sig": b64(ed25519.Sign(signer.sign, proxyPayload(b.id(), until)))}}}
	}
	refused := func(m map[string]any) bool { return m["code"] == "bad_proxy" }
	b.tell(consent(b, now()+60000)) // without C's signature
	b.wait("refusal", refused)
	b.tell(consent(c, now()+2*maxProxyTime))
	b.wait("refusal", refused)
	if _, ok := n.st.Member(c.id()); ok {
		t.Fatal("joined without consent")
	}
	b.tell(consent(c, now()+60000))
	eventually(t, "C is a member", knows(n, c))
	id, raw := a.make(envPrivate, c, "for C")
	a.send(raw)
	m := b.wait("relay", is("relay", ""))
	got, _ := base64.StdEncoding.DecodeString(m["env"].(string))
	if text, err := open(got, c.box); err != nil || string(text) != "for C" {
		t.Fatal("C cannot read", err)
	}
	if _, err := open(got, b.box); err == nil {
		t.Fatal("the carrier can read")
	}
	if w, _ := n.st.Stats(); w != 1 {
		t.Fatal("removed before C confirmed")
	}
	key := c.id() + "|" + a.id() + "|" + id
	b.tell(map[string]any{"t": "ack.for", "key": key, "sig": b64(ed25519.Sign(b.sign, ackPayload(key)))})
	b.wait("refusal", refused)
	b.tell(map[string]any{"t": "ack.for", "key": key, "sig": b64(ed25519.Sign(c.sign, ackPayload(key)))})
	eventually(t, "queue empties", func() bool { w, _ := n.st.Stats(); return w == 0 })
}

func TestSweep(t *testing.T) {
	n := startNode(t, t.TempDir(), "", testKey)
	defer n.cancel()
	a, b := newPhone(t, "A"), newPhone(t, "B")
	b.login(n, nil)
	b.ws.CloseNow()
	a.login(n, nil)
	id, raw := a.make(envPrivate, b, "old")
	a.send(raw)
	a.wait("stored", is("stored", id))
	blob := upload(t, n, a, []byte("data"))
	n.st.Sweep(time.Now().Add(6 * 24 * time.Hour))
	if w, _ := n.st.Stats(); w != 1 {
		t.Fatal("deleted too early")
	}
	n.st.Sweep(time.Now().Add(8 * 24 * time.Hour))
	if w, _ := n.st.Stats(); w != 0 {
		t.Fatal("not deleted")
	}
	if code, _ := download(n, blob); code != 404 {
		t.Fatal("file not deleted")
	}
	if _, err := os.Stat(n.st.blobPath(blob)); err == nil {
		t.Fatal("file left on disk")
	}
}
