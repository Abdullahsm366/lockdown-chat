package main

import (
	"cmp"
	"context"
	"crypto/ed25519"
	"crypto/hmac"
	"crypto/sha256"
	"crypto/tls"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"log"
	"math"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"slices"
	"sort"
	"strconv"
	"sync"
	"sync/atomic"
	"time"

	"github.com/coder/websocket"

	"lockdownchat/server/releases"
)

const (
	peerFrame   = 1 << 20
	batchBytes  = 200 << 10
	wantTimeout = 15 * time.Second
	chunkSize   = 12 << 10
	maxHops     = 12
)

type peerMsg struct {
	T     string            `json:"t"`
	ID    string            `json:"id,omitempty"`
	Name  string            `json:"name,omitempty"`
	Nonce string            `json:"nonce,omitempty"`
	Mac   string            `json:"mac,omitempty"`
	Vec   map[string]uint64 `json:"vec,omitempty"`
	O     string            `json:"o,omitempty"`
	After uint64            `json:"after,omitempty"`
	Upto  uint64            `json:"upto,omitempty"`
	List  []Entry           `json:"list,omitempty"`
	Path  []string          `json:"path,omitempty"`
	Data  []byte            `json:"data,omitempty"`
	End   bool              `json:"end,omitempty"`
	Err   string            `json:"err,omitempty"`

	N     int64    `json:"n,omitempty"`
	V     int64    `json:"v,omitempty"`
	Hops  int      `json:"hops,omitempty"`
	FP    string   `json:"fp,omitempty"`
	Sig   string   `json:"sig,omitempty"`
	IDs   []string `json:"ids,omitempty"`
	Full  bool     `json:"full,omitempty"`
	From  string   `json:"from,omitempty"`
	Src   string   `json:"src,omitempty"`
	P     int      `json:"p,omitempty"`
	R     int64    `json:"r,omitempty"`
	Trail []hop    `json:"trail,omitempty"`
	Back  bool     `json:"back,omitempty"`

	Rel []releases.Signed `json:"rel,omitempty"`
}

type peer struct {
	id, name string
	dialer   string // id of the side that opened the link
	since    int64
	ws       *websocket.Conn
	out      chan peerMsg // chat traffic, always sent first
	bulk     chan peerMsg // file chunks
	live     liveQueue
	flow     *flow // video and files going out
	heavy    int64 // video and file bytes that came in
	rtt      atomic.Int64
	ctx      context.Context
	cancel   context.CancelFunc
	have     map[string]uint64    // what the neighbour holds
	told     map[string]uint64    // what we told the neighbour we hold
	empty    map[string]uint64    // up to here the neighbour has nothing more to give
	late     map[string]time.Time // when it left a question unanswered
	tried    map[string]uint64    // up to here it was asked for missing parts
	askedAt  map[string]time.Time // when it was last asked for one
	files    map[string]*transfer // on their way here
	sends    map[string]*serving  // on their way there
	turn     chan struct{}
}

type found struct {
	addrs []string
	seen  time.Time
}

type want struct {
	from  *peer
	at    time.Time
	last  uint64 // the end of the missing part, or 0 when news is asked for
	after uint64
}

// Mesh links servers of one neighbourhood. Every server copies every log, and only asks one
// neighbour for each missing part, so the same message is not sent over every link.
type Mesh struct {
	st                *Store
	hub               *Hub
	fp                string
	fpSig             string
	mu                sync.Mutex
	peers             map[string]*peer
	found             map[string]found
	wants             map[string]want   // origin -> outstanding request
	via               map[string]string // origin -> neighbour that last brought news of it
	fetch             map[string]chan struct{}
	dialing           map[string]bool
	addrID            map[string]string // manual address -> server found there
	manual            map[string]string // manual address -> last result, for the control page
	kick              chan struct{}
	redial            chan struct{}
	nodes             map[string]*node // other running servers
	nonces            map[string]bool  // greetings this server sent, to tell itself from a copy
	copyAt            string
	copySeen, copyTry time.Time
	beatN             int64
	beatV             int64
	people            chan struct{} // someone connected or left here
	area              chan struct{} // the picture of the neighbourhood changed
	up                *Updates
	reqs              atomic.Int64
}

