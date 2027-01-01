package main

import (
	"context"
	"crypto/aes"
	"crypto/cipher"
	"encoding/base64"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"log"
	"math"
	"net/http"
	"slices"
	"sync"
	"sync/atomic"
	"time"

	"github.com/coder/websocket"
)

// Calls of a person on this computer (PROTOCOL.md, "What a call contains"). The program signs, seals and measures. The
// page has the microphone, the camera, the codecs and the loudspeaker.

const (
	frameSignal = 0
	frameAudio  = 1
	frameVideo  = 2
	frameReport = 3

	levelChat  = 0
	levelVoice = 1
	levelVideo = 2

	callRings  = 45_000
	callOld    = 60_000 // older offers do not ring
	callLost   = 60_000 // without a sign of the other side
	callSettle = 5_000
	callBack   = 32 << 10 // video that may be on its way
	partMax    = 15 << 10
	pictureMax = 255 * partMax
	liveMax    = 16 << 10
)

var (
	levelNames = []string{"chat", "voice", "video"}
	videoRates = []int{150, 300, 600}
)

func levelOf(s string) int { return max(0, slices.Index(levelNames, s)) }

// ---- frames ----

type frameKey struct {
	aead cipher.AEAD
	next [4]uint64
	top  [4]int64
	seen [4]map[int64]bool
}

type frame struct {
	kind byte
	seq  int64
	ms   uint32
	data []byte
}

func newFrameKey(key []byte) *frameKey {
	b, err := aes.NewCipher(key)
	if err != nil {
		panic(err)
	}
	g, err := cipher.NewGCM(b)
	if err != nil {
		panic(err)
	}
	k := &frameKey{aead: g, top: [4]int64{-1, -1, -1, -1}}
	for i := range k.seen {
		k.seen[i] = map[int64]bool{}
	}
	return k
}

func frameNonce(head []byte) []byte { return append([]byte{head[0], 0, 0, 0}, head[1:9]...) }

func (k *frameKey) seal(kind byte, ms int64, data []byte) []byte {
	head := binary.BigEndian.AppendUint64([]byte{kind}, k.next[kind])
	k.next[kind]++
	return k.aead.Seal(head[:9:9], frameNonce(head), append(binary.BigEndian.AppendUint32(nil, uint32(ms)), data...), head)
}

// open refuses what was changed, what came before, and what is very late.
func (k *frameKey) open(b []byte) *frame {
	if len(b) < 9+4+16 || b[0] < frameAudio || b[0] > frameReport {
		return nil
	}
	kind, n := b[0], binary.BigEndian.Uint64(b[1:])
	const window = 1024
	if n > math.MaxInt64 || int64(n) <= k.top[kind]-window || k.seen[kind][int64(n)] {
		return nil
	}
	plain, err := k.aead.Open(nil, frameNonce(b), b[9:], b[:9])
	if err != nil {
		return nil
	}
	seq := int64(n)
	if k.seen[kind][seq] = true; seq > k.top[kind] {
		if k.top[kind] = seq; len(k.seen[kind]) > 2*window {
			for s := range k.seen[kind] {
				if s <= seq-window {
					delete(k.seen[kind], s)
				}
			}
		}
	}
	return &frame{kind, seq, binary.BigEndian.Uint32(plain), plain[4:]}
}

func splitPicture(n uint32, b []byte) (out [][]byte) {
	if len(b) == 0 || len(b) > pictureMax {
		return nil
	}
	count := (len(b) + partMax - 1) / partMax
	for i := range count {
		out = append(out, append(append(binary.BigEndian.AppendUint32(nil, n), byte(i), byte(count)), b[i*partMax:min(len(b), (i+1)*partMax)]...))
	}
	return
}

// pictures puts pictures together again. After a gap nothing comes out until one that decodes by itself.
type pictures struct {
	n, last int64
	parts   [][]byte
	size    int
	need    bool // a whole picture
}

func newPictures() *pictures { return &pictures{n: -1, last: -1, need: true} }

