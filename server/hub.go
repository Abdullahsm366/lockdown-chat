package main

import (
	"context"
	"crypto/ed25519"
	"crypto/subtle"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"log"
	"maps"
	"math"
	"net"
	"net/http"
	"net/netip"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/coder/websocket"
)

const (
	protoVersion = 1
	maxFrame     = 256 << 10
	maxConns     = 1000
	newPerHour   = 600.0 // new people from one IP: a repeater or access point can hide a whole street behind it
)

const (
	sizeBurst     = 4 << 20 // about 50 full voice messages
	sizePerSec    = 100     // about 8 MB a day
	smallEnvelope = 8 << 10

	// People known here for less than a day share an allowance with the others behind the same address.
	newBurst      = 64 << 20
	newPerSec     = 5 << 10
	newFilesBurst = 500 << 20
	newFilesSec   = newFilesBurst / 86400.0

	maxKnock     = 1000 // connections that have not said who they are
	maxKnockAddr = 200  // of which from one address
)

var (
	blobRe   = regexp.MustCompile(`^[0-9a-f]{32}$`)
	personRe = regexp.MustCompile(`^[0-9a-f]{64}$`)
)

type clientMsg struct {
	T            string   `json:"t"`
	V            int      `json:"v"`
	Card         Card     `json:"card"`
	Sig          string   `json:"sig"`
	FP           string   `json:"fp"` // the certificate the phone sees, if it signed that too
	JoinProof    string   `json:"joinProof"`
	RoomAfter    uint64   `json:"roomAfter"`
	MembersAfter uint64   `json:"membersAfter"`
	Env          string   `json:"env"`
	Seq          uint64   `json:"seq"`
	Size         int64    `json:"size"`
	Req          reqField `json:"req"`

	To   string `json:"to"`
	P    int    `json:"p"`
	N    int64  `json:"n"`
	Data []byte `json:"data"`

	Log    json.RawMessage `json:"log"` // the terms of the record that the app showed
	Device Device          `json:"device"`
	Hide   bool            `json:"hide"`
	On     bool            `json:"on"`

	Dev       int             `json:"dev"` // knows people with several devices
	Devs      json.RawMessage `json:"devs"`
	DevsAfter uint64          `json:"devsAfter"`
	Link      int             `json:"link"` // connects only to be linked
	R         reqField        `json:"r"`
	W         string          `json:"w"`
	Why       string          `json:"why"`
	ID        string          `json:"id"`
	Merge     *mergeStmt      `json:"merge"`
	Stop      *mergeStop      `json:"stop"`

	List json.RawMessage `json:"list"` // of "proxy" or "devs.put"
	Key  string          `json:"key"`
}

// reqField is "req":1 in auth and a text of the phone's choice in blob.new.
type reqField string

func (r *reqField) UnmarshalJSON(b []byte) error {
	var s string
	if json.Unmarshal(b, &s) != nil {
		s = string(b)
	}
	*r = reqField(s)
	return nil
}

type conn struct {
	id           string
	ip           string // what limits are counted for
	addr         string // the full address
	told         bool   // may be recorded; guarded by Hub.mu
	saw          bool   // hello spoke of the record
	hidden       bool   // whether the person is; guarded by Hub.mu
	acct         atomic.Pointer[string]
	many         atomic.Bool // the person has several devices
	merged       atomic.Bool // this was an account of its own
	dev          bool        // knows about them
	tls          bool
	link         bool   // may only use the meeting place
	want         string // the person it logged in for
	devsAfter    uint64
	req          bool            // knows help requests
	needV        uint64          // the state of the requests that it was last sent
	urgent       map[string]bool // urgent requests it was sent, by envelope
	reach        map[string]int  // what it knows about how far its requests got; guarded by Hub.mu
	areaSig      string          // what it was last told about the servers; guarded by Hub.mu
	areaHops     string
	areaAt       time.Time
	since        int64 // when the person first joined
	ws           *websocket.Conn
	out          chan any
	wake         chan struct{}
	cancel       context.CancelFunc
	roomAfter    uint64
	membersAfter uint64
	bucket       bucket
	live         liveQueue
	flow         *flow  // video going out
	heavy        int64  // video bytes that came in
	bytes        bucket // live traffic
	rtt          atomic.Int64
	area         map[string]bool  // who we said is connected elsewhere; guarded by Hub.mu
	proxy        map[string]int64 // people this phone carries mail for, until when; guarded by Hub.mu
}