func newMesh(st *Store, hub *Hub, fp string) *Mesh {
	m := &Mesh{st: st, hub: hub, fp: fp, fpSig: base64.StdEncoding.EncodeToString(ed25519.Sign(st.key, fpPayload(fp))), peers: map[string]*peer{}, found: map[string]found{}, wants: map[string]want{}, via: map[string]string{},
		fetch: map[string]chan struct{}{}, dialing: map[string]bool{}, nonces: map[string]bool{}, addrID: map[string]string{}, manual: map[string]string{}, kick: make(chan struct{}, 1), redial: make(chan struct{}, 1),
		nodes: map[string]*node{}, people: make(chan struct{}, 1), area: make(chan struct{}, 1)}
	m.up = newUpdates(filepath.Join(filepath.Dir(st.blobDir), "updates"), m)
	hub.mesh = m
	return m
}

func signal1(c chan struct{}) {
	select {
	case c <- struct{}{}:
	default:
	}
}

// Changed announces new log entries to the neighbours.
func (m *Mesh) Changed() { signal1(m.kick) }

func (m *Mesh) Redial() { signal1(m.redial) }

func (m *Mesh) Run(ctx context.Context) {
	go func() {
		for {
			select {
			case <-ctx.Done():
				return
			case <-m.kick:
				time.Sleep(50 * time.Millisecond) // gather a burst into one announcement
				m.announce()
			}
		}
	}()
	go m.beatLoop(ctx.Done())
	go m.up.Run(ctx)
	go m.hub.areaLoop(ctx.Done())
	go m.hub.reachLoop(ctx.Done())
	t := time.NewTicker(5 * time.Second)
	defer t.Stop()
	for {
		m.dialAll(ctx)
		m.pull()
		select {
		case <-ctx.Done():
			return
		case <-t.C:
		case <-m.redial:
		}
	}
}

func netTag(key string) string { return mac(key, "LDC1-net")[:16] }

// lookForCopy asks who answers under this server's own identity. It is usually this computer itself.
func (m *Mesh) lookForCopy(addrs []string) {
	m.mu.Lock()
	due := time.Since(m.copyTry) > time.Minute
	if due {
		m.copyTry = time.Now()
	}
	m.mu.Unlock()
	if !due {
		return
	}
	go func() {
		for _, a := range addrs {
			m.dial(context.Background(), a, m.st.Settings().NetKey)
		}
	}()
}

// CopyAt gives the address of another computer that runs with a copy of this server's data folder.
func (m *Mesh) CopyAt() string {
	m.mu.Lock()
	defer m.mu.Unlock()
	if time.Since(m.copySeen) > 5*time.Minute {
		return ""
	}
	return m.copyAt
}

// Found records a server of the same neighbourhood seen on the local network.
func (m *Mesh) Found(id string, addrs []string) {
	if len(id) != 64 || len(addrs) == 0 {
		return
	}
	if id == m.st.id {
		m.lookForCopy(addrs)
		return
	}
	m.mu.Lock()
	_, old := m.found[id]
	if old || len(m.found) < 1000 {
		m.found[id] = found{addrs, time.Now()}
	}
	m.mu.Unlock()
	if !old {
		m.Redial()
	}
}

// chosen picks who to dial: the next servers on a ring sorted by id, plus far ones as shortcuts.
// The ring alone connects everyone who can see each other, without 50x50 links.
func chosen(self string, ids []string) []string {
	ring := append([]string{self}, ids...)
	sort.Strings(ring)
	n, at := len(ring), slices.Index(ring, self)
	var out []string
	for _, d := range []int{1, 2, n / 4, n / 2} {
		if id := ring[(at+d)%n]; id != self && !slices.Contains(out, id) {
			out = append(out, id)
		}
	}
	return out
}

