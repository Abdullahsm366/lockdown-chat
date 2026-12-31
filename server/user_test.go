package main

import (
	"bytes"
	"context"
	"io"
	"net"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"
	"time"
)

type tuser struct {
	*User
	t      testing.TB
	cancel context.CancelFunc
}

func english(s string) string { return s }

func startUser(t testing.TB, dir, name string) *tuser {
	t.Helper()
	var u *User
	var err error
	if isUser(dir) {
		u, err = openUser(dir, nil, nil)
	} else {
		u, err = makeUser(dir, name, nil, nil, 0)
	}
	if err != nil {
		t.Fatal(err)
	}
	u.db.DB.NoSync = true
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan struct{})
	go u.RunCalls(ctx)
	go func() { u.RunServer(ctx); close(done) }()
	n := &tuser{User: u, t: t}
	stopped := false
	n.cancel = func() {
		if !stopped {
			stopped = true
			cancel()
			<-done
			u.Close()
		}
	}
	t.Cleanup(n.cancel)
	return n
}

func (u *tuser) do(f func() error) {
	u.t.Helper()
	u.mu.Lock()
	defer u.mu.Unlock()
	if err := f(); err != nil {
		u.t.Fatal(err)
	}
}

func (u *tuser) is(what string, f func() bool) {
	u.t.Helper()
	for end := time.Now().Add(15 * time.Second); ; time.Sleep(10 * time.Millisecond) {
		u.mu.Lock()
		ok := f()
		u.mu.Unlock()
		if ok {
			return
		}
		if time.Now().After(end) {
			u.t.Fatalf("%s: never happened: %s (error %q)", u.set.Name, what, u.srvErr)
		}
	}
}

func (u *tuser) joins(n *tnode, code string) {
	u.t.Helper()
	u.do(func() error {
		return u.join(invite{ID: n.st.id, FP: n.certFP, Code: code, Addrs: []string{n.addr}, Sure: true})
	})
}

func (u *tuser) agrees() {
	u.t.Helper()
	u.is("the question about the record", func() bool { return u.logAsk != nil })
	u.do(func() error { return u.agree() })
	u.is("connected", func() bool { return u.srv != nil && u.srv.ready })
}

func (u *tuser) says(to, text string) string {
	u.t.Helper()
	u.do(func() error { return u.say(to, obj{"k": "text", "text": text}, message{Text: text}) })
	u.mu.Lock()
	defer u.mu.Unlock()
	return u.msgs[len(u.msgs)-1].ID
}

func (u *tuser) state(id, want string) {
	u.t.Helper()
	u.is("message "+want, func() bool { m := u.mineBy(id); return m != nil && m.St == want })
}

func (u *tuser) reads(from, text string) {
	u.t.Helper()
	u.is("reads "+text, func() bool {
		return slices.ContainsFunc(u.msgs, func(m *message) bool { return m.From == from && m.Text == text })
	})
}

func TestUserThroughServer(t *testing.T) {
	n := startNode(t, t.TempDir(), "", "")
	defer n.cancel()
	n.st.UpdateSettings(func(s *Settings) { s.Join, s.JoinCode, s.Record = "code", "ABCD2345", true })
	dir := t.TempDir()
	a, b := startUser(t, dir, "Anna"), startUser(t, t.TempDir(), "Ben")
	a.joins(n, "WRONG234")
	a.is("the question", func() bool { return a.logAsk != nil })
	a.do(a.agree)
	a.is("refused code", func() bool { return a.srvErr == "bad_code" })
	a.joins(n, "ABCD2345")
	a.is("connected", func() bool { return a.srv != nil && a.srv.ready })
	b.joins(n, "ABCD2345")
	b.agrees()
	a.is("Ben's card", func() bool { return a.nameOf(b.id) == "Ben" })
	b.is("Anna's card", func() bool { return b.nameOf(a.id) == "Anna" })
	a.is("Ben online", func() bool { return a.srv.online[b.id] })

	first := a.says(b.id, "hello")
	a.state(first, "stored")
	b.is("a request, not a message", func() bool { return b.asks[a.id] != nil && len(b.msgs) == 0 })
	b.do(func() error { b.accept(a.id); return nil })
	b.reads(a.id, "hello")
	a.state(first, "got")
	b.says(a.id, "hi")
	a.reads(b.id, "hi")

	pub := a.says("room", "to all")
	a.state(pub, "stored")
	b.reads(a.id, "to all")

	data := bytes.Repeat([]byte("picture"), 5000)
	if err := a.sendFile(context.Background(), b.id, "x.png", "image/png", data); err != nil {
		t.Fatal(err)
	}
	var f *fileRef
	b.is("a file", func() bool {
		for _, m := range b.msgs {
			f = m.File
		}
		return f != nil
	})
	if got, err := b.getFile(context.Background(), f); err != nil || !bytes.Equal(got, data) {
		t.Fatal("file: ", err, len(got))
	}

	// The switch that stops everything: what is written waits, and nothing arrives.
	a.do(func() error { a.set.Stopped = true; a.reconnect(); return a.saveSet() })
	a.is("stopped", func() bool { return a.srv == nil })
	late := a.says(b.id, "later")
	b.says(a.id, "meanwhile")
	time.Sleep(300 * time.Millisecond)
	a.do(func() error {
		if a.srv != nil || a.mineBy(late).St != "wait" {
			t.Fatal("not stopped")
		}
		return nil
	})
	a.cancel() // and it survives a restart
	a = startUser(t, dir, "")
	a.do(func() error {
		if !a.set.Stopped || a.set.Name != "Anna" || a.mineBy(late) == nil {
			t.Fatal("lost at the restart")
		}
		a.set.Stopped = false
		a.reconnect()
		return a.saveSet()
	})
	b.reads(a.id, "later")
	a.state(late, "got")
	a.reads(b.id, "meanwhile")
	a.do(func() error {
		seen := map[string]bool{}
		for _, m := range a.msgs {
			if seen[m.From+m.ID] {
				t.Fatal("twice: ", m.Text)
			}
			seen[m.From+m.ID] = true
		}
		return nil
	})

	b.do(func() error { b.refuse(a.id, "blocked"); return nil })
	a.state(a.says(b.id, "are you there"), "stored") // the sender does not learn it
	time.Sleep(200 * time.Millisecond)
	b.do(func() error {
		for _, m := range b.msgs {
			if m.Text == "are you there" {
				t.Fatal("a blocked person got through")
			}
		}
		return nil
	})
}

