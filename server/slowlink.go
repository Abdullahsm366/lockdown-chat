package main

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"math/rand/v2"
	"slices"
	"sync"
	"time"
)

// Radios that are too slow for a handshake, such as LoRa and packet radio, carry signed envelopes to everyone
// in range. The packets are those of LINKS.md, section 2, so phones and computers understand each other.
//
//	item    kind(1) || body            1 envelope: hops(1) || envelope   2 acknowledgement   3 card
//	packet  type(1) || tag(4) || ...   tag = first 4 bytes of SHA-256(item)
//	  A1 part  index(1) || count(1) || bytes      A4 ask   count(1)
//	  A2 need  count(1) || bit map                A5 card wanted  8 bytes of the owner's key; the tag is empty
//	  A3 got                                      A6 list  up to 40 times tag(4) || count(1); the tag is empty
//
// A device that missed every part does not know that there was anything, so the sender repeats its list, less and
// less often. Answers wait a random moment, and are left out if another device gave them.
const (
	itemEnvelope = 1
	itemAck      = 2
	itemCard     = 3

	slowPart = 0xA1
	slowNeed = 0xA2
	slowGot  = 0xA3
	slowAsk  = 0xA4
	slowWant = 0xA5
	slowList = 0xA6

	slowHead     = 7
	slowMaxParts = 64
	slowMaxOut   = 200
	slowMaxIn    = 64
	slowMaxTries = 8
	slowMaxAsks  = 6
	slowKeep     = 12 * 3600_000
	halfHour     = 30 * 60_000
)

// timeline runs everything of one radio in turn, so none of it needs locks. Tests replace it with virtual time.
type timeline interface {
	Now() int64 // milliseconds
	Later(ms int64, f func())
}

type realTime struct {
	mu     sync.Mutex
	closed bool
	start  time.Time
}

func (t *realTime) Now() int64 { return time.Since(t.start).Milliseconds() }
func (t *realTime) Do(f func()) {
	t.mu.Lock()
	defer t.mu.Unlock()
	if !t.closed {
		f()
	}
}
func (t *realTime) Later(ms int64, f func()) {
	time.AfterFunc(time.Duration(ms)*time.Millisecond, func() { t.Do(f) })
}
func (t *realTime) Close() { t.mu.Lock(); t.closed = true; t.mu.Unlock() }

// packetRadio is a shared, lossy medium: a packet may reach nobody, one device or many.
type packetRadio interface {
	MTU() int
	AirMs(n int) int64                 // time on the air of a packet of n bytes
	Send(p []byte, done func(ok bool)) // done when the radio is ready for the next one
}

type slowHost interface {
	envelope(raw []byte)
	ack(key string, sig []byte)
	card(b []byte)
	cardFor(prefix []byte) []byte // a card in binary form by the first 8 bytes of its key, or nil
}

type slowOut struct {
	parts   [][]byte
	tag     string
	n       int64 // order of arrival
	pending []int
	tries   int
	timer   int
	until   int64
	got     bool
	probe   bool
	first   bool
	done    func(bool)
}

func (o *slowOut) tell(ok bool) {
	if f := o.done; f != nil {
		o.done = nil
		f(ok)
	}
}

type slowIn struct {
	tag   string
	parts [][]byte
	left  int
	last  int64
	asks  int
	timer int
}

type slowLink struct {
	t      timeline
	r      packetRadio
	h      slowHost
	out    map[string]*slowOut
	in     map[string]*slowIn
	known  map[string]int64 // items heard whole here, until when to remember them
	hush   map[string]bool  // answers that another device already gave
	want   map[string]int64
	gave   map[string]int64
	urgent map[string]bool // items that go before all others
	ctl    [][]byte
	busy   bool
	n      int64

	listTimer int
	listWait  int64

	Sent, Heard int
	LastHeard   int64
}

func newSlowLink(t timeline, r packetRadio, h slowHost) *slowLink {
	return &slowLink{t: t, r: r, h: h, out: map[string]*slowOut{}, in: map[string]*slowIn{}, known: map[string]int64{},
		hush: map[string]bool{}, want: map[string]int64{}, gave: map[string]int64{}, urgent: map[string]bool{}, LastHeard: -1}
}