func (m *Mesh) dialAll(ctx context.Context) {
	set := m.st.Settings()
	m.mu.Lock()
	ids := []string{}
	for id, f := range m.found {
		if time.Since(f.seen) > 5*time.Minute && m.peers[id] == nil {
			delete(m.found, id)
			continue
		}
		ids = append(ids, id)
	}
	type job struct {
		key    string
		addrs  []string
		manual bool
	}
	var jobs []job
	for _, id := range chosen(m.st.id, ids) {
		if m.peers[id] == nil {
			jobs = append(jobs, job{id, m.found[id].addrs, false})
		}
	}
	for _, a := range set.Peers {
		if m.peers[m.addrID[a]] == nil {
			jobs = append(jobs, job{a, []string{a}, true})
		}
	}
	for _, j := range jobs {
		if m.dialing[j.key] {
			continue
		}
		m.dialing[j.key] = true
		go func() {
			var err error
			for _, a := range j.addrs {
				if err = m.dial(ctx, a, set.NetKey); err == nil {
					break
				}
			}
			m.mu.Lock()
			delete(m.dialing, j.key)
			if j.manual {
				m.manual[j.key] = ""
				if err != nil {
					m.manual[j.key] = err.Error()
				}
			}
			m.mu.Unlock()
		}()
	}
	m.mu.Unlock()
}

func peerMac(key, side, nonceS, nonceC, idS, idC, fpS string) string {
	return mac(key, "LDC1-peer-"+side+"\n"+nonceS+"\n"+nonceC+"\n"+idS+"\n"+idC+"\n"+fpS)
}

func readPeer(ctx context.Context, ws *websocket.Conn) (msg peerMsg, err error) {
	_, raw, err := ws.Read(ctx)
	if err == nil {
		err = json.Unmarshal(raw, &msg)
	}
	return
}

var (
	errNetKey = errors.New("wrong_net_key")
	errSelf   = errors.New("self")
)

func (m *Mesh) dial(ctx context.Context, addr, key string) error {
	hctx, cancel := context.WithTimeout(ctx, 15*time.Second)
	defer cancel()
	fp := ""
	// The certificate is self-signed. Its fingerprint goes into both MACs, so a server in the
	// middle that does not hold the network key is refused.
	tc := &tls.Config{InsecureSkipVerify: true, MinVersion: tls.VersionTLS12, VerifyConnection: func(cs tls.ConnectionState) error {
		h := sha256.Sum256(cs.PeerCertificates[0].Raw)
		fp = hex.EncodeToString(h[:])
		return nil
	}}
	hc := &http.Client{Transport: &http.Transport{TLSClientConfig: tc, Proxy: nil, DialContext: func(ctx context.Context, network, a string) (net.Conn, error) {
		c, err := (&net.Dialer{Timeout: 8 * time.Second}).DialContext(ctx, network, a)
		if t, ok := c.(*net.TCPConn); ok {
			t.SetWriteBuffer(sockBuffer)
		}
		return c, err
	}}}
	ws, _, err := websocket.Dial(hctx, "wss://"+addr+"/v1/peer", &websocket.DialOptions{HTTPClient: hc})
	if err != nil {
		return err
	}
	ws.SetReadLimit(peerFrame)
	fail := func(err error) error { ws.CloseNow(); return err }
	hello, err := readPeer(hctx, ws)
	if err != nil {
		return fail(err)
	}
	if hello.ID == m.st.id {
		m.mu.Lock()
		if !m.nonces[hello.Nonce] { // our identity, but we did not say this
			m.copyAt, m.copySeen = addr, time.Now()
		}
		m.mu.Unlock()
		return fail(errSelf)
	}
	nonce := randomHex(32)
	if err := writeJSON(hctx, ws, peerMsg{T: "auth", ID: m.st.id, Name: m.st.Settings().PublicName(), Nonce: nonce, Mac: peerMac(key, "c", hello.Nonce, nonce, hello.ID, m.st.id, fp)}); err != nil {
		return fail(err)
	}
	ok, err := readPeer(hctx, ws)
	if err != nil {
		return fail(err)
	}
	if ok.T != "ok" || !hmac.Equal([]byte(ok.Mac), []byte(peerMac(key, "s", hello.Nonce, nonce, hello.ID, m.st.id, fp))) {
		return fail(errNetKey)
	}
	m.mu.Lock()
	m.addrID[addr] = hello.ID
	m.mu.Unlock()
	hello.Name = cmp.Or(ok.Name, hello.Name) // the real one, now that both hold the key
	go m.serve(ctx, ws, hello, m.st.id)
	return nil
}

