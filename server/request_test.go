package main

import (
	"crypto/ed25519"
	"encoding/hex"
	"fmt"
	"slices"
	"strings"
	"testing"
	"time"
)

func needBody(c, s, r string, v int) string {
	text := `House 14\nThe stairs fell`
	if s == "done" || s == "cancelled" {
		return fmt.Sprintf(`{"k":"text","text":"%s: finished","req":{"r":"%s","v":%d,"c":"%s","s":"%s"}}`, c, r, v, c, s)
	}
	return fmt.Sprintf(`{"k":"text","text":"%s\n%s","req":{"r":"%s","v":%d,"c":"%s","s":"%s"}}`, c, text, r, v, c, s)
}

func knowsReq(_, auth map[string]any) { auth["req"] = 1 }

func (p *phone) stored(raw []byte) string {
	p.t.Helper()
	env, _ := parseEnvelope(raw)
	id := hex.EncodeToString(env.ID[:])
	p.send(raw)
	m := p.wait("answer", func(m map[string]any) bool { return m["id"] == id && (m["t"] == "stored" || m["t"] == "error") })
	if m["t"] == "error" {
		return m["code"].(string)
	}
	return ""
}

func (p *phone) old(age time.Duration) (*Envelope, func(string) []byte) {
	e := &Envelope{Type: envRoom, Created: uint64(now() - age.Milliseconds()), TTL: 604800}
	copy(e.ID[:], randomBytes(16))
	return e, func(text string) []byte {
		raw, err := seal(*e, p.sign, nil, []byte(text))
		if err != nil {
			p.t.Fatal(err)
		}
		return raw
	}
}

const r1 = "9f2c51aa07be4d13"

func inRoom(n *tnode, raw []byte) bool {
	items, _ := n.st.Pending("", 0, 10000)
	for _, it := range items {
		if it.Env == b64(raw) {
			return true
		}
	}
	return false
}

// A call for rescue outlives any amount of chat, and its end closes it whatever came in between.
func TestRequestStaysInTheRoom(t *testing.T) {
	n := startNode(t, t.TempDir(), "", testKey)
	defer n.cancel()
	v := newPhone(t, "V")
	v.login(n, knowsReq)
	_, open := v.make(envRoom, nil, needBody("rescue", "open", r1, 5))
	if code := v.stored(open); code != "" {
		t.Fatal(code)
	}
	fill := func(k int) {
		s := newPhone(t, "s")
		var list []Entry
		_, sk, _ := ed25519.GenerateKey(nil)
		o := hex.EncodeToString(sk.Public().(ed25519.PublicKey))
		for i := range k {
			_, raw := s.make(envRoom, nil, `{"k":"text","text":"hi"}`)
			e := Entry{O: o, S: uint64(i + 1), K: "env", At: now(), D: b64(raw)}
			e.Sig = b64(ed25519.Sign(sk, e.payload()))
			list = append(list, e)
		}
		if _, err := n.st.ApplyRemote(o, uint64(k), list); err != nil {
			t.Fatal(err)
		}
	}
	fill(maxRoom + 100)
	if !inRoom(n, open) {
		t.Fatal("chat pushed the request out")
	}
	late := newPhone(t, "L")
	late.login(n, knowsReq)
	seen, card := "", false
	late.wait("urgent", func(m map[string]any) bool {
		if m["t"] == "members" && seen == "" && m["seq"] == nil {
			card = true
		}
		if m["t"] == "room" || m["t"] == "urgent" {
			seen += m["t"].(string)
		}
		return m["t"] == "urgent" && m["env"] == b64(open)
	})
	if seen != "urgent" || !card {
		t.Fatal("not first, or without the card: ", seen, card)
	}
	late.wait("room copy", func(m map[string]any) bool { return m["t"] == "room" && m["env"] == b64(open) })
	plain := newPhone(t, "P") // knows nothing about requests
	plain.login(n, nil)
	plain.wait("room", func(m map[string]any) bool {
		if m["t"] == "urgent" {
			t.Fatal("urgent sent to an old app")
		}
		return m["t"] == "room" && m["env"] == b64(open)
	})
	_, done := v.make(envRoom, nil, needBody("rescue", "done", r1, 2))
	v.stored(done)
	if inRoom(n, open) || !inRoom(n, done) {
		t.Fatal("the end did not replace the request")
	}
	_, again := v.make(envRoom, nil, needBody("rescue", "open", r1, 9))
	v.stored(again)
	if q := n.st.Requests(); len(q) != 1 || q[0].S != "done" {
		t.Fatal("opened again")
	}
	x := newPhone(t, "X")
	x.login(n, knowsReq)
	_, forged := x.make(envRoom, nil, needBody("rescue", "open", r1, 9))
	x.stored(forged)
	if q := n.st.Requests(); len(q) != 2 {
		t.Fatal("the name of a request must include its owner")
	}
	fill(maxRoom + 100)
	if !inRoom(n, done) {
		t.Fatal("the end was pushed out")
	}
	n.st.Sweep(time.Now().Add(9 * 24 * time.Hour))
	if len(n.st.Requests()) != 0 {
		t.Fatal("not swept")
	}
}

