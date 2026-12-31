package main

import (
	"context"
	"path/filepath"
	"testing"
	"time"
)

func linkingUser(t *testing.T, n *tnode) *tuser {
	d := startUser(t, t.TempDir(), placeholder)
	d.do(func() error { d.set.Linking = true; return d.saveSet() })
	d.joins(n, "")
	return d
}

func (u *tuser) step(want string) {
	u.t.Helper()
	for end := time.Now().Add(10 * time.Second); ; time.Sleep(5 * time.Millisecond) {
		u.mu.Lock()
		l := u.link
		at, why := "", ""
		if l != nil {
			at, why = l.step, l.why
		}
		u.mu.Unlock()
		if at == want {
			return
		}
		if at == "failed" || time.Now().After(end) {
			u.t.Fatalf("step %q (%s), not %q", at, why, want)
		}
	}
}

func (u *tuser) shown() string { u.mu.Lock(); defer u.mu.Unlock(); return u.link.end.Digits() }

func histOn(t *testing.T, u *tuser) {
	ctx, cancel := context.WithCancel(context.Background())
	t.Cleanup(cancel)
	go u.RunHist(ctx)
}

func linkUp(t *testing.T, a, d *tuser, scan bool) {
	t.Helper()
	a.do(func() error { return a.startLink(context.Background(), linkUse, false, "") })
	a.mu.Lock()
	text := a.link.code
	if scan {
		text = a.link.text(a.set.Server, a.id)
	}
	a.mu.Unlock()
	d.do(func() error { return d.startLink(context.Background(), linkUse, true, text) })
	d.step("digits")
	a.step("digits")
	a.do(func() error { return a.typeLink(d.shown()) })
	a.step("reply")
	if !scan {
		time.Sleep(100 * time.Millisecond) // the keys wait for the digits
		d.do(func() error { return d.typeLink(a.shown()) })
	}
	d.step("confirm")
	d.do(func() error { return d.agreeLink() })
	d.step("done")
	a.step("done")
}

func TestUserLinksThroughServer(t *testing.T) {
	for _, scan := range []bool{false, true} {
		n := startNode(t, t.TempDir(), "", "")
		a, b := startUser(t, t.TempDir(), "Anna"), startUser(t, t.TempDir(), "Ben")
		for _, u := range []*tuser{a, b} {
			u.joins(n, "")
			u.is("connected with a list", func() bool { return u.srv != nil && u.own.List != nil })
		}
		b.is("knows Anna", func() bool { return b.cardOf(a.id) != nil })
		a.is("knows Ben", func() bool { return a.cardOf(b.id) != nil })
		for _, u := range []*tuser{a, b} {
			u.do(func() error { u.set.Who = "everyone"; return u.saveSet() })
		}
		a.says(b.id, "before one")
		b.reads(a.id, "before one")
		b.says(a.id, "before two")
		a.reads(b.id, "before two")
		d := linkingUser(t, n)
		histOn(t, d)
		linkUp(t, a, d, scan)
		d.is("connected", func() bool { return d.srv != nil && d.srv.ready && d.set.Name == "Anna" })
		if _, ok := n.st.Member(d.id); ok {
			t.Fatal("the device became a person")
		}
		d.is("the notice", func() bool { return len(d.devicesView()["new"].([]obj)) == 1 })
		a.is("the notice", func() bool { return len(a.devicesView()["new"].([]obj)) == 1 })
		b.is("the list", func() bool { return b.lists[a.id] != nil && b.lists[a.id].List.has(d.id) })
		b.says(a.id, "to both")
		a.shows("to both", b.id, false)
		d.shows("to both", b.id, false)
		d.is("knows Ben", func() bool { return d.cardOf(b.id) != nil })
		d.says(b.id, "from the new one")
		b.shows("from the new one", a.id, false)
		a.shows("from the new one", b.id, true)
		a.do(func() error { return a.sendHist(context.Background(), d.id, 0) })
		d.shows("before one", b.id, true)
		d.shows("before two", b.id, false)
		d.mu.Lock()
		first := d.msgs[0].Text
		d.mu.Unlock()
		if first != "before one" {
			t.Fatal("not in the order of time: ", first)
		}
		a.do(func() error { return a.removeDevice(d.id) })
		d.is("removed", func() bool { return d.own.Gone && d.srv == nil })
		b.is("the list without it", func() bool { return !b.lists[a.id].List.has(d.id) })
		b.says(a.id, "only one")
		a.shows("only one", b.id, false)
		n.cancel()
	}
}