func (m *Mesh) ServeWS(w http.ResponseWriter, r *http.Request) {
	ip := addrKey(r)
	if m.hub.locked("peer " + ip) {
		http.Error(w, "busy", http.StatusTooManyRequests)
		return
	}
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	enter := m.hub.knock("peer "+ip, cancel)
	defer enter()
	ws, err := websocket.Accept(w, r, nil)
	if err != nil {
		return
	}
	ws.SetReadLimit(4096) // small until the other side proves that it holds the key
	set := m.st.Settings()
	nonce := randomHex(32)
	m.mu.Lock()
	if len(m.nonces) > 1000 {
		clear(m.nonces)
	}
	m.nonces[nonce] = true
	m.mu.Unlock()
	if writeJSON(ctx, ws, peerMsg{T: "hello", ID: m.st.id, Name: set.PublicName(), Nonce: nonce}) != nil {
		ws.CloseNow()
		return
	}
	a, err := readPeer(ctx, ws)
	if err != nil || a.T != "auth" || len(a.ID) != 64 || a.ID == m.st.id {
		ws.CloseNow()
		return
	}
	if !hmac.Equal([]byte(a.Mac), []byte(peerMac(set.NetKey, "c", nonce, a.Nonce, m.st.id, a.ID, m.fp))) {
		m.hub.take(m.hub.fails, "peer "+ip, 20, 20.0/60)
		m.hub.record.Add(Line{Kind: "peer_refused", IP: ip})
		writeJSON(ctx, ws, peerMsg{T: "error", Err: "wrong_net_key"})
		ws.Close(websocket.StatusPolicyViolation, "wrong_net_key")
		return
	}
	if writeJSON(ctx, ws, peerMsg{T: "ok", Name: set.Name, Mac: peerMac(set.NetKey, "s", nonce, a.Nonce, m.st.id, a.ID, m.fp)}) != nil {
		ws.CloseNow()
		return
	}
	ws.SetReadLimit(peerFrame)
	enter()
	m.serve(context.Background(), ws, a, a.ID)
}

func (m *Mesh) serve(ctx context.Context, ws *websocket.Conn, who peerMsg, dialer string) {
	defer ws.CloseNow()
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	p := &peer{id: who.ID, name: cleanName(who.Name), dialer: dialer, since: now(), ws: ws, out: make(chan peerMsg, 256), bulk: make(chan peerMsg, 2), live: newLiveQueue(), flow: newFlow(),
		ctx: ctx, cancel: cancel, have: map[string]uint64{}, told: map[string]uint64{}, empty: map[string]uint64{}, late: map[string]time.Time{}, tried: map[string]uint64{}, askedAt: map[string]time.Time{}, files: map[string]*transfer{}, sends: map[string]*serving{}, turn: make(chan struct{}, maxServing)}
	p.rtt.Store(-1)
	m.mu.Lock()
	if old := m.peers[p.id]; old != nil {
		// Both sides may dial at once. Both keep the link opened by the smaller id.
		if old.dialer < p.dialer {
			m.mu.Unlock()
			return
		}
		old.cancel()
	}
	m.peers[p.id] = p
	m.mu.Unlock()
	log.Printf("linked to server %s", p.id[:8])
	m.hub.record.Add(Line{Kind: "linked", ID: p.id, Name: p.name})

	defer func() {
		m.mu.Lock()
		if m.peers[p.id] == p {
			delete(m.peers, p.id)
		}
		for o, w := range m.wants {
			if w.from == p {
				delete(m.wants, o)
			}
		}
		m.mu.Unlock()
		m.pull()
		m.Redial()
		log.Printf("link to server %s closed", p.id[:8])
	}()
	go p.write()
	go keepAlive(ctx, ws, 15*time.Second, &p.rtt, cancel)
	if list, _ := m.st.Urgent(); len(list) > 0 {
		p.push(peerMsg{T: "urgent", List: entriesOf(list)})
	}
	m.greet(p)
	m.up.greet(p)
	m.announce()
	for {
		msg, err := readPeer(ctx, ws)
		if err != nil {
			return
		}
		if !m.handle(p, msg) {
			return
		}
	}
}

