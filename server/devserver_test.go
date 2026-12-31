package main

import (
	"encoding/base64"
	"encoding/json"
	"strings"
	"testing"
	"time"
)

type owner1 struct {
	*phone
	n    uint64
	devs []*phone
}

func (p *owner1) entry(ago time.Duration) map[string]any {
	p.n++
	l := &devList{Acct: p.id(), N: p.n, TS: now() - ago.Milliseconds(), Devs: []devEntry{}}
	cards := []Card{p.card}
	for _, d := range p.devs {
		l.Devs = append(l.Devs, consent(p.id(), d.sign, now()-1000))
		cards = append(cards, d.card)
	}
	l.sign(p.sign)
	return map[string]any{"list": l, "cards": cards}
}

func (p *phone) dev(n *tnode, extra map[string]any) map[string]any {
	return p.login(n, func(_, auth map[string]any) {
		auth["dev"] = 1
		for k, v := range extra {
			auth[k] = v
		}
	})
}

func expect(t testing.TB, r map[string]any, typ, code string) {
	t.Helper()
	if r["t"] != typ || code != "" && r["code"] != code {
		t.Fatal("got ", r, " instead of ", typ, " ", code)
	}
}

func (p *phone) put(e any, code string) {
	p.t.Helper()
	b, _ := json.Marshal(e)
	m := map[string]any{}
	json.Unmarshal(b, &m)
	m["t"] = "devs.put"
	p.tell(m)
	r := p.wait("answer to devs.put", func(m map[string]any) bool { return m["t"] == "devs.ok" || m["t"] == "error" })
	if r["code"] != nil && r["code"] != code || r["code"] == nil && code != "" {
		p.t.Fatal(r, code)
	}
}

func devsOf(acct string, count int) func(map[string]any) bool {
	return func(m map[string]any) bool {
		if m["t"] != "devs" {
			return false
		}
		for _, x := range m["list"].([]any) {
			l := x.(map[string]any)["list"].(map[string]any)
			if l["acct"] == acct && len(l["devs"].([]any)) == count {
				return true
			}
		}
		return false
	}
}

func hasMember(m map[string]any, p *phone) bool {
	l, _ := m["list"].([]any)
	for _, x := range l {
		if c, ok := x.(map[string]any); ok && c["signKey"] == p.card.SignKey {
			return true
		}
	}
	return false
}

func onlineHas(m map[string]any, id string) bool {
	l, _ := m["online"].([]any)
	for _, x := range l {
		if x == id {
			return true
		}
	}
	return false
}

func two(t *testing.T) (a, b *tnode) {
	a = startNode(t, t.TempDir(), "", "k")
	t.Cleanup(a.cancel)
	b = startNode(t, t.TempDir(), "", "k", a.addr)
	t.Cleanup(b.cancel)
	return
}

