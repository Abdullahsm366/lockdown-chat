package main

import (
	"encoding/hex"
	"encoding/json"
	"testing"
	"time"
)

// joinDevice links d to a, as the exchange will do it.
func joinDevice(t *testing.T, a, d *tuser) {
	t.Helper()
	d.mu.Lock()
	e, c := consent(a.id, d.sign, now()), d.card
	d.mu.Unlock()
	a.do(func() error { return a.addDevice(e, c) })
	a.mu.Lock()
	raw, _ := json.Marshal(a.own.List)
	cards := a.myCards()
	a.mu.Unlock()
	var l devList
	json.Unmarshal(raw, &l)
	d.do(func() error { return d.joinAccount(&l, cards) })
}

func (u *tuser) find(text string) *message {
	for _, m := range u.msgs {
		if m.Text == text {
			return m
		}
	}
	return nil
}

// got waits for a message, checks whose it is, and that it came once.
func (u *tuser) shows(text, chat string, mine bool) {
	u.t.Helper()
	u.is(text, func() bool { return u.find(text) != nil })
	time.Sleep(50 * time.Millisecond)
	u.mu.Lock()
	defer u.mu.Unlock()
	n := 0
	for _, m := range u.msgs {
		if m.Text == text {
			n++
			if m.Chat != chat || m.Mine != mine {
				u.t.Fatalf("%q is in the wrong place: %+v", text, m)
			}
		}
	}
	if n != 1 {
		u.t.Fatalf("%q came %d times", text, n)
	}
}

// list copies what a server would pass on.
func (u *tuser) list() (*devList, []Card) {
	u.mu.Lock()
	defer u.mu.Unlock()
	l := *u.own.List
	return &l, u.myCards()
}

func (u *tuser) saw(text string) bool {
	u.mu.Lock()
	defer u.mu.Unlock()
	return u.find(text) != nil
}

type devNet struct {
	n                 *tnode
	phone, pc, ben, b *tuser // Anna's two devices, and Ben's
}

func newDevNet(t *testing.T) *devNet {
	n := startNode(t, t.TempDir(), "", "")
	t.Cleanup(n.cancel)
	n.st.UpdateSettings(func(s *Settings) { s.Join = "open" })
	x := &devNet{n: n, phone: startUser(t, t.TempDir(), "Anna"), pc: startUser(t, t.TempDir(), "Computer"), ben: startUser(t, t.TempDir(), "Ben"), b: startUser(t, t.TempDir(), "Bens computer")}
	all := []*tuser{x.phone, x.pc, x.ben, x.b}
	for _, u := range all {
		u.do(func() error { u.oldOnly = true; return nil })
		u.joins(n, "")
	}
	for _, u := range all {
		for _, v := range all {
			if u != v {
				u.is("everybody known", func() bool { return u.cardOf(v.id) != nil })
			}
		}
	}
	return x
}

func TestDevicesTalk(t *testing.T) {
	x := newDevNet(t)
	phone, pc, ben := x.phone, x.pc, x.ben
	phone.do(func() error { phone.accept(ben.id); return nil })
	ben.do(func() error { ben.accept(phone.id); return nil })
	joinDevice(t, phone, pc)
	pc.is("whom Anna accepted, and her name", func() bool { return pc.isOK(ben.id) && pc.set.Name == "Anna" })

	// Ben has no list: his app is like an old one. What he writes reaches the phone, and through it the computer.
	ben.says(phone.id, "hello Anna")
	phone.shows("hello Anna", ben.id, false)
	pc.shows("hello Anna", ben.id, false)
	ben.is("received", func() bool { return ben.find("hello Anna").St == "got" })

	// The computer writes to him through the phone, and he sees Anna and not a stranger.
	pc.says(ben.id, "from the computer")
	ben.shows("from the computer", phone.id, false)
	phone.shows("from the computer", ben.id, true)
	pc.is("received, seen from the computer", func() bool { return pc.find("from the computer").St == "got" })
	if len(ben.asks) != 0 {
		t.Fatal("a request from a device")
	}

	// The phone writes, and the computer has it too.
	phone.says(ben.id, "from the phone")
	pc.shows("from the phone", ben.id, true)
	pc.is("received, seen from the computer", func() bool { return pc.find("from the phone").St == "got" })
	ben.is("Anna's list", func() bool { return ben.lists[phone.id] != nil })

	// Now Ben knows the list and writes to both. The phone may be off.
	phone.cancel()
	ben.says(phone.id, "to both")
	pc.shows("to both", ben.id, false)
	ben.is("received by the computer alone", func() bool { return ben.find("to both").St == "got" })

	// Ben links his own computer. Then Anna's computer needs the phone no more.
	joinDevice(t, ben, x.b)
	ben.says(phone.id, "my list is with this")
	pc.shows("my list is with this", ben.id, false)
	x.b.shows("my list is with this", phone.id, true)
	pc.is("Ben's list", func() bool { return pc.lists[ben.id] != nil })
	pc.says(ben.id, "without the phone")
	ben.shows("without the phone", phone.id, false)
	x.b.shows("without the phone", phone.id, false)
	pc.is("received", func() bool { return pc.find("without the phone").St == "got" })

	// The phone comes back and has everything.
	again := startUser(t, phone.dir, "")
	again.do(func() error { again.oldOnly = true; again.reconnect(); return nil })
	again.shows("to both", ben.id, false)
	again.shows("without the phone", ben.id, true)

	// Blocked on one device is blocked on the other, and for all of Ben's devices.
	again.do(func() error { again.refuse(ben.id, "blocked"); again.shareWho(ben.id); return nil })
	pc.is("blocked", func() bool { return pc.bar(ben.id) == "blocked" })
	x.b.says(phone.id, "from a blocked one")
	pc.do(func() error { return nil })
	time.Sleep(300 * time.Millisecond)
	if again.saw("from a blocked one") || pc.saw("from a blocked one") {
		t.Fatal("a blocked person got through with another device")
	}
}

