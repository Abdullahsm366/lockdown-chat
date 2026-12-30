package main

import (
	"context"
	"crypto/ed25519"
	"crypto/tls"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"math"
	"net/http"
	"testing"
	"time"

	"github.com/coder/websocket"
	bolt "go.etcd.io/bbolt"
)

func TestLogPosition(t *testing.T) {
	dir := t.TempDir()
	s, err := openStore(dir, 7*24*time.Hour)
	if err != nil {
		t.Fatal(err)
	}
	other := hex.EncodeToString(randomBytes(32))
	at := func(o string) uint64 { return s.Vector()[o] }
	a, b := newPhone(t, "A"), newPhone(t, "B")
	s.Login(a.id(), a.card)
	for _, upto := range []uint64{math.MaxUint64, 1 << 62} {
		s.ApplyRemote(other, upto, nil)
		s.ApplyRemote(s.id, upto, nil)
	}
	if at(other) != 0 || at(s.id) != 1 {
		t.Fatal(s.Vector())
	}
	s.ApplyRemote(s.id, 500, nil) // this folder is older than what a neighbour saw
	s.Login(b.id(), b.card)
	if at(s.id) != 501 {
		t.Fatal(s.Vector())
	}

	// Data from an earlier version is put right once, when it is opened.
	s.db.Update(func(tx *bolt.Tx) error {
		tx.Bucket(bMeta).Delete([]byte("vec"))
		tx.Bucket(bVec).Put([]byte(other), key64(9999))
		return tx.Bucket(bVec).Put([]byte(s.id), key64(math.MaxUint64))
	})
	s.db.Close()
	if s, err = openStore(dir, 7*24*time.Hour); err != nil {
		t.Fatal(err)
	}
	defer s.db.Close()
	before := at(s.id)
	if at(other) != 0 || before < 501 || before > uint64(now()) {
		t.Fatal(s.Vector())
	}
	c := newPhone(t, "C")
	if s.Login(c.id(), c.card); at(s.id) != before+1 {
		t.Fatal("nothing was written after the repair")
	}
}

// TestFullInbox fills an inbox and checks who still gets through.
func TestFullInbox(t *testing.T) {
	s, err := openStore(t.TempDir(), 7*24*time.Hour)
	if err != nil {
		t.Fatal(err)
	}
	defer s.db.Close()
	s.db.NoSync = true
	bob := newPhone(t, "Bob")
	s.Login(bob.id(), bob.card)
	queue := func(from string, n int) {
		s.db.Update(func(tx *bolt.Tx) error {
			b, _ := tx.Bucket(bInbox).CreateBucketIfNotExists([]byte(bob.id()))
			for range n {
				q, _ := b.NextSequence()
				put(b, key64(q), msgRef{O: s.id, S: 1, Key: bob.id() + "|" + from + "|" + randomHex(16)})
			}
			return nil
		})
	}
	room := func(from string) (ok bool) {
		s.db.Update(func(tx *bolt.Tx) (err error) { ok, err = makeRoom(tx, bob.id(), from); return })
		return
	}
	strangers := []string{}
	for range 20 {
		id := randomHex(32)
		strangers = append(strangers, id)
		queue(id, maxQueue/20)
	}
	if room(strangers[0]) {
		t.Fatal("someone with many waiting messages got more room")
	}
	if !room(randomHex(32)) {
		t.Fatal("a person with none waiting was refused")
	}
	friend := randomHex(32)
	s.db.Update(func(tx *bolt.Tx) error {
		return put(tx.Bucket(bMsg), []byte(friend+"|"+bob.id()+"|"+randomHex(16)), msgState{Acked: true, Exp: now() + 1e9})
	})
	queue(friend, 300)
	if !room(friend) {
		t.Fatal("someone Bob writes to was refused")
	}
}

func TestManyWaitingConnections(t *testing.T) {
	n := startNode(t, t.TempDir(), "", testKey)
	defer n.cancel()
	for range maxKnockAddr + 20 {
		if ws, _, err := websocket.Dial(context.Background(), "ws://"+n.http+"/v1/ws", nil); err == nil {
			defer ws.CloseNow()
		}
	}
	if m := newPhone(t, "A").login(n, nil); m["t"] != "ready" {
		t.Fatal(m)
	}
	n.hub.mu.Lock()
	defer n.hub.mu.Unlock()
	if len(n.hub.door) > maxKnockAddr {
		t.Fatal(len(n.hub.door))
	}
}

func TestAddrKey(t *testing.T) {
	for in, want := range map[string]string{
		"192.168.1.5:90": "192.168.1.5", "[::ffff:192.168.1.5]:90": "192.168.1.5",
		"[2001:db8:1:2:3::4]:90": "2001:db8:1:2::/64", "[2001:db8:1:2:9::9]:90": "2001:db8:1:2::/64", "[fe80::1%eth0]:1": "fe80::/64",
	} {
		if got := addrKey(&http.Request{RemoteAddr: in}); got != want {
			t.Errorf("%s: %s", in, got)
		}
	}
}