func TestRequestAllowance(t *testing.T) {
	n := startNode(t, t.TempDir(), "", testKey)
	defer n.cancel()
	v := newPhone(t, "V")
	v.login(n, knowsReq)
	for range 10 {
		_, raw := v.make(envRoom, nil, `{"k":"text","text":"hi"}`)
		v.stored(raw)
	}
	_, raw := v.make(envRoom, nil, `{"k":"text","text":"hi"}`)
	if v.stored(raw) != "slow_down" {
		t.Fatal("the message limit is gone")
	}
	for i := range 9 { // 3 requests and 6 more states
		_, raw = v.make(envRoom, nil, needBody("rescue", "open", fmt.Sprintf("%016x", i%3), i+1))
		if code := v.stored(raw); code != "" {
			t.Fatal(i, code)
		}
	}
	_, raw = v.make(envRoom, nil, needBody("rescue", "open", fmt.Sprintf("%016x", 0), 50))
	if v.stored(raw) != "slow_down" {
		t.Fatal("no limit for states")
	}
	for i := range 3 {
		_, raw = v.make(envRoom, nil, needBody("rescue", "done", fmt.Sprintf("%016x", i), 1))
		if code := v.stored(raw); code != "" {
			t.Fatal("cannot end a request: ", code)
		}
	}
	// 60 newcomers behind one address, and then they are ordinary messages.
	for i := range 80 {
		s := newPhone(t, "s")
		_, raw := s.make(envRoom, nil, needBody("food", "open", r1, 1))
		if code := v.stored(raw); code != "" {
			t.Fatal(i, code)
		}
	}
	h := n.hub
	q := &request{From: newPhone(t, "z").id(), Need: Need{R: r1, C: "food", S: "open"}}
	if h.needAllowed(q, "127.0.0.1") {
		t.Fatal("no limit for an address")
	}
	if !h.needAllowed(q, "10.0.0.9") {
		t.Fatal("another address shares the limit")
	}
}