func TestUserRecovers(t *testing.T) {
	n := startNode(t, t.TempDir(), "", "")
	defer n.cancel()
	n.st.UpdateSettings(func(s *Settings) { s.Join, s.Record = "open", true })
	a, b := startUser(t, t.TempDir(), "Anna"), startUser(t, t.TempDir(), "Ben")
	a.joins(n, "")
	a.agrees()
	b.joins(n, "")
	b.agrees()
	b.is("Anna", func() bool { return b.nameOf(a.id) == "Anna" })
	code := recoveryCode(a.sign.Seed())
	a.cancel()
	id := a.id
	dir := t.TempDir()
	u, err := makeUser(dir, placeholder, parseRecovery(code), nil, 0)
	if err != nil || u.id != id {
		t.Fatal("not the same person: ", err)
	}
	u.Close()
	c := startUser(t, dir, "")
	c.joins(n, "")
	c.agrees()
	c.is("the name comes back", func() bool { return c.set.Name == "Anna" })
	c.is("connected again", func() bool { return c.srv != nil && c.srv.ready })
	c.is("Ben", func() bool { return c.nameOf(b.id) == "Ben" })
	b.is("the new key", func() bool { return b.people[id].Card.BoxKey == c.card.BoxKey && b.people[id].Card.Name == "Anna" })
	b.says(id, "welcome back")
	c.is("a request", func() bool { return c.asks[b.id] != nil })
}

// linkUsers joins two people directly, as the local network does.
func linkUsers(t *testing.T, a, b *tuser) (cut func()) {
	x, y := &lan{u: a.User, live: map[[8]byte]*stream{}, busy: map[string]time.Time{}}, &lan{u: b.User, live: map[[8]byte]*stream{}, busy: map[string]time.Time{}}
	copy(x.token[:], randomBytes(8))
	copy(y.token[:], randomBytes(8))
	l, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	go func() {
		c, err := l.Accept()
		if err == nil {
			y.serve(ctx, c, false, func() {})
		}
	}()
	c, err := net.Dial("tcp4", l.Addr().String())
	if err != nil {
		t.Fatal(err)
	}
	go x.serve(ctx, c, true, func() {})
	t.Cleanup(cancel)
	return func() { cancel(); l.Close() }
}

func (u *tuser) near(id string) {
	u.t.Helper()
	u.is("a direct link", func() bool {
		for l := range u.links {
			if l.peer == id {
				return true
			}
		}
		return false
	})
}