func (p *pictures) add(b []byte) (picture []byte, whole bool) {
	if len(b) < 7 {
		return
	}
	n, i, count := int64(binary.BigEndian.Uint32(b)), int(b[4]), int(b[5])
	if i >= count || n < p.n || n <= p.last {
		return
	}
	if n > p.n {
		p.n, p.parts, p.size = n, make([][]byte, count), 0
	}
	if len(p.parts) != count || p.parts[i] != nil {
		return
	}
	p.parts[i] = b[6:]
	if p.size++; p.size < count {
		return
	}
	for _, x := range p.parts {
		picture = append(picture, x...)
	}
	if n != p.last+1 {
		p.need = true
	}
	p.last, p.parts = n, make([][]byte, count)
	whole = hasIDR(picture)
	if p.need && !whole {
		return nil, false
	}
	p.need = false
	return
}

// hasIDR looks for a part of an H.264 picture that needs no other.
func hasIDR(b []byte) bool {
	for i := 0; i+3 < len(b); i++ {
		if b[i] == 0 && b[i+1] == 0 && b[i+2] == 1 && b[i+3]&31 == 5 {
			return true
		}
	}
	return false
}

// ---- measuring ----

type arrival struct {
	at      int64
	kind    byte
	seq     int64
	transit int64
	bytes   int
}

type arrivals struct{ all []arrival }

type measure struct {
	loss   float64
	late   int64
	kbps   int
	frames int
}

func (a *arrivals) note(f *frame, bytes int, at int64) {
	a.all = append(a.all, arrival{at, f.kind, f.seq, at - int64(f.ms), bytes})
	i := 0
	for a.all[i].at < at-30_000 {
		i++
	}
	a.all = a.all[i:]
}

func (a *arrivals) over(span int64, kind byte, at int64) (m measure) {
	best, low, high, late, timed, bytes := int64(math.MaxInt64), int64(math.MaxInt64), int64(-1), int64(0), int64(0), 0
	for _, x := range a.all {
		if x.kind != frameVideo {
			best = min(best, x.transit)
		}
	}
	for _, x := range a.all {
		if x.at <= at-span {
			continue
		}
		if bytes += x.bytes; x.kind == kind {
			low, high, m.frames = min(low, x.seq), max(high, x.seq), m.frames+1
		}
		if x.kind != frameVideo {
			late, timed = late+x.transit-best, timed+1
		}
	}
	if m.frames > 0 {
		m.loss = 1 - float64(m.frames)/float64(high-low+1)
	}
	if timed > 0 {
		m.late = late / timed
	}
	m.kbps = int(int64(bytes) * 8 / span)
	return
}

// picker chooses what the path can carry: down at once, up by one step after ten steady seconds.
type picker struct {
	level   int
	good    int64
	wait    int64
	climbed int64
	broken  bool // it stopped with the link, not because the link was weak
}

const pickUp = 10_000

func newPicker(start int) picker {
	return picker{level: start, good: -1, wait: pickUp, climbed: math.MinInt64 / 2}
}

func (p *picker) update(loss float64, late, silent, at int64) {
	fits := levelChat
	switch {
	case silent > 5000:
	case loss < .05 && late < 250:
		fits = levelVideo
	case loss < .20 && late < 800:
		fits = levelVoice
	}
	if silent > 5000 {
		p.broken = p.broken || p.level >= levelVoice
	} else if p.broken {
		if p.broken = false; fits >= levelVoice && p.level < levelVoice {
			p.level, p.good = levelVoice, -1
			return
		}
	}
	switch {
	case fits < p.level:
		if at-p.climbed < 20_000 { // it just failed there, so the next try waits longer
			p.wait = min(p.wait*2, 160_000)
		} else {
			p.wait = pickUp
		}
		p.level, p.good = fits, -1
	case fits > p.level:
		if p.good < 0 {
			p.good = at
		}
		if at-p.good >= p.wait {
			p.level, p.climbed, p.good = p.level+1, at, -1
		}
	default:
		p.good = -1
	}
}

// ---- a call ----

