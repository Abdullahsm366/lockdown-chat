package main

import (
	"context"
	"encoding/base64"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"log"
	"math/rand/v2"
	"net"
	"runtime"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"

	"go.bug.st/serial"
)

// RadioSet is one slow radio that the owner attached to this computer.
type RadioSet struct {
	Mode string `json:"mode"` // lora | kiss
	Addr string `json:"addr"` // a serial port, or host:port on the local network
	Call string `json:"call"` // the owner's call sign, which packet radio puts in every packet
}

const (
	maxRadios   = 4
	slowBytes   = 4096 // the largest envelope for a slow radio: text yes, voice messages no
	slowRoom    = 1024
	slowPatient = 10 * 60_000 // how long a message waits here for someone who was never heard by radio
)

// Radios joins the slow radios to the server. Everything that arrives by one of them is stored like
// anything else, and so goes on to Wi-Fi, cable, Bluetooth and the other radios.
type Radios struct {
	hub  *Hub
	wake chan struct{}

	mu   sync.Mutex
	runs map[string]*radioRun // by address
}

func newRadios(h *Hub) *Radios {
	return &Radios{hub: h, wake: make(chan struct{}, 1), runs: map[string]*radioRun{}}
}

type radioRun struct {
	RadioSet
	set    *Radios
	cancel context.CancelFunc
	done   chan struct{}

	mu    sync.Mutex
	state string
	link  *slowLink // while connected
	time  *realTime

	// Used only by the radio's own timeline.
	told  map[string]offered // by message key
	heard map[string]bool    // people whose messages or cards came by this radio
	room  uint64
	own   bucket // air time, in milliseconds
	all   bucket
	need  *needAir
}

type offered struct {
	until int64 // not again before this
	tries int
}

const (
	slowTries  = 3
	slowForget = 8 * 86400_000
)

func (r *Radios) Notify() { signal1(r.wake) }

// Ports lists the serial ports a radio may be on, USB ones first.
func radioPorts() []string {
	l, err := serial.GetPortsList()
	if err != nil {
		log.Print("ports: ", err)
		problem("error", "radio.ports", err)
	}
	out := []string{}
	for _, p := range l {
		if runtime.GOOS != "darwin" || strings.HasPrefix(p, "/dev/cu.") && !strings.Contains(p, "Bluetooth") && !strings.Contains(p, "debug") {
			out = append(out, p)
		}
	}
	usb := func(p string) bool {
		return strings.Contains(p, "USB") || strings.Contains(p, "ACM") || strings.Contains(p, "usb")
	}
	slices.SortStableFunc(out, func(a, b string) int {
		switch {
		case usb(a) == usb(b):
			return 0
		case usb(a):
			return -1
		}
		return 1
	})
	return out
}

// Add starts a radio and remembers it. The answer is an error code for the control page.
func (r *Radios) Add(x RadioSet) string {
	x.Addr, x.Call = strings.TrimSpace(x.Addr), strings.ToUpper(strings.TrimSpace(x.Call))
	if x.Mode != "lora" && x.Mode != "kiss" {
		return "bad_radio"
	}
	if x.Mode == "kiss" && !callSign.MatchString(x.Call) {
		return "bad_call"
	}
	if !slices.Contains(radioPorts(), x.Addr) {
		if x.Mode == "lora" && net.ParseIP(x.Addr) != nil {
			x.Addr = net.JoinHostPort(x.Addr, "4403")
		}
		host, port, err := net.SplitHostPort(x.Addr)
		n, perr := strconv.Atoi(port)
		if err != nil || perr != nil || n < 1 || n > 65535 || host != "localhost" && net.ParseIP(host) == nil {
			return "bad_radio_addr"
		}
	}
	code := ""
	err := r.hub.st.UpdateSettings(func(s *Settings) {
		s.Radios = slices.DeleteFunc(slices.Clone(s.Radios), func(o RadioSet) bool { return o.Addr == x.Addr })
		if len(s.Radios) >= maxRadios {
			code = "too_many"
			return
		}
		s.Radios = append(s.Radios, x)
	})
	if err != nil {
		return "storage"
	}
	r.Notify()
	return code
}

