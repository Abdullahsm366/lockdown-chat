package main

import (
	"bytes"
	"cmp"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"io"
	"math"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"
)

// Help requests are public-room envelopes with one more field in the body. The room keeps only its last
// messages, so the newest state of every request is remembered on its own (PROTOCOL.md, section 9).

const (
	reqBody     = 500 // bytes of a whole body
	reqPlace    = 80
	reqDetails  = 240
	reqMaxV     = 1000
	reqEnvelope = envHeader + envSig + reqBody

	reqPerson   = 3 // unfinished requests of one person
	reqOpen     = 500
	reqDone     = 20 // finished ones of one person
	reqAllDone  = 2000
	reqFirst    = 200 // urgent requests that go ahead of everything when a phone connects
	reqKeepDone = 8 * 24 * time.Hour
)

var (
	bReqs    = []byte("requests") // reqID -> request
	bReqHide = []byte("reqhide")  // reqID -> reqHidden; what the owner hid on this server

	reqLife = map[string]time.Duration{"rescue": 24 * time.Hour, "medical": 24 * time.Hour, "water": 48 * time.Hour, "food": 48 * time.Hour, "help": 48 * time.Hour, "general": 72 * time.Hour}
	reqSort = []string{"rescue", "medical", "water", "food", "help", "general"}
	reqR    = regexp.MustCompile(`^[0-9a-f]{16}$`)
	reqG    = regexp.MustCompile(`^-?[0-9]+(\.[0-9]+)?$`)
)

// Need is the field "req" of a public message.
type Need struct {
	R string `json:"r"`
	V int    `json:"v"`
	C string `json:"c"`
	S string `json:"s"`
	E *int   `json:"e,omitempty"`
	N *int   `json:"n,omitempty"`
	G string `json:"g,omitempty"`
}

func (n *Need) ended() bool  { return n.S == "done" || n.S == "cancelled" }
func (n *Need) urgent() bool { return n.C == "rescue" || n.C == "medical" }

func within(p *int, low, high int) bool { return p == nil || *p >= low && *p <= high }

func position(g string) bool {
	p := strings.Split(g, ",")
	if len(p) != 3 {
		return false
	}
	for i, most := range []float64{90, 180, 1e6} {
		x, err := strconv.ParseFloat(p[i], 64)
		if err != nil || !reqG.MatchString(p[i]) || math.Abs(x) > most || i == 2 && x < 0 {
			return false
		}
	}
	return true
}

// exact reads an object with its names just as they are written, as every phone does. Decoding into a struct
// would also take "REQ" for "req" and mix the two when both are there.
func exact(raw []byte) (m map[string]any, ok bool) {
	d := json.NewDecoder(bytes.NewReader(raw))
	d.UseNumber() // a number out of range in a field that nobody knows spoils nothing
	if d.Decode(&m) != nil || m == nil {
		return nil, false
	}
	_, err := d.Token()
	return m, err == io.EOF
}