func TestDevicesOfOnePerson(t *testing.T) {
	a, b := two(t)
	a.st.UpdateSettings(func(s *Settings) { s.Join, s.JoinCode = "open", "ABCD" })
	x, pc := &owner1{phone: newPhone(t, "Khalid")}, newPhone(t, "Khalid")
	old, friend, far := newPhone(t, "Old"), newPhone(t, "Friend"), newPhone(t, "Far")
	expect(t, x.dev(a, nil), "ready", "")
	expect(t, old.login(a, nil), "ready", "")
	expect(t, friend.dev(a, nil), "ready", "")
	expect(t, far.dev(b, nil), "ready", "")
	x.devs = []*phone{pc}
	x.put(x.entry(0), "")
	friend.wait("list", devsOf(x.id(), 1))
	far.wait("list from a neighbour", devsOf(x.id(), 1))
	a.st.UpdateSettings(func(s *Settings) { s.Join = "closed" }) // the person is in, and so is the device
	expect(t, pc.dev(a, nil), "ready", "")
	pc.wait("presence", func(m map[string]any) bool { return onlineHas(m, x.id()) && !onlineHas(m, pc.id()) })
	eventually(t, "four people", func() bool { return len(a.st.AllMembers(0)) == 4 })
	if _, ok := b.st.Member(pc.id()); ok {
		t.Fatal("the device is a person at the neighbour")
	}

	// Mail for the device, from here and from a neighbour.
	_, raw := friend.make(envPrivate, pc, "to the computer")
	friend.send(raw)
	pc.text("to the computer")
	_, raw = far.make(envPrivate, pc, "from afar")
	far.send(raw)
	pc.text("from afar")

	// The person is there as long as one device is.
	x.ws.CloseNow()
	time.Sleep(300 * time.Millisecond)
	if !a.hub.People()[x.id()] || !a.hub.Visible()[x.id()] {
		t.Fatal("gone")
	}
	pc.ws.CloseNow()
	friend.wait("leaving", func(m map[string]any) bool { return m["t"] == "presence" && m["id"] == x.id() && m["on"] == false })

	// Only a word in the public room shows a device to apps that do not know lists.
	expect(t, pc.dev(a, nil), "ready", "")
	_, raw = pc.make(envRoom, nil, `{"k":"text","text":"hello all"}`)
	pc.send(raw)
	old.wait("the card", func(m map[string]any) bool { return m["t"] == "members" && hasMember(m, pc) })
	friend.wait("the words", is("room", ""))
	if l := a.st.AllMembers(0); len(l) != 4 {
		t.Fatal(len(l), " people after a word in the room")
	}

	// Leaving the list ends everything at once.
	expect(t, x.dev(a, nil), "ready", "")
	_, raw = friend.make(envPrivate, pc, "unread")
	friend.send(raw)
	pc.wait("mail", is("env", ""))
	was := x.entry(0) // the same devices
	x.devs = nil
	x.put(x.entry(0), "")
	pc.wait("the end", func(m map[string]any) bool { return m["code"] == "device_removed" })
	if l, _ := a.st.Pending(pc.id(), 0, 10); len(l) != 0 || a.st.Account(pc.id()) != pc.id() {
		t.Fatal("mail remains")
	}
	expect(t, pc.dev(a, nil), "error", "join_closed")
	expect(t, pc.dev(a, map[string]any{"devs": was}), "error", "device_removed")
	x.put(was, "old_devs")
	eventually(t, "the neighbour knows", func() bool { return b.st.Account(pc.id()) == pc.id() })
}

func TestDeviceBringsItsList(t *testing.T) {
	a := startNode(t, t.TempDir(), "", "k")
	defer a.cancel()
	x, pc, thief := &owner1{phone: newPhone(t, "Khalid")}, newPhone(t, "Khalid"), newPhone(t, "Thief")
	x.devs = []*phone{pc}
	e := x.entry(0)
	expect(t, thief.dev(a, map[string]any{"devs": e}), "error", "bad_devs")
	stale := &owner1{phone: newPhone(t, "Stale"), devs: []*phone{thief}}
	expect(t, thief.dev(a, map[string]any{"devs": stale.entry(36 * 24 * time.Hour)}), "error", "old_devs")
	expect(t, pc.dev(a, map[string]any{"devs": e}), "ready", "")
	if l := a.st.AllMembers(0); len(l) != 1 || cardID(l[0].Card) != x.id() || !l[0].Admitted {
		t.Fatal(l)
	}
	// A card that belongs to nobody in the list, and a person of their own as somebody's device.
	bad := x.entry(0)
	bad["cards"] = []Card{thief.card}
	pc.put(bad, "bad_devs")
	expect(t, thief.dev(a, nil), "ready", "")
	x.devs = []*phone{pc, thief}
	pc.put(x.entry(0), "is_account")
	if a.st.Account(thief.id()) != thief.id() {
		t.Fatal("taken over")
	}
	// Somebody else cannot publish it.
	x.devs = []*phone{pc}
	thief.put(x.entry(0), "bad_devs")
}

