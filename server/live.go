package main

import (
	"crypto/ed25519"
	"encoding/hex"
	"fmt"
	"maps"
	"net"
	"slices"
	"time"
)

// Live frames carry calls. They are never stored: a frame that cannot move at once is dropped,
// so a call degrades instead of delaying chat.
const (
	maxLive      = 16 << 10
	liveSignal   = 0
	liveAudio    = 1
	liveVideo    = 2
	liveBytesSec = 320 << 10 // per phone, about 2.6 Mbit/s
	beatEvery    = 20 * time.Second
	nodeTimeout  = 70 * time.Second
	sockBuffer   = 128 << 10
)

var liveMaxAge = [3]time.Duration{5 * time.Second, 400 * time.Millisecond, 400 * time.Millisecond}

type liveItem struct {
	msg any
	at  time.Time
	p   int
}

// liveQueue keeps the newest frames of each priority.
type liveQueue [3]chan liveItem

func newLiveQueue() liveQueue {
	return liveQueue{make(chan liveItem, 32), make(chan liveItem, 32), make(chan liveItem, 64)}
}

func (q liveQueue) put(p int, msg any) {
	it := liveItem{msg, time.Now(), p}
	for range 3 {
		select {
		case q[p] <- it:
			return
		default:
			select {
			case <-q[p]: // drop the oldest
			default:
			}
		}
	}
}

func (it liveItem) stale() bool { return time.Since(it.at) > liveMaxAge[it.p] }

// smallBuffer stops the system from hiding seconds of old audio in a slow socket.
type smallBuffer struct{ net.Listener }

func (l smallBuffer) Accept() (net.Conn, error) {
	c, err := l.Listener.Accept()
	if t, ok := c.(*net.TCPConn); ok {
		t.SetWriteBuffer(sockBuffer)
	}
	return c, err
}

// node is what this server knows about another running server.
type node struct {
	n    int64 // counter of the last beat
	v    int64 // version of the people list
	name string
	fp   string // certificate, signed by that server
	sig  string
	ids  map[string]bool
	via  string // neighbour on the fastest way there
	hops int
	at   time.Time
}

type hop struct {
	Name string `json:"name"`
	MS   int64  `json:"ms"` // round trip of the link that leads here; -1 when not measured yet
}

// beatLoop tells the neighbourhood that this server is running, and who is connected to it.
func (m *Mesh) beatLoop(done <-chan struct{}) {
	full := time.NewTicker(beatEvery)
	defer full.Stop()
	for {
		select {
		case <-done:
			return
		case <-m.people:
			time.Sleep(time.Second) // gather a burst of arrivals
			m.beat(true)
		case <-full.C:
			m.beat(false)
			m.expireNodes()
		}
	}
}

func (m *Mesh) beat(withPeople bool) {
	ids := slices.Collect(maps.Keys(m.hub.Visible()))
	name := m.st.Settings().Name
	m.mu.Lock()
	defer m.mu.Unlock()
	m.beatN = max(m.beatN+1, now()) // grows across restarts
	if withPeople {
		m.beatV = m.beatN
	}
	msg := peerMsg{T: "beat", O: m.st.id, Name: name, FP: m.fp, Sig: m.fpSig, N: m.beatN, V: m.beatV, Hops: 1}
	if withPeople {
		msg.IDs, msg.Full = ids, true
	}
	for _, p := range m.peers {
		p.push(msg)
	}
}

// greet sends a new neighbour everything known about who is running.
func (m *Mesh) greet(p *peer) {
	ids := slices.Collect(maps.Keys(m.hub.Visible()))
	name := m.st.Settings().Name
	m.mu.Lock()
	defer m.mu.Unlock()
	m.beatN = max(m.beatN+1, now())
	m.beatV = m.beatN
	p.push(peerMsg{T: "beat", O: m.st.id, Name: name, FP: m.fp, Sig: m.fpSig, N: m.beatN, V: m.beatV, Hops: 1, IDs: ids, Full: true})
	for o, d := range m.nodes {
		if d.via != p.id && o != p.id {
			p.push(peerMsg{T: "beat", O: o, Name: d.name, FP: d.fp, Sig: d.sig, N: d.n, V: d.v, Hops: d.hops + 1, IDs: slices.Collect(maps.Keys(d.ids)), Full: true})
		}
	}
}