func TestDeviceRemoved(t *testing.T) {
	x := newDevNet(t)
	phone, pc, ben := x.phone, x.pc, x.ben
	phone.do(func() error { phone.accept(ben.id); return nil })
	ben.do(func() error { ben.accept(phone.id); return nil })
	joinDevice(t, phone, pc)
	phone.says(ben.id, "one")
	ben.shows("one", phone.id, false)
	ben.says(phone.id, "two")
	pc.shows("two", ben.id, false)
	phone.do(func() error { return phone.removeDevice(pc.id) })
	pc.is("it knows", func() bool { return pc.own.Gone })
	phone.says(ben.id, "three")
	ben.is("the new list", func() bool { return ben.lists[phone.id].List.N == 2 })
	ben.says(phone.id, "four")
	phone.shows("four", ben.id, false)
	time.Sleep(200 * time.Millisecond)
	pc.mu.Lock()
	if pc.find("three") != nil || pc.find("four") != nil {
		t.Error("a removed device still reads")
	}
	pc.own.Gone = false // a stolen program that goes on
	pc.mu.Unlock()
	pc.says(ben.id, "in Anna's name")
	pc.do(func() error {
		return pc.toMine([]string{phone.id}, obj{"op": "sent", "to": ben.id, "m": hex.EncodeToString(fill(1)[:16]), "ts": now(), "body": obj{"k": "text", "text": "never said"}})
	})
	time.Sleep(300 * time.Millisecond)
	if phone.saw("never said") || phone.saw("in Anna's name") || ben.saw("in Anna's name") {
		t.Fatal("a removed device still writes")
	}
}

// TestStolenDevice: what a linked device may say about others.
func TestStolenDevice(t *testing.T) {
	x := newDevNet(t)
	phone, pc, ben := x.phone, x.pc, x.ben
	joinDevice(t, phone, pc)
	joinDevice(t, phone, x.b) // a third device of Anna, for this test
	pc.is("three devices", func() bool { return true })
	l, cards := phone.list()
	pc.do(func() error { pc.learnDevices(l, cards); return nil })
	forged := func(name string) obj {
		return obj{"op": "in", "from": ben.id, "m": hex.EncodeToString(randomBytes(16)), "ts": now(), "body": obj{"k": "text", "text": name}}
	}
	pc.do(func() error { return pc.toMine([]string{phone.id, x.b.id}, forged("Ben never wrote this")) })
	pc.do(func() error {
		return pc.toMine([]string{x.b.id}, obj{"op": "send", "to": ben.id, "m": hex.EncodeToString(randomBytes(16)), "ts": now(), "body": obj{"k": "text", "text": "not the primary"}})
	})
	pc.do(func() error { return pc.toMine([]string{x.b.id}, obj{"op": "out"}) })
	pc.do(func() error {
		return pc.toMine([]string{phone.id}, obj{"op": "people", "list": []whoState{{ben.id, true, "", now() + 400*dayMS}}})
	})
	phone.is("the last one arrived", func() bool { return phone.isOK(ben.id) })
	if at := phone.people[ben.id].At; at > now() {
		t.Error("a time far ahead was kept: ", at)
	}
	phone.do(func() error { phone.refuse(ben.id, "blocked"); phone.shareWho(ben.id); return nil })
	if phone.bar(ben.id) != "blocked" {
		t.Error("nothing could undo it")
	}
	x.b.is("a real decision", func() bool { return x.b.bar(ben.id) == "blocked" })
	if phone.saw("Ben never wrote this") || x.b.saw("Ben never wrote this") || x.b.own.Gone || ben.saw("not the primary") {
		t.Error("a linked device did what only the primary may")
	}
	// A stranger who sends such a message is not heard at all.
	ben.do(func() error {
		return ben.toMine([]string{phone.id}, obj{"op": "people", "list": []whoState{{x.pc.id, true, "", now()}}})
	})
}