func TestUserLinkWrongDigits(t *testing.T) {
	n := startNode(t, t.TempDir(), "", "")
	defer n.cancel()
	a, d := startUser(t, t.TempDir(), "Anna"), linkingUser(t, n)
	a.joins(n, "")
	a.is("connected with a list", func() bool { return a.srv != nil && a.own.List != nil })
	for i := range linkFree {
		a.do(func() error { return a.startLink(context.Background(), linkUse, false, "") })
		a.mu.Lock()
		text := a.link.code
		a.mu.Unlock()
		d.do(func() error { return d.startLink(context.Background(), linkUse, true, text) })
		a.step("digits")
		d.step("digits")
		for range 3 {
			a.mu.Lock()
			a.typeLink("12345")
			a.mu.Unlock()
		}
		d.is("the end", func() bool { return d.link.step == "failed" })
		a.mu.Lock()
		if a.link.why != "digits" || a.set.LinkFails != i+1 {
			t.Fatal(a.link.why, a.set.LinkFails)
		}
		a.mu.Unlock()
	}
	a.mu.Lock()
	defer a.mu.Unlock()
	if err := a.startLink(context.Background(), linkUse, false, ""); err == nil || err.Error() != "link_wait" {
		t.Fatal(err)
	}
	if len(a.own.List.Devs) != 0 {
		t.Fatal("linked")
	}
}

func TestUserErase(t *testing.T) {
	p := newUserPage(t)
	p.login()
	for range 2 {
		p.api("make.link", obj{}, 200)
		if s := p.api("state", obj{}, 200); s["linking"] != true {
			t.Fatal(s)
		}
		p.api("wipe", obj{}, 200)
		if isUser(p.a.dir) || isFile(filepath.Join(p.a.dir, userKeyFile)) {
			t.Fatal("still there")
		}
		if s := p.api("state", obj{}, 200); s["account"] != false {
			t.Fatal(s)
		}
	}
	p.api("make", obj{"name": "Anna"}, 200)
	p.api("wipe", obj{}, 400)
}

// A linked device asks for help: my others stay silent, and those who know me see my name and can offer help.
func TestUserNeedFromDevice(t *testing.T) {
	n := startNode(t, t.TempDir(), "", "")
	defer n.cancel()
	a, b := startUser(t, t.TempDir(), "Anna"), startUser(t, t.TempDir(), "Ben")
	for _, u := range []*tuser{a, b} {
		u.joins(n, "")
		u.is("connected with a list", func() bool { return u.srv != nil && u.own.List != nil })
	}
	d := linkingUser(t, n)
	linkUp(t, b, d, true)
	a.is("the list", func() bool { return a.lists[b.id] != nil && a.lists[b.id].List.has(d.id) })
	d.is("connected", func() bool { return d.srv != nil && d.srv.ready })
	var key string
	d.do(func() (err error) {
		key, err = d.newNeed("rescue", "House 9", "", 1, func(s string) string { return s })
		return
	})
	for _, u := range []*tuser{a, b} {
		u.is("sees it", func() bool { return u.needs[key] != nil })
	}
	a.mu.Lock()
	if v := a.needView(a.needs[key]); v["name"] != "Ben" || v["from"] != b.id || v["own"] == true || len(a.rings) != 1 {
		t.Error("to others: ", v, len(a.rings))
	}
	a.mu.Unlock()
	b.mu.Lock()
	if v := b.needView(b.needs[key]); v["own"] != true || len(b.rings) != 0 {
		t.Error("to my other device: ", v, len(b.rings))
	}
	if b.offerHelp(key, true, 5, "") == nil {
		t.Error("an offer to myself")
	}
	b.mu.Unlock()
	a.do(func() error { return a.offerHelp(key, true, 10, "coming") })
	d.is("the offer", func() bool { o := d.needs[key].Offers[a.id]; return o != nil && o.Text == "coming" })
	d.says(a.id, "thank you")
	a.shows("thank you", b.id, false)
}