type call struct {
	id, who    string // who is the account
	name       string
	dev        string   // the device that takes part
	devs       []string // those that were called
	off        map[string]bool
	busy       map[string]bool
	out, video bool
	phase      string // dial, ring, in, on
	key        []byte
	sealer     *frameKey
	opener     *frameKey
	born       int64
	started    int64
	cap        int
	both       int
	theirs     int
	pick       picker
	stats      arrivals
	joiner     *pictures
	repIn      int64
	repOut     int64
	heard      bool
	pictures   uint32
	skipping   bool
	kbps       int
	kbpsAt     int64
	page       *callPage
	loud       bool // the system has to ring
	shown      obj  // the last view, so that only changes are told
}

func (c *call) mine() int { return min(c.pick.level, c.cap, c.both) }
func (c *call) level() int {
	if c.phase != "on" {
		return levelChat
	}
	return min(c.mine(), c.theirs)
}

func (c *call) view() obj {
	kbps := 0
	if c.level() == levelVideo {
		kbps = c.kbps
	}
	return obj{"id": c.id, "who": c.who, "name": c.name, "out": c.out, "video": c.video, "phase": c.phase, "level": c.level(), "possible": min(c.pick.level, c.both), "cap": c.cap, "started": c.started, "kbps": kbps}
}

// callPage is the page that has the microphone.
type callPage struct {
	out  chan any // []byte is media, anything else JSON
	stop context.CancelFunc
}

func (p *callPage) send(v any) bool {
	if p == nil {
		return false
	}
	select {
	case p.out <- v:
		return true
	default:
		return false
	}
}

// calls is what goes on now. Its lock is held only for moments and never while waiting for the account's, because
// sound must not wait for the disk.
type calls struct {
	mu    sync.Mutex
	now   *call
	done  []string
	do    []func() // needs the account, which the worker locks for it
	kick  chan struct{}
	in    chan liveIn
	srv   atomic.Pointer[server]
	tell  func(what string)
	open  func() bool // whether a page is open. It opens one if not
	sound func()      // of the system: a browser is silent in a page that was only just opened
}

type liveIn struct {
	from string
	data []byte
}

func newCalls() *calls {
	return &calls{tell: func(string) {}, open: func() bool { return true }, sound: func() {}, kick: make(chan struct{}, 1), in: make(chan liveIn, 64)}
}

func (l *calls) later(f func()) { l.do = append(l.do, f); signal1(l.kick) }

func (l *calls) isDone(id string) bool { return slices.Contains(l.done, id) }
func (l *calls) end1(id string) {
	if l.done = append(l.done, id); len(l.done) > 200 {
		l.done = l.done[1:]
	}
}

// media sends a frame if there is room. The line of a server is long, and late sound is worth nothing.
func (l *calls) media(to string, p int, data []byte) {
	s := l.srv.Load()
	if s == nil || len(s.out) > 100 {
		return
	}
	select {
	case s.out <- obj{"t": "live", "to": to, "p": p, "data": text64(data)}:
		if p == 2 {
			s.vSent.Add(int64(len(data)))
		}
	default:
	}
}

func (l *calls) backlog() int64 {
	if s := l.srv.Load(); s != nil {
		return s.vSent.Load() - s.vGot.Load()
	}
	return math.MaxInt64
}