func slowTag(item []byte) string { h := sha256.Sum256(item); return string(h[:4]) }

func (l *slowLink) window() int64 { return l.r.AirMs(12)*4 + 50 }

// Cost is how long an envelope of n bytes keeps the air busy if nothing is lost.
func (l *slowLink) Cost(n int) int64 {
	step := l.r.MTU() - slowHead
	return int64((n+2+step-1)/step) * l.r.AirMs(l.r.MTU())
}

// SendEnvelope calls done(true) once any device confirms the whole envelope.
func (l *slowLink) SendEnvelope(raw []byte, done func(bool)) {
	l.offer(append([]byte{itemEnvelope, linkHops}, raw...), done)
}

// First makes an envelope go before everything else that waits.
func (l *slowLink) First(raw []byte) {
	if len(l.urgent) > 1000 {
		clear(l.urgent)
	}
	l.urgent[slowTag(append([]byte{itemEnvelope, linkHops}, raw...))] = true
}

func (l *slowLink) WantCard(prefix []byte) {
	k := string(prefix)
	if len(prefix) != 8 || l.want[k] > l.t.Now() {
		return
	}
	if len(l.want) > 1000 {
		clear(l.want)
	}
	l.want[k] = l.t.Now() + 10*60_000
	l.ctl = append(l.ctl, append([]byte{slowWant, 0, 0, 0, 0}, prefix...))
	l.pump()
}

func (l *slowLink) offer(item []byte, done func(bool)) {
	if done == nil {
		done = func(bool) {}
	}
	step := l.r.MTU() - slowHead
	count := (len(item) + step - 1) / step
	if len(l.out) >= slowMaxOut {
		var old *slowOut
		for _, o := range l.out {
			if o.got && len(o.pending) == 0 && (old == nil || o.n < old.n) {
				old = o
			}
		}
		if old != nil {
			delete(l.out, old.tag)
		}
	}
	tag := slowTag(item)
	if count > slowMaxParts || len(l.out) >= slowMaxOut || l.out[tag] != nil {
		done(false)
		return
	}
	if l.known[tag] > l.t.Now() { // someone sent it here, so everyone in range had the same chance to hear it
		done(true)
		return
	}
	l.n++
	o := &slowOut{tag: tag, first: l.urgent[tag], n: l.n, until: l.t.Now() + slowKeep, done: done}
	for i := 0; i < count; i++ {
		p := append(append([]byte{slowPart}, tag...), byte(i), byte(count))
		o.parts = append(o.parts, append(p, item[i*step:min(len(item), (i+1)*step)]...))
		o.pending = append(o.pending, i)
	}
	l.out[tag] = o
	l.pump()
}

// ---- sending, one packet at a time ----

func (l *slowLink) pump() {
	if l.busy {
		return
	}
	p := l.next()
	if p == nil {
		return
	}
	l.busy = true
	l.r.Send(p, func(ok bool) {
		wait := int64(2000)
		if ok {
			l.Sent++
			wait = l.r.AirMs(8)/2 + rand.Int64N(l.r.AirMs(8)+1) // leave gaps, so that others get a turn
		}
		l.t.Later(wait, func() { l.busy = false; l.pump() })
	})
}

func (l *slowLink) next() []byte {
	if len(l.ctl) > 0 {
		p := l.ctl[0]
		l.ctl = l.ctl[1:]
		return p
	}
	// Urgent requests, then the shortest first: one line of text must not wait behind a long item.
	var o *slowOut
	for _, x := range l.out {
		if (len(x.pending) > 0 || x.probe) && (o == nil || x.first && !o.first || x.first == o.first && (len(x.pending) < len(o.pending) || len(x.pending) == len(o.pending) && x.n < o.n)) {
			o = x
		}
	}
	if o == nil {
		return nil
	}
	if o.probe {
		o.probe = false
		l.await(o)
		return append(append([]byte{slowAsk}, o.tag...), byte(len(o.parts)))
	}
	i := o.pending[0]
	o.pending = o.pending[1:]
	if len(o.pending) == 0 {
		l.await(o)
	}
	return o.parts[i]
}