func TestDevicesHidden(t *testing.T) {
	a, b := two(t)
	x, pc, friend, far := &owner1{phone: newPhone(t, "Khalid")}, newPhone(t, "Khalid"), newPhone(t, "Friend"), newPhone(t, "Far")
	expect(t, friend.dev(a, nil), "ready", "")
	expect(t, far.dev(b, nil), "ready", "")
	eventually(t, "linked", knows(b, friend))
	expect(t, x.dev(a, map[string]any{"hide": true}), "ready", "")
	x.devs = []*phone{pc}
	x.put(x.entry(0), "")
	expect(t, x.dev(a, map[string]any{"hide": true}), "ready", "")
	x.wait("own list", devsOf(x.id(), 1))
	expect(t, pc.dev(a, map[string]any{"hide": false}), "ready", "")
	if a.hub.Visible()[x.id()] || a.hub.Visible()[pc.id()] {
		t.Fatal("one hidden device is not enough")
	}
	_, raw := pc.make(envRoom, nil, `{"k":"text","text":"boo"}`)
	pc.send(raw)
	far.wait("the words", is("room", ""))
	if _, ok := b.st.Devs(x.id()); ok || b.st.Account(pc.id()) != pc.id() {
		t.Fatal("the list left the server")
	}
	if _, ok := b.st.Member(pc.id()); ok {
		t.Fatal("the card left the server")
	}
	if l, _, _ := a.st.DevsAfter(0, friend.id(), 10); len(l) != 0 {
		t.Fatal("shown to others")
	}
	asked := func(p *phone) int {
		p.tell(map[string]any{"t": "devs.get", "id": x.id()})
		m := p.wait("answer", func(m map[string]any) bool { return m["t"] == "devs" && m["id"] == x.id() })
		return len(m["list"].([]any))
	}
	if asked(friend) != 0 || asked(x.phone) != 1 {
		t.Fatal("asked about someone hidden")
	}
	x.tell(map[string]any{"t": "hide", "on": false})
	far.wait("list", devsOf(x.id(), 1))
	friend.wait("presence", func(m map[string]any) bool { return m["t"] == "presence" && m["id"] == x.id() && m["on"] == true })
	eventually(t, "the list can be asked for", func() bool { return asked(friend) == 1 })
	pc.tell(map[string]any{"t": "hide", "on": true})
	friend.wait("presence", func(m map[string]any) bool { return m["t"] == "presence" && m["id"] == x.id() && m["on"] == false })
	if a.hub.Visible()[x.id()] {
		t.Fatal("still visible")
	}
}

func TestDevicesBlocked(t *testing.T) {
	a := startNode(t, t.TempDir(), "", "k")
	defer a.cancel()
	x, pc, pad, y := &owner1{phone: newPhone(t, "Khalid")}, newPhone(t, "PC"), newPhone(t, "Pad"), &owner1{phone: newPhone(t, "Other")}
	x.devs = []*phone{pc}
	expect(t, x.dev(a, map[string]any{"devs": x.entry(0)}), "ready", "")
	expect(t, pc.dev(a, nil), "ready", "")
	if err := a.hub.Block(pc.id()); err != nil {
		t.Fatal(err)
	}
	for _, p := range []*phone{x.phone, pc} {
		p.wait("block", func(m map[string]any) bool { return m["code"] == "blocked" })
	}
	if l := a.st.BlockedList(); len(l) != 1 || l[0].SignKey != x.id() {
		t.Fatal(l)
	}
	// A later list does not help, whoever brings it.
	x.devs = []*phone{pc, pad}
	raw, _ := json.Marshal(x.entry(0))
	if e := parseDevs(raw); e == nil || a.st.db.Update(func(tx *Tx) error { return a.st.saveDevs(tx, e, false, &Effects{}) }) != nil {
		t.Fatal()
	}
	expect(t, pad.dev(a, nil), "error", "blocked")
	// In someone else's list it stays blocked, and that person does not suffer.
	y.devs = []*phone{pc}
	expect(t, y.dev(a, map[string]any{"devs": y.entry(0)}), "ready", "")
	expect(t, pc.dev(a, nil), "error", "blocked")
	if a.st.Blocked(y.id()) {
		t.Fatal("blocked too")
	}
	a.st.SetBlocked(x.id(), false)
	if a.st.Blocked(pc.id()) || a.st.Blocked(pad.id()) {
		t.Fatal("still blocked")
	}
}