// parseNeed reads a request from a public envelope. What breaks a rule is an ordinary message.
func parseNeed(env *Envelope) (n Need, place, details string, ok bool) {
	if env.Type != envRoom || len(env.Body) > reqBody || !utf8.Valid(env.Body) {
		return
	}
	b, good := exact(env.Body)
	k, isK := b["k"].(string)
	text, isText := b["text"].(string)
	req, isReq := b["req"].(map[string]any)
	if !good || !isK || k != "text" || !isText || !isReq {
		return
	}
	good = true
	word := func(name string) string {
		s, is := req[name].(string)
		good = good && (is || name == "g" && req[name] == nil)
		return s
	}
	whole := func(name string) *int {
		if req[name] == nil {
			return nil
		}
		x, is := req[name].(json.Number)
		f, err := x.Float64()
		if !is || err != nil || f != math.Trunc(f) || math.Abs(f) > 1e6 {
			good = false
			return nil
		}
		i := int(f)
		return &i
	}
	v := whole("v")
	n = Need{R: word("r"), C: word("c"), S: word("s"), G: word("g"), E: whole("e"), N: whole("n")}
	if !good || v == nil {
		return
	}
	n.V = *v
	if !reqR.MatchString(n.R) || n.V < 1 || n.V > reqMaxV || n.C == "" || len(n.C) > 20 || !within(n.E, 1, 240) || !within(n.N, 1, 999) || n.G != "" && !position(n.G) {
		return
	}
	switch n.S {
	case "open", "helped", "done", "cancelled":
	default:
		return
	}
	if n.E != nil && n.S != "helped" {
		return
	}
	if reqLife[n.C] == 0 {
		n.C = "general"
	}
	lines := strings.Split(text, "\n")
	if len(lines) > 3 || n.ended() && (len(lines) > 1 || n.G != "") {
		return
	}
	if lines = append(lines, "", ""); len(lines[1]) > reqPlace || len(lines[2]) > reqDetails {
		return
	}
	return n, plainLine(lines[1]), plainLine(lines[2]), true
}

// plainLine removes what could make a stranger's words look like something else.
func plainLine(s string) string {
	return strings.TrimSpace(strings.Map(func(r rune) rune {
		switch {
		case r < 0x20, r >= 0x7f && r < 0xa0, r == 0x61c, r == 0x200e, r == 0x200f, r >= 0x2028 && r <= 0x202e, r >= 0x2066 && r <= 0x2069:
			return -1
		}
		return r
	}, s))
}

// request is the newest state of one help request, as this server keeps it.
type request struct {
	Need
	From    string `json:"from"`
	ID      string `json:"id"` // of the envelope
	Created int64  `json:"at"`
	First   int64  `json:"first"` // when the first state came here
	Came    int64  `json:"came"`  // when this state came here
	Exp     int64  `json:"x"`
	O       string `json:"o"` // the log entry that holds the envelope
	Entry   uint64 `json:"entry"`
	Seq     uint64 `json:"seq"`           // its place in the room; 0 while the entry itself is still on its way
	Via     string `json:"via,omitempty"` // the neighbour that brought the first state, or the group of an address here
	D       string `json:"d"`             // the envelope
	EntryAt int64  `json:"ea"`
	Sig     string `json:"sig"`
	Hidden  bool   `json:"-"`
}

type reqHidden struct {
	Exp int64 `json:"x"`
}

func (q *request) id() string { return reqID(q.From, q.R) }

func reqID(from, r string) string {
	h := sha256.Sum256([]byte(from + "|" + r))
	return hex.EncodeToString(h[:])
}

func (q *request) entry() Entry {
	return Entry{O: q.O, S: q.Entry, K: "env", At: q.EntryAt, D: q.D, Sig: q.Sig}
}

// at is when the state was written. Whoever dates it ahead gains no time: it was there when it came at the latest.
func (q *request) at() int64 {
	if q.Came > 0 {
		return min(q.Created, q.Came)
	}
	return q.Created
}

// ends is when the request leaves this server's list.
func (q *request) ends() int64 {
	const day = 24 * time.Hour
	switch {
	case q.ended():
		return q.at() + reqKeepDone.Milliseconds()
	case q.urgent(): // whoever does not answer may be unable to: seven days, and one for wrong clocks
		return q.at() + (8 * day).Milliseconds()
	}
	return q.at() + reqLife[q.C].Milliseconds()
}

// stale tells whether nothing was heard for longer than a state of this kind counts.
func (q *request) stale() bool {
	return !q.ended() && now() > q.at()+reqLife[q.C].Milliseconds()
}

// ahead tells whether phones would refuse the date of a state.
func (q *request) ahead() bool { return q.Created > now()+(24*time.Hour).Milliseconds() }