func TestUsersWithoutServer(t *testing.T) {
	a, b, c := startUser(t, t.TempDir(), "Anna"), startUser(t, t.TempDir(), "Ben"), startUser(t, t.TempDir(), "Cara")
	room := a.says("room", "before the link")
	cut := linkUsers(t, a, b)
	a.near(b.id)
	b.near(a.id)
	b.reads(a.id, "before the link")
	a.state(room, "near")
	id := a.says(b.id, "direct")
	b.is("a request", func() bool { return b.asks[a.id] != nil })
	b.do(func() error { b.accept(a.id); return nil })
	a.state(id, "got")
	b.reads(a.id, "direct")

	// Ben carries on what Anna wrote in the room, and her letter to Cara, whom he meets after Anna has left.
	linkUsers(t, b, c)
	c.reads(a.id, "before the link")
	c.is("Anna's card through Ben", func() bool { return c.nameOf(a.id) == "Anna" })
	c.says("room", "from Cara")
	a.reads(c.id, "from Cara")
	a.is("Cara's card", func() bool { return a.nameOf(c.id) == "Cara" })
	far := a.says(c.id, "through Ben")
	c.is("a request", func() bool { return c.asks[a.id] != nil })
	c.do(func() error { c.accept(a.id); return nil })
	a.state(far, "got")
	b.is("nothing left to carry for them", func() bool {
		for _, x := range b.cargo {
			if !x.Own && x.env.Type == envPrivate {
				return false
			}
		}
		return true
	})
	cut()
	a.is("alone", func() bool { return len(a.links) == 0 })
}

func TestUserMeetsPhoneOverBluetooth(t *testing.T) {
	a, b := startUser(t, t.TempDir(), "Anna"), startUser(t, t.TempDir(), "Ben")
	in1, out1 := make(chan []byte, 100), make(chan []byte, 100)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go a.Talk(ctx, "bt", "x", false, in1, func(f []byte) error { out1 <- f; return nil })
	go b.Talk(ctx, "bt", "y", true, out1, func(f []byte) error { in1 <- f; return nil })
	a.near(b.id)
	b.near(a.id)
	a.do(func() error { a.set.Off["bt"] = true; a.dropLinks("bt"); return nil })
	a.is("off", func() bool { return len(a.links) == 0 })
	if err := a.Talk(ctx, "bt", "x", false, in1, nil); err != errLinkRefused {
		t.Fatal("a link although it is off: ", err)
	}
}

func TestUserNeeds(t *testing.T) {
	n := startNode(t, t.TempDir(), "", "")
	defer n.cancel()
	n.st.UpdateSettings(func(s *Settings) { s.Join, s.Record = "open", true })
	a, b := startUser(t, t.TempDir(), "Anna"), startUser(t, t.TempDir(), "Ben")
	rang := make(chan string, 20)
	b.changed = func(s string) {
		if strings.HasPrefix(s, "alarm:") {
			rang <- s
		}
	}
	for _, u := range []*tuser{a, b} {
		u.joins(n, "")
		u.agrees()
	}
	b.is("Anna", func() bool { return b.nameOf(a.id) != "" })
	var key string
	a.do(func() (err error) {
		key, err = a.newNeed("rescue", "House 14,\nthird street", strings.Repeat("ä", 200), 3, english)
		return
	})
	a.is("stored", func() bool { return a.needs[key].St == "stored" && a.needs[key].Reach >= 1 })
	b.is("the request", func() bool { q := b.needs[key]; return q != nil && q.Place == "House 14, third street" && *q.N == 3 })
	select {
	case <-rang:
	case <-time.After(5 * time.Second):
		t.Fatal("no alarm")
	}
	b.do(func() error { return b.offerHelp(key, true, 10, "I have a rope") })
	a.is("the offer", func() bool {
		o := a.needs[key].Offers[b.id]
		return o != nil && o.Eta == 10 && o.Text == "I have a rope"
	})
	b.is("Anna may write", func() bool { return b.isOK(a.id) && b.needs[key].Lent == "new" })
	a.says(b.id, "come to the back door")
	b.reads(a.id, "come to the back door")
	a.do(func() error { a.needs[key].S = "done"; return a.publish(a.needs[key], english) })
	b.is("finished", func() bool { q := b.needs[key]; return q.S == "done" && q.Place == "" && q.Lent == "" })
	b.is("only a stranger again", func() bool { return !b.isOK(a.id) })
	b.is("one line in the room", func() bool {
		k := 0
		for _, m := range b.msgs {
			if m.Need == key {
				k++
			}
		}
		return k == 1
	})
}

func TestUserDataIsEncrypted(t *testing.T) {
	dir := t.TempDir()
	a := startUser(t, dir, "Anna Unmistakable")
	a.says("room", "Words that must not be readable")
	a.cancel()
	raw := readAll(t, filepath.Join(dir, userFile))
	for _, s := range []string{"Unmistakable", "readable", a.id} {
		if bytes.Contains(raw, []byte(s)) {
			t.Fatal("on the disk in plain: ", s)
		}
	}
	if _, err := makeUser(dir, "Other", nil, nil, 0); err == nil {
		t.Fatal("an account was replaced")
	}
}

func readAll(t testing.TB, path string) []byte {
	f, err := os.Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer f.Close()
	raw, _ := io.ReadAll(f)
	return raw
}
