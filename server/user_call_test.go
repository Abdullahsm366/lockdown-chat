package main

import (
	"bytes"
	"encoding/binary"
	"testing"
	"time"
)

type tpage struct {
	*callPage
	end   string
	level int
	sound [][]byte
	image [][]byte
	whole bool
}

func newPage() *tpage { return &tpage{callPage: &callPage{out: make(chan any, 256)}} }
func (p *tpage) read() {
	for {
		select {
		case v := <-p.out:
			switch x := v.(type) {
			case []byte:
				if x[0] == frameAudio {
					p.sound = append(p.sound, x[9:])
				} else {
					p.image = append(p.image, x[2:])
				}
			case obj:
				if e, ok := x["end"].(string); ok {
					p.end = e
				}
				if x["whole"] == true {
					p.whole = true
				}
				if w, ok := x["v"].(obj); ok {
					p.level = w["level"].(int)
				}
			}
		default:
			return
		}
	}
}

func (u *tuser) phase() string {
	u.calls.mu.Lock()
	defer u.calls.mu.Unlock()
	if u.calls.now == nil {
		return ""
	}
	return u.calls.now.phase
}

func (u *tuser) last(who string) *message {
	for i := len(u.msgs) - 1; i >= 0; i-- {
		if u.msgs[i].Chat == who {
			return u.msgs[i]
		}
	}
	return &message{}
}

func TestUserCalls(t *testing.T) {
	n := startNode(t, t.TempDir(), "", "")
	defer n.cancel()
	a, b, s := startUser(t, t.TempDir(), "Anna"), startUser(t, t.TempDir(), "Ben"), startUser(t, t.TempDir(), "Stranger")
	for _, u := range []*tuser{a, b, s} {
		u.joins(n, "")
		u.is("connected", func() bool { return u.calls.srv.Load() != nil && u.own.List != nil })
	}
	a.is("knows Ben", func() bool { return a.cardOf(b.id) != nil && a.cardOf(s.id) != nil })
	b.is("knows both", func() bool { return b.cardOf(a.id) != nil && b.cardOf(s.id) != nil })
	s.is("knows Ben", func() bool { return s.cardOf(b.id) != nil })
	b.do(func() error { b.accept(a.id); return nil })
	d := linkingUser(t, n)
	linkUp(t, b, d, true)
	for _, u := range []*tuser{a, s} {
		u.is("the list", func() bool { return u.lists[b.id] != nil && u.lists[b.id].List.has(d.id) && u.cardOf(d.id) != nil })
	}
	d.is("connected and knows Anna", func() bool { return d.calls.srv.Load() != nil && d.isOK(a.id) })
	hang := func(u *tuser) { u.calls.mu.Lock(); u.calls.hangUp(u.User); u.calls.mu.Unlock() }

	// a stranger does not ring and learns nothing
	ps := newPage()
	if err := s.dial(b.id, levelVoice, ps.callPage); err != nil {
		t.Fatal(err)
	}
	time.Sleep(700 * time.Millisecond)
	if b.phase() != "" || d.phase() != "" || s.phase() != "dial" {
		t.Fatal("a stranger rings: ", b.phase(), d.phase(), s.phase())
	}
	hang(s)
	b.is("a request", func() bool { return b.asks[s.id] != nil })

	// both devices ring, one answers
	pa, pd := newPage(), newPage()
	if err := a.dial(b.id, levelVideo, pa.callPage); err != nil {
		t.Fatal(err)
	}
	if a.dial(b.id, levelVideo, pa.callPage) == nil {
		t.Fatal("two calls")
	}
	a.is("rings", func() bool { return a.phase() == "ring" })
	b.is("rings", func() bool { return b.phase() == "in" })
	d.is("rings", func() bool { return d.phase() == "in" })
	if err := d.calls.accept(d.User, a.calls.now.id, levelVideo, pd.callPage); err != nil {
		t.Fatal(err)
	}
	a.is("speaks", func() bool { return a.phase() == "on" })
	b.is("stops ringing", func() bool { return b.phase() == "" })
	pa.read()
	if pa.level != levelVideo {
		t.Fatal("level", pa.level)
	}
	big := append([]byte{0, 0, 0, 1, 0x65}, bytes.Repeat([]byte{7}, 40_000)...)
	small := []byte{0, 0, 0, 1, 0x41, 9, 9}
	a.calls.fromPage(pa.callPage, append([]byte{frameVideo, 0}, small...)) // not a whole one: held back
	a.calls.fromPage(pa.callPage, append([]byte{frameAudio}, "hello"...))
	d.calls.fromPage(pd.callPage, append([]byte{frameAudio}, "hi"...))
	a.calls.fromPage(newPage().callPage, append([]byte{frameAudio}, "not mine"...))
	a.calls.fromPage(pa.callPage, append([]byte{frameVideo, 1}, big...))
	d.is("sound and picture", func() bool { pd.read(); return len(pd.sound) == 1 && len(pd.image) == 1 })
	a.is("sound", func() bool { pa.read(); return len(pa.sound) == 1 && pa.whole })
	a.is("confirmed", func() bool { return a.calls.backlog() == 0 })
	a.calls.fromPage(pa.callPage, append([]byte{frameVideo, 0}, small...))
	d.is("the next picture", func() bool { pd.read(); return len(pd.image) == 2 })
	if !bytes.Equal(pd.image[0], big) || !bytes.Equal(pd.image[1], small) || string(pd.sound[0]) != "hello" || string(pa.sound[0]) != "hi" {
		t.Fatal("changed on the way")
	}
	time.Sleep(2500 * time.Millisecond) // reports go both ways
	d.calls.mu.Lock()
	heard, level := d.calls.now.heard, d.calls.now.level()
	d.calls.mu.Unlock()
	if !heard || level != levelVideo {
		t.Fatal("level fell on a good path", level)
	}
	hang(d)
	a.is("over", func() bool { return a.phase() == "" && a.last(b.id).Kind == "call" && a.last(b.id).MS >= 2000 })
	d.is("kept", func() bool { return d.last(a.id).Kind == "call" && !d.last(a.id).Mine && d.unread[a.id] == 0 })
	if pa.read(); pa.end != "over" {
		t.Fatal(pa.end)
	}

	// nobody answers: a message says so on every device
	if err := a.dial(b.id, levelVoice, newPage().callPage); err != nil {
		t.Fatal(err)
	}
	b.is("rings", func() bool { return b.phase() == "in" })
	hang(a)
	for _, u := range []*tuser{b, d} {
		u.is("missed", func() bool { return u.phase() == "" && u.last(a.id).Kind == "missed" })
	}

	// declined on one device: the other stops too
	if err := a.dial(b.id, levelVoice, newPage().callPage); err != nil {
		t.Fatal(err)
	}
	b.is("rings", func() bool { return b.phase() == "in" })
	d.is("rings", func() bool { return d.phase() == "in" })
	hang(b)
	a.is("told", func() bool { return a.phase() == "" && a.last(b.id).Why == "no" })
	d.is("stops", func() bool { return d.phase() == "" })

	// both call at once: one call remains
	d.cancelAll()
	pa, pb := newPage(), newPage()
	if err := a.dial(b.id, levelVoice, pa.callPage); err != nil {
		t.Fatal(err)
	}
	b.calls.mu.Lock() // as if the offer had not come yet
	b.calls.now = nil
	b.calls.mu.Unlock()
	if err := b.dial(a.id, levelVoice, pb.callPage); err != nil {
		t.Fatal(err)
	}
	a.is("one call", func() bool { return a.phase() == "on" && b.phase() == "on" })
	if a.calls.now.id != b.calls.now.id {
		t.Fatal("two calls")
	}
	hang(a)
	b.is("over", func() bool { return b.phase() == "" })

	// away
	n.cancel()
}