type proxyFor struct {
	Card  Card   `json:"card"`
	Until int64  `json:"until"`
	Sig   string `json:"sig"`
}

const (
	maxProxy     = 8
	maxProxyTime = int64(time.Hour / time.Millisecond)
)

func proxyPayload(courier string, until int64) []byte {
	return []byte("LDC1-proxy\n" + courier + "\n" + strconv.FormatInt(until, 10))
}

func ackPayload(key string) []byte { return []byte("LDC1-ack\n" + key) }

func (c *conn) push(v any) {
	select {
	case c.out <- v:
	default: // the client is not reading; it will resync when it reconnects
		c.cancel()
	}
}

func (c *conn) poke() {
	select {
	case c.wake <- struct{}{}:
	default:
	}
}

// bucket is a token bucket rate limiter.
type bucket struct {
	tokens, max, perSec float64
	last                time.Time
}

func newBucket(max, perSec float64) bucket {
	return bucket{tokens: max, max: max, perSec: perSec, last: time.Now()}
}

func (b *bucket) take() bool { return b.takeN(1) }

func (b *bucket) takeN(n float64) bool {
	t := time.Now()
	b.tokens = min(b.max, b.tokens+t.Sub(b.last).Seconds()*b.perSec)
	b.last = t
	if b.tokens < n {
		return false
	}
	b.tokens -= n
	return true
}

type Hub struct {
	st      *Store
	mesh    *Mesh
	bridge  *Bridge // phones reached over Bluetooth
	radios  *Radios // LoRa and packet radio
	record  *Record
	reports *Reports
	ways    map[string]map[string]wayOf // hidden person, then who they call
	waysAt  time.Time
	mu      sync.Mutex
	conns   map[string]*conn
	door    map[*knock]bool
	fails   map[string]*bucket // wrong codes and signatures, per IP
	news    map[string]*bucket // new identities, per IP
	rooms   map[string]*bucket // public room messages, per sender
	sizes   map[string]*bucket // bytes of new envelopes, per sender
	needs   map[string]*bucket // states of help requests, per sender and address
	reach   chan struct{}      // a neighbour may have got a request from here
	lists   map[string]*bucket // changes of lists of devices, per account
	links   map[string]*bucket // tries at the meeting place, per address
	meet    *meeting
	shown   map[string]bool // the people whom the apps here know to be connected
	clock   map[string]bool // recent senders: does their clock run more than a day ahead of ours?
}

func newHub(st *Store) *Hub {
	return &Hub{st: st, record: newRecord(st), reports: newReports(st), ways: map[string]map[string]wayOf{}, conns: map[string]*conn{}, door: map[*knock]bool{}, fails: map[string]*bucket{}, news: map[string]*bucket{}, rooms: map[string]*bucket{}, sizes: map[string]*bucket{}, needs: map[string]*bucket{}, reach: make(chan struct{}, 1), lists: map[string]*bucket{}, links: map[string]*bucket{}, meet: newMeeting(), shown: map[string]bool{}, clock: map[string]bool{}}
}

// knock is a connection that has not yet said who it is.
type knock struct {
	addr string
	at   time.Time
	shut func()
}

// knock registers such a connection and returns the call that ends the wait. When too many wait, the oldest leaves.
func (h *Hub) knock(addr string, shut func()) func() {
	k := &knock{addr, time.Now(), shut}
	h.mu.Lock()
	defer h.mu.Unlock()
	per := map[string]int{}
	for x := range h.door {
		per[x.addr]++
	}
	from := ""
	if per[addr] >= maxKnockAddr {
		from = addr
	} else if len(h.door) >= maxKnock {
		for a, n := range per {
			if n > per[from] {
				from = a
			}
		}
	}
	if from != "" {
		var old *knock
		for x := range h.door {
			if x.addr == from && (old == nil || x.at.Before(old.at)) {
				old = x
			}
		}
		delete(h.door, old)
		old.shut()
	}
	h.door[k] = true
	return func() { h.mu.Lock(); delete(h.door, k); h.mu.Unlock() }
}

// addrKey is the address that limits are counted for. One home has a whole IPv6 /64 to choose from.
func addrKey(r *http.Request) string {
	ip, _, _ := net.SplitHostPort(r.RemoteAddr)
	a, err := netip.ParseAddr(ip)
	if err != nil {
		return ip
	}
	if a = a.Unmap().WithZone(""); a.Is6() {
		p, _ := a.Prefix(64)
		return p.String()
	}
	return a.String()
}