// beats tells whether a state replaces another one of the same request.
func (q *request) beats(o *request) bool {
	if q.ended() != o.ended() {
		return q.ended()
	}
	// A server whose clock is ahead gets a copy with its own time. That copy must not push out the one that phones accept.
	if q.ahead() != o.ahead() {
		return o.ahead()
	}
	return cmp.Or(cmp.Compare(q.V, o.V), cmp.Compare(q.Created, o.Created), cmp.Compare(o.ID, q.ID)) > 0
}

func needOf(raw string, env *Envelope) (*request, bool) {
	n, _, _, ok := parseNeed(env)
	if !ok {
		return nil, false
	}
	return &request{Need: n, From: hex.EncodeToString(env.From[:]), ID: hex.EncodeToString(env.ID[:]), Created: int64(env.Created), D: raw}, true
}

// reqTable is the list of requests during one transaction.
type reqTable struct {
	all   map[string]*request
	young map[string]bool
}

func loadReqs(tx *Tx) *reqTable {
	t := &reqTable{all: map[string]*request{}, young: map[string]bool{}}
	tx.Bucket(bReqs).ForEach(func(k, v []byte) error {
		var q request
		if json.Unmarshal(v, &q) == nil {
			t.all[string(k)] = &q
		}
		return nil
	})
	return t
}

func (t *reqTable) newcomer(tx *Tx, id string) bool {
	y, ok := t.young[id]
	if !ok {
		m, known := get[Member](tx.Bucket(bMembers), acctOf(tx, id))
		y = !known || newcomer(m)
		t.young[id] = y
	}
	return y
}

func (t *reqTable) drop(tx *Tx, q *request) error {
	delete(t.all, q.id())
	if err := tx.Bucket(bReqs).Delete([]byte(q.id())); err != nil {
		return err
	}
	return t.leaveRoom(tx, q, false)
}

// leaveRoom takes the envelope of a request out of the room: always when a newer state replaces it, and
// otherwise only if the room has gone on without it.
func (t *reqTable) leaveRoom(tx *Tx, q *request, replaced bool) error {
	b := tx.Bucket(bRoom)
	if q.Seq == 0 || !replaced && q.Seq > roomEdge(tx, b.Sequence()) {
		return nil
	}
	return b.Delete(key64(q.Seq))
}

// roomFor makes a place for a request that is new here, or says that there is none. Urgent ones never give
// way to others, and newcomers give way before people known for longer. Between newcomers it is the newest
// one of whichever neighbour brought most of them.
func (t *reqTable) roomFor(tx *Tx, q *request) (bool, error) {
	var mine, all []*request
	via := map[string]int{}
	acct := acctOf(tx, q.From)
	for _, o := range t.all {
		if o.ended() != q.ended() {
			continue
		}
		all = append(all, o)
		if o.From == q.From || acctOf(tx, o.From) == acct {
			mine = append(mine, o)
		}
		if t.newcomer(tx, o.From) {
			via[o.Via]++
		}
	}
	older := func(a, b *request) int { return cmp.Or(cmp.Compare(a.at(), b.at()), cmp.Compare(a.ID, b.ID)) }
	young := t.newcomer(tx, q.From)
	if q.ended() {
		slices.SortFunc(mine, older)
		if len(mine) >= reqDone {
			if older(q, mine[0]) < 0 {
				return false, nil
			}
			return true, t.drop(tx, mine[0])
		}
		if len(all) < reqAllDone {
			return true, nil
		}
		slices.SortFunc(all, func(a, b *request) int {
			if x, y := t.newcomer(tx, a.From), t.newcomer(tx, b.From); x != y {
				if x {
					return -1
				}
				return 1
			}
			return older(a, b)
		})
		if young && !t.newcomer(tx, all[0].From) {
			return false, nil
		}
		return true, t.drop(tx, all[0])
	}
	if len(mine) >= reqPerson {
		slices.SortFunc(mine, func(a, b *request) int {
			if a.urgent() != b.urgent() {
				if a.urgent() {
					return 1
				}
				return -1
			}
			return older(a, b)
		})
		x := mine[0]
		if x.urgent() && !q.urgent() || x.urgent() == q.urgent() && older(q, x) < 0 {
			return false, nil
		}
		return true, t.drop(tx, x)
	}
	if young && q.Via != "" && via[q.Via] >= reqOpen/4 {
		// The neighbour's own newcomers make room for each other: an urgent one for one that is not.
		for _, o := range all {
			if q.urgent() && !o.urgent() && o.Via == q.Via && t.newcomer(tx, o.From) {
				return true, t.drop(tx, o)
			}
		}
		return false, nil
	}
	if len(all) < reqOpen {
		return true, nil
	}
	most := ""
	for o, n := range via {
		if n > via[most] {
			most = o
		}
	}
	class := func(o *request) (c int) {
		if o.urgent() {
			c++
		}
		if !t.newcomer(tx, o.From) {
			c += 2
		}
		return
	}
	mineIs := class(q)
	var x *request
	for _, o := range all {
		c := class(o)
		switch {
		case c < mineIs && (q.urgent() || c == 0):
		case c == mineIs && young && o.Via == most && via[most] > via[q.Via]+1:
		default:
			continue
		}
		if x == nil || cmp.Or(cmp.Compare(class(x), c), cmp.Compare(via[o.Via], via[x.Via]), cmp.Compare(o.First, x.First), cmp.Compare(o.ID, x.ID)) > 0 {
			x = o
		}
	}
	if x == nil {
		return false, nil
	}
	return true, t.drop(tx, x)
}