func TestRequestPlaces(t *testing.T) {
	st, err := openStore(t.TempDir(), 7*24*time.Hour)
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	st.db.NoSync = true
	add := func(via, c string, p *phone, r string) bool {
		_, raw := p.make(envRoom, nil, needBody(c, "open", r, 1))
		env, _ := parseEnvelope(raw)
		q, ok := needOf(b64(raw), env)
		if !ok {
			t.Fatal("not a request")
		}
		fx, kept := Effects{via: via}, false
		if err := st.update(&fx, func(tx *Tx) (err error) { kept, err = st.keepNeed(tx, q, 1, &fx); return }); err != nil {
			t.Fatal(err)
		}
		return kept
	}
	count := func(f func(*request) bool) (n int) {
		for _, q := range st.Requests() {
			if f(q) {
				n++
			}
		}
		return
	}
	known := newPhone(t, "K")
	st.LoginAs(known.id(), known.card, false)
	st.db.Update(func(tx *Tx) error {
		m, _ := get[Member](tx.Bucket(bMembers), known.id())
		m.Joined -= (48 * time.Hour).Milliseconds()
		return put(tx.Bucket(bMembers), []byte(known.id()), m)
	})
	for range 200 {
		add("n1", "rescue", newPhone(t, "x"), r1)
	}
	if n := count(func(q *request) bool { return q.Via == "n1" }); n != reqOpen/4 {
		t.Fatal("one neighbour holds ", n)
	}
	for _, via := range []string{"n2", "n3", "n4"} {
		for range 125 {
			add(via, "food", newPhone(t, "x"), r1)
		}
	}
	all := func() int { return count(func(*request) bool { return true }) }
	if all() != reqOpen {
		t.Fatal(all())
	}
	if !add("", "rescue", newPhone(t, "here"), r1) || !add("", "water", known, r1) {
		t.Fatal("a call from here finds no place")
	}
	if !add("n1", "rescue", known, "0000000000000001") || all() != reqOpen {
		t.Fatal("somebody known finds no place, or too many: ", all())
	}
	if add("n5", "general", newPhone(t, "x"), r1) == false {
		t.Log("a newcomer's notice found no place")
	}
	add("", "rescue", known, "0000000000000002")
	if !add("", "medical", known, "0000000000000003") {
		t.Fatal("a fourth, urgent request of one person")
	}
	if add("", "general", known, "0000000000000004") {
		t.Fatal("a notice replaced an urgent request")
	}
	if n := count(func(q *request) bool { return q.From == known.id() }); n != 3 || count(func(q *request) bool { return q.From == known.id() && !q.urgent() }) != 0 {
		t.Fatal("wrong ones kept: ", n)
	}
}

func TestRequestBetweenServers(t *testing.T) {
	n1 := startNode(t, t.TempDir(), "", testKey)
	defer n1.cancel()
	n2 := startNode(t, t.TempDir(), "", testKey, n1.addr)
	defer n2.cancel()
	n3 := startNode(t, t.TempDir(), "", testKey, n2.addr)
	defer n3.cancel()
	eventually(t, "links", func() bool { n2.mesh.mu.Lock(); defer n2.mesh.mu.Unlock(); return len(n2.mesh.peers) == 2 })
	a, b := newPhone(t, "A"), newPhone(t, "B")
	a.login(n1, knowsReq)
	b.login(n3, knowsReq)
	id, raw := a.make(envRoom, nil, needBody("medical", "open", r1, 1))
	a.stored(raw)
	b.wait("urgent", func(m map[string]any) bool { return m["t"] == "urgent" && m["env"] == b64(raw) })
	b.wait("room", func(m map[string]any) bool { return m["t"] == "room" && m["env"] == b64(raw) })
	a.wait("reach", func(m map[string]any) bool { return m["t"] == "reach" && m["id"] == id && m["servers"] == 2.0 })
	// Hidden by the owner of the middle server: not for phones there, and still for the neighbours.
	key := reqID(a.id(), r1)
	if _, _, err := n2.st.HideRequest(key, true); err != nil {
		t.Fatal(err)
	}
	c := newPhone(t, "C")
	c.login(n2, knowsReq)
	_, raw2 := a.make(envRoom, nil, needBody("medical", "helped", r1, 2))
	a.stored(raw2)
	b.wait("urgent 2", func(m map[string]any) bool { return m["t"] == "urgent" && m["env"] == b64(raw2) })
	_, hi := a.make(envRoom, nil, `{"k":"text","text":"hi"}`)
	a.stored(hi)
	c.wait("the chat", func(m map[string]any) bool {
		if m["env"] == b64(raw2) || m["env"] == b64(raw) {
			t.Fatal("a hidden request was handed out")
		}
		return m["env"] == b64(hi)
	})
	_, fx, err := n2.st.HideRequest(key, false)
	if err != nil {
		t.Fatal(err)
	}
	n2.hub.Notify(fx)
	c.wait("shown again", func(m map[string]any) bool { return m["t"] == "room" && m["env"] == b64(raw2) })
	n2.hub.Block(a.id())
	if len(n2.st.Requests()) != 0 || len(n3.st.Requests()) != 1 {
		t.Fatal("a block must count on one server only")
	}
}