func (p *peer) write() {
	defer p.cancel()
	send := func(v any) bool { return writeJSON(p.ctx, p.ws, v) == nil }
	frame := func(it liveItem) bool { return it.stale() || send(it.msg) }
	for {
		ok := true
		video, bulk := p.live[liveVideo], p.bulk
		if !p.flow.open() {
			video, bulk = nil, nil // a nil channel is never ready
		}
		// Chat first, then call signals and audio, then video and files.
		select {
		case msg := <-p.out:
			ok = send(msg)
		default:
			select {
			case it := <-p.live[liveSignal]:
				ok = frame(it)
			case it := <-p.live[liveAudio]:
				ok = frame(it)
			default:
				select {
				case <-p.ctx.Done():
					return
				case msg := <-p.out:
					ok = send(msg)
				case it := <-p.live[liveSignal]:
					ok = frame(it)
				case it := <-p.live[liveAudio]:
					ok = frame(it)
				case <-p.flow.wake:
				case it := <-video:
					if !it.stale() {
						p.flow.add(len(it.msg.(peerMsg).Data))
						ok = send(it.msg)
					}
				case msg := <-bulk:
					if len(msg.Data) > 0 {
						p.flow.add(len(msg.Data))
					}
					ok = send(msg)
				}
			}
		}
		if !ok {
			return
		}
	}
}

func (p *peer) push(msg peerMsg) {
	select {
	case p.out <- msg:
	default:
		p.cancel()
	}
}

func (m *Mesh) announce() {
	vec := m.st.Vector()
	m.mu.Lock()
	defer m.mu.Unlock()
	for _, p := range m.peers {
		delta := map[string]uint64{}
		for o, s := range vec {
			if s > p.told[o] {
				p.told[o] = s
				if s > p.have[o] || o == p.id { // no need to tell a neighbour what it already holds, except that its own got here
					delta[o] = s
				}
			}
		}
		if len(delta) > 0 {
			p.push(peerMsg{T: "have", Vec: delta})
		}
	}
}

const (
	holeKey    = "hole " // before an origin in Mesh.wants
	maxAsks    = 32      // questions about holes at the same time
	holeReturn = time.Hour
)

// fill asks every neighbour in turn for the parts that were passed over. The caller holds the lock.
func (m *Mesh) fill(holes map[string][]hole) {
	open := 0
	for _, w := range m.wants {
		if w.last > 0 {
			open++
		}
	}
	for o, l := range holes {
		if _, busy := m.wants[holeKey+o]; busy || open >= maxAsks {
			continue
		}
		var best *peer
		for _, p := range m.peers {
			if time.Since(p.askedAt[o]) > holeReturn { // others may have found it by now
				delete(p.tried, o)
			}
			if w, busy := m.wants[o]; busy && w.from == p || p.tried[o] >= l[len(l)-1].To {
				continue
			}
			if best == nil || p.askedAt[o].Before(best.askedAt[o]) {
				best = p
			}
		}
		if best == nil {
			continue
		}
		h := l[slices.IndexFunc(l, func(h hole) bool { return h.To > best.tried[o] })]
		best.askedAt[o] = time.Now()
		after := max(h.From-1, best.tried[o])
		m.wants[holeKey+o] = want{best, time.Now(), h.To, after}
		open++
		best.push(peerMsg{T: "want", O: o, After: after, Upto: h.To})
	}
}

// pull asks for every missing log part, each from one neighbour at a time.
func (m *Mesh) pull() {
	vec, holes := m.st.Vector(), m.st.Holes()
	m.mu.Lock()
	defer m.mu.Unlock()
	for o, w := range m.wants {
		if time.Since(w.at) >= wantTimeout {
			if w.last > 0 {
				w.from.tried[o[len(holeKey):]] = w.last
			} else {
				w.from.late[o] = time.Now()
			}
			delete(m.wants, o)
		}
	}
	for _, second := range []bool{false, true} { // neighbours that did not answer lately are asked last
		for _, p := range m.peers {
			for o, s := range p.have {
				if m.wants[holeKey+o].from == p { // answers are told apart by the neighbour
					continue
				}
				if _, busy := m.wants[o]; busy || s <= max(vec[o], p.empty[o]) || time.Since(p.late[o]) < 10*time.Minute != second {
					continue
				}
				m.wants[o] = want{from: p, at: time.Now()}
				p.push(peerMsg{T: "want", O: o, After: vec[o]})
			}
		}
	}
	m.fill(holes)
}