// keepNeed remembers a state of a request if it is the newest. seq is its place in the room, or 0.
func (s *Store) keepNeed(tx *Tx, q *request, seq uint64, fx *Effects) (bool, error) {
	if fx.reqs == nil {
		fx.reqs = loadReqs(tx)
	}
	t := fx.reqs
	q.First, q.Came, q.Seq, q.Via = now(), now(), seq, cmp.Or(fx.via, fx.near)
	q.Exp = q.ends()
	if q.Exp < now() {
		return false, nil
	}
	old := t.all[q.id()]
	if old != nil {
		if old.ID == q.ID {
			if old.Seq > 0 || seq == 0 {
				return false, nil
			}
			q.Came, q.Exp = old.Came, old.Exp
		} else if !q.beats(old) {
			return false, nil
		}
		if err := t.leaveRoom(tx, old, true); err != nil {
			return false, err
		}
		q.First, q.Via = old.First, old.Via
		if q.ended() && !old.ended() { // it leaves the unfinished ones and needs a place among the finished
			if ok, err := t.roomFor(tx, q); err != nil || !ok {
				fx.Reqs = true
				return false, cmp.Or(err, t.drop(tx, old))
			}
		}
	} else if ok, err := t.roomFor(tx, q); err != nil || !ok {
		return false, err
	}
	t.all[q.id()] = q
	if h, ok := get[reqHidden](tx.Bucket(bReqHide), q.id()); ok {
		q.Hidden = true
		if err := put(tx.Bucket(bReqHide), []byte(q.id()), reqHidden{max(h.Exp, q.Exp)}); err != nil {
			return false, err
		}
	}
	if q.urgent() && !q.ended() && (old == nil || old.ID != q.ID) {
		fx.Urgent = append(fx.Urgent, q)
	}
	fx.Reqs = true
	return true, put(tx.Bucket(bReqs), []byte(q.id()), q)
}