func jitter(ms int64) int64 { return ms + rand.Int64N(ms/4+1) }

func (l *slowLink) await(o *slowOut) {
	o.timer++
	t := o.timer
	wait := min((l.r.AirMs(l.r.MTU())*2+l.window()*2+2000)<<min(o.tries, 8), halfHour)
	l.t.Later(jitter(wait), func() {
		if o.timer != t || l.out[o.tag] != o || len(o.pending) > 0 || o.got {
			return
		}
		if o.tries++; o.tries >= slowMaxTries || l.t.Now() > o.until {
			delete(l.out, o.tag)
			o.tell(false)
		} else {
			o.probe = true
			l.pump()
		}
	})
}

// listSoon restarts the list with a short wait. After that each wait is twice as long.
func (l *slowLink) listSoon() { l.listWait = l.r.AirMs(l.r.MTU())*4 + 20_000; l.list() }

func (l *slowLink) list() {
	l.listTimer++
	t := l.listTimer
	l.t.Later(jitter(l.listWait), func() {
		if t != l.listTimer {
			return
		}
		var ready []*slowOut
		any := false
		for k, o := range l.out {
			if !o.got {
				continue
			}
			if len(o.pending) == 0 && o.until < l.t.Now() {
				delete(l.out, k)
				continue
			}
			any = true
			if len(o.pending) == 0 {
				ready = append(ready, o)
			}
		}
		if len(ready) > 0 {
			slices.SortFunc(ready, func(a, b *slowOut) int { return int(a.n - b.n) })
			ready = ready[max(0, len(ready)-min(40, (l.r.MTU()-5)/5)):]
			p := []byte{slowList, 0, 0, 0, 0}
			for _, o := range ready {
				p = append(append(p, o.tag...), byte(len(o.parts)))
			}
			l.ctl = append(l.ctl, p)
			l.pump()
			l.listWait = min(l.listWait*2, halfHour)
		}
		if any {
			l.list()
		}
	})
}

// ---- receiving ----

func (l *slowLink) onPacket(p []byte) {
	if len(p) < 5 || p[0] < slowPart || p[0] > slowList {
		return
	}
	l.Heard++
	l.LastHeard = l.t.Now()
	tag := string(p[1:5])
	switch p[0] {
	case slowPart:
		if len(p) > slowHead {
			l.part(tag, int(p[5]), int(p[6]), bytes.Clone(p[slowHead:]))
		}
	case slowAsk:
		if len(p) == 6 {
			l.asked(tag, int(p[5]))
		}
	case slowGot:
		l.silence("got" + tag)
		if o := l.out[tag]; o != nil {
			if !o.got {
				o.got = true
				l.listSoon()
			}
			o.tell(true)
		}
	case slowNeed:
		if len(p) < 7 {
			return
		}
		o := l.out[tag]
		if o == nil {
			l.silence("need" + tag)
			return
		}
		if int(p[5]) != len(o.parts) || l.t.Now() > o.until {
			return
		}
		for i := range o.parts {
			if 6+i/8 < len(p) && p[6+i/8]>>(i%8)&1 == 1 && !slices.Contains(o.pending, i) {
				o.pending = append(o.pending, i)
			}
		}
		o.tries = 0
		o.timer++
		if len(o.pending) == 0 {
			l.await(o)
		}
		l.pump()
	case slowList:
		fresh := 0
		for q := p[5:]; len(q) >= 5 && fresh < 4; q = q[5:] {
			t := string(q[:4])
			if l.out[t] == nil && l.in[t] == nil && l.known[t] <= l.t.Now() {
				fresh++
				l.asked(t, int(q[4]))
			}
		}
	case slowWant:
		if len(p) != 13 {
			return
		}
		id := bytes.Clone(p[5:])
		if l.gave[string(id)] > l.t.Now() {
			return
		}
		card := l.h.cardFor(id)
		if card == nil {
			return
		}
		if len(l.gave) > 1000 {
			clear(l.gave)
		}
		l.gave[string(id)] = l.t.Now() + 5*60_000
		// Whoever is first silences the rest.
		l.t.Later(rand.Int64N(l.window()*2), func() { l.offer(append([]byte{itemCard}, card...), nil) })
	}
}

