package main

import (
	"bytes"
	"container/heap"
	"context"
	"io"
	"math/rand/v2"
	"net"
	"os"
	"strings"
	"testing"
	"time"
)

// simTime runs hours of radio traffic in a moment.
type simTime struct {
	now, n int64
	q      simQueue
}
type simEvent struct {
	at, n int64
	f     func()
}
type simQueue []simEvent

func (q simQueue) Len() int { return len(q) }
func (q simQueue) Less(i, j int) bool {
	return q[i].at < q[j].at || q[i].at == q[j].at && q[i].n < q[j].n
}
func (q simQueue) Swap(i, j int) { q[i], q[j] = q[j], q[i] }
func (q *simQueue) Push(x any)   { *q = append(*q, x.(simEvent)) }
func (q *simQueue) Pop() any {
	o := *q
	x := o[len(o)-1]
	*q = o[:len(o)-1]
	return x
}
func (s *simTime) Now() int64               { return s.now }
func (s *simTime) Later(ms int64, f func()) { s.n++; heap.Push(&s.q, simEvent{s.now + ms, s.n, f}) }
func (s *simTime) run(ms int64, until func() bool) bool {
	end := s.now + ms
	for !until() {
		if len(s.q) == 0 || s.q[0].at > end {
			s.now = end
			return until()
		}
		e := heap.Pop(&s.q).(simEvent)
		s.now = e.at
		e.f()
	}
	return true
}

// simAir is one shared channel: overlapping packets destroy each other, and loss of the rest vanish at each listener.
type simAir struct {
	t      *simTime
	loss   float64
	on     []*simPacket
	radios []*simRadio
	count  int
}
type simPacket struct {
	start, end int64
	hit        bool
}
type simRadio struct {
	a    *simAir
	link *slowLink
	off  bool
	got  [][]byte
	acks []string
	card []byte
	in   [][]byte
}

func (r *simRadio) MTU() int          { return 233 }
func (r *simRadio) AirMs(n int) int64 { return 300 + int64(n)*8 }
func (r *simRadio) Send(p []byte, done func(bool)) {
	t := r.a.t
	for _, x := range r.a.on {
		if x.end > t.now && x.start < t.now-5 {
			t.Later(300+rand.Int64N(500), func() { r.Send(p, done) })
			return
		}
	}
	x := &simPacket{start: t.now, end: t.now + r.AirMs(len(p))}
	live := []*simPacket{x}
	for _, o := range r.a.on {
		if o.end > t.now {
			o.hit, x.hit = true, true
			live = append(live, o)
		}
	}
	r.a.on = live
	r.a.count++
	t.Later(x.end-x.start, func() {
		for _, o := range r.a.radios {
			if o != r && !o.off && !x.hit && rand.Float64() >= r.a.loss {
				o.link.onPacket(p)
			}
		}
		done(true)
	})
}
func (r *simRadio) envelope(b []byte)        { r.got = append(r.got, b) }
func (r *simRadio) ack(key string, _ []byte) { r.acks = append(r.acks, key) }
func (r *simRadio) card0(b []byte)           { r.in = append(r.in, b) }
func (r *simRadio) cardFor(p []byte) []byte {
	if r.card != nil && bytes.Equal(p, r.card[:8]) {
		return r.card
	}
	return nil
}

type simHost struct{ *simRadio }

func (h simHost) card(b []byte) { h.card0(b) }

func newAir(loss float64, n int) (*simTime, *simAir) {
	t := &simTime{}
	a := &simAir{t: t, loss: loss}
	for range n {
		r := &simRadio{a: a}
		r.link = newSlowLink(t, r, simHost{r})
		a.radios = append(a.radios, r)
	}
	return t, a
}