// Early takes urgent requests that a neighbour passes on ahead of the logs that hold them.
func (s *Store) Early(via string, list []Entry) (fx Effects, err error) {
	var news []*request
	for _, e := range list {
		if len(e.O) != 64 || e.K != "env" || len(e.D) > reqEnvelope*4/3+4 {
			return fx, errBadEntry
		}
		raw, err := base64.StdEncoding.DecodeString(e.D)
		if err != nil {
			return fx, errBadEntry
		}
		env, err := parseEnvelope(raw)
		if err != nil {
			return fx, errBadEntry
		}
		q, ok := needOf(e.D, env)
		if !ok || !q.urgent() || q.ended() {
			continue // from a version with other rules: its log will bring it
		}
		q.O, q.Entry, q.EntryAt, q.Sig = e.O, e.S, e.At, e.Sig
		wanted := false
		s.db.View(func(tx *Tx) error {
			old, had := get[request](tx.Bucket(bReqs), q.id())
			wanted = (!had || q.beats(&old)) && tx.Bucket(bBlocked).Get([]byte(q.From)) == nil && tx.Bucket(bMsg).Get([]byte(envKeyOf(env))) == nil
			return nil
		})
		if !wanted {
			continue
		}
		if !e.valid() {
			return fx, errBadEntry
		}
		news = append(news, q)
	}
	if len(news) == 0 {
		return
	}
	fx.via = via
	err = s.update(&fx, func(tx *Tx) error {
		for _, q := range news {
			if _, err := s.keepNeed(tx, q, 0, &fx); err != nil {
				return err
			}
		}
		return nil
	})
	return
}

// update is a write that may change the requests.
func (s *Store) update(fx *Effects, f func(tx *Tx) error) error {
	err := s.db.Update(f)
	if fx.Reqs {
		s.needV.Add(1)
	}
	return err
}

// Urgent lists the urgent requests that have not ended, and a number that changes with the list.
func (s *Store) Urgent() ([]*request, uint64) {
	s.needMu.Lock()
	defer s.needMu.Unlock()
	if v := s.needV.Load(); v != s.needAt || s.needList == nil {
		s.needAt, s.needList = v, []*request{}
		for _, q := range s.Requests() {
			if q.urgent() && !q.ended() {
				s.needList = append(s.needList, q)
			}
		}
	}
	return s.needList, s.needAt
}

// Requests lists what this server keeps, the most urgent first.
func (s *Store) Requests() (out []*request) {
	s.db.View(func(tx *Tx) error {
		t := loadReqs(tx)
		for k, q := range t.all {
			q.Hidden = tx.Bucket(bReqHide).Get([]byte(k)) != nil
			if q.Exp >= now() {
				out = append(out, q)
			}
		}
		slices.SortFunc(out, func(a, b *request) int {
			flag := func(x bool) int {
				if x {
					return 1
				}
				return 0
			}
			return cmp.Or(flag(a.ended())-flag(b.ended()), slices.Index(reqSort, a.C)-slices.Index(reqSort, b.C),
				flag(a.stale())-flag(b.stale()), flag(t.newcomer(tx, a.From))-flag(t.newcomer(tx, b.From)), cmp.Compare(b.at(), a.at()), cmp.Compare(a.ID, b.ID))
		})
		return nil
	})
	return
}

// HasNeed tells whether a state belongs to a request that is already known here.
func (s *Store) HasNeed(from, r string) (yes bool) {
	s.db.View(func(tx *Tx) error { yes = tx.Bucket(bReqs).Get([]byte(reqID(from, r))) != nil; return nil })
	return
}

// Asked tells whether a person has a request here.
func (s *Store) Asked(from string) bool {
	return slices.ContainsFunc(s.Requests(), func(q *request) bool { return q.From == from })
}

// HideRequest keeps one request from the phones of this server, or shows it again. Neighbours still get it.
func (s *Store) HideRequest(id string, on bool) (q request, fx Effects, err error) {
	err = s.update(&fx, func(tx *Tx) error {
		fx.Reqs = true
		var ok bool
		if q, ok = get[request](tx.Bucket(bReqs), id); !ok {
			return errBadEntry
		}
		if on {
			return put(tx.Bucket(bReqHide), []byte(id), reqHidden{q.Exp})
		}
		if err := tx.Bucket(bReqHide).Delete([]byte(id)); err != nil {
			return err
		}
		if q.Seq > 0 { // phones have read past its old place
			b := tx.Bucket(bRoom)
			ref := b.Get(key64(q.Seq))
			if ref == nil {
				return nil
			}
			if err := b.Delete(key64(q.Seq)); err != nil {
				return err
			}
			q.Seq, _ = b.NextSequence()
			if err := b.Put(key64(q.Seq), ref); err != nil {
				return err
			}
			fx.Room = true
			return put(tx.Bucket(bReqs), []byte(id), q)
		}
		return nil
	})
	return
}