func (h *Hub) take(m map[string]*bucket, key string, max, perSec float64) bool {
	return h.takeN(m, key, 1, max, perSec)
}

func (h *Hub) takeN(m map[string]*bucket, key string, n, max, perSec float64) bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	b := m[key]
	if b == nil {
		if len(m) > 10000 {
			clear(m)
		}
		fresh := newBucket(max, perSec)
		b = &fresh
		m[key] = b
	}
	return b.takeN(n)
}

func (h *Hub) locked(ip string) bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	b := h.fails[ip]
	return b != nil && b.tokens+time.Since(b.last).Seconds()*b.perSec < 1
}

func writeJSON(ctx context.Context, ws *websocket.Conn, v any) error {
	raw, err := json.Marshal(v)
	if err != nil {
		return err
	}
	ctx, cancel := context.WithTimeout(ctx, 30*time.Second)
	defer cancel()
	return ws.Write(ctx, websocket.MessageText, raw)
}

type obj = map[string]any

func errMsg(code string) obj { return obj{"t": "error", "code": code} }

func (h *Hub) ServeWS(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	ip := addrKey(r)
	enter := h.knock(ip, cancel)
	defer enter()

	// Accept refuses browser requests from another origin by default.
	ws, err := websocket.Accept(w, r, nil)
	if err != nil {
		return
	}
	defer ws.CloseNow()
	ws.SetReadLimit(maxFrame)
	fp := ""
	if r.TLS != nil {
		fp = h.mesh.fp
	}
	c, code := h.handshake(ctx, ws, r, fp)
	if code != "" {
		writeJSON(ctx, ws, errMsg(code))
		ws.Close(websocket.StatusPolicyViolation, code)
		return
	}
	if c == nil {
		return
	}
	c.cancel, c.tls = cancel, fp != ""
	enter()
	if c.link {
		h.serveLink(ctx, cancel, c)
		return
	}

	h.mu.Lock()
	old := h.conns[c.id]
	if old == nil && len(h.conns) >= maxConns { // whoever joined last gives way
		last := c
		for _, x := range h.conns {
			if x.since > last.since {
				last = x
			}
		}
		if last == c {
			h.mu.Unlock()
			writeJSON(ctx, ws, errMsg("server_full"))
			ws.Close(websocket.StatusPolicyViolation, "server_full")
			return
		}
		delete(h.conns, last.id)
		last.cancel()
	}
	h.conns[c.id] = c
	h.mu.Unlock()
	if old != nil {
		old.push(errMsg("replaced"))
	}
	defer h.drop(c)
	if h.st.Blocked(c.id) { // the block may have come during the handshake
		return
	}
	h.regroup(c.want)
	if c.want != c.person() { // or it left the list
		writeJSON(ctx, ws, errMsg("device_removed"))
		return
	}
	// Written directly, so that nothing else can reach the phone before it.
	if writeJSON(ctx, ws, obj{"t": "ready", "id": c.id, "name": h.st.Settings().Name, "keepDays": int(h.st.keep.Hours() / 24), "maxBlob": maxBlobSize}) != nil {
		return
	}
	if on := h.st.Settings().Record; on != c.saw { // switched during the handshake
		c.push(obj{"t": "log", "log": recordTerms(on)})
	}
	h.showPresence()
	h.mu.Lock() // nobody comes or goes between the look and the sending
	online := h.visible()
	online[c.person()] = true
	c.push(obj{"t": "presence", "online": slices.Collect(maps.Keys(online))})
	h.mu.Unlock()
	c.poke()
	h.mesh.PeopleChanged()
	signal1(h.mesh.area)

	go h.readLoop(ctx, c, ip)
	go keepAlive(ctx, ws, 20*time.Second, &c.rtt, cancel)
	h.writeLoop(ctx, c)
}

func (h *Hub) drop(c *conn) {
	h.mu.Lock()
	mine := h.conns[c.id] == c
	if mine {
		delete(h.conns, c.id)
	}
	h.mu.Unlock()
	h.meet.leave(c, "left")
	if mine {
		h.st.Seen(c.person())
		h.showPresence()
	}
}