func TestDevicesShareLimits(t *testing.T) {
	a := startNode(t, t.TempDir(), "", "k")
	defer a.cancel()
	x, pc := &owner1{phone: newPhone(t, "Khalid")}, newPhone(t, "PC")
	x.devs = []*phone{pc}
	expect(t, x.dev(a, map[string]any{"devs": x.entry(0)}), "ready", "")
	expect(t, pc.dev(a, nil), "ready", "")
	refused := 0
	for i := range 12 {
		p := []*phone{x.phone, pc}[i%2]
		_, raw := p.make(envRoom, nil, "hi")
		if p.stored(raw) == "slow_down" {
			refused++
		}
	}
	if refused != 2 {
		t.Fatal(refused, " refused")
	}
	for i := range 8 { // unfinished uploads
		if _, err := a.st.NewBlob(x.id(), []string{x.id(), pc.id()}[i%2], 10); err != nil {
			t.Fatal(err)
		}
	}
	if _, err := a.st.NewBlob(x.id(), pc.id(), 10); err != errStorageFull {
		t.Fatal(err)
	}
	if _, err := a.st.NewBlob(newPhone(t, "").id(), pc.id(), 10); err == nil {
		t.Log("the device's own share is not used up by half of the uploads") // 4 of 8
	}
	for range 200 { // more than one device may send at once
		_, raw := x.make(envPrivate, pc, "x")
		if code := x.stored(raw); code != "" {
			t.Fatal(code)
		}
	}
	changes := 0
	for range 12 {
		x.devs = append(x.devs[:0:0], pc)
		x.tell(func() map[string]any { e := x.entry(0); e["t"] = "devs.put"; return e }())
		if m := x.wait("answer", func(m map[string]any) bool { return m["t"] == "devs.ok" || m["code"] == "slow_down" }); m["t"] == "devs.ok" {
			changes++
		}
	}
	if changes != 9 { // and the one at the login
		t.Fatal(changes, " changes")
	}
}

func TestOwnQueue(t *testing.T) {
	st, err := openStore(t.TempDir(), 7*24*time.Hour)
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	st.db.NoSync = true
	x, pc, y := &owner1{phone: newPhone(t, "Khalid")}, newPhone(t, "PC"), newPhone(t, "Other")
	x.devs = []*phone{pc}
	st.Login(x.id(), x.card)
	st.Login(y.id(), y.card)
	raw, _ := json.Marshal(x.entry(0))
	if _, err := st.PutDevs(x.id(), parseDevs(raw)); err != nil {
		t.Fatal(err)
	}
	ok := func(from *phone) int {
		n := 0
		for range 520 {
			_, raw := from.make(envPrivate, pc, "x")
			env, _ := parseEnvelope(raw)
			if _, err := st.Submit(raw, env); err == nil {
				n++
			}
		}
		return n
	}
	if n := ok(y); n != 500 {
		t.Fatal(n)
	}
	if n := ok(x.phone); n != 520 {
		t.Fatal(n)
	}
}

// ---- the meeting place ----

func (p *phone) open(code, w string) {
	p.tell(map[string]any{"t": "link.open", "r": code, "w": w})
}

func met(m map[string]any) bool { return m["t"] == "link.open" && m["met"] == true }
func code(c string) func(map[string]any) bool {
	return func(m map[string]any) bool { return m["t"] == "error" && m["code"] == c }
}
func ended(m map[string]any) bool { return m["t"] == "link.end" }