// box finds or makes the place where an item's parts are collected.
func (l *slowLink) box(tag string, count int, evict bool) *slowIn {
	b := l.in[tag]
	if b == nil {
		if len(l.in) >= slowMaxIn {
			if !evict {
				return nil
			}
			var old *slowIn
			for _, x := range l.in {
				if old == nil || x.last < old.last {
					old = x
				}
			}
			delete(l.in, old.tag)
		}
		b = &slowIn{tag: tag, parts: make([][]byte, count), left: count}
		l.in[tag] = b
	}
	if len(b.parts) != count {
		return nil
	}
	b.last = l.t.Now()
	return b
}

func (l *slowLink) part(tag string, i, count int, data []byte) {
	if count == 0 || count > slowMaxParts || i >= count || l.out[tag] != nil {
		return
	}
	if l.known[tag] > l.t.Now() {
		if i == count-1 {
			l.answerGot(tag)
		}
		return
	}
	b := l.box(tag, count, true)
	if b == nil {
		return
	}
	if b.parts[i] == nil {
		b.left--
	}
	b.parts[i] = data
	if b.left > 0 { // ask when the sender has gone quiet with parts missing
		l.nag(b, l.r.AirMs(l.r.MTU())*2*int64(count-i)+l.window())
		return
	}
	delete(l.in, tag)
	item := bytes.Join(b.parts, nil)
	if slowTag(item) != tag {
		return
	}
	if len(l.known) > 5000 {
		for k, t := range l.known {
			if t < l.t.Now()+12*3600_000 || len(l.known) > 4000 {
				delete(l.known, k)
			}
		}
	}
	l.known[tag] = l.t.Now() + 24*3600_000
	l.answerGot(tag)
	switch {
	case item[0] == itemEnvelope && len(item) > 2:
		l.h.envelope(item[2:])
	case item[0] == itemAck && len(item) == 145:
		l.h.ack(hex.EncodeToString(item[1:33])+"|"+hex.EncodeToString(item[33:65])+"|"+hex.EncodeToString(item[65:81]), item[81:])
	case item[0] == itemCard:
		l.h.card(item[1:])
	}
}

func (l *slowLink) nag(b *slowIn, wait int64) {
	b.timer++
	t := b.timer
	l.t.Later(wait, func() {
		if b.timer != t || l.in[b.tag] != b {
			return
		}
		if b.asks++; b.asks > slowMaxAsks {
			delete(l.in, b.tag)
			return
		}
		l.answerNeed(b)
		l.nag(b, min(wait*2, 10*60_000))
	})
}

func (l *slowLink) asked(tag string, count int) {
	if count == 0 || count > slowMaxParts || l.out[tag] != nil {
		return
	}
	if l.known[tag] > l.t.Now() {
		l.answerGot(tag)
		return
	}
	if b := l.box(tag, count, false); b != nil {
		l.answerNeed(b)
		l.nag(b, l.r.AirMs(l.r.MTU())*2*int64(count)+l.window())
	}
}

func (l *slowLink) answerNeed(b *slowIn) {
	l.answer("need"+b.tag, func() []byte {
		if l.in[b.tag] != b {
			return nil
		}
		m := make([]byte, (len(b.parts)+7)/8)
		for i, p := range b.parts {
			if p == nil {
				m[i/8] |= 1 << (i % 8)
			}
		}
		return append(append(append([]byte{slowNeed}, b.tag...), byte(len(b.parts))), m...)
	})
}

func (l *slowLink) answerGot(tag string) {
	l.answer("got"+tag, func() []byte { return append([]byte{slowGot}, tag...) })
}

func (l *slowLink) answer(name string, packet func() []byte) {
	delete(l.hush, name)
	l.t.Later(rand.Int64N(l.window()), func() {
		if l.hush[name] {
			delete(l.hush, name)
			return
		}
		if p := packet(); p != nil {
			l.ctl = append(l.ctl, p)
			l.pump()
		}
	})
}

func (l *slowLink) silence(name string) {
	if len(l.hush) > 1000 {
		clear(l.hush)
	}
	l.hush[name] = true
}