// handshake lets a phone in, or gives the reason why not, which also goes into the security log.
func (h *Hub) handshake(ctx context.Context, ws *websocket.Conn, r *http.Request, fp string) (*conn, string) {
	ip := addrKey(r)
	c, who, code := h.login(ctx, ws, ip, fp)
	switch code {
	case "blocked":
		h.record.Add(Line{Kind: "blocked_try", ID: who.ID, Name: who.Name, IP: ip})
	case "bad_code", "join_closed", "rate_limited", "bad_signature":
		h.record.Add(Line{Kind: code, Name: who.Name, IP: ip})
	}
	if c != nil && !c.link {
		c.addr, _, _ = net.SplitHostPort(r.RemoteAddr)
		h.noteDevice(c, who.Device)
	}
	return c, code
}

// noteDevice records where a person connects from, if the owner keeps that record and the person was told.
func (h *Hub) noteDevice(c *conn, d Device) {
	h.mu.Lock()
	ok := c.told
	h.mu.Unlock()
	if !ok || !h.st.Settings().Record {
		return
	}
	go func() {
		m, _ := h.st.Person(c.id)
		h.record.Add(Line{Kind: "device", ID: c.person(), Name: m.Name, IP: c.addr, MAC: macFor(c.addr), Device: d.clean()})
	}()
}

// recordTerms is what a phone is told about the record, or nil.
func recordTerms(on bool) any {
	if !on {
		return nil
	}
	return terms
}

// SetRecord turns the record of calls and devices on or off and tells everyone who is connected.
// Nothing is recorded about a person before their app answers.
func (h *Hub) SetRecord(on bool) error {
	h.mu.Lock()
	for _, c := range h.conns {
		c.told = false
	}
	h.mu.Unlock()
	if err := h.st.UpdateSettings(func(s *Settings) { s.Record = on }); err != nil {
		return err
	}
	h.record.StopCalls()
	h.broadcast("", obj{"t": "log", "log": recordTerms(on)})
	return nil
}

// setHidden changes whether others can find a connected person.
func (h *Hub) setHidden(c *conn, on bool) {
	h.mu.Lock()
	same := c.hidden == on && !c.many.Load() || h.conns[c.id] != c // or replaced by a newer connection
	h.mu.Unlock()
	if same {
		return
	}
	card, _, ok := h.st.CardOf(c.id)
	if !ok {
		return
	}
	fx, err := h.st.LoginAs(c.id, card, on)
	if err != nil {
		log.Print("hidden: ", err)
		problem("error", "store.hidden", err)
	}
	h.Notify(fx)
	h.regroup(c.person())
	h.showPresence()
}

func (h *Hub) login(ctx context.Context, ws *websocket.Conn, ip, fp string) (_ *conn, who Line, code string) {
	ctx, cancel := context.WithTimeout(ctx, 20*time.Second)
	defer cancel()
	set := h.st.Settings()
	nonce := randomHex(32)
	saw := set.Record
	hello := obj{"t": "hello", "v": protoVersion, "serverId": h.st.id, "name": set.PublicName(), "nonce": nonce, "join": set.Join, "now": now(), "auth": 2, "hide": 1, "req": 1, "dev": 1}
	if saw {
		hello["log"] = terms
	}
	if fp != "" { // never without encryption
		hello["rep"] = obj{"v": 1, "site": set.RepSite}
	}
	if writeJSON(ctx, ws, hello) != nil {
		return nil, who, ""
	}
	_, raw, err := ws.Read(ctx)
	if err != nil {
		return nil, who, ""
	}
	var m clientMsg
	if json.Unmarshal(raw, &m) != nil || m.T != "auth" {
		return nil, who, "bad_request"
	}
	if m.V != protoVersion {
		return nil, who, "bad_version"
	}
	pub := m.Card.check()
	if pub == nil {
		return nil, who, "bad_card"
	}
	signed := authPayload(h.st.id, nonce)
	if m.FP != "" { // the certificate counts, and not what the phone says about it
		signed = authPayloadTLS(h.st.id, nonce, fp)
	}
	if !ed25519.Verify(pub, signed, decodeKey(m.Sig, 64)) {
		return nil, who, "bad_signature"
	}
	id := hex.EncodeToString(pub)
	who = Line{ID: id, Name: m.Card.Name, Device: m.Device}
	if h.st.Blocked(id) {
		return nil, who, "blocked"
	}
	c := &conn{id: id, ip: ip, ws: ws, out: make(chan any, 1024), wake: make(chan struct{}, 1)}
	c.rtt.Store(-1)
	if m.Link == 1 { // nothing else is open to it, so it needs no code
		c.link = true
		return c, who, ""
	}
	var devs *devsEntry
	if len(m.Devs) > 0 {
		if devs = parseDevs(m.Devs); devs == nil {
			return nil, who, "bad_devs"
		}
	}
	acct, code := h.personOf(id, devs)
	if code != "" {
		return nil, who, code
	}
	if h.st.Removed(acct) || devs == nil && !h.st.Listed(id) || devs != nil && acct != id && !devs.List.has(id) {
		return nil, who, "device_removed"
	}
	if who.ID = acct; h.st.Blocked(acct) {
		return nil, who, "blocked"
	}
	old, _ := h.st.Member(acct)
	if !old.Admitted {
		set = h.st.Settings() // the owner may have changed the rules during the handshake
		switch set.Join {
		case "open":
		case "code":
			if h.locked(ip) {
				return nil, who, "rate_limited"
			}
			if subtle.ConstantTimeCompare([]byte(joinProof(nonce, set.JoinCode, m.Card.SignKey)), []byte(m.JoinProof)) != 1 {
				h.take(h.fails, ip, 60, 1)
				return nil, who, "bad_code"
			}
		default:
			return nil, who, "join_closed"
		}
		if !h.take(h.news, ip, newPerHour, newPerHour/3600) {
			return nil, who, "rate_limited"
		}
	}
	if code := h.enter(id, acct, m, devs); code != "" {
		return nil, who, code
	}
	m2, _ := h.st.Member(acct)
	if !old.Admitted {
		h.record.Add(Line{Kind: "joined", ID: acct, Name: m2.Name, IP: ip})
	}
	c.acct.Store(&acct)
	c.want, c.hidden, c.req, c.dev, c.since = acct, m2.Hidden, m.Req == "1", m.Dev == 1, m2.Joined
	c.needV, c.urgent, c.reach = math.MaxUint64, map[string]bool{}, map[string]int{}
	c.saw, c.told = saw, saw && told(m.Log)
	c.roomAfter, c.membersAfter, c.devsAfter = m.RoomAfter, m.MembersAfter, m.DevsAfter
	c.bucket, c.bytes = newBucket(120, 1), newBucket(2*liveBytesSec, liveBytesSec)
	c.live, c.flow = newLiveQueue(), newFlow()
	return c, who, ""
}