func fpPayload(fp string) []byte { return []byte("LDC1-fp\n" + fp) }

// fpSigned checks that the server itself vouches for its certificate, so a phone that trusts one
// server can recognise the others when it moves to them.
func fpSigned(id, fp, sig string) bool {
	pub, err := hex.DecodeString(id)
	return err == nil && len(pub) == ed25519.PublicKeySize && len(fp) == 64 && ed25519.Verify(pub, fpPayload(fp), decodeKey(sig, 64))
}

func (m *Mesh) onBeat(p *peer, msg peerMsg) {
	if len(msg.O) != 64 || msg.O == m.st.id || msg.Hops < 1 || msg.Hops > 64 || len(msg.IDs) > maxConns {
		return
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	d := m.nodes[msg.O]
	if d == nil {
		if len(m.nodes) >= 2000 {
			return
		}
		d = &node{ids: map[string]bool{}}
		m.nodes[msg.O] = d
	}
	if msg.N <= d.n && (!msg.Full || msg.V <= d.v) {
		return // the first copy came by the fastest way; later copies stop here
	}
	if msg.O == p.id {
		p.name = cleanName(msg.Name) // an owner who hides it does not say it before the key is proved
	}
	d.n, d.name, d.via, d.hops, d.at = max(d.n, msg.N), cleanName(msg.Name), p.id, msg.Hops, time.Now()
	if msg.Full {
		d.v, d.ids = msg.V, make(map[string]bool, len(msg.IDs))
		for _, id := range msg.IDs {
			d.ids[id] = true
		}
	} else if msg.V != d.v {
		p.push(peerMsg{T: "beat.get", O: msg.O})
	}
	if msg.Sig != d.sig && fpSigned(msg.O, msg.FP, msg.Sig) {
		d.fp, d.sig = msg.FP, msg.Sig
	}
	msg.FP, msg.Sig = d.fp, d.sig
	msg.Hops++
	for _, q := range m.peers {
		if q != p {
			q.push(msg)
		}
	}
	signal1(m.area)
}

func (m *Mesh) onBeatGet(p *peer, o string) {
	m.mu.Lock()
	d := m.nodes[o]
	if d != nil {
		p.push(peerMsg{T: "beat", O: o, Name: d.name, FP: d.fp, Sig: d.sig, N: d.n, V: d.v, Hops: d.hops + 1, IDs: slices.Collect(maps.Keys(d.ids)), Full: true})
	}
	m.mu.Unlock()
	if o == m.st.id {
		m.PeopleChanged()
	}
}

func (m *Mesh) expireNodes() {
	m.mu.Lock()
	defer m.mu.Unlock()
	for o, d := range m.nodes {
		if time.Since(d.at) > nodeTimeout {
			delete(m.nodes, o)
			signal1(m.area)
		}
	}
}

func (m *Mesh) PeopleChanged() { signal1(m.people) }

// locate finds the server where a person is connected now.
func (m *Mesh) locate(id string) string {
	best, hops := "", 1000
	for o, d := range m.nodes {
		if d.ids[id] && d.hops < hops && m.peers[d.via] != nil {
			best, hops = o, d.hops
		}
	}
	return best
}

// SendLive moves a frame one step. dest is empty when this server is the first on the way. src is the server
// of a sender who is hidden: whoever gets the frame can answer over it for a while.
func (m *Mesh) SendLive(dest, from, to string, p int, data []byte, hops int, src string) bool {
	if p < 0 || p > 2 || len(data) > maxLive || hops > maxHops || !personRe.MatchString(from) || !personRe.MatchString(to) || src != "" && !personRe.MatchString(src) {
		return false
	}
	here, seen := m.hub.deliverLive(from, to, p, data)
	if here && src != "" {
		m.hub.openWay(from, to, src)
	}
	if here {
		return seen
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	if dest == "" || dest == m.st.id { // look again: the person may have moved
		if dest = m.locate(to); dest == "" {
			dest = m.hub.wayBack(to, from)
		}
	}
	d := m.nodes[dest]
	if d == nil || m.peers[d.via] == nil {
		return false
	}
	m.peers[d.via].live.put(p, peerMsg{T: "live", O: dest, From: from, ID: to, P: p, Data: data, Hops: hops + 1, Src: src})
	return true
}

// onPath continues a route check: every server adds the link that leads to the next step.
func (m *Mesh) onPath(msg peerMsg) {
	if msg.Back {
		if m.hub.pathResult(msg) {
			return
		}
	} else if ms, here := m.hub.rtt(msg.ID); here {
		msg.Trail = append(msg.Trail, hop{"", ms})
		msg.Back = true
		msg.O = msg.Src
		if m.hub.pathResult(msg) {
			return
		}
		msg.Hops = 0
	}
	if msg.Hops++; msg.Hops > maxHops {
		return
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	if !msg.Back && (msg.O == "" || msg.O == m.st.id) {
		msg.O = m.locate(msg.ID)
	}
	d := m.nodes[msg.O]
	if d == nil || m.peers[d.via] == nil {
		return
	}
	p := m.peers[d.via]
	if !msg.Back {
		msg.Trail = append(msg.Trail, hop{p.name, p.rtt.Load()})
	}
	p.push(msg)
}

// Area returns the running servers and everyone connected to them, except on this server.
func (m *Mesh) Area() (servers []obj, people map[string]bool, known int) {
	vec := m.st.Vector()
	m.mu.Lock()
	defer m.mu.Unlock()
	people, servers = map[string]bool{}, []obj{}
	for o, d := range m.nodes {
		vec[o] = 1
		s := obj{"id": o, "name": d.name, "hops": d.hops}
		if d.fp != "" {
			s["fp"], s["fpSig"] = d.fp, d.sig
		}
		servers = append(servers, s)
		for id := range d.ids {
			people[id] = true
		}
	}
	vec[m.st.id] = 1
	slices.SortFunc(servers, func(a, b obj) int { return a["hops"].(int) - b["hops"].(int) })
	return servers, people, len(vec)
}

// ---- phones ----

// deliverLive tells whether the person is connected here, and whether the sender may know that.
// Someone hidden gets signals, but looks away to everyone whom they did not call themselves.
func (h *Hub) deliverLive(from, to string, p int, data []byte) (here, seen bool) {
	h.mu.Lock()
	c := h.conns[to]
	hidden, near := c != nil && c.hidden, h.conns[from] != nil // near: onLive has traced it
	h.mu.Unlock()
	if c == nil {
		return false, false
	}
	seen = !hidden || h.wayBack(to, from) != ""
	if (seen || p == liveSignal) && !h.st.Blocked(from) {
		c.live.put(p, obj{"t": "live", "from": from, "p": p, "data": data})
		if !near {
			h.trace(from, to, data)
		}
	}
	return true, seen
}

const (
	wayTime = time.Minute
	maxWays = 20
)

type wayOf struct {
	src string
	at  time.Time
}

// openWay remembers that a hidden person calls someone, and from which server.
func (h *Hub) openWay(hidden, to, src string) {
	h.mu.Lock()
	defer h.mu.Unlock()
	t := time.Now()
	if t.Sub(h.waysAt) > time.Second { // forget what has ended
		h.waysAt = t
		for id, m := range h.ways {
			maps.DeleteFunc(m, func(_ string, w wayOf) bool { return t.Sub(w.at) > wayTime })
			if len(m) == 0 {
				delete(h.ways, id)
			}
		}
	}
	m := h.ways[hidden]
	if m == nil {
		if len(h.ways) >= maxMembers {
			return
		}
		m = map[string]wayOf{}
		h.ways[hidden] = m
	}
	if _, ok := m[to]; !ok && len(m) >= maxWays { // of one person only the newest calls count
		old := ""
		for id, w := range m {
			if old == "" || w.at.Before(m[old].at) {
				old = id
			}
		}
		delete(m, old)
	}
	m[to] = wayOf{src, t}
}

func (h *Hub) wayBack(hidden, to string) string {
	h.mu.Lock()
	defer h.mu.Unlock()
	if w := h.ways[hidden][to]; time.Since(w.at) < wayTime {
		return w.src
	}
	return ""
}

// trace shows a frame to the record of calls, if the owner keeps one.
func (h *Hub) trace(from, to string, data []byte) {
	if !h.st.Settings().Record {
		return
	}
	h.record.Live(from, to, data, func(id string) *Line {
		h.mu.Lock()
		c := h.conns[id]
		ok := c != nil && c.told
		h.mu.Unlock()
		if !ok {
			return nil
		}
		m, _ := h.st.Person(id)
		return &Line{ID: c.person(), Name: m.Name}
	})
}

func (h *Hub) rtt(id string) (int64, bool) {
	h.mu.Lock()
	defer h.mu.Unlock()
	if c := h.conns[id]; c != nil && !c.hidden {
		return c.rtt.Load(), true
	}
	return 0, false
}

func (h *Hub) pathResult(msg peerMsg) bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	c := h.conns[msg.From]
	if c != nil {
		c.push(obj{"t": "path", "to": msg.ID, "links": msg.Trail})
	}
	return c != nil
}

func (h *Hub) onLive(c *conn, m clientMsg) {
	if len(m.Data) == 0 || len(m.Data) > maxLive || m.P < 0 || m.P > 2 || !personRe.MatchString(m.To) {
		c.push(errMsg("bad_request"))
		return
	}
	if m.P == liveVideo {
		c.heavy += int64(len(m.Data))
		c.push(obj{"t": "got", "n": c.heavy})
	}
	if !c.bytes.takeN(float64(len(m.Data) + 100)) {
		return // over the limit: dropped like any late frame, and the receiver reports the loss
	}
	h.trace(c.id, m.To, m.Data)
	h.mu.Lock()
	src := ""
	if c.hidden {
		src = h.st.id
	}
	h.mu.Unlock()
	if src != "" {
		h.openWay(c.id, m.To, src)
	}
	if !h.mesh.SendLive("", c.id, m.To, m.P, m.Data, 0, src) && m.P == liveSignal {
		c.push(obj{"t": "error", "code": "not_online", "to": m.To})
	}
}

func (h *Hub) onPath(c *conn, to string) {
	h.mesh.mu.Lock()
	dest := h.mesh.locate(to)
	h.mesh.mu.Unlock()
	if _, here := h.rtt(to); !here && dest == "" {
		c.push(obj{"t": "error", "code": "not_online", "to": to})
		return
	}
	set := h.st.Settings()
	h.mesh.onPath(peerMsg{T: "path", O: dest, Src: h.st.id, From: c.id, ID: to, Trail: []hop{{set.Name, c.rtt.Load()}}})
}

// areaLoop tells phones who is connected anywhere in the neighbourhood, sending only what changed.
func (h *Hub) areaLoop(done <-chan struct{}) {
	for {
		select {
		case <-done:
			return
		case <-h.mesh.area:
		}
		h.sendArea()
		time.Sleep(2 * time.Second)
	}
}

func (h *Hub) sendArea() {
	servers, people, known := h.mesh.Area()
	lines := make([]string, 0, len(servers))
	hops := ""
	for _, s := range servers {
		lines = append(lines, fmt.Sprint(s["id"], s["name"], s["fp"]))
		hops += fmt.Sprint(s["id"], s["hops"])
	}
	slices.Sort(lines)
	sig := fmt.Sprint(known, lines)
	h.mu.Lock()
	defer h.mu.Unlock()
	for _, c := range h.conns {
		on, off := []string{}, []string{}
		for id := range people {
			if !c.area[id] {
				on = append(on, id)
			}
		}
		for id := range c.area {
			if !people[id] {
				off = append(off, id)
			}
		}
		c.area = people // shared and read-only from here on
		// How far away a server is swings with every signal, so that alone is worth a message only now and then.
		if len(on)+len(off) == 0 && c.areaSig == sig && (c.areaHops == hops || time.Since(c.areaAt) < 5*time.Minute) {
			continue
		}
		c.areaSig, c.areaHops, c.areaAt = sig, hops, time.Now()
		c.push(obj{"t": "area", "servers": servers, "known": known, "on": on, "off": off})
	}
}