func TestSlowLink(t *testing.T) {
	for round := range 20 {
		tm, a := newAir(0.3, 6)
		want := map[string]bool{}
		confirmed := 0
		for i := range 5 {
			m := randomBytes([]int{1350, 210}[i%2])
			want[string(m)] = true
			a.radios[i%3].link.SendEnvelope(m, func(ok bool) {
				if ok {
					confirmed++
				}
			})
		}
		all := func() bool {
			for i, r := range a.radios {
				if len(r.got) != 5-[]int{2, 2, 1, 0, 0, 0}[i] {
					return false
				}
			}
			return true
		}
		if !tm.run(slowKeep, all) { // half of the rounds need 5 minutes, one in a hundred over an hour
			t.Fatal("round", round, "not delivered")
		}
		if round == 0 {
			t.Logf("5 messages at 5 listeners with 30%% loss: %d s, %d packets", tm.now/1000, a.count)
		}
		tm.run(600_000, func() bool { return false })
		if !all() || confirmed != 5 {
			t.Fatal("repeated or not confirmed", confirmed)
		}
		for _, r := range a.radios {
			for _, m := range r.got {
				if !want[string(m)] {
					t.Fatal("damaged")
				}
			}
		}
	}

	// Nobody there: not confirmed at the end, and a radio that comes back in time still gets it.
	tm, a := newAir(0, 2)
	a.radios[1].off = true
	res := ""
	a.radios[0].link.SendEnvelope(randomBytes(1350), func(ok bool) { res = map[bool]string{true: "yes", false: "no"}[ok] })
	tm.run(120_000, func() bool { return false })
	if res != "" {
		t.Fatal(res)
	}
	a.radios[1].off = false
	if !tm.run(3600_000, func() bool { return len(a.radios[1].got) == 1 && res == "yes" }) {
		t.Fatal("late radio got nothing")
	}
	tm, a = newAir(0, 1)
	a.radios[0].link.SendEnvelope(randomBytes(300), func(ok bool) { res = map[bool]string{true: "yes", false: "no"}[ok] })
	if tm.run(24*3600_000, func() bool { return res == "no" }); res != "no" {
		t.Fatal("alone:", res)
	}

	tm, a = newAir(0.1, 3)
	card := randomBytes(1330)
	a.radios[1].card, a.radios[2].card = card, card
	a.radios[0].link.WantCard(card[:8])
	if !tm.run(600_000, func() bool { return len(a.radios[0].in) == 1 }) || !bytes.Equal(a.radios[0].in[0], card) {
		t.Fatal("card")
	}

	tm, a = newAir(0, 1)
	for range 200_000 {
		if p := randomBytes(rand.IntN(40)); len(p) > 0 {
			p[0] = byte(0xA0 + rand.IntN(7))
			a.radios[0].link.onPacket(p)
		}
	}
	tm.run(3600_000, func() bool { return false })
	if len(a.radios[0].got) != 0 {
		t.Fatal("junk accepted")
	}
}

// fakeModem is a KISS modem on the network whose "air" is the other fakeModem.
func fakeModem(t *testing.T) (a, b string) {
	conns := [2]chan net.Conn{make(chan net.Conn, 1), make(chan net.Conn, 1)}
	addr := [2]string{}
	for i := range 2 {
		l, err := net.Listen("tcp", "127.0.0.1:0")
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { l.Close() })
		addr[i] = l.Addr().String()
		go func() {
			c, err := l.Accept()
			if err == nil {
				conns[i] <- c
			}
		}()
	}
	go func() {
		x, y := <-conns[0], <-conns[1]
		go io.Copy(x, y)
		io.Copy(y, x)
	}()
	return addr[0], addr[1]
}