// keepAlive measures the round trip and ends a dead connection. It runs beside the writer, so waiting does not hold frames back.
func keepAlive(ctx context.Context, ws *websocket.Conn, every time.Duration, rtt *atomic.Int64, cancel context.CancelFunc) {
	defer cancel()
	for {
		start := time.Now()
		pctx, done := context.WithTimeout(ctx, 20*time.Second)
		err := ws.Ping(pctx)
		done()
		if err != nil {
			return
		}
		rtt.Store(time.Since(start).Milliseconds())
		select {
		case <-ctx.Done():
			return
		case <-time.After(every):
		}
	}
}

func (h *Hub) writeLoop(ctx context.Context, c *conn) {
	inbox := map[string]uint64{} // how far each person's mail was sent on this connection
	control := func(v any) bool {
		if writeJSON(ctx, c.ws, v) != nil {
			return false
		}
		if m := v.(obj); m["code"] == "replaced" || m["code"] == "blocked" || m["code"] == "device_removed" {
			c.ws.Close(websocket.StatusPolicyViolation, m["code"].(string))
			return false
		}
		return true
	}
	frame := func(it liveItem) bool { return it.stale() || writeJSON(ctx, c.ws, it.msg) == nil }
	for {
		ok := true
		video := c.live[liveVideo]
		if !c.flow.open() {
			video = nil // a nil channel is never ready
		}
		// Chat goes first, then call signals, audio and video.
		select {
		case v := <-c.out:
			ok = control(v)
		case <-c.wake:
			ok = h.sendNews(ctx, c, inbox)
		default:
			select {
			case it := <-c.live[liveSignal]:
				ok = frame(it)
			case it := <-c.live[liveAudio]:
				ok = frame(it)
			default:
				select {
				case <-ctx.Done():
					return
				case v := <-c.out:
					ok = control(v)
				case <-c.wake:
					ok = h.sendNews(ctx, c, inbox)
				case it := <-c.live[liveSignal]:
					ok = frame(it)
				case it := <-c.live[liveAudio]:
					ok = frame(it)
				case <-c.flow.wake:
				case it := <-video:
					if !it.stale() {
						c.flow.add(len(it.msg.(obj)["data"].([]byte)))
						ok = frame(it)
					}
				}
			}
		}
		if !ok {
			return
		}
	}
}

