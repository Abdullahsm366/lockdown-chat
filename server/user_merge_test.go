package main

import (
	"context"
	"testing"
	"time"
)

func mergeUp(t *testing.T, a, b *tuser) {
	t.Helper()
	a.do(func() error { return a.startLink(context.Background(), mergeUse, false, "") })
	a.mu.Lock()
	text := a.link.code
	a.mu.Unlock()
	b.do(func() error { return b.startLink(context.Background(), mergeUse, true, text) })
	b.step("digits")
	a.step("digits")
	a.do(func() error { return a.typeLink(b.shown()) })
	a.step("reply")
	b.do(func() error { return b.typeLink(a.shown()) })
	b.step("confirm")
	b.do(func() error { return b.agreeLink() })
	b.step("done")
	a.step("done")
}

func (u *tuser) passes(from string) { // as if the wait were over
	u.t.Helper()
	u.do(func() error {
		for i := range u.merges[from].List {
			u.merges[from].List[i].First -= mergeHere.Milliseconds()
		}
		u.carryOut()
		return nil
	})
}

func mergeNet(t *testing.T) (n *tnode, a, b, c *tuser) {
	n = startNode(t, t.TempDir(), "", "")
	t.Cleanup(n.cancel)
	a, b, c = startUser(t, t.TempDir(), "Anna"), startUser(t, t.TempDir(), "Anna's computer"), startUser(t, t.TempDir(), "Ben")
	for _, u := range []*tuser{a, b, c} {
		u.joins(n, "")
		u.is("connected with a list", func() bool { return u.srv != nil && u.own.List != nil })
		u.do(func() error { u.set.Who = "everyone"; return u.saveSet() })
		histOn(t, u)
	}
	for _, u := range []*tuser{a, b, c} {
		u.is("everybody known", func() bool { return len(u.people) >= 2 })
	}
	c.says(a.id, "to the phone")
	a.shows("to the phone", c.id, false)
	c.says(b.id, "to the computer")
	b.shows("to the computer", c.id, false)
	b.says(c.id, "from the computer")
	c.shows("from the computer", b.id, false)
	return
}

func TestUserMergesAccounts(t *testing.T) {
	n, a, b, c := mergeNet(t)
	mergeUp(t, a, b)
	c.is("the statement", func() bool { return c.merges[b.id] != nil && c.lists[a.id].List.has(b.id) })
	a.is("it waits", func() bool { return len(a.mergesView()) == 1 })
	b.is("it waits", func() bool { return len(b.mergesView()) == 1 })
	c.says(a.id, "during the wait, a")
	a.shows("during the wait, a", c.id, false)
	c.says(b.id, "during the wait, b")
	b.shows("during the wait, b", c.id, false)
	if a.saw("during the wait, b") || b.saw("during the wait, a") {
		t.Fatal("joined before the time")
	}
	if n.st.Account(b.id) != b.id {
		t.Fatal("joined on the server before the time")
	}

	n.hub.carryOut(0) // the first look does not count
	if n.hub.carryOut(mergeWait + time.Minute); n.st.Account(b.id) != a.id {
		t.Fatal("not joined on the server")
	}
	b.passes(b.id)
	b.is("back as a device", func() bool { return b.acct() == a.id && b.srv != nil && b.srv.ready && b.set.Name == "Anna" })
	a.passes(b.id)
	a.is("has the device", func() bool { return a.isMe(b.id) })
	b.says(c.id, "ahead of Ben's clock") // until his own wait is over she is two people to him
	c.shows("ahead of Ben's clock", b.id, false)
	c.passes(b.id)
	c.shows("ahead of Ben's clock", a.id, false)
	c.shows("from the computer", a.id, false)
	c.shows("to the computer", a.id, true)
	c.mu.Lock()
	if c.people[b.id] != nil || c.find("to the phone") == nil {
		t.Error("two people")
	}
	c.mu.Unlock()
	c.says(a.id, "after it")
	a.shows("after it", c.id, false)
	b.shows("after it", c.id, false)
	a.do(func() error { return a.sendHist(context.Background(), b.id, 0) })
	b.shows("to the phone", c.id, false)
	a.is("the messages of the other account", func() bool { return a.find("to the computer") != nil && a.find("from the computer") != nil })
	a.shows("from the computer", c.id, true)
}