// Many identities do not fill the air, and everyone's first state goes before any repeat.
func TestRequestAirTime(t *testing.T) {
	a, own := newNeedAir(), newBucket(180_000, 0)
	mk := func(o, from string, s string) *request {
		return &request{Need: Need{R: randomHex(8), V: 1, C: "rescue", S: s}, From: from, ID: randomHex(16), Created: now(), Exp: now() + 1e9, O: o}
	}
	var list []*request
	for i := range 50 {
		list = append(list, mk("bad", fmt.Sprint("new", i), "open"))
	}
	one := mk("good", "new-g", "open")
	kn := mk("good", "known", "open")
	list = append(list, one, kn)
	pick := func() []*request {
		return a.pick(list, &own, func(*request) float64 { return 6500 }, func(*request) bool { return false }, func(q *request) bool { return strings.HasPrefix(q.From, "new") })
	}
	got := pick()
	if at := slices.Index(got, one); got[0] != kn || at < 0 || at > 3 {
		t.Fatal("wrong order")
	}
	if len(got) != 7 { // 45 s for newcomers, and one from somebody known
		t.Fatal(len(got))
	}
	a.heard(kn, false)
	s := a.sent[kn.id()]
	s.next = 1
	a.sent[kn.id()] = s
	if again := pick(); len(again) != 0 {
		t.Fatal("repeated while others wait")
	}
	list = []*request{kn}
	if again := pick(); len(again) != 1 {
		t.Fatal("not repeated")
	}
	// Two states an hour, and the end of a request is outside that.
	list = nil
	for range 4 {
		list = append(list, mk("s", "known", "open"))
	}
	end := mk("s", "known", "done")
	end.R = kn.R
	end.From = kn.From // its opening went out above
	list = append(list, end)
	if got := pick(); len(got) != 2 || got[0] != end {
		t.Fatal(len(got))
	}
}

// The end of a request goes first only where its beginning was sent. Others wait for everything else.
func TestRequestEndsWithoutBeginning(t *testing.T) {
	a, own := newNeedAir(), newBucket(180_000, 0)
	mk := func(i int, s string) *request {
		return &request{Need: Need{R: fmt.Sprintf("%016x", i), V: 1, C: "rescue", S: s}, From: fmt.Sprint("p", i), ID: fmt.Sprint(s, i), Created: now(), Exp: now() + 1e9, O: "x"}
	}
	var list []*request
	for i := range 1000 {
		list = append(list, mk(i, "done"))
	}
	call := mk(5000, "open")
	list = append(list, call)
	pick := func() []*request {
		return a.pick(list, &own, func(*request) float64 { return 6500 }, func(*request) bool { return false }, func(*request) bool { return true })
	}
	if got := pick(); got[0] != call {
		t.Fatal("ends that nobody waits for went first")
	}
	a.young.tokens, a.half.tokens = 6500, 90_000
	end := mk(5000, "done")
	list = append(list[:1000], mk(6000, "open"), end)
	if got := pick(); len(got) == 0 || got[0] != end {
		t.Fatal("the end of a request that was sent did not go first")
	}
}

// A copy made for a server whose clock is ahead does not take the place of the real state, in either order.
func TestRequestCopyAhead(t *testing.T) {
	for _, first := range []string{"real", "ahead"} {
		n := startNode(t, t.TempDir(), "", testKey)
		p, o := newPhone(t, "P"), newPhone(t, "O")
		pub := o.sign.Public().(ed25519.PublicKey)
		num := uint64(0)
		send := func(ahead time.Duration, early bool, v int) []byte {
			_, f := p.old(-ahead)
			raw := f(needBody("rescue", "open", r1, v))
			num++
			e := Entry{O: hex.EncodeToString(pub), S: num, K: "env", At: now(), D: b64(raw)}
			e.Sig = b64(ed25519.Sign(o.sign, e.payload()))
			if early {
				if _, err := n.st.Early(e.O, []Entry{e}); err != nil {
					t.Fatal(err)
				}
			}
			if _, err := n.st.ApplyRemote(e.O, e.S, []Entry{e}, e.O); err != nil {
				t.Fatal(err)
			}
			return raw
		}
		check := func(raw []byte, what string) {
			if l, _ := n.st.Urgent(); len(l) != 1 || l[0].D != b64(raw) || !inRoom(n, raw) {
				t.Fatal(first, " first: ", what)
			}
		}
		var real []byte
		if first == "real" {
			real = send(0, true, 1)
			send(400*24*time.Hour, true, 1)
		} else {
			send(400*24*time.Hour, true, 1)
			real = send(0, true, 1)
		}
		check(real, "the copy won")
		send(400*24*time.Hour, false, 1)
		check(real, "the copy won by its log alone")
		check(send(0, true, 2), "the next state did not win")
		n.cancel()
	}
}