func TestMeetingPlace(t *testing.T) {
	a := startNode(t, t.TempDir(), "", "k")
	defer a.cancel()
	a.st.UpdateSettings(func(s *Settings) { s.Join, s.JoinCode, s.Name, s.HideName = "code", "SECRET", "Home", true })
	in := func(h, auth map[string]any) {
		auth["dev"], auth["joinProof"] = 1, joinProof(h["nonce"].(string), "SECRET", auth["card"].(Card).SignKey)
	}
	link := map[string]any{"link": 1}
	p, n, third := newPhone(t, "Phone"), newPhone(t, "New"), newPhone(t, "Third")
	expect(t, p.login(a, in), "ready", "")
	r := n.dev(a, link)
	expect(t, r, "ready", "")
	if r["name"] == "Home" {
		t.Fatal("the hidden name")
	}
	p.open("ABCDEFGH", "has")
	p.wait("open", is("link.open", ""))
	n.open("ABCDEFGH", "new")
	n.wait("met", met)
	p.wait("met", met)
	expect(t, third.dev(a, link), "ready", "")
	third.open("ABCDEFGH", "new")
	third.wait("busy", code("link_busy"))

	// A whole linking through it.
	N, _ := newLinkEnd(linkUse, a.st.id, true, n.sign)
	P, _ := newLinkEnd(linkUse, a.st.id, false, p.sign)
	pass := func(from, to *phone, v any) []byte {
		t.Helper()
		b, ok := v.([]byte)
		if !ok {
			b, _ = json.Marshal(v)
		}
		from.tell(map[string]any{"t": "link", "data": b})
		m := to.wait("link", is("link", ""))
		out, _ := base64.StdEncoding.DecodeString(m["data"].(string))
		return out
	}
	c, _ := N.Commit("")
	idP, rP, err := P.Choose(pass(n, p, c))
	if err != nil {
		t.Fatal(err)
	}
	both := pass(p, n, append(append([]byte{}, idP...), rP...))
	v, err := N.Reveal(both[:32], both[32:])
	if err != nil {
		t.Fatal(err)
	}
	var got linkReveal
	json.Unmarshal(pass(n, p, v), &got)
	if err := P.Check(got); err != nil {
		t.Fatal(err)
	}
	if ok, _ := P.Typed(N.Digits()); !ok {
		t.Fatal("digits")
	}
	if ok, _ := N.Typed(P.Digits()); !ok {
		t.Fatal("digits")
	}
	keys, _ := P.Keys()
	if err := N.TakeKeys(pass(p, n, keys)); err != nil {
		t.Fatal(err)
	}
	n.tell(map[string]any{"t": "link.end", "why": "done"})
	p.wait("end", func(m map[string]any) bool { return ended(m) && m["why"] == "done" })

	// Nothing about the new device stayed.
	if _, ok := a.st.Member(n.id()); ok || a.hub.Online()[n.id()] || a.hub.Online()[third.id()] {
		t.Fatal("stored")
	}
	// The link connection may do nothing else.
	spy := newPhone(t, "Spy")
	expect(t, spy.dev(a, link), "ready", "")
	_, raw := spy.make(envRoom, nil, "hi")
	spy.send(raw)
	for m := range spy.got {
		t.Fatal("answered ", m)
	}
	// Two strangers never meet, nor do two members, and each says truly what it is.
	s1, s2 := newPhone(t, "S1"), newPhone(t, "S2")
	s1.dev(a, link)
	s2.dev(a, link)
	s1.open("BBBBBBBB", "new")
	s1.wait("open", is("link.open", ""))
	s2.open("BBBBBBBB", "has")
	s2.wait("refusal", code("bad_request"))
	p.open("bad", "has")
	p.wait("refusal", code("bad_request"))
	// When one leaves, the other is told.
	p.open("BBBBBBBB", "has")
	p.wait("met", met)
	s1.ws.CloseNow()
	p.wait("left", ended)
	// A device that is not the first one cannot link.
	x := &owner1{phone: p, devs: []*phone{n}}
	p.put(x.entry(0), "")
	expect(t, n.dev(a, nil), "ready", "") // without a code
	n.open("CCCCCCCC", "has")
	n.wait("refusal", code("not_primary"))
	// Too much data.
	s3 := newPhone(t, "S3")
	s3.dev(a, link)
	s3.open("DDDDDDDD", "new")
	p.open("DDDDDDDD", "has")
	p.wait("met", met)
	go func() {
		for range 70 {
			p.tell(map[string]any{"t": "link", "data": make([]byte, 64<<10)})
		}
	}()
	s3.wait("end", func(m map[string]any) bool { return ended(m) && m["why"] == "too_much" })
	a.hub.meet.mu.Lock()
	left := len(a.hub.meet.places) + len(a.hub.meet.at)
	a.hub.meet.mu.Unlock()
	if left != 0 {
		t.Fatal(left, " remain")
	}
}