func (r *Radios) Remove(addr string) error {
	defer r.Notify()
	return r.hub.st.UpdateSettings(func(s *Settings) {
		s.Radios = slices.DeleteFunc(slices.Clone(s.Radios), func(o RadioSet) bool { return o.Addr == addr })
	})
}

func (r *Radios) View() []obj {
	out := []obj{}
	for _, s := range r.hub.st.Settings().Radios {
		o := obj{"mode": s.Mode, "addr": s.Addr, "call": s.Call, "state": radioConnecting, "sent": 0, "heard": 0, "last": -1}
		r.mu.Lock()
		x := r.runs[s.Addr]
		r.mu.Unlock()
		if x != nil {
			x.mu.Lock()
			o["state"] = x.state
			l, t := x.link, x.time
			x.mu.Unlock()
			if l != nil {
				t.Do(func() {
					o["sent"], o["heard"] = l.Sent, l.Heard
					if l.LastHeard >= 0 {
						o["last"] = (t.Now() - l.LastHeard) / 1000
					}
				})
			}
		}
		out = append(out, o)
	}
	return out
}

// Run keeps the radios that the owner chose working at the same time, each on its own.
func (r *Radios) Run(ctx context.Context) {
	tick := time.NewTicker(15 * time.Second)
	defer tick.Stop()
	for {
		want := map[string]RadioSet{}
		if ctx.Err() == nil {
			for _, s := range r.hub.st.Settings().Radios {
				want[s.Addr] = s
			}
		}
		r.mu.Lock()
		var over []*radioRun
		for k, x := range r.runs {
			if want[k] != x.RadioSet {
				x.cancel()
				over = append(over, x)
				delete(r.runs, k)
			}
		}
		r.mu.Unlock()
		for _, x := range over {
			<-x.done
		}
		if ctx.Err() != nil {
			return
		}
		r.mu.Lock()
		for k, s := range want {
			if x := r.runs[k]; x == nil {
				rctx, cancel := context.WithCancel(ctx)
				x = &radioRun{RadioSet: s, set: r, cancel: cancel, done: make(chan struct{}), state: radioConnecting, told: map[string]offered{}, heard: map[string]bool{},
					room: r.hub.st.RoomTail(0), own: newBucket(180_000, 80), all: newBucket(30_000, 20), need: newNeedAir()}
				r.runs[k] = x
				go x.run(rctx)
			} else {
				x.offerNews()
			}
		}
		r.mu.Unlock()
		select {
		case <-ctx.Done():
		case <-r.wake:
		case <-tick.C:
		}
	}
}

func (x *radioRun) set1(state string) { x.mu.Lock(); x.state = state; x.mu.Unlock() }

func (x *radioRun) open() (io.ReadWriteCloser, error) {
	if _, _, err := net.SplitHostPort(x.Addr); err == nil {
		c, err := net.DialTimeout("tcp", x.Addr, 10*time.Second)
		if err != nil {
			return nil, err
		}
		return c, nil
	}
	baud := 115200
	if x.Mode == "kiss" {
		baud = 9600
	}
	return serial.Open(x.Addr, &serial.Mode{BaudRate: baud})
}

func (x *radioRun) run(ctx context.Context) {
	defer close(x.done)
	last := ""
	for ctx.Err() == nil {
		err := x.serve(ctx)
		x.set1("no_radio")
		if ctx.Err() == nil && err != nil && err.Error() != last {
			last = err.Error()
			log.Print("radio ", x.Addr, ": ", err)
		}
		select {
		case <-ctx.Done():
		case <-time.After(10 * time.Second):
		}
	}
}