// TestLoginNamesCertificate: a signature made for one certificate opens no other connection.
func TestLoginNamesCertificate(t *testing.T) {
	n := startNode(t, t.TempDir(), "", testKey)
	defer n.cancel()
	try := func(url, signed, said string) any {
		hc := &http.Client{Transport: &http.Transport{TLSClientConfig: &tls.Config{InsecureSkipVerify: true}}}
		ws, _, err := websocket.Dial(context.Background(), url, &websocket.DialOptions{HTTPClient: hc})
		if err != nil {
			t.Fatal(err)
		}
		defer ws.CloseNow()
		ws.SetReadLimit(1 << 20)
		p := newPhone(t, "A")
		p.ws = ws
		h := p.read()
		if h["auth"] != 2.0 {
			t.Fatal(h)
		}
		sig := ed25519.Sign(p.sign, authPayloadTLS(h["serverId"].(string), h["nonce"].(string), signed))
		writeJSON(context.Background(), ws, map[string]any{"t": "auth", "v": 1, "card": p.card, "fp": said, "sig": base64.StdEncoding.EncodeToString(sig)})
		r := p.read()
		if r["t"] == "ready" {
			return "ready"
		}
		return r["code"]
	}
	other := randomHex(32)
	wss, plain := "wss://"+n.addr+"/v1/ws", "ws://"+n.http+"/v1/ws"
	if r := try(wss, n.certFP, n.certFP); r != "ready" {
		t.Fatal(r)
	}
	for _, r := range []any{try(wss, other, other), try(wss, other, n.certFP), try(plain, n.certFP, n.certFP)} {
		if r != "bad_signature" {
			t.Fatal(r)
		}
	}
}

func cards(t *testing.T, k ed25519.PrivateKey, from, n int) (string, []Entry) {
	o := hex.EncodeToString(k.Public().(ed25519.PublicKey))
	var l []Entry
	for i := range n {
		c, _ := json.Marshal(newPhone(t, "x").card)
		e := Entry{O: o, S: uint64(from + i), K: "member", At: now(), D: string(c)}
		e.Sig = b64(ed25519.Sign(k, e.payload()))
		l = append(l, e)
	}
	return o, l
}

func TestHoles(t *testing.T) {
	s, _ := openStore(t.TempDir(), 7*24*time.Hour)
	defer s.db.Close()
	_, k, _ := ed25519.GenerateKey(nil)
	o, l := cards(t, k, 1, 600)
	add := func(e ...Entry) {
		t.Helper()
		if _, err := s.ApplyRemote(o, 0, e); err != nil {
			t.Fatal(err)
		}
	}
	add(l[9], l[19])
	if h := s.Holes()[o]; len(h) != 2 || h[0].From != 1 || h[0].To != 9 || h[1].From != 11 || h[1].To != 19 {
		t.Fatal(h)
	}
	add(l[0], l[4], l[8])
	if h := s.Holes()[o]; h[0].From != 2 || h[0].To != 8 || s.Vector()[o] != 20 {
		t.Fatal(h)
	}
	add(l[:20]...)
	if h := s.Holes()[o]; len(h) != 0 {
		t.Fatal(h)
	}
	for i := 21; i < 600; i += 2 { // many holes are joined, and nothing is lost
		add(l[i])
	}
	if h := s.Holes()[o]; len(h) != maxHoles {
		t.Fatal(len(h))
	}
	add(l...)
	if h := s.Holes()[o]; len(h) != 0 {
		t.Fatal(h)
	}
	if list, _ := s.EntriesAfter(o, 0, 150, 1<<30); len(list) != 150 {
		t.Fatal(len(list))
	}
	if n := len(s.Members(0)); n != 600 {
		t.Fatal(n)
	}
	s.ApplyRemote(o, 0, func() []Entry { _, x := cards(t, k, 700, 1); return x }())
	s.Sweep(time.Now().Add(8 * 24 * time.Hour))
	s.db.View(func(tx *bolt.Tx) error {
		if tx.Bucket(bHoles).Get([]byte(o)) != nil {
			t.Fatal("the hole outlived the messages")
		}
		return nil
	})
}

// Whatever comes through other servers, those whom this server let in stay, and a new one can come in.
func TestFullPeople(t *testing.T) {
	s, _ := openStore(t.TempDir(), 7*24*time.Hour)
	defer s.db.Close()
	s.db.NoSync = true
	ann := newPhone(t, "Ann")
	s.Login(ann.id(), ann.card)
	s.Admit(ann.id())
	_, k, _ := ed25519.GenerateKey(nil)
	_, k2, _ := ed25519.GenerateKey(nil)
	o, l := cards(t, k, 1, maxMembers+100)
	at := time.Now()
	for i := 0; i < len(l); i += 200 {
		s.ApplyRemote(o, 0, l[i:min(i+200, len(l))])
	}
	t.Log(time.Since(at))
	if n := len(s.Members(0)); n != maxMembers {
		t.Fatal(n)
	}
	o2, l2 := cards(t, k2, 1, 30)
	s.ApplyRemote(o2, 0, l2)
	n := 0
	for _, m := range s.Members(0) {
		if m.Via == o2 {
			n++
		}
	}
	bob := newPhone(t, "Bob")
	_, err := s.Login(bob.id(), bob.card)
	_, a := s.Member(ann.id())
	_, b := s.Member(bob.id())
	if n != 30 || err != nil || !a || !b || len(s.Members(0)) != maxMembers {
		t.Fatal(n, err, a, b)
	}
}