func TestMeetingLimits(t *testing.T) {
	a := startNode(t, t.TempDir(), "", "k")
	defer a.cancel()
	defer func(w, i time.Duration) { linkWait, linkIdle = w, i }(linkWait, linkIdle)
	linkWait, linkIdle = 700*time.Millisecond, 300*time.Millisecond
	s := newPhone(t, "S")
	s.dev(a, map[string]any{"link": 1})
	s.wait("idle", ended)
	s.dev(a, map[string]any{"link": 1})
	s.open("ABCDEFGH", "new")
	s.wait("nobody came", func(m map[string]any) bool { return ended(m) && m["why"] == "time" })
	linkWait = time.Minute
	conns := make([]*conn, 120)
	for i := range conns {
		c := &conn{id: randomHex(32), ip: randomHex(4), link: i < 60, out: make(chan any, 10)}
		conns[i] = c
		side := map[bool]string{true: "new", false: "has"}[c.link]
		got := a.hub.openPlace(c, strings.Repeat(string(linkLetter(i/28)), 4)+strings.Repeat(string(linkLetter(i%28)), 4), side)
		if want := map[bool]string{true: "", false: "link_full"}[i < 50 || i >= 60 && i < 110]; got != want {
			t.Fatal(i, got)
		}
	}
	for _, c := range conns {
		a.hub.meet.leave(c, "left")
	}
	one, tries := &conn{id: randomHex(32), ip: "x", link: true, out: make(chan any, 1000)}, 0
	for a.hub.openPlace(one, "ABCDEFGH", "new") == "" {
		a.hub.meet.leave(one, "")
		tries++
	}
	if tries != linkTries {
		t.Fatal(tries)
	}
}

func linkLetter(i int) byte { return "ABCDEFGHJKMNPQRSTUVWXYZ23456789"[i] }

// An older version keeps the entry unread, and the first start of this one reads it.
func TestDevsFromBefore(t *testing.T) {
	dir := t.TempDir()
	a := startNode(t, dir, "", "k")
	x, pc := &owner1{phone: newPhone(t, "Khalid")}, newPhone(t, "PC")
	x.devs = []*phone{pc}
	expect(t, x.dev(a, map[string]any{"devs": x.entry(0)}), "ready", "")
	a.cancel()
	st, err := openStore(dir, 7*24*time.Hour)
	if err != nil {
		t.Fatal(err)
	}
	st.db.Update(func(tx *Tx) error {
		for _, b := range [][]byte{bDevs, bDevSeq, bDevOf} {
			deleteWhere(tx.Bucket(b), func([]byte) bool { return true }, nil)
		}
		return tx.Bucket(bMeta).Delete([]byte("devs"))
	})
	if st.Account(pc.id()) != pc.id() {
		t.Fatal()
	}
	st.Close()
	if st, err = openStore(dir, 7*24*time.Hour); err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	if st.Account(pc.id()) != x.id() {
		t.Fatal("not read")
	}
	if err := st.Sweep(time.Now().Add(40 * 24 * time.Hour)); err != nil {
		t.Fatal(err)
	}
	if _, ok := st.Devs(x.id()); ok || st.Account(pc.id()) != pc.id() {
		t.Fatal("outlived the person")
	}
}