func (x *radioRun) serve(ctx context.Context) error {
	x.set1(radioConnecting)
	c, err := x.open()
	if err != nil {
		return err
	}
	var once sync.Once
	shut := func() { once.Do(func() { c.Close() }) }
	defer shut()
	defer context.AfterFunc(ctx, shut)()

	t := &realTime{start: time.Now()}
	defer t.Close()
	out := make(chan []byte, 64)
	stop := make(chan struct{})
	defer close(stop)
	go func() {
		for {
			select {
			case <-stop:
				return
			case b := <-out:
				if _, err := c.Write(b); err != nil {
					shut()
					return
				}
			}
		}
	}()
	write := func(b []byte) {
		select {
		case out <- b:
		default: // the radio has stopped reading
			shut()
		}
	}
	var l *slowLink
	onPacket := func(p []byte) { l.onPacket(p) }
	var input func([]byte)
	t.Do(func() {
		if x.Mode == "lora" {
			m := newMeshtastic(t, write, onPacket, x.set1)
			l, input = newSlowLink(t, m, x), m.Input
			m.Start()
		} else {
			k := newKissRadio(t, x.Call, write, onPacket)
			l, input = newSlowLink(t, k, x), k.Input
			x.set1(radioWorking) // a modem does not say anything until it hears something
		}
	})
	x.mu.Lock()
	x.link, x.time = l, t
	x.mu.Unlock()
	defer func() {
		t.Do(func() { // what was still waiting may be offered again
			for _, o := range l.out {
				o.tell(false)
			}
		})
		x.mu.Lock()
		x.link, x.time = nil, nil
		x.mu.Unlock()
	}()
	x.set.Notify()
	b := make([]byte, 4096)
	for {
		n, err := c.Read(b)
		if err != nil {
			return err
		}
		if n == 0 {
			return errors.New("the radio was unplugged")
		}
		t.Do(func() { input(b[:n]) })
	}
}

// ---- from the radio to everyone else ----

func (x *radioRun) envelope(raw []byte) {
	env, err := parseEnvelope(raw)
	if err != nil {
		return
	}
	h := x.set.hub
	from, to, id := hex.EncodeToString(env.From[:]), hex.EncodeToString(env.To[:]), hex.EncodeToString(env.ID[:])
	if from == h.st.id || h.st.Blocked(from) {
		return
	}
	x.told[to+"|"+from+"|"+id] = offered{until: now() + slowForget} // everyone in range had the same chance to hear it
	x.note(from)
	if _, ok := h.st.Member(from); !ok {
		x.link1().WantCard(env.From[:8])
	}
	fx, code := h.accept(raw, env, "radio:"+x.Addr, func() bool { return h.take(h.news, "radio:"+x.Addr, 120, 1) })
	if code == "" {
		h.Notify(fx)
	}
}

func (x *radioRun) link1() *slowLink { x.mu.Lock(); defer x.mu.Unlock(); return x.link }

func (x *radioRun) note(id string) {
	if len(x.heard) > maxMembers {
		clear(x.heard)
	}
	x.heard[id] = true
}

func (x *radioRun) ack(key string, sig []byte) {
	x.set.hub.signedAck(key, base64.StdEncoding.EncodeToString(sig))
}

func (x *radioRun) card(b []byte) {
	c, ok := cardFromBytes(b)
	if !ok {
		return
	}
	pub := c.check()
	if pub == nil {
		return
	}
	x.note(hex.EncodeToString(pub))
	x.set.hub.bridge.learn(c, "radio:"+x.Addr)
}

func (x *radioRun) cardFor(prefix []byte) []byte {
	m, ok := x.set.hub.st.MemberBy(hex.EncodeToString(prefix))
	if !ok || m.Hidden {
		return nil
	}
	return cardToBytes(m.Card)
}

// The binary card: signKey(32) || boxKey(1216) || ts(8) || signature(64) || name.
func cardToBytes(c Card) []byte {
	k, b, s := decodeKey(c.SignKey, 32), decodeKey(c.BoxKey, 1216), decodeKey(c.Sig, 64)
	if k == nil || b == nil || s == nil {
		return nil
	}
	out := binary.BigEndian.AppendUint64(append(append([]byte(nil), k...), b...), uint64(c.TS))
	return append(append(out, s...), c.Name...)
}