func TestUserStopsMerge(t *testing.T) {
	n, a, b, c := mergeNet(t)
	mergeUp(t, a, b)
	c.is("the statement", func() bool { return c.merges[b.id] != nil })
	b.do(func() error { return b.stopMerge(b.id) })
	for _, u := range []*tuser{a, c} {
		u.is("the stop", func() bool { return len(u.merges[b.id].open()) == 0 })
	}
	n.hub.carryOut(mergeWait + time.Minute)
	for _, u := range []*tuser{a, b, c} {
		u.passes(b.id)
	}
	if n.st.Account(b.id) != b.id || a.isMe(b.id) || b.linked() || c.people[b.id] == nil {
		t.Fatal("joined anyway")
	}
	c.says(b.id, "still two")
	b.shows("still two", c.id, false)
	if a.saw("still two") {
		t.Fatal("it reached the other account")
	}
}

// A stop on the other side takes the account out of my list, so that I can still change my devices.
func TestUserStoppedMergeLeavesList(t *testing.T) {
	n, a, b, _ := mergeNet(t)
	d := linkingUser(t, n)
	linkUp(t, a, d, true)
	d.is("in", func() bool { return d.srv != nil && d.srv.ready })
	mergeUp(t, a, b)
	a.is("a list with the account", func() bool { e, _ := n.st.Devs(a.id); return e.List != nil && e.List.has(b.id) })
	b.do(func() error { return b.stopMerge(b.id) })
	a.is("without it again", func() bool { e, _ := n.st.Devs(a.id); return !a.own.List.has(b.id) && !e.List.has(b.id) })
	if !a.isMe(d.id) || b.linked() {
		t.Fatal("the wrong one")
	}
	a.do(func() error { return a.removeDevice(d.id) })
	a.is("removed on the server", func() bool { e, _ := n.st.Devs(a.id); return !e.List.has(d.id) && !a.untold() })
}

// What an older version left behind: a list with an account that no statement joins any more.
func TestUserListAfterOldStop(t *testing.T) {
	n, a, b, _ := mergeNet(t)
	d := linkingUser(t, n)
	linkUp(t, a, d, true)
	d.is("in", func() bool { return d.srv != nil && d.srv.ready })
	mergeUp(t, a, b)
	a.is("a list with the account", func() bool { e, _ := n.st.Devs(a.id); return e.List != nil && e.List.has(b.id) })
	stop := a.merges[b.id].open()[0].Merge.stop(b.sign)
	if _, err := n.st.PutMerge(&mergeItem{Stop: stop}); err != nil { // the news does not reach her
		t.Fatal(err)
	}
	a.do(func() error { return a.removeDevice(d.id) })
	a.is("removed on the server", func() bool { e, _ := n.st.Devs(a.id); return !e.List.has(d.id) })
	if n.st.Account(b.id) != b.id {
		t.Fatal("it became a device")
	}
	a.do(func() error { a.own.Told, a.own.List.TS = 0, now()-10_000; return nil })
	if !a.untold() {
		t.Fatal("nothing is said about a list that no server took")
	}
}

func TestUserMergeTimes(t *testing.T) {
	_, a, b, _ := mergeNet(t)
	at := now()
	half := func() *mergeStmt { return signMergeFrom(b.sign, a.id, at) }
	a.mu.Lock()
	defer a.mu.Unlock()
	if a.mergeNow(half(), consent(a.id, b.sign, at+1), b.card) == nil || a.merges[b.id] != nil || a.own.List.has(b.id) {
		t.Fatal("a consent that a stop would not end")
	}
	if err := a.mergeNow(half(), consent(a.id, b.sign, at), b.card); err != nil || !a.own.List.has(b.id) {
		t.Fatal(err)
	}
}