func (m *Mesh) handle(p *peer, msg peerMsg) bool {
	if len(msg.Data) > 0 && (msg.T == "blob.data" || msg.P == liveVideo) {
		p.heavy += int64(len(msg.Data))
		p.push(peerMsg{T: "got", N: p.heavy})
	}
	switch msg.T {
	case "got":
		p.flow.got(msg.N)
	case "have":
		m.mu.Lock()
		for o, s := range msg.Vec {
			if len(o) == 64 && (len(p.have) < 5000 || p.have[o] > 0) {
				if o == m.st.id && s > p.have[o] {
					signal1(m.hub.reach)
				}
				p.have[o] = max(p.have[o], s)
			}
		}
		m.mu.Unlock()
		m.pull()
	case "want":
		list, upto := m.st.EntriesAfter(msg.O, msg.After, cmp.Or(msg.Upto, math.MaxUint64), batchBytes)
		p.push(peerMsg{T: "entries", O: msg.O, Upto: upto, List: list})
	case "entries":
		m.mu.Lock()
		key := msg.O
		if m.wants[holeKey+msg.O].from == p {
			key = holeKey + msg.O
		}
		w, asked := m.wants[key]
		p.have[msg.O] = max(p.have[msg.O], msg.Upto)
		known := p.have[msg.O]
		m.mu.Unlock()
		if !asked || w.from != p {
			return true // a late answer; the part was asked from someone else
		}
		if len(msg.List) > 0 && msg.List[len(msg.List)-1].S > known {
			return false
		}
		if w.last > 0 {
			msg.Upto = 0
		}
		fx, err := m.st.ApplyRemote(msg.O, msg.Upto, msg.List, p.id)
		if err != nil {
			log.Printf("server %s sent a bad log: %v", p.id[:8], err)
			return false
		}
		at := m.st.Vector()[msg.O]
		m.mu.Lock()
		delete(m.wants, key)
		if w.last > 0 {
			p.tried[msg.O] = w.last
			if n := len(msg.List); n > 0 && msg.List[n-1].S > w.after {
				p.tried[msg.O] = min(msg.List[n-1].S, w.last)
			}
		} else if len(msg.List) == 0 || at < msg.List[len(msg.List)-1].S { // nothing more to be had here, whatever it says it holds
			p.empty[msg.O] = known
		}
		if len(msg.List) > 0 {
			m.via[msg.O] = p.id
		}
		if fx.Filled {
			for _, q := range m.peers {
				if q != p {
					q.push(peerMsg{T: "filled", O: msg.O})
				}
			}
		}
		m.mu.Unlock()
		m.hub.Notify(fx)
		m.pull()
	case "urgent": // ahead of the logs that hold them
		if len(msg.List) > reqFirst {
			return false
		}
		fx, err := m.st.Early(p.id, msg.List)
		if err != nil {
			log.Printf("server %s sent a bad request: %v", p.id[:8], err)
			return false
		}
		m.hub.Notify(fx)
	case "filled": // it may now have what we miss
		m.mu.Lock()
		delete(p.tried, msg.O)
		m.mu.Unlock()
		m.pull()
	case "beat":
		m.onBeat(p, msg)
	case "beat.get":
		m.onBeatGet(p, msg.O)
	case "rel":
		m.up.heard(p, msg)
	case "live":
		m.SendLive(msg.O, msg.From, msg.ID, msg.P, msg.Data, msg.Hops, msg.Src)
	case "path":
		if len(msg.Trail) <= maxHops+2 {
			m.onPath(msg)
		}
	case "blob.get":
		m.startServing(p, msg)
	case "blob.stop":
		m.mu.Lock()
		if s := p.sends[msg.ID]; s != nil && s.req == msg.R {
			s.stop()
		}
		m.mu.Unlock()
	case "blob.data":
		m.mu.Lock()
		t := p.files[msg.ID]
		m.mu.Unlock()
		if t != nil && (msg.R == t.req || msg.R == 0) { // versions before 0.5.1 do not repeat the number
			t.take(msg)
		}
	}
	return true
}

// transfer is a file on its way here from a neighbour.
type transfer struct {
	p     *peer
	m     *Mesh
	id    string
	req   int64 // tells the answer to this question from the rest of an earlier one
	in    chan peerMsg
	done  chan struct{} // nobody reads any more
	lost  chan struct{} // a part was dropped, because this side was too slow
	ended bool          // the neighbour has sent everything
}

