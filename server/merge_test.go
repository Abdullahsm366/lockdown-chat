package main

import (
	"crypto/ed25519"
	"testing"
	"time"
)

func TestMergeSignatures(t *testing.T) {
	a, b, c := newPhone(t, "A"), newPhone(t, "B"), newPhone(t, "C")
	m := signMerge(b.sign, a.sign, 1000)
	if !m.check() || !m.stop(a.sign).check() || !m.stop(b.sign).check() || !m.stop(a.sign).stops(m) {
		t.Fatal("refused")
	}
	one := *m
	one.SigTo = one.SigFrom
	later := *m
	later.TS++
	other := *m
	other.To = c.id()
	if one.check() || later.check() || other.check() || m.stop(c.sign).check() || signMerge(a.sign, a.sign, 1).check() {
		t.Fatal("accepted")
	}
}

func (p *phone) merge(i mergeItem, want string) {
	p.t.Helper()
	typ := "merge.put"
	if i.Stop != nil {
		typ = "merge.stop"
	}
	p.tell(map[string]any{"t": typ, "merge": i.Merge, "stop": i.Stop})
	r := p.wait("answer to a merge", func(m map[string]any) bool { return m["t"] == "merge.ok" || m["t"] == "error" })
	if code, _ := r["code"].(string); code != want {
		p.t.Fatal(r, want)
	}
}

func mergesFor(acct string, n int) func(map[string]any) bool {
	return func(m map[string]any) bool {
		if m["t"] != "devs" {
			return false
		}
		for _, x := range m["list"].([]any) {
			e := x.(map[string]any)
			l, _ := e["merges"].([]any)
			if e["list"].(map[string]any)["acct"] == acct && len(l) == n {
				return true
			}
		}
		return false
	}
}

func TestMergeAccounts(t *testing.T) {
	a, b := two(t)
	x, y := &owner1{phone: newPhone(t, "Phone")}, &owner1{phone: newPhone(t, "Computer")}
	old, friend, far := newPhone(t, "Old"), newPhone(t, "Friend"), newPhone(t, "Far")
	expect(t, x.dev(a, nil), "ready", "")
	expect(t, y.dev(a, nil), "ready", "")
	expect(t, old.login(a, nil), "ready", "")
	expect(t, friend.dev(a, nil), "ready", "")
	expect(t, far.dev(b, nil), "ready", "")
	stmt := signMerge(y.sign, x.sign, now())
	x.merge(mergeItem{Merge: stmt}, "no_devs")
	x.put(x.entry(0), "")
	y.put(y.entry(0), "")
	friend.merge(mergeItem{Merge: stmt}, "bad_merge")
	x.devs = []*phone{y.phone}
	x.put(x.entry(0), "is_account")
	x.merge(mergeItem{Merge: stmt}, "")
	x.put(x.entry(0), "")
	friend.wait("statement", mergesFor(y.id(), 1))
	far.wait("statement and list", func(m map[string]any) bool { return devsOf(x.id(), 1)(m) && mergesFor(x.id(), 1)(m) })

	for _, n := range []*tnode{a, b} {
		eventually(t, "all cards and the statement", func() bool {
			e, _ := n.st.Devs(y.id())
			return len(n.st.AllMembers(0)) == 5 && len(e.Merges) == 1 && len(devList1(n, x.id())) == 1
		})
	}
	// Until the wait is over nothing changes.
	for _, n := range []*tnode{a, b} {
		n.hub.carryOut(1000 * time.Hour) // the statement did not wait for this
		n.hub.carryOut(71 * time.Hour)
		if n.st.Account(y.id()) != y.id() || len(n.st.AllMembers(0)) != 5 {
			t.Fatal("too early")
		}
	}
	expect(t, y.dev(a, nil), "ready", "")
	for _, n := range []*tnode{a, b} {
		n.hub.carryOut(2 * time.Hour)
		if n.st.Account(y.id()) != x.id() || len(n.st.AllMembers(0)) != 4 {
			t.Fatal("not joined ", len(n.st.AllMembers(0)))
		}
	}
	// Whoever knows only the old identity still reaches it, also after a new login with a new card.
	a.st.UpdateSettings(func(s *Settings) { s.Join = "closed" })
	expect(t, y.dev(a, nil), "ready", "")
	y.wait("presence", func(m map[string]any) bool { return onlineHas(m, x.id()) })
	_, raw := old.make(envPrivate, y.phone, "to the old identity")
	old.send(raw)
	y.text("to the old identity")
	if !a.hub.Visible()[y.id()] {
		t.Fatal("older apps think it is gone")
	}
	// It cannot be merged elsewhere, nor stopped any more.
	z := &owner1{phone: newPhone(t, "Third")}
	a.st.UpdateSettings(func(s *Settings) { s.Join = "open" })
	expect(t, z.dev(a, map[string]any{"devs": z.entry(0)}), "ready", "")
	z.merge(mergeItem{Merge: signMerge(y.sign, z.sign, now())}, "is_merged")
	y.merge(mergeItem{Stop: stmt.stop(y.sign)}, "is_merged")
	// Removing the device does not make it a person again.
	x.devs = nil
	x.put(x.entry(0), "")
	y.wait("the end", func(m map[string]any) bool { return m["code"] == "device_removed" })
	expect(t, y.dev(a, nil), "error", "device_removed")
	if a.st.MergedInto(y.id()) != x.id() || len(a.st.AllMembers(0)) != 5 {
		t.Fatal("a person again")
	}
	if err := a.hub.Block(x.id()); err != nil || !a.st.Blocked(y.id()) {
		t.Fatal("not blocked with it")
	}
}