func (h *Hub) sendNews(ctx context.Context, c *conn, inbox map[string]uint64) bool {
	if !h.sendUrgent(ctx, c) {
		return false
	}
	members := []Member{}
	if c.dev {
		members = h.st.Members(c.membersAfter)
	} else {
		members = h.st.MembersOld(c.membersAfter)
	}
	for len(members) > 0 {
		n := min(len(members), 50)
		cards := make([]Card, n)
		for i, m := range members[:n] {
			cards[i] = m.Card
			c.membersAfter = max(c.membersAfter, m.Seq)
		}
		members = members[n:]
		page := obj{"t": "members", "list": cards}
		if len(members) == 0 { // only the last page moves the client's cursor
			page["seq"] = c.membersAfter
		}
		if writeJSON(ctx, c.ws, page) != nil {
			return false
		}
	}
	if !h.sendDevs(ctx, c) {
		return false
	}
	send := func(t, id string, cursor uint64) (uint64, bool) {
		items, last := h.st.Pending(id, cursor, 50)
		for _, it := range items {
			m := obj{"t": t, "seq": it.Seq, "env": it.Env}
			if t == "relay" {
				delete(m, "seq") // only the recipient can acknowledge
			}
			if writeJSON(ctx, c.ws, m) != nil {
				return 0, false
			}
		}
		if len(items) == 50 {
			c.poke()
		}
		return last, true
	}
	ok := true
	if inbox[c.id], ok = send("env", c.id, inbox[c.id]); !ok {
		return false
	}
	if c.roomAfter, ok = send("room", "", c.roomAfter); !ok {
		return false
	}
	h.mu.Lock()
	var carry []string
	for id, until := range c.proxy {
		if until > now() {
			carry = append(carry, id)
		}
	}
	h.mu.Unlock()
	for _, id := range carry {
		if inbox[id], ok = send("relay", id, inbox[id]); !ok {
			return false
		}
	}
	return true
}

// setProxy lets a phone carry mail for people out of Wi-Fi reach, each with their signed consent.
func (h *Hub) setProxy(c *conn, list []proxyFor, ip string) {
	if len(list) > maxProxy {
		c.push(errMsg("bad_request"))
		return
	}
	next := map[string]int64{}
	for _, p := range list {
		pub := p.Card.check()
		id := hex.EncodeToString(pub)
		refuse := func(code string) { c.push(obj{"t": "error", "code": code, "who": id}) }
		if pub == nil || p.Until > now()+maxProxyTime || p.Until <= now() || !ed25519.Verify(pub, proxyPayload(c.id, p.Until), decodeKey(p.Sig, 64)) {
			refuse("bad_proxy")
			continue
		}
		if h.st.Blocked(id) {
			refuse("blocked_sender")
			continue
		}
		if h.st.Removed(id) {
			refuse("device_removed")
			continue
		}
		if _, _, known := h.st.CardOf(id); !known {
			if h.st.Settings().Join != "open" {
				refuse("join_closed")
				continue
			}
			if !h.take(h.news, ip, newPerHour, newPerHour/3600) {
				refuse("slow_down")
				continue
			}
		}
		fx, err := h.st.Login(id, p.Card)
		if err != nil {
			refuse(publicErr(err))
			continue
		}
		h.Notify(fx)
		next[id] = p.Until
	}
	h.mu.Lock()
	c.proxy = next
	h.mu.Unlock()
	c.poke()
}

// carriedAck accepts "I received it", signed by the recipient and brought by any phone.
func (h *Hub) carriedAck(c *conn, m clientMsg) {
	if !h.signedAck(m.Key, m.Sig) {
		c.push(errMsg("bad_proxy"))
	}
}

func (h *Hub) signedAck(key, sig string) bool {
	to, _, _ := strings.Cut(key, "|")
	pub, err := hex.DecodeString(to)
	if err != nil || len(pub) != 32 || len(key) != 162 || !ed25519.Verify(pub, ackPayload(key), decodeKey(sig, 64)) {
		return false
	}
	fx, err := h.st.AckKey(key)
	if err != nil {
		log.Print("ack: ", err)
		problem("error", "store.ack", err)
	}
	h.Notify(fx)
	return true
}