// request asks a neighbour for a file from a byte on. Close must follow.
func (m *Mesh) request(p *peer, id string, from int64, path []string) *transfer {
	t := &transfer{p: p, m: m, id: id, req: m.reqs.Add(1), in: make(chan peerMsg, 4), done: make(chan struct{}), lost: make(chan struct{})}
	m.mu.Lock()
	p.files[id] = t
	m.mu.Unlock()
	p.push(peerMsg{T: "blob.get", ID: id, N: from, Path: path, R: t.req})
	return t
}

func (t *transfer) Close() {
	t.m.mu.Lock()
	if t.p.files[t.id] == t {
		delete(t.p.files, t.id)
	}
	t.m.mu.Unlock()
	close(t.done)
	if !t.ended {
		t.p.push(peerMsg{T: "blob.stop", ID: t.id, R: t.req})
	}
}

// Next waits for the next part. The neighbour has wait to send it.
func (t *transfer) Next(ctx context.Context, wait time.Duration) (peerMsg, error) {
	quiet := time.NewTimer(wait)
	defer quiet.Stop()
	select {
	case <-ctx.Done():
		return peerMsg{}, ctx.Err()
	case <-t.p.ctx.Done():
	case <-t.lost:
	case <-quiet.C:
	case msg := <-t.in:
		t.ended = msg.End || msg.Err != ""
		if msg.Err == "" {
			return msg, nil
		}
	}
	return peerMsg{}, errNoBlob
}

// take hands a part to whoever waits for it. It holds up the link only while the reader is alive.
func (t *transfer) take(msg peerMsg) {
	slow := time.NewTimer(5 * time.Second)
	defer slow.Stop()
	select {
	case t.in <- msg:
	case <-t.done:
	case <-t.p.ctx.Done():
	case <-slow.C:
		t.m.mu.Lock()
		if t.p.files[t.id] == t {
			delete(t.p.files, t.id)
			close(t.lost)
		}
		t.m.mu.Unlock()
	}
}

const (
	maxServing = 8   // files sent to one neighbour at a time
	maxAsked   = 200 // and those that wait for their turn
)

type serving struct {
	req  int64
	stop context.CancelFunc
}

// startServing sends a file to a neighbour. A new question about the same file replaces the earlier one.
func (m *Mesh) startServing(p *peer, msg peerMsg) {
	ctx, cancel := context.WithCancel(p.ctx)
	send := func(r peerMsg) bool {
		r.T, r.ID, r.R = "blob.data", msg.ID, msg.R
		select {
		case <-ctx.Done():
			return false
		default:
		}
		select {
		case p.bulk <- r:
			return true
		case <-ctx.Done():
			return false
		}
	}
	mine := &serving{msg.R, cancel}
	m.mu.Lock()
	old := p.sends[msg.ID]
	if old != nil {
		old.stop()
	}
	if old == nil && len(p.sends) >= maxAsked {
		m.mu.Unlock()
		cancel()
		return
	}
	p.sends[msg.ID] = mine
	m.mu.Unlock()
	go func() {
		defer func() {
			cancel()
			m.mu.Lock()
			if p.sends[msg.ID] == mine {
				delete(p.sends, msg.ID)
			}
			m.mu.Unlock()
		}()
		select {
		case p.turn <- struct{}{}:
			defer func() { <-p.turn }()
		case <-ctx.Done():
			return
		}
		if releases.IsHash(msg.ID) {
			m.up.serve(msg, send)
		} else {
			m.serveBlob(p, msg, send)
		}
	}()
}

func (m *Mesh) serveBlob(p *peer, msg peerMsg, send func(peerMsg) bool) {
	if !blobRe.MatchString(msg.ID) || len(msg.Path) > maxHops || slices.Contains(msg.Path, m.st.id) || m.Fetch(p.ctx, msg.ID, msg.Path) != nil {
		send(peerMsg{Err: "not_found"})
		return
	}
	f, err := os.Open(m.st.blobPath(msg.ID))
	if err != nil {
		send(peerMsg{Err: "not_found"})
		return
	}
	defer f.Close()
	for {
		buf := make([]byte, chunkSize)
		n, err := f.Read(buf)
		if n > 0 && !send(peerMsg{Data: buf[:n]}) {
			return
		}
		if err != nil {
			send(peerMsg{End: true})
			return
		}
	}
}