// TestRadioBridge: two separate networks, joined only by a slow radio. Names, a private message, its receipt
// and the public room cross over, while a voice message stays.
func TestRadioBridge(t *testing.T) {
	if testing.Short() {
		t.Skip("real radio speed")
	}
	pa, pb := fakeModem(t)
	if real := strings.Split(os.Getenv("LDC_KISS"), ","); len(real) == 2 { // two real modems
		pa, pb = real[0], real[1]
	}
	n1, n2 := startNode(t, t.TempDir(), "", testKey), startNode(t, t.TempDir(), "", "ZZZZZZZZZZZZZZZZ")
	defer n1.cancel()
	defer n2.cancel()
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	for i, n := range []*tnode{n1, n2} {
		go n.hub.radios.Run(ctx)
		if code := n.hub.radios.Add(RadioSet{Mode: "kiss", Addr: []string{pa, pb}[i], Call: "n0call"}); code != "" {
			t.Fatal(code)
		}
	}
	working := func(n *tnode) bool { v := n.hub.radios.View(); return len(v) == 1 && v[0]["state"] == radioWorking }
	eventually(t, "both radios", func() bool { return working(n1) && working(n2) })
	a, b := newPhone(t, "A"), newPhone(t, "B")
	a.login(n1, nil)
	b.login(n2, nil)

	_, raw := a.make(envRoom, nil, `{"k":"text","text":"anyone there?"}`)
	a.send(raw)
	b.wait("room", func(m map[string]any) bool { return m["t"] == "room" })
	eventually(t, "A's card at the other side", func() bool { _, ok := n2.st.Member(a.id()); return ok })
	start := time.Now()
	_, raw = b.make(envPrivate, a, "found you")
	b.send(raw)
	a.text("found you")
	t.Logf("private message by packet radio: %v", time.Since(start).Round(time.Second))
	eventually(t, "B's card", func() bool { _, ok := n1.st.Member(b.id()); return ok })
	_, big := b.make(envPrivate, a, string(bytes.Repeat([]byte("v"), 8000)))
	b.send(big)
	_, raw = b.make(envPrivate, a, "after the voice message")
	b.send(raw)
	a.text("after the voice message")
	env, _ := parseEnvelope(big)
	if n1.st.Known(env) {
		t.Fatal("a voice message took the slow radio")
	}
	if code := n1.hub.radios.Add(RadioSet{Mode: "kiss", Addr: pa, Call: "x"}); code != "bad_call" {
		t.Fatal(code)
	}
	if err := n1.hub.radios.Remove(pa); err != nil || len(n1.hub.radios.View()) != 0 {
		t.Fatal("not removed")
	}
}

// TestMeshtastic runs two servers over the official Meshtastic library in place of the firmware:
// start "python fake_meshtastic.py 44031 44032", then set LDC_MESHTASTIC=127.0.0.1:44031,127.0.0.1:44032.
func TestMeshtastic(t *testing.T) {
	ports := strings.Split(os.Getenv("LDC_MESHTASTIC"), ",")
	if len(ports) != 2 {
		t.Skip("needs the Meshtastic stand-in")
	}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	n := []*tnode{startNode(t, t.TempDir(), "", testKey), startNode(t, t.TempDir(), "", "ZZZZZZZZZZZZZZZZ")}
	for i, x := range n {
		defer x.cancel()
		go x.hub.radios.Run(ctx)
		if strings.HasPrefix(ports[i], "/") { // a virtual serial port, which the list of real ones does not have
			x.st.UpdateSettings(func(s *Settings) { s.Radios = []RadioSet{{Mode: "lora", Addr: ports[i]}} })
			x.hub.radios.Notify()
		} else if code := x.hub.radios.Add(RadioSet{Mode: "lora", Addr: ports[i]}); code != "" {
			t.Fatal(code)
		}
	}
	a, b := newPhone(t, "A"), newPhone(t, "B")
	a.login(n[0], nil)
	b.login(n[1], nil)
	eventually(t, "radios", func() bool {
		return n[0].hub.radios.View()[0]["state"] == radioWorking && n[1].hub.radios.View()[0]["state"] == radioWorking
	})
	_, raw := a.make(envRoom, nil, `{"k":"text","text":"anyone there?"}`)
	a.send(raw)
	b.wait("room", func(m map[string]any) bool { return m["t"] == "room" })
	eventually(t, "card", func() bool { _, ok := n[1].st.Member(a.id()); return ok })
	_, raw = b.make(envPrivate, a, "found you")
	b.send(raw)
	a.text("found you")
}