func (u *tuser) cancelAll() {
	u.do(func() error { u.set.Stopped = true; u.saveSet(); return nil })
	u.reconnect()
}

func TestCallFrames(t *testing.T) {
	key := bytes.Repeat([]byte{3}, 32)
	from, to := newFrameKey(key), newFrameKey(key)
	x, y := from.seal(frameAudio, 1<<32+5, []byte("a")), from.seal(frameAudio, 40, []byte("b"))
	if binary.BigEndian.Uint64(y[1:9]) != 1 || len(x) != 9+4+1+16 {
		t.Fatal("form")
	}
	if f := to.open(y); f == nil || string(f.data) != "b" || f.seq != 1 {
		t.Fatal("open")
	}
	if f := to.open(x); f == nil || f.ms != 5 { // late, but new
		t.Fatal("late")
	}
	if to.open(x) != nil {
		t.Fatal("twice")
	}
	z := from.seal(frameReport, 1, []byte("{}"))
	z[0] = frameVideo
	if to.open(z) != nil {
		t.Fatal("another kind")
	}
	for i := range len(y) {
		if to.open(y[:i]) != nil {
			t.Fatal("short")
		}
	}

	p := newPictures()
	idr, next := []byte{0, 0, 1, 0x65, 1}, []byte{0, 0, 1, 0x41, 1}
	add := func(n uint32, b []byte) bool { x, _ := p.add(splitPicture(n, b)[0]); return x != nil }
	if add(0, next) || !add(1, idr) || !add(2, next) || add(4, next) || !p.need || add(5, next) || !add(6, idr) || p.need || add(6, idr) {
		t.Fatal("pictures")
	}

	k := newPicker(levelVideo)
	k.update(.3, 0, 0, 1000)
	if k.level != levelChat {
		t.Fatal("down at once")
	}
	k.update(0, 0, 0, 2000)
	k.update(0, 0, 0, 11_000)
	if k.level != levelChat {
		t.Fatal("too early")
	}
	k.update(0, 0, 0, 12_000)
	if k.level != levelVoice {
		t.Fatal("up")
	}
	k.update(0, 0, 6000, 13_000)
	k.update(0, 0, 0, 14_000)
	if k.level != levelVoice {
		t.Fatal("back with the link")
	}
}