func (h *Hub) readLoop(ctx context.Context, c *conn, ip string) {
	defer c.cancel()
	for {
		_, raw, err := c.ws.Read(ctx)
		if err != nil {
			return
		}
		var m clientMsg
		if json.Unmarshal(raw, &m) != nil {
			return
		}
		if h.onLink(c, m) {
			continue
		}
		switch m.T {
		case "send":
			if c.many.Load() && c.bucket.max < 600 { // one message goes to every device of both people
				c.bucket = newBucket(600, 5)
			} else if !c.many.Load() && c.bucket.max > 120 {
				c.bucket = newBucket(120, 1)
			}
			h.send(c, m.Env)
		case "devs.get":
			if c.bucket.take() && personRe.MatchString(m.ID) {
				h.getDevs(c, m.ID)
			}
		case "merge.put", "merge.stop":
			if c.bucket.take() {
				h.onMerge(c, &mergeItem{m.Merge, m.Stop})
			}
		case "devs.put":
			if c.bucket.take() {
				h.onDevs(c, raw)
			}
		case "ack":
			fx, err := h.st.Ack(c.id, m.Seq)
			if err != nil {
				log.Print("ack: ", err)
				problem("error", "store.ack", err)
			}
			h.Notify(fx)
		case "log.ok":
			if told(m.Log) && h.st.Settings().Record {
				h.mu.Lock()
				before := c.told
				c.told = true
				h.mu.Unlock()
				if !before {
					h.noteDevice(c, m.Device)
				}
			}
		case "hide":
			if c.bucket.take() {
				h.setHidden(c, m.On)
			}
		case "report":
			if c.tls && !h.st.Blocked(c.id) {
				c.push(h.onReport(c, raw))
			}
		case "got":
			c.flow.got(m.N)
		case "live":
			h.onLive(c, m)
		case "path":
			if c.bucket.take() {
				h.onPath(c, m.To)
			}
		case "proxy":
			var list []proxyFor
			if json.Unmarshal(m.List, &list) != nil {
				return
			}
			if c.bucket.take() {
				h.setProxy(c, list, ip)
			}
		case "ack.for":
			h.carriedAck(c, m)
		case "blob.new":
			reply := obj{"t": "blob.ticket", "req": string(m.Req)}
			if m.Size <= 0 || m.Size > maxBlobSize {
				reply["error"] = "too_large"
			} else if !c.bucket.take() {
				reply["error"] = "slow_down"
			} else if id, err := h.st.NewBlob(c.person(), c.id, m.Size); err != nil {
				reply["error"] = publicErr(err)
			} else {
				reply["id"] = id
			}
			c.push(reply)
		}
	}
}

func publicErr(err error) string {
	switch err {
	case errUnknownRecipient, errQueueFull, errStorageFull:
		return err.Error()
	}
	log.Print("store: ", err)
	problem("error", "store.write", err)
	return "server_error"
}

func (h *Hub) send(c *conn, b64 string) {
	raw, err := base64.StdEncoding.DecodeString(b64)
	var env *Envelope
	if err == nil {
		env, err = parseEnvelope(raw)
	}
	if err != nil {
		c.push(errMsg("bad_envelope"))
		return
	}
	id, to := hex.EncodeToString(env.ID[:]), hex.EncodeToString(env.To[:])
	refuse := func(code string) { c.push(obj{"t": "error", "code": code, "id": id, "to": to}) }
	fx, code := h.accept(raw, env, c.ip, c.bucket.take)
	if code != "" {
		refuse(code)
		return
	}
	c.push(obj{"t": "stored", "id": id, "to": to})
	h.Notify(fx)
}

// clockVote records whether a sender's clock is far ahead of this computer's. It returns true when
// several people agree on that and outnumber the rest: then it is this computer whose clock is wrong,
// as on a small board that lost power, and refusing everyone's messages would be the greater harm.
func (h *Hub) clockVote(from string, ahead bool) bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	if len(h.clock) > 2000 {
		clear(h.clock)
	}
	h.clock[from] = ahead
	if h.st != nil && h.st.Newcomer(from) {
		return false // the owner is told, and people who are known decide
	}
	odd, all := 0, 0
	for id, x := range h.clock {
		if h.st != nil && h.st.Newcomer(id) {
			continue
		}
		all++
		if x {
			odd++
		}
	}
	return odd >= 3 && odd > all/2
}

// clockOdd counts the people whose clock is far ahead of this computer's.
func (h *Hub) clockOdd() int {
	h.mu.Lock()
	defer h.mu.Unlock()
	n := 0
	for _, x := range h.clock {
		if x {
			n++
		}
	}
	return n
}