func cardFromBytes(b []byte) (Card, bool) {
	if len(b) < 1321 || len(b) > 1600 {
		return Card{}, false
	}
	e := base64.StdEncoding.EncodeToString
	return Card{SignKey: e(b[:32]), BoxKey: e(b[32:1248]), TS: int64(binary.BigEndian.Uint64(b[1248:])), Sig: e(b[1256:1320]), Name: string(b[1320:])}, true
}

// ---- from everyone else to the radio ----

// offerNews sends what is worth the air: text for people who are not on this network now, and short public
// messages. One private message takes about 15 seconds of air on LoRa, so nothing larger ever goes out,
// and the public room gets a small share of the time.
func (x *radioRun) offerNews() {
	x.mu.Lock()
	l, t, ok := x.link, x.time, x.state == radioWorking
	x.mu.Unlock()
	if !ok || l == nil {
		return
	}
	st := x.set.hub.st
	here, crowd := x.set.hub.Online(), false
	if x.set.hub.mesh != nil {
		servers, on, _ := x.set.hub.mesh.Area()
		crowd = len(servers) > 0
		for id := range on {
			here[id] = true
		}
	}
	t.Do(func() {
		n := now()
		for k, o := range x.told {
			if o.until < n-slowForget {
				delete(x.told, k)
			}
		}
		// Another computer of this neighbourhood may have a radio too. Whoever waits longer hears the
		// first one, and then has nothing left to send.
		send := func(raw []byte, done func(bool)) {
			wait := int64(0)
			if crowd {
				wait = rand.Int64N(3*l.Cost(len(raw)) + 1)
			}
			t.Later(wait, func() { l.SendEnvelope(raw, done) })
		}
		for _, q := range x.need.pick(st.Requests(), &x.own, func(q *request) float64 { return float64(l.Cost(len(q.D) * 3 / 4)) },
			func(q *request) bool { return x.told[envKeyRoom(q)].until > n }, func(q *request) bool { return st.Newcomer(q.From) }) {
			raw, err := base64.StdEncoding.DecodeString(q.D)
			if err != nil {
				continue
			}
			x.told[envKeyRoom(q)] = offered{until: n + slowForget}
			l.First(raw)
			send(raw, func(ok bool) { x.need.heard(q, ok) })
		}
		for _, w := range st.Carry(slowBytes, func(key string, at int64) bool {
			to, _, _ := strings.Cut(key, "|")
			return x.told[key].until < n && !here[to] && (x.heard[to] || n-at > slowPatient)
		}) {
			if !x.own.takeN(float64(l.Cost(len(w.raw)))) {
				break
			}
			tries := x.told[w.key].tries + 1
			x.told[w.key] = offered{n + slowForget, tries}
			send(w.raw, func(ok bool) {
				if !ok && tries < slowTries { // nobody heard it
					x.told[w.key] = offered{now() + halfHour, tries}
				}
			})
		}
		items, last := st.pending("", x.room, 100, true) // hidden here, but not from the neighbours
		x.room = last
		var texts, needs [][2][]byte
		for _, it := range items {
			raw, err := base64.StdEncoding.DecodeString(it.Env)
			if err != nil || len(raw) > slowRoom {
				continue
			}
			env, err := parseEnvelope(raw)
			if err != nil {
				continue
			}
			var body struct{ K string }
			key := hex.EncodeToString(env.To[:]) + "|" + hex.EncodeToString(env.From[:]) + "|" + hex.EncodeToString(env.ID[:])
			if json.Unmarshal(env.Body, &body) != nil || body.K != "text" || x.told[key].until > n {
				continue
			}
			if q, ok := needOf("", env); !ok {
				texts = append(texts, [2][]byte{[]byte(key), raw})
			} else if !q.urgent() {
				needs = append(needs, [2][]byte{[]byte(key), raw})
			}
		}
		for _, m := range append(needs, texts...) {
			if x.all.takeN(float64(l.Cost(len(m[1])))) {
				x.told[string(m[0])] = offered{until: n + slowForget}
				send(m[1], nil)
			}
		}
	})
}