func TestMergeStopped(t *testing.T) {
	a := startNode(t, t.TempDir(), "", "k")
	defer a.cancel()
	x, y, thief := &owner1{phone: newPhone(t, "Phone")}, &owner1{phone: newPhone(t, "Computer")}, &owner1{phone: newPhone(t, "Thief")}
	for _, p := range []*owner1{x, y, thief} {
		expect(t, p.dev(a, map[string]any{"devs": p.entry(0)}), "ready", "")
	}
	// The thief had the computer for a minute.
	bad := signMerge(y.sign, thief.sign, now())
	thief.merge(mergeItem{Merge: bad}, "")
	thief.devs = []*phone{y.phone}
	thief.put(thief.entry(0), "")
	good := signMerge(y.sign, x.sign, now()+1)
	x.merge(mergeItem{Merge: good}, "")
	x.devs = []*phone{y.phone}
	x.put(x.entry(0), "")
	a.hub.carryOut(0)
	if a.hub.carryOut(73 * time.Hour); a.st.Account(y.id()) != y.id() {
		t.Fatal("two statements stand against each other")
	}
	y.merge(mergeItem{Stop: bad.stop(thief.sign)}, "")
	if a.hub.carryOut(0); a.st.Account(y.id()) != x.id() {
		t.Fatal("the other one is left")
	}
	// A circle.
	x.merge(mergeItem{Merge: signMerge(x.sign, y.sign, now())}, "merge_circle")
}

// A list can come before the statement, and a stop before what it stops.
func TestMergeOrder(t *testing.T) {
	st, err := openStore(t.TempDir(), 7*24*time.Hour)
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	x, y := &owner1{phone: newPhone(t, "Phone")}, &owner1{phone: newPhone(t, "Computer")}
	x.devs = []*phone{y.phone}
	st.Login(x.id(), x.card)
	stmt := signMerge(y.sign, x.sign, now())
	l := x.entry(0)
	fx := Effects{}
	err = st.db.Update(func(tx *Tx) error {
		if err := st.saveDevs(tx, &devsEntry{List: l["list"].(*devList), Cards: l["cards"].([]Card)}, false, &fx); err != nil {
			return err
		}
		return st.saveMerge(tx, &mergeItem{Merge: stmt}, false, &fx)
	})
	if err != nil || st.Account(y.id()) != y.id() {
		t.Fatal(err, "counts at once")
	}
	other := signMerge(y.sign, x.sign, now()+5)
	st.db.Update(func(tx *Tx) error {
		st.saveMerge(tx, &mergeItem{Stop: other.stop(y.sign)}, false, &fx)
		return st.saveMerge(tx, &mergeItem{Merge: other}, false, &fx)
	})
	st.CarryOut(0)
	if done, _, _ := st.CarryOut(73 * time.Hour); len(done) != 1 || st.Account(y.id()) != x.id() {
		t.Fatal(done)
	}
}

func devList1(n *tnode, acct string) []devEntry {
	e, ok := n.st.Devs(acct)
	if !ok {
		return nil
	}
	return e.List.Devs
}