// The limits for finished requests hold for those that were open here first, and a date ahead gains nothing.
func TestRequestLimits(t *testing.T) {
	st, err := openStore(t.TempDir(), 7*24*time.Hour)
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	st.db.NoSync = true
	add := func(near, body string, p *phone, ahead time.Duration) *request {
		_, f := p.old(-ahead)
		raw := f(body)
		env, _ := parseEnvelope(raw)
		if _, err := st.Submit(raw, env, near); err != nil {
			t.Fatal(err)
		}
		q, _ := needOf("", env)
		for _, x := range st.Requests() {
			if x.ID == q.ID {
				return x
			}
		}
		return nil
	}
	p := newPhone(t, "P")
	for i := range reqDone + 5 {
		r := fmt.Sprintf("%016x", i)
		add("a", needBody("food", "open", r, 1), p, 0)
		if add("a", needBody("food", "done", r, 2), p, 0) == nil {
			t.Fatal("the newest end was not kept")
		}
	}
	if n := len(st.Requests()); n != reqDone {
		t.Fatal("finished requests of one person: ", n)
	}
	early := add("a", needBody("rescue", "open", r1, 1), newPhone(t, "E"), 400*24*time.Hour)
	time.Sleep(5 * time.Millisecond)
	add("a", needBody("rescue", "open", r1, 1), newPhone(t, "N"), 0)
	if l := st.Requests(); l[0].ID == early.ID || early.Exp > now()+(8*24*time.Hour).Milliseconds() {
		t.Fatal("a date ahead stays first or longer")
	}
	early.Came -= (25 * time.Hour).Milliseconds()
	if !early.stale() {
		t.Fatal("a date ahead never grows old")
	}
	for i := range reqOpen { // four addresses here fill every place
		add(fmt.Sprint("here", i%4), needBody("rescue", "open", r1, 1), newPhone(t, "x"), 0)
	}
	if add("another", needBody("rescue", "open", r1, 1), newPhone(t, "real"), 0) == nil {
		t.Fatal("a flood from some addresses kept out a call from another")
	}
}

// Data from an older copy must not make a phone miss what comes next, and the room still ends after 2000.
func TestRoomNumbersAfterRestore(t *testing.T) {
	dir := t.TempDir()
	st, err := openStore(dir, 7*24*time.Hour)
	if err != nil {
		t.Fatal(err)
	}
	x := newPhone(t, "x")
	write := func(k int) (last uint64) {
		st.db.NoSync = true
		for range k {
			_, raw := x.make(envRoom, nil, `{"k":"text","text":"hi"}`)
			env, _ := parseEnvelope(raw)
			if _, err := st.Submit(raw, env); err != nil {
				t.Fatal(err)
			}
		}
		_, last = st.Pending("", 0, 10000)
		return
	}
	seen := write(1200)
	for i := range 5 {
		st.Close()
		time.Sleep(1500 * time.Millisecond) // the test writes faster than one message in a millisecond
		if st, err = openStore(dir, 7*24*time.Hour); err != nil {
			t.Fatal(err)
		}
		if next := write(i % 2 * 300); i%2 == 1 && next <= seen+300 {
			t.Fatal("the numbers did not leap")
		} else {
			seen = max(seen, next)
		}
	}
	if items, _ := st.Pending("", 0, 10000); len(items) != 1800 {
		t.Fatal(len(items))
	}
	write(500)
	if items, _ := st.Pending("", 0, 10000); len(items) != maxRoom {
		t.Fatal(len(items))
	}
	write(1900)
	st.db.View(func(tx *Tx) error {
		if l, _ := get[[]jump](tx.Bucket(bMeta), "jumps"); len(l) > 4 {
			t.Error("jumps are not merged: ", l)
		}
		return nil
	})
	if items, _ := st.Pending("", 0, 10000); len(items) != maxRoom {
		t.Fatal(len(items))
	}
	st.Close()
}