// accept applies the same rules to an envelope whichever way it came: Wi-Fi, cable, Bluetooth or radio.
// src is the address or the radio that brought it.
func (h *Hub) accept(raw []byte, env *Envelope, src string, rate func() bool) (Effects, string) {
	from := hex.EncodeToString(env.From[:])
	acct := h.st.Account(from)
	n := uint64(now())
	const day = 86400000
	known := h.st.Known(env)
	need := false
	if q, ok := needOf("", env); ok && !known && !h.st.Blocked(from) && env.Created <= n+day && env.Created+uint64(env.TTL)*1000+day >= n {
		need = h.needAllowed(q, src)
	}
	ahead := env.Created > n+day
	switch {
	case !h.clockVote(from, ahead) && ahead:
		return Effects{}, "bad_time"
	case env.Created+uint64(env.TTL)*1000+day < n:
		return Effects{}, "expired"
	case h.st.Blocked(from):
		return Effects{}, "blocked_sender"
	case need: // has an allowance of its own
	case !rate(), env.Type == envRoom && !h.takeAll(h.rooms, both(from, acct), 1, 10, 10.0/60):
		return Effects{}, "slow_down"
	}
	fresh := !known && !need && h.st.Newcomer(from)
	if size := h.st.LogSize(); !known && !need && size > h.st.maxLog && len(raw) > smallEnvelope || fresh && size > h.st.maxLog+1<<30 {
		return Effects{}, "storage_full" // text has room for longer, and from people who are known always
	}
	if fresh && !h.takeN(h.sizes, "new "+src, float64(len(raw)), newBurst, newPerSec) {
		return Effects{}, "slow_down"
	}
	// Every server of the neighbourhood keeps a copy for days, so size matters more than count.
	// A repeat costs nothing: it is not stored again, and a carrier must not use up the sender's share.
	if !known && !need && !h.takeAll(h.sizes, both(from, acct), float64(len(raw)), sizeBurst, sizePerSec) {
		return Effects{}, "slow_down"
	}
	fx, err := h.st.Submit(raw, env, nearBy(src))
	if err != nil {
		return fx, publicErr(err)
	}
	return fx, ""
}

// Notify wakes the phones and neighbouring servers that a write concerns.
func (h *Hub) Notify(fx Effects) {
	if fx.Devs {
		h.regroup("")
	}
	h.mu.Lock()
	for _, id := range fx.Gone {
		if c := h.conns[id]; c != nil {
			c.push(errMsg("device_removed"))
		}
	}
	for id, c := range h.conns {
		wake := fx.Room || fx.Devs && c.dev || len(fx.Urgent) > 0 || fx.Members || fx.Inbox[id]
		for who := range c.proxy {
			wake = wake || fx.Inbox[who]
		}
		if wake {
			c.poke()
		}
	}
	h.mu.Unlock()
	if fx.Devs {
		h.showPresence()
	}
	if h.bridge != nil {
		h.bridge.Notify(fx)
	}
	if h.radios != nil && (fx.Room || fx.Reqs || len(fx.Inbox) > 0) {
		h.radios.Notify()
	}
	if len(fx.Urgent) > 0 && h.mesh != nil {
		h.mesh.passUrgent(fx)
	}
	if fx.Reqs {
		signal1(h.reach)
	}
	if fx.Log && h.mesh != nil {
		h.mesh.Changed()
	}
}

func (h *Hub) broadcast(except string, v any) {
	h.mu.Lock()
	defer h.mu.Unlock()
	for id, c := range h.conns {
		if id != except {
			c.push(v)
		}
	}
}

// Visible is Online without those who do not want to be found.
func (h *Hub) Visible() map[string]bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	return h.visible()
}

// People is everyone who is connected with some device.
func (h *Hub) People() map[string]bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	out := map[string]bool{}
	for _, c := range h.conns {
		out[c.person()] = true
	}
	return out
}

func (h *Hub) Online() map[string]bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	out := map[string]bool{}
	for id := range h.conns {
		out[id] = true
	}
	return out
}

// Block stops a person on this server only, and replaces the join code they knew.
func (h *Hub) Block(id string) error {
	id = h.st.Root(id)
	if err := h.st.SetBlocked(id, true); err != nil {
		return err
	}
	if err := h.st.UpdateSettings(func(s *Settings) { s.JoinCode = newCode(12) }); err != nil {
		return err
	}
	m, _ := h.st.Member(id)
	h.record.Add(Line{Kind: "blocked", ID: id, Name: m.Name})
	h.mu.Lock()
	defer h.mu.Unlock()
	for _, c := range h.conns {
		if c.person() == id {
			c.push(errMsg("blocked"))
		}
	}
	return nil
}