// dropNeeds forgets the requests of a person who was blocked here.
func dropNeeds(tx *Tx, from string) error {
	t := loadReqs(tx)
	for _, q := range t.all {
		if q.From == from {
			if err := t.drop(tx, q); err != nil {
				return err
			}
			if err := t.leaveRoom(tx, q, true); err != nil {
				return err
			}
		}
	}
	return nil
}

// trimRoom keeps the last messages of the room, and those older ones that are the newest state of a request.
func trimRoom(tx *Tx, n uint64) error {
	edge := roomEdge(tx, n)
	if edge == 0 {
		return nil
	}
	b, k := tx.Bucket(bRoom), key64(edge)
	var ref msgRef
	raw := b.Get(k)
	if raw == nil {
		return nil
	}
	if json.Unmarshal(raw, &ref) == nil && ref.Q != "" {
		if q, ok := get[request](tx.Bucket(bReqs), ref.Q); ok && q.Seq == edge {
			return nil
		}
	}
	return b.Delete(k)
}

// jump is a gap in the numbers of the room.
type jump struct {
	At  uint64 `json:"at"` // the first number after it
	Gap uint64 `json:"gap"`
}

// leap makes the numbers that phones remember go on from the present time at every start. After somebody put
// back an older copy of the data, a phone would otherwise be ahead of the server and miss what comes next.
func leap(tx *Tx) error {
	t := uint64(max(now(), 0))
	if b := tx.Bucket(bMemSeq); b.Sequence() < t {
		if err := b.SetSequence(t); err != nil {
			return err
		}
	}
	if b := tx.Bucket(bDevSeq); b.Sequence() < t {
		if err := b.SetSequence(t); err != nil {
			return err
		}
	}
	b, meta := tx.Bucket(bRoom), tx.Bucket(bMeta)
	was := b.Sequence()
	if was >= t {
		return nil
	}
	l, _ := get[[]jump](meta, "jumps")
	if n := len(l); n > 0 && l[n-1].At == was+1 {
		l[n-1].At, l[n-1].Gap = t+1, l[n-1].Gap+t-was
	} else {
		l = append(l, jump{t + 1, t - was})
	}
	for len(l) > 0 && l[0].At <= roomBefore(l, t) { // nothing before it is still in the room's window
		l = l[1:]
	}
	if err := put(meta, []byte("jumps"), l); err != nil {
		return err
	}
	return b.SetSequence(t)
}

func roomBefore(l []jump, n uint64) uint64 {
	if n <= maxRoom {
		return 0
	}
	n -= maxRoom
	for i := len(l) - 1; i >= 0 && n < l[i].At; i-- {
		if n <= l[i].Gap {
			return 0
		}
		n -= l[i].Gap
	}
	return n
}

// roomEdge is the number of the message that is maxRoom messages before n, or 0.
func roomEdge(tx *Tx, n uint64) uint64 {
	l, _ := get[[]jump](tx.Bucket(bMeta), "jumps")
	return roomBefore(l, n)
}

// sweepReqs removes what has run out.
func sweepReqs(tx *Tx, n int64) error {
	t := loadReqs(tx)
	for _, q := range t.all {
		if q.Exp < n {
			if err := t.drop(tx, q); err != nil {
				return err
			}
		}
	}
	return deleteWhere(tx.Bucket(bReqHide), func(v []byte) bool {
		var h reqHidden
		return json.Unmarshal(v, &h) != nil || h.Exp < n
	}, nil)
}