// live is called for each frame that a server brings, outside the account's lock.
func (l *calls) live(s *server, m serverMsg) {
	switch {
	case m.T == "got":
		s.vGot.Store(int64(min(m.N, 1<<62)))
		return
	case m.T == "error":
		l.away(m.To)
		return
	}
	data, err := base64.StdEncoding.DecodeString(m.Data)
	if err != nil {
		return
	}
	if m.P == 2 {
		s.vHere += int64(len(data))
		s.tell(obj{"t": "got", "n": s.vHere})
	}
	if len(data) == 0 || len(data) > liveMax {
		return
	}
	if data[0] == frameSignal {
		select {
		case l.in <- liveIn{m.From, data[1:]}:
		default:
		}
		return
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	c := l.now
	if c == nil || c.phase != "on" || c.dev != m.From || c.opener == nil {
		return
	}
	f := c.opener.open(data)
	if f == nil {
		return
	}
	c.heard = true
	at := now()
	c.stats.note(f, len(data), at)
	switch f.kind {
	case frameAudio:
		if c.level() >= levelVoice {
			c.page.send(append(binary.BigEndian.AppendUint64([]byte{frameAudio}, uint64(f.seq)), f.data...))
		}
	case frameVideo:
		if p, whole := c.joiner.add(f.data); p != nil && c.level() == levelVideo {
			flag := byte(0)
			if whole {
				flag = 1
			}
			if !c.page.send(append([]byte{frameVideo, flag}, p...)) {
				c.joiner.need = true
			}
		}
	case frameReport:
		var r struct {
			Loss  float64 `json:"loss"`
			Late  float64 `json:"late"`
			Level string  `json:"level"`
			Key   bool    `json:"key"`
		}
		if json.Unmarshal(f.data, &r) != nil {
			return
		}
		c.repIn, c.theirs = at, levelOf(r.Level)
		if r.Key {
			c.skipping = true
			c.page.send(obj{"whole": true})
		}
		if r.Loss > .02 || r.Late > 120 {
			c.slower(at)
		} else if i := slices.Index(videoRates, c.kbps); at-c.kbpsAt > 10_000 && i < len(videoRates)-1 {
			c.kbps, c.kbpsAt = videoRates[i+1], at
		}
		l.publish()
	}
}

func (c *call) slower(at int64) {
	if i := slices.Index(videoRates, c.kbps); at-c.kbpsAt >= 2000 && i > 0 {
		c.kbps, c.kbpsAt = videoRates[i-1], at
	}
}

// fromPage takes what the microphone and the camera gave.
func (l *calls) fromPage(p *callPage, b []byte) {
	l.mu.Lock()
	defer l.mu.Unlock()
	c := l.now
	if c == nil || c.page != p || c.phase != "on" || len(b) < 2 {
		return
	}
	at := now()
	switch {
	case b[0] == frameAudio && c.level() >= levelVoice && len(b) < 2000:
		l.media(c.dev, 1, c.sealer.seal(frameAudio, at-c.born, b[1:]))
	case b[0] == frameVideo && c.level() == levelVideo && len(b) > 2:
		if l.backlog() > callBack { // left out rather than late, and then on from a whole picture
			if !c.skipping {
				c.skipping = true
				c.slower(at)
				l.publish()
			}
			return
		}
		if c.skipping {
			if b[1] != 1 {
				c.page.send(obj{"whole": true})
				return
			}
			c.skipping = false
		}
		parts := splitPicture(c.pictures, b[2:])
		if parts != nil {
			c.pictures++
		}
		for _, x := range parts {
			l.media(c.dev, 2, c.sealer.seal(frameVideo, at-c.born, x))
		}
	}
}

func (l *calls) publish() {
	c := l.now
	if c == nil {
		l.tell("call")
		return
	}
	v := c.view()
	same := c.shown != nil
	for k := range v {
		same = same && c.shown[k] == v[k]
	}
	if !same {
		c.shown = v
		c.page.send(obj{"v": v})
		l.tell("call")
	}
}

// ---- signals ----

func (u *User) signal(l *calls, c *call, to, op string) {
	body := obj{"k": "call", "op": op, "call": c.id}
	if op == "offer" || op == "accept" {
		body["key"], body["max"] = text64(c.key), levelNames[levelVoice]
		if op == "offer" && c.video || op == "accept" && c.both == levelVideo {
			body["max"] = levelNames[levelVideo]
		}
	}
	l.later(func() {
		s := l.srv.Load()
		if s == nil {
			return
		}
		n := uint64(0)
		if o := u.theirs(c.who); o != nil {
			n = o.N
		}
		raw, err := u.sealFor(60, envPrivate, to, u.as(body, to, "", n), hex16(), now())
		if err != nil || len(raw) >= liveMax {
			log.Print("call: ", err)
			problem("error", "call.seal", err)
			return
		}
		s.tell(obj{"t": "live", "to": to, "p": 0, "data": text64(append([]byte{frameSignal}, raw...))})
	})
}

func (l *calls) finish(u *User, why string) {
	c := l.now
	if c == nil {
		return
	}
	l.now = nil
	l.end1(c.id)
	c.page.send(obj{"end": why, "out": c.out, "began": c.started > 0})
	l.publish()
	at := now()
	l.later(func() {
		if c.out && c.started == 0 && (why == "none" || why == "away" || why == "over") {
			if err := u.say(c.who, obj{"k": "missed", "call": c.id}, message{Kind: "missed"}); err != nil {
				log.Print("missed call: ", err)
				problem("error", "call.missed", err)
			}
			return
		}
		m := &message{ID: c.id[:32], Chat: c.who, From: c.who, At: min(at, max(c.started, c.born)), Mine: c.out, Kind: "call", Old: true, Why: why}
		if c.out {
			m.From = u.acct()
		}
		if c.started > 0 {
			m.MS = max(1000, at-c.started)
		} else if !c.out && why != "over" { // the other side sends a message about it
			return
		}
		u.add(m, nil)
	})
}

func (l *calls) hangUp(u *User) {
	c := l.now
	if c == nil {
		return
	}
	switch {
	case c.phase == "in":
		u.signal(l, c, c.dev, "reject")
	case c.phase == "on":
		u.signal(l, c, c.dev, "end")
	default:
		for _, d := range c.devs {
			u.signal(l, c, d, "end")
		}
	}
	l.finish(u, "over")
}

// away means that the server does not know where a device is.
func (l *calls) away(dev string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if c := l.now; c != nil && c.out && c.phase == "dial" && slices.Contains(c.devs, dev) {
		c.off[dev] = true
		signal1(l.kick)
	}
}

var errNoCall = errors.New("call_over")

// dial calls every device of a person. The first that accepts takes part.
func (u *User) dial(who string, best int, page *callPage) error {
	l := u.calls
	u.mu.Lock()
	defer u.mu.Unlock()
	card := u.cardOf(who)
	switch {
	case u.own.Gone:
		return errors.New("removed")
	case !hexID(who, 32) || u.isMe(who):
		return errIn
	case card == nil:
		return errors.New("unknown_recipient")
	case u.bar(who) == "blocked":
		return errors.New("blocked_by_me")
	case l.srv.Load() == nil:
		return errors.New("call_server")
	case u.linked() && u.theirs(who) == nil: // their app would take this device for a stranger
		return errors.New("call_old")
	}
	devs := []string{who}
	if d := u.theirs(who); d != nil && now()-d.TS < listOld {
		for _, x := range u.devsOf(d) {
			if u.cardOf(x) != nil {
				devs = append(devs, x)
			}
		}
	}
	if !u.isOK(who) { // whoever I call may answer
		u.accept(who)
		u.shareWho(who)
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.now != nil {
		return errors.New("in_call")
	}
	c := newCall(randomHex(16), who, u.nameOf(who), true, best == levelVideo)
	c.phase, c.devs, c.page = "dial", devs, page
	if !c.video {
		c.cap = levelVoice
	}
	l.now = c
	for _, d := range devs {
		u.signal(l, c, d, "offer")
	}
	l.publish()
	return nil
}

func newCall(id, who, name string, out, video bool) *call {
	key := randomBytes(32)
	return &call{id: id, who: who, name: name, out: out, video: video, key: key, sealer: newFrameKey(key), born: now(), cap: levelVideo, both: levelVoice, joiner: newPictures(), skipping: true, kbps: 300, off: map[string]bool{}, busy: map[string]bool{}}
}

func (l *calls) activate(u *User, c *call) {
	at := now()
	c.phase, c.started, c.repIn = "on", at, at
	c.pick, c.theirs = newPicker(c.both), c.both // what was agreed; the measurements correct it within seconds
	l.report(c, at)
	l.publish()
}

func (l *calls) accept(u *User, id string, best int, page *callPage) error {
	l.mu.Lock()
	defer l.mu.Unlock()
	c := l.now
	if c == nil || c.id != id || c.phase != "in" {
		return errNoCall
	}
	c.page, c.both = page, min(best, c.both)
	l.activate(u, c)
	u.signal(l, c, c.dev, "accept")
	return nil
}

// takeSignal reads a signal of somebody. A stranger's call does not ring and gets no answer.
func (u *User) takeSignal(x liveIn) {
	var s struct {
		Op   string `json:"op"`
		Call string `json:"call"`
		Key  string `json:"key"`
		Max  string `json:"max"`
	}
	l := u.calls
	u.mu.Lock()
	env, err := parseEnvelope(x.data)
	if err != nil || env.Type != envPrivate || hex.EncodeToString(env.From[:]) != x.from || hex.EncodeToString(env.To[:]) != u.id || u.isMe(x.from) || u.bar(x.from) != "" {
		u.mu.Unlock()
		return
	}
	p := u.unseal(env, x.data)
	if p == nil || p.K != "call" || json.Unmarshal(p.raw, &s) != nil || !hexID(s.Call, 16) || s.Op == "offer" && u.set.Hidden {
		u.mu.Unlock()
		return
	}
	who, wait, ok := u.account(x.from, p) // an offer comes again while a list is on its way
	if !ok || wait || !u.isOK(who) || u.own.Gone {
		u.mu.Unlock()
		return
	}
	u.learn(p.Card, x.from)
	u.knownBy(x.from, p)
	name, me := u.nameOf(who), u.acct()
	u.mu.Unlock()

	l.mu.Lock()
	defer l.mu.Unlock()
	c, key, best, at := l.now, decodeKey(s.Key, 32), levelVoice, now()
	if s.Max == levelNames[levelVideo] {
		best = levelVideo
	}
	mine := c != nil && c.id == s.Call && c.out && slices.Contains(c.devs, x.from)
	switch s.Op {
	case "offer":
		if key == nil || l.isDone(s.Call) || at-int64(env.Created) > callOld || int64(env.Created) > at+callOld {
			return
		}
		incoming := func() *call {
			c := newCall(s.Call, who, name, false, best == levelVideo)
			c.phase, c.dev, c.opener, c.both = "in", x.from, newFrameKey(key), best
			return c
		}
		switch {
		case c != nil && c.id == s.Call: // our answer was lost
			if c.out || c.dev != x.from {
				return
			}
			if c.phase == "on" {
				u.signal(l, c, x.from, "accept")
			} else if l.open() {
				u.signal(l, c, x.from, "ringing")
			}
		case c != nil && c.out && c.phase != "on" && c.who == who: // both called: the call of the smaller identity stays
			if who > me {
				return
			}
			l.end1(c.id)
			for _, d := range c.devs {
				if d != x.from {
					u.signal(l, c, d, "taken")
				}
			}
			n := incoming()
			n.page, n.cap, n.both = c.page, c.cap, min(n.both, c.cap)
			l.now = n
			l.activate(u, n)
			u.signal(l, n, x.from, "accept")
		case c != nil:
			u.signal(l, newCall(s.Call, who, name, false, false), x.from, "busy")
		default:
			c = incoming()
			l.now = c
			if c.loud = !l.open(); c.loud {
				l.sound()
			} else {
				u.signal(l, c, x.from, "ringing")
			}
			l.publish()
			l.tell("ring")
		}
	case "ringing":
		if mine && c.phase == "dial" {
			c.phase = "ring"
			l.publish()
		}
	case "accept":
		if !mine || key == nil {
			return
		}
		if c.phase == "on" {
			if c.dev != x.from {
				u.signal(l, c, x.from, "taken")
			}
			return
		}
		c.dev, c.opener, c.both = x.from, newFrameKey(key), levelVoice
		if c.video {
			c.both = best
		}
		for _, d := range c.devs {
			if d != x.from {
				u.signal(l, c, d, "taken")
			}
		}
		l.activate(u, c)
	case "reject":
		if mine && c.phase != "on" {
			for _, d := range c.devs {
				if d != x.from {
					u.signal(l, c, d, "taken")
				}
			}
			l.finish(u, "no")
		}
	case "busy":
		if mine && c.phase != "on" {
			c.busy[x.from] = true
			signal1(l.kick)
		}
	case "end", "taken":
		if c == nil || c.id != s.Call || c.phase == "on" && c.dev != x.from || c.out && !slices.Contains(c.devs, x.from) || !c.out && c.dev != x.from {
			return
		}
		switch {
		case s.Op == "taken" && c.out:
		case s.Op == "taken":
			l.finish(u, "taken")
		case c.phase == "on":
			l.finish(u, "over")
		case !c.out:
			l.finish(u, "none")
		}
	}
}

func (l *calls) measured(c *call, at int64) measure {
	if c.level() >= levelVoice {
		if m := c.stats.over(3000, frameAudio, at); m.frames > 0 {
			return m
		}
	}
	return c.stats.over(10_000, frameReport, at) // two reports in three seconds say little
}

func (l *calls) report(c *call, at int64) {
	m := l.measured(c, at)
	c.repOut = at
	o := obj{"loss": math.Round(m.loss*1000) / 1000, "late": m.late, "kbps": m.kbps, "level": levelNames[c.mine()]}
	if c.level() == levelVideo && c.joiner.need {
		o["key"] = true
	}
	b, _ := json.Marshal(o)
	l.media(c.dev, 1, c.sealer.seal(frameReport, at-c.born, b))
}

// beat runs once a second.
func (l *calls) beat(u *User) {
	l.mu.Lock()
	defer l.mu.Unlock()
	c, at := l.now, now()
	if c == nil {
		return
	}
	age := at - c.born
	switch c.phase {
	case "dial", "ring":
		if age >= callRings {
			for _, d := range c.devs {
				u.signal(l, c, d, "end")
			}
			l.finish(u, "none")
		} else if age/1000%2 == 0 { // every device until it answers, because not all may have heard
			if c.phase == "dial" || len(c.devs) > 1 && age < 10_000 {
				for _, d := range c.devs {
					u.signal(l, c, d, "offer")
				}
			}
		}
	case "in":
		if age >= callRings+5000 {
			l.finish(u, "none")
		} else if c.loud && age/1000%3 == 0 {
			l.sound()
		}
	case "on":
		silent := at - c.repIn
		if silent > callLost {
			u.signal(l, c, c.dev, "end")
			l.finish(u, "lost")
			return
		}
		if !c.out && !c.heard { // the accept may have been lost
			u.signal(l, c, c.dev, "accept")
		}
		m := l.measured(c, at)
		if at-c.started < callSettle { // a microphone takes a while to open
			m.late = 0
		}
		c.pick.update(m.loss, m.late, silent, at)
		if c.level() != levelChat || at-c.repOut >= 2000 {
			l.report(c, at)
		}
		l.publish()
	}
}

// asked ends a call that no device can take.
func (l *calls) asked(u *User) {
	l.mu.Lock()
	defer l.mu.Unlock()
	c := l.now
	if c == nil || !c.out || c.phase == "on" {
		return
	}
	busy := 0
	for _, d := range c.devs {
		if c.busy[d] {
			busy++
		} else if !c.off[d] {
			return
		}
	}
	if busy > 0 {
		l.finish(u, "busy")
	} else if c.phase == "dial" {
		l.finish(u, "away")
	}
}

func (u *User) RunCalls(ctx context.Context) {
	l := u.calls
	t := time.NewTicker(time.Second)
	defer t.Stop()
	for {
		select {
		case <-ctx.Done():
			l.mu.Lock()
			l.hangUp(u)
			l.mu.Unlock()
			l.work(u)
			return
		case x := <-l.in:
			u.takeSignal(x)
		case <-l.kick:
			l.asked(u)
		case <-t.C:
			l.beat(u)
		}
		l.work(u)
	}
}

func (l *calls) work(u *User) {
	l.mu.Lock()
	list := l.do
	l.do = nil
	l.mu.Unlock()
	if len(list) == 0 {
		return
	}
	u.mu.Lock()
	defer u.mu.Unlock()
	if u.closed.Load() {
		return
	}
	for _, f := range list {
		f()
	}
}

func (l *calls) view() any {
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.now == nil {
		return nil
	}
	return l.now.view()
}

// ---- the page ----

type callIn struct {
	Session, Key string
	Do           string `json:"do"` // dial, take, end, cap, fresh
	ID           string `json:"id"`
	Best         string `json:"best"`
	Level        int    `json:"level"`
}

// call is the line of the page that has the microphone. When it breaks, the call ends.
func (a *UserApp) call(w http.ResponseWriter, r *http.Request) {
	ws, err := websocket.Accept(w, r, nil) // refuses the pages of other sites
	if err != nil {
		return
	}
	defer ws.CloseNow()
	ws.SetReadLimit(pictureMax + 16)
	ctx, cancel := context.WithCancel(r.Context())
	defer cancel()
	first, stop := context.WithTimeout(ctx, 10*time.Second)
	_, raw, err := ws.Read(first)
	stop()
	var in callIn
	if err != nil || json.Unmarshal(raw, &in) != nil || !a.knows(in.Session) {
		return
	}
	u, lk := a.open()
	if u == nil || !lk.lock.Pass(in.Key, true) {
		return
	}
	l, page := u.calls, &callPage{out: make(chan any, 256), stop: cancel}
	best := min(levelOf(in.Best), levelVideo)
	if best < levelVoice {
		return
	}
	switch in.Do {
	case "dial":
		err = u.dial(in.ID, best, page)
	case "take":
		err = l.accept(u, in.ID, best, page)
	default:
		return
	}
	if err != nil {
		writeJSON(ctx, ws, obj{"err": err.Error()})
		return
	}
	defer func() {
		l.mu.Lock()
		if l.now != nil && l.now.page == page {
			l.hangUp(u)
		}
		l.mu.Unlock()
	}()
	l.mu.Lock()
	if l.now != nil && l.now.page == page {
		page.send(obj{"v": l.now.view()})
	}
	l.mu.Unlock()
	go func() {
		defer cancel()
		for {
			select {
			case <-ctx.Done():
				return
			case <-a.ctx.Done():
				return
			case v := <-page.out:
				wait, stop := context.WithTimeout(ctx, 10*time.Second)
				if b, ok := v.([]byte); ok {
					err = ws.Write(wait, websocket.MessageBinary, b)
				} else {
					err = writeJSON(wait, ws, v)
				}
				stop()
				if o, ok := v.(obj); err != nil || ok && o["end"] != nil {
					ws.Close(websocket.StatusNormalClosure, "")
					return
				}
			}
		}
	}()
	used := time.Now()
	for {
		kind, b, err := ws.Read(ctx)
		if err != nil {
			if !errors.Is(err, io.EOF) && websocket.CloseStatus(err) == -1 && ctx.Err() == nil {
				log.Print("call page: ", err)
			}
			return
		}
		if time.Since(used) > 20*time.Second { // somebody who speaks is there
			used = time.Now()
			lk.lock.Pass(in.Key, true)
		}
		if kind == websocket.MessageBinary {
			l.fromPage(page, b)
			continue
		}
		var x callIn
		if json.Unmarshal(b, &x) != nil {
			return
		}
		l.mu.Lock()
		if c := l.now; c != nil && c.page == page {
			switch x.Do {
			case "end":
				l.hangUp(u)
			case "cap": // less than what is possible, never more
				if c.cap, c.skipping = max(levelChat, min(x.Level, levelVideo)), true; c.phase == "on" {
					l.report(c, now())
				}
				l.publish()
			case "fresh":
				if c.joiner.need = true; c.phase == "on" {
					l.report(c, now())
				}
			}
		}
		l.mu.Unlock()
	}
}