func (p *owner1) putStop(s *mergeStop) string {
	p.tell(map[string]any{"t": "merge.stop", "stop": s})
	r := p.wait("answer to a stop", func(m map[string]any) bool { return m["t"] == "merge.ok" || m["t"] == "error" })
	code, _ := r["code"].(string)
	return code
}

// Nobody can use up the right of another to stop a merge, nor fill the server with stops of nothing.
func TestMergeStopLimits(t *testing.T) {
	a := startNode(t, t.TempDir(), "", "k")
	defer a.cancel()
	x, y, other := &owner1{phone: newPhone(t, "Phone")}, &owner1{phone: newPhone(t, "Computer")}, &owner1{phone: newPhone(t, "Other")}
	for _, p := range []*owner1{x, y, other} {
		expect(t, p.dev(a, map[string]any{"devs": p.entry(0)}), "ready", "")
	}
	for i := range 2 * devsPerDay {
		if code := other.putStop(signMerge(y.sign, other.sign, int64(i+1)).stop(other.sign)); code != "unknown_merge" {
			t.Fatal(code)
		}
	}
	stmt := signMerge(y.sign, x.sign, now())
	x.merge(mergeItem{Merge: stmt}, "")
	for range 2 * devsPerDay { // sent again by someone else
		if code := other.putStop(stmt.stop(x.sign)); code != "" {
			t.Fatal(code)
		}
	}
	if code := y.putStop(stmt.stop(y.sign)); code != "" {
		t.Fatal(code)
	}
	a.st.db.View(func(tx *Tx) error {
		if all := loadMerges(tx); len(all) != 1 || len(all[y.id()].List) != 3 || len(func() []mergeSeen { r := all[y.id()]; return r.open() }()) != 0 {
			t.Error(all)
		}
		return nil
	})
}

func TestMergeHidden(t *testing.T) {
	a := startNode(t, t.TempDir(), "", "k")
	defer a.cancel()
	x, y, z := &owner1{phone: newPhone(t, "Phone")}, &owner1{phone: newPhone(t, "Computer")}, newPhone(t, "Other")
	expect(t, x.dev(a, map[string]any{"devs": x.entry(0)}), "ready", "")
	expect(t, y.dev(a, map[string]any{"devs": y.entry(0), "hide": true}), "ready", "")
	stmt := signMerge(y.sign, x.sign, now())
	x.merge(mergeItem{Merge: stmt}, "hidden")
	expect(t, y.dev(a, map[string]any{"devs": y.entry(0)}), "ready", "")
	x.merge(mergeItem{Merge: stmt}, "")
	expect(t, y.dev(a, map[string]any{"devs": y.entry(0), "hide": true}), "ready", "")
	y.wait("its own statement", mergesFor(y.id(), 1))
	expect(t, z.dev(a, nil), "ready", "")
	if e, _ := a.st.Devs(x.id()); len(e.Merges) != 0 {
		t.Fatal("others learn of someone hidden")
	}
}

func joined(t *testing.T, a *tnode) (x, y *owner1) {
	x, y = &owner1{phone: newPhone(t, "Phone")}, &owner1{phone: newPhone(t, "Computer")}
	for _, p := range []*owner1{x, y} {
		expect(t, p.dev(a, map[string]any{"devs": p.entry(0)}), "ready", "")
	}
	x.merge(mergeItem{Merge: signMerge(y.sign, x.sign, now())}, "")
	x.devs = []*phone{y.phone}
	x.put(x.entry(0), "")
	a.hub.carryOut(0)
	a.hub.carryOut(mergeWait)
	if a.st.Account(y.id()) != x.id() {
		t.Fatal("not joined")
	}
	return
}

func TestMergedDeviceRemoved(t *testing.T) {
	a := startNode(t, t.TempDir(), "", "k")
	defer a.cancel()
	x, y := joined(t, a)
	x.devs = nil
	x.put(x.entry(0), "")
	expect(t, y.dev(a, nil), "error", "device_removed")
	expect(t, y.dev(a, map[string]any{"devs": y.entry(0)}), "error", "device_removed")
	if a.st.Account(y.id()) != y.id() || a.st.Root(y.id()) != x.id() || len(a.st.AllMembers(0)) != 1 {
		t.Fatal("it counts for itself, and is no person")
	}
	carrier := newPhone(t, "Carrier")
	expect(t, carrier.dev(a, nil), "ready", "")
	until := now() + time.Hour.Milliseconds()
	carrier.tell(map[string]any{"t": "proxy", "list": []proxyFor{{y.card, until, b64(ed25519.Sign(y.sign, proxyPayload(carrier.id(), until)))}}})
	carrier.wait("refusal", func(m map[string]any) bool { return m["code"] == "device_removed" && m["who"] == y.id() })
	x.devs = []*phone{y.phone} // linked again
	e := x.entry(0)
	x.put(e, "")
	expect(t, y.dev(a, map[string]any{"devs": e}), "ready", "")
	if a.st.Account(y.id()) != x.id() {
		t.Fatal("not a device again")
	}
}