var errNoBlob = errors.New("not_found")

// Fetch makes a file available locally, asking neighbours on the way to the server that holds it.
func (m *Mesh) Fetch(ctx context.Context, id string, path []string) error {
	ctx, cancel := context.WithTimeout(ctx, 5*time.Minute)
	defer cancel()
	for {
		if b, ok := m.st.Blob(id); ok && b.Done {
			return nil
		}
		home, ok := m.st.BlobHome(id)
		if !ok || home.Origin == m.st.id {
			return errNoBlob
		}
		m.mu.Lock()
		if busy := m.fetch[id]; busy != nil { // someone else is already fetching it
			m.mu.Unlock()
			select {
			case <-busy:
				if b, ok := m.st.Blob(id); ok && b.Done {
					return nil
				}
				return errNoBlob
			case <-ctx.Done():
				return ctx.Err()
			}
		}
		done := make(chan struct{})
		m.fetch[id] = done
		var try []*peer
		add := func(pid string) {
			if p := m.peers[pid]; p != nil && !slices.Contains(path, pid) && !slices.Contains(try, p) && len(try) < 3 {
				try = append(try, p)
			}
		}
		add(home.Origin)
		add(m.via[home.Origin])
		for pid := range m.peers {
			add(pid)
		}
		m.mu.Unlock()

		err := errNoBlob
		for _, p := range try {
			if err = m.fetchFrom(ctx, p, id, home.Size, append(slices.Clone(path), m.st.id)); err == nil {
				break
			}
		}
		m.mu.Lock()
		delete(m.fetch, id)
		m.mu.Unlock()
		close(done)
		return err
	}
}

func (m *Mesh) fetchFrom(ctx context.Context, p *peer, id string, size int64, path []string) error {
	tmp, err := os.CreateTemp(m.st.blobDir, "get-*")
	if err != nil {
		return err
	}
	defer os.Remove(tmp.Name())
	defer tmp.Close()
	t := m.request(p, id, 0, path)
	defer t.Close()
	var n int64
	for {
		msg, err := t.Next(ctx, 5*time.Minute) // it may have to fetch the file itself first
		if err != nil {
			return err
		}
		if n += int64(len(msg.Data)); n > size {
			return errNoBlob
		}
		if _, err := tmp.Write(msg.Data); err != nil {
			return err
		}
		if !msg.End {
			continue
		}
		if n != size {
			return errNoBlob
		}
		if err := tmp.Close(); err != nil {
			return err
		}
		if err := m.st.reserveCopy(size); err != nil {
			return err
		}
		if err := os.Rename(tmp.Name(), m.st.blobPath(id)); err != nil {
			return err
		}
		_, err = m.st.FinishBlob(id, blobMeta{Size: size, At: now(), Owner: "copy"}, false)
		return err
	}
}

// Reset drops all links, after the network key changes.
func (m *Mesh) Reset() {
	m.mu.Lock()
	for _, p := range m.peers {
		p.cancel()
	}
	m.found = map[string]found{}
	m.manual = map[string]string{}
	m.mu.Unlock()
	m.Redial()
}

func (m *Mesh) View() (links []obj, manual []obj) {
	links, manual = []obj{}, []obj{}
	set := m.st.Settings()
	m.mu.Lock()
	defer m.mu.Unlock()
	for _, p := range m.peers {
		links = append(links, obj{"id": p.id, "name": p.name, "since": p.since})
	}
	sort.Slice(links, func(i, j int) bool { return links[i]["id"].(string) < links[j]["id"].(string) })
	for _, a := range set.Peers {
		manual = append(manual, obj{"addr": a, "ok": m.peers[m.addrID[a]] != nil, "error": m.manual[a]})
	}
	return
}

func cleanPeerAddr(s string) (string, bool) {
	host, port, err := net.SplitHostPort(s)
	if err != nil {
		host, port = s, "7443"
	}
	n, err := strconv.Atoi(port)
	if err != nil || n < 1 || n > 65535 || net.ParseIP(host) == nil {
		return "", false
	}
	return net.JoinHostPort(host, port), true
}