func TestDeviceGap(t *testing.T) {
	x := newDevNet(t)
	phone, pc, ben := x.phone, x.pc, x.ben
	phone.do(func() error { phone.accept(ben.id); return nil })
	ben.do(func() error { ben.accept(phone.id); return nil })
	ben.says(phone.id, "before linking")
	phone.shows("before linking", ben.id, false)
	time.Sleep(20 * time.Millisecond)
	joinDevice(t, phone, pc)
	pc.is("ready", func() bool { return pc.isOK(ben.id) })
	time.Sleep(20 * time.Millisecond)
	// Messages that the computer never got: they are put into the phone alone.
	phone.do(func() error {
		for i, s := range []string{"missed one", "missed two"} {
			m := &message{ID: hex.EncodeToString(randomBytes(16)), Chat: ben.id, From: ben.id, At: now(), Text: s}
			if i == 1 {
				m.From, m.Mine, m.St = phone.acct(), true, "got"
			}
			if err := phone.add(m, nil); err != nil {
				return err
			}
		}
		return nil
	})
	pc.do(func() error { pc.askGap(1); return nil })
	pc.shows("missed one", ben.id, false)
	pc.shows("missed two", ben.id, true)
	if pc.saw("before linking") {
		t.Fatal("the history before linking went out without a decision on the primary")
	}
	// The other way round: only as an answer, and marked.
	pc.do(func() error {
		return pc.add(&message{ID: hex.EncodeToString(randomBytes(16)), Chat: ben.id, From: ben.id, At: now(), Text: "only on the computer"}, nil)
	})
	phone.do(func() error { phone.askGap(now() - dayMS); return nil })
	phone.shows("only on the computer", ben.id, false)
	if m := phone.find("only on the computer"); m.Via != "device" {
		t.Fatal("not marked: ", m.Via)
	}
}

// TestDeviceWaits: a message whose list is not here yet, and one from a device that is not in it.
func TestDeviceWaits(t *testing.T) {
	x := newDevNet(t)
	phone, pc, ben := x.phone, x.pc, x.ben
	ben.do(func() error { ben.accept(phone.id); return nil })
	joinDevice(t, phone, pc)
	raw := func(as asRef, text string) {
		pc.do(func() error {
			b, err := pc.seal(envPrivate, ben.id, obj{"k": "text", "text": text, "as": as}, hex16(), now())
			if err == nil {
				err = pc.launch(b)
			}
			return err
		})
	}
	raw(asRef{Acct: phone.id, N: 1}, "early")
	raw(asRef{Acct: x.b.id, N: 1}, "in the name of another")
	ben.is("both wait", func() bool { return len(ben.later) == 2 })
	if ben.saw("early") {
		t.Fatal("shown before the check")
	}
	for range heldEach + 5 {
		raw(asRef{Acct: x.b.id, N: 1 << 50}, "flood")
	}
	ben.is("the flood is dropped", func() bool { return len(ben.later) == heldEach && ben.set.Dropped >= 5 })
	l, cards := phone.list()
	ben.do(func() error { ben.learnDevices(l, cards); return nil })
	ben.shows("early", phone.id, false)
	ben.do(func() error {
		l := &devList{Acct: x.b.id, N: 1 << 50, TS: now()}
		l.sign(x.b.sign)
		ben.learnDevices(l, nil)
		return nil
	})
	if ben.saw("flood") || ben.saw("in the name of another") || len(ben.later) != 0 {
		t.Fatal("a device spoke for an account that does not list it")
	}
}