func TestMergeForgets(t *testing.T) {
	st, err := openStore(t.TempDir(), 7*24*time.Hour)
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	x, y := &owner1{phone: newPhone(t, "Phone")}, &owner1{phone: newPhone(t, "Computer")}
	st.Login(y.id(), y.card)
	open := func(at time.Time, items ...mergeItem) (n int) {
		st.db.Update(func(tx *Tx) error {
			for _, i := range items {
				st.saveMerge(tx, &i, false, &Effects{})
			}
			// The items are new now, so an earlier stop is made older by hand.
			r, _ := get[mergeRec](tx.Bucket(bMerge), y.id())
			for k := range r.List {
				if r.List[k].Stop != nil {
					r.List[k].First -= (10 * 24 * time.Hour).Milliseconds()
				}
			}
			put(tx.Bucket(bMerge), []byte(y.id()), r)
			sweepMerges(tx, at)
			r, _ = get[mergeRec](tx.Bucket(bMerge), y.id())
			n = len(r.open())
			return nil
		})
		return
	}
	s := signMerge(y.sign, x.sign, now())
	stop, stmt := mergeItem{Stop: s.stop(y.sign)}, mergeItem{Merge: s}
	if open(time.Now().Add(memberKeep-5*24*time.Hour), stop, stmt) != 0 {
		t.Fatal("the stop was forgotten before its statement")
	}
	if open(time.Now().Add(2*memberKeep)) != 0 || open(time.Now(), stmt) != 0 {
		t.Fatal("a statement that was stopped came back")
	}
	other := mergeItem{Merge: signMerge(y.sign, x.sign, now()+1)}
	if open(time.Now().Add(2*memberKeep), other) != 1 {
		t.Fatal("one that stands was forgotten")
	}
}

// A list with the consent that came with a stopped statement changes nothing on a server that knows the account
// only from its neighbour, also after the statement was tidied away.
func TestMergeStoppedConsent(t *testing.T) {
	st, err := openStore(t.TempDir(), 7*24*time.Hour)
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	x, y := &owner1{phone: newPhone(t, "Phone")}, &owner1{phone: newPhone(t, "Computer")}
	st.Login(x.id(), x.card)
	st.Login(y.id(), y.card)
	s := signMerge(y.sign, x.sign, now())
	save := func(n uint64, ts int64) {
		l := &devList{Acct: x.id(), N: n, TS: now(), Devs: []devEntry{consent(x.id(), y.sign, ts)}}
		l.sign(x.sign)
		if err := st.db.Update(func(tx *Tx) error {
			return st.saveDevs(tx, &devsEntry{List: l, Cards: []Card{x.card, y.card}}, false, &Effects{})
		}); err != nil {
			t.Fatal(err)
		}
	}
	st.db.Update(func(tx *Tx) error {
		st.saveMerge(tx, &mergeItem{Merge: s}, false, &Effects{})
		return st.saveMerge(tx, &mergeItem{Stop: s.stop(y.sign)}, false, &Effects{})
	})
	if save(1, s.TS); st.Account(y.id()) != y.id() {
		t.Fatal("a device after the stop")
	}
	st.db.Update(func(tx *Tx) error { return sweepMerges(tx, time.Now().Add(2*memberKeep)) })
	st.db.View(func(tx *Tx) error {
		if r, _ := get[mergeRec](tx.Bucket(bMerge), y.id()); len(r.List) != 0 || len(r.Past) != 1 {
			t.Error("not tidied: ", r)
		}
		return nil
	})
	if save(2, s.TS); st.Account(y.id()) != y.id() {
		t.Fatal("a device after the stop was tidied away")
	}
	if save(3, s.TS+1); st.Account(y.id()) != x.id() {
		t.Fatal("a later consent does not count")
	}
}
