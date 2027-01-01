package main

import (
	"cmp"
	"crypto/ed25519"
	"crypto/rand"
	"encoding/base64"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	bolt "go.etcd.io/bbolt"
)

const (
	maxMembers   = 5000
	maxQueue     = 5000 // waiting envelopes per recipient
	maxPerSender = 500  // of which from one sender
	maxRoom      = 2000
	maxBlobSize  = 25 << 20
	maxBlobTotal = 2 << 30
	maxBlobDaily = 200 << 20     // per member
	blobTicketTT = 2 * time.Hour // long enough to resume an upload over a weak link
	memberKeep   = 30 * 24 * time.Hour
	reannounce   = 3 * 24 * time.Hour
	settled      = 24 * time.Hour // after this a person is no longer a newcomer
	maxTickets   = 8              // unfinished uploads per member
	codeAlphabet = "ABCDEFGHJKMNPQRSTVWXYZ23456789"
)

var (
	errUnknownRecipient = errors.New("unknown_recipient")
	errQueueFull        = errors.New("queue_full")
	errFull             = errors.New("server_full")
	errStorageFull      = errors.New("storage_full")
	errBadEntry         = errors.New("bad entry")

	bMeta    = []byte("meta")
	bLog     = []byte("log")     // origin -> seq -> record; replicated between servers
	bVec     = []byte("vec")     // origin -> last seq held
	bHoles   = []byte("holes")   // origin -> parts passed over before that
	bInbox   = []byte("inbox")   // member -> local seq -> msgRef; this server's delivery queue
	bMsg     = []byte("msg")     // to|from|id -> msgState; dedup and delivery state
	bRoom    = []byte("room")    // local seq -> msgRef
	bMembers = []byte("members") // id -> Member
	bMemSeq  = []byte("memseq")  // Member.Seq -> id
	bBlobs   = []byte("blobs")
	bBlobIdx = []byte("blobidx") // file id -> blobHome; which server first received it
	bBlocked = []byte("blocked")
	bEvents  = []byte("events")  // the security log of this server
	bCalls   = []byte("calls")   // who called whom, if the owner turned that on
	bDevices = []byte("devices") // from which device people connected, likewise
	bReports = []byte("reports") // errors that the apps and this program reported
)

// Entry is one line in a server's own signed log. Other servers copy it unchanged.
type Entry struct {
	O   string `json:"o"`
	S   uint64 `json:"s"`
	K   string `json:"k"` // env | ack | member | blob | devs | merge
	At  int64  `json:"at"`
	D   string `json:"d"`
	Sig string `json:"sig"`
}

func (e *Entry) payload() []byte {
	return fmt.Appendf(nil, "LDC1-entry\n%s\n%d\n%s\n%d\n%s", e.O, e.S, e.K, e.At, e.D)
}

func (e *Entry) valid() bool {
	o, err := hex.DecodeString(e.O)
	return err == nil && len(o) == 32 && ed25519.Verify(o, e.payload(), decodeKey(e.Sig, 64))
}

type record struct {
	Entry
	Exp int64 `json:"x"` // local clock, milliseconds
}

type msgRef struct {
	O   string `json:"o"`
	S   uint64 `json:"s"`
	Key string `json:"k"`
	Q   string `json:"q,omitempty"` // the help request it is a state of
}

type msgState struct {
	Exp   int64  `json:"x"`
	Seq   uint64 `json:"s,omitempty"` // position in the inbox
	Acked bool   `json:"a,omitempty"`
}

type Member struct {
	Card
	Joined    int64  `json:"joined"`
	Seen      int64  `json:"seen"`             // last sign of life anywhere in the network
	Announced int64  `json:"announced"`        // when this server last wrote the card to its log
	Hidden    bool   `json:"hidden,omitempty"` // does not want to be found; known only to this server
	Admitted  bool   `json:"admitted"`         // this server let the person in; being known through a neighbour is not enough
	Via       string `json:"via,omitempty"`    // the server through which the person became known
	Seq       uint64 `json:"seq"`              // changes when the card changes, so phones fetch only news
}

type blobMeta struct {
	Size  int64  `json:"size"`
	At    int64  `json:"at"`
	Owner string `json:"owner"`
	Dev   string `json:"dev,omitempty"`
	Done  bool   `json:"done"`
}

type blobHome struct {
	Origin string `json:"o"`
	Size   int64  `json:"size"`
	Exp    int64  `json:"x"`
}

type Settings struct {
	Seed      []byte     `json:"seed"`
	Name      string     `json:"name"`
	JoinCode  string     `json:"joinCode"`
	Join      string     `json:"join"` // open | code | closed
	NetKey    string     `json:"netKey"`
	Peers     []string   `json:"peers"`
	WifiName  string     `json:"wifiName"`
	WifiPass  string     `json:"wifiPass"`
	HideName  bool       `json:"hideName"`
	Bluetooth bool       `json:"bluetooth"`
	Always    bool       `json:"always"`   // start with the computer and hold off sleep
	InviteIP  string     `json:"inviteIP"` // the address phones were last invited to
	OldIP     string     `json:"oldIP"`    // an earlier one, until the owner has read the notice
	Radios    []RadioSet `json:"radios"`   // slow radios attached by the owner
	Quiet     bool       `json:"quiet"`    // do not announce this server to devices nearby
	Record    bool       `json:"record"`   // keep a record of calls and devices, of those who were told
	CodeSeen  bool       `json:"codeSeen"` // the owner has seen the recovery code
	RepSite   bool       `json:"repSite"`  // pass reports of errors on to the project's website
	RepOwn    string     `json:"repOwn"`   // this program's own: "" ask | auto | off
	RepHere   bool       `json:"repHere"`  // those made by themselves stay on this computer
	RepDay    string     `json:"repDay"`   // when the last one was made by itself
}

// PublicName is what devices that have not joined may see.
func (s Settings) PublicName() string {
	if s.HideName {
		return "Lockdown Chat"
	}
	return s.Name
}

type Store struct {
	db       *DB
	old      *bolt.DB // the data of the version before, until this one has proved itself
	oldMu    sync.Mutex
	dir      string
	blobDir  string
	pageSize int   // read once: asking while the file grows can end the program
	maxLog   int64 // past this, only small envelopes are accepted
	keep     time.Duration
	id       string
	key      ed25519.PrivateKey
	mu       sync.RWMutex
	set      Settings

	needV    atomic.Uint64 // changes with the help requests
	needMu   sync.Mutex
	needAt   uint64
	needList []*request
}

// Effects tells the hub what a write changed, so it can wake the right connections.
type Effects struct {
	Log     bool
	Inbox   map[string]bool
	Room    bool
	Members bool
	Devs    bool     // someone's list of devices changed
	Gone    []string // devices that left their account
	Filled  bool     // something missing has arrived
	people  *roster
	Reqs    bool       // the list of help requests changed
	Urgent  []*request // urgent requests in a state that is new here
	reqs    *reqTable
	via     string // the neighbour that brought this
	near    string // or the group of the address here that it came from
}

func (f *Effects) inbox(id string) {
	if f.Inbox == nil {
		f.Inbox = map[string]bool{}
	}
	f.Inbox[id] = true
}

func now() int64 { return time.Now().UnixMilli() }

func randomBytes(n int) []byte {
	b := make([]byte, n)
	if _, err := rand.Read(b); err != nil {
		panic(err)
	}
	return b
}

func randomHex(n int) string { return hex.EncodeToString(randomBytes(n)) }

func newCode(n int) string {
	out := make([]byte, 0, n)
	for len(out) < n {
		if b := int(randomBytes(1)[0]); b < 256-256%len(codeAlphabet) { // no modulo bias
			out = append(out, codeAlphabet[b%len(codeAlphabet)])
		}
	}
	return string(out)
}

func cleanCode(s string) string {
	return strings.Map(func(r rune) rune {
		if strings.ContainsRune(codeAlphabet, r) {
			return r
		}
		return -1
	}, strings.ToUpper(s))
}

func put(b *Bucket, k []byte, v any) error {
	raw, err := json.Marshal(v)
	if err != nil {
		return err
	}
	return b.Put(k, raw)
}

func get[T any](b *Bucket, k string) (v T, ok bool) {
	raw := b.Get([]byte(k))
	return v, raw != nil && json.Unmarshal(raw, &v) == nil
}

func key64(n uint64) []byte { return binary.BigEndian.AppendUint64(nil, n) }

func (s *Store) Settings() Settings {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.set
}

func (s *Store) UpdateSettings(f func(*Settings)) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	next := s.set
	next.Peers = append([]string{}, s.set.Peers...)
	f(&next)
	if err := s.db.Update(func(tx *Tx) error { return put(tx.Bucket(bMeta), []byte("settings"), next) }); err != nil {
		return err
	}
	s.set = next
	return nil
}

// ---- log ----

func vecOf(tx *Tx, o string) uint64 {
	if raw := tx.Bucket(bVec).Get([]byte(o)); raw != nil {
		return binary.BigEndian.Uint64(raw)
	}
	return 0
}

// repairVec runs once on data from before 0.4.3, whose positions were not always those of signed entries.
func repairVec(tx *Tx, seed []byte) error {
	meta := tx.Bucket(bMeta)
	if string(meta.Get([]byte("vec"))) == "2" {
		return nil
	}
	self := hex.EncodeToString(ed25519.NewKeyFromSeed(seed).Public().(ed25519.PublicKey))
	next := map[string]uint64{}
	err := tx.Bucket(bVec).ForEach(func(o, v []byte) error {
		at, last := binary.BigEndian.Uint64(v), uint64(0)
		if b := tx.Bucket(bLog).Bucket(o); b != nil {
			if k, _ := b.Cursor().Last(); k != nil {
				last = binary.BigEndian.Uint64(k)
			}
		}
		if string(o) == self { // numbers of our own that may be in use elsewhere are not used again
			if at > uint64(now()) {
				at = max(last, uint64(now()))
			}
			last = at
		}
		next[string(o)] = last
		return nil
	})
	if err != nil {
		return err
	}
	for o, n := range next {
		if err := tx.Bucket(bVec).Put([]byte(o), key64(n)); err != nil {
			return err
		}
	}
	return meta.Put([]byte("vec"), []byte("2"))
}

// appendOwn writes a new entry to this server's own log and applies it.
func (s *Store) appendOwn(tx *Tx, k, d string, fx *Effects) error {
	e := Entry{O: s.id, S: vecOf(tx, s.id) + 1, K: k, At: now(), D: d}
	if e.S == 0 {
		return errors.New("the log is at its end")
	}
	e.Sig = base64.StdEncoding.EncodeToString(ed25519.Sign(s.key, e.payload()))
	return s.apply(tx, e, fx)
}

// apply stores one entry and updates the local views. The caller has checked signatures.
func (s *Store) apply(tx *Tx, e Entry, fx *Effects) error {
	at := vecOf(tx, e.O)
	if e.S <= at {
		l, _ := get[[]hole](tx.Bucket(bHoles), e.O)
		if !slices.ContainsFunc(l, func(h hole) bool { return h.From <= e.S && e.S <= h.To && h.Exp > now() }) {
			return nil
		}
		if b := tx.Bucket(bLog).Bucket([]byte(e.O)); b != nil && b.Get(key64(e.S)) != nil {
			return nil
		}
		fx.Filled = true
	} else if e.S > at+1 {
		if err := addHole(tx, e.O, hole{at + 1, e.S - 1, now() + s.keep.Milliseconds()}); err != nil {
			return err
		}
	}
	exp, err := s.act(tx, e, fx)
	if err == errBadEntry {
		// Correctly signed, but malformed or from a newer version. Keep and pass it on without
		// acting on it: refusing it would cut the network at this entry.
		exp, err = now()+s.keep.Milliseconds(), nil
	}
	if err != nil {
		return err
	}
	b, err := tx.Bucket(bLog).CreateBucketIfNotExists([]byte(e.O))
	if err != nil {
		return err
	}
	if err := put(b, key64(e.S), record{Entry: e, Exp: exp}); err != nil {
		return err
	}
	fx.Log = true
	return tx.Bucket(bVec).Put([]byte(e.O), key64(max(at, e.S)))
}

// act applies the meaning of an entry and returns when the entry expires.
// It returns errBadEntry only before it has written anything.
func (s *Store) act(tx *Tx, e Entry, fx *Effects) (int64, error) {
	exp := now() + s.keep.Milliseconds()
	ref := msgRef{O: e.O, S: e.S}
	switch e.K {
	case "env":
		raw, err := base64.StdEncoding.DecodeString(e.D)
		if err != nil {
			return 0, errBadEntry
		}
		env, err := parseEnvelope(raw)
		if err != nil {
			return 0, errBadEntry
		}
		const day = 86400000
		end := int64(env.Created) + int64(env.TTL)*1000 + day
		exp = min(exp, now()+int64(env.TTL)*1000, max(end, now()))
		if end < now() {
			break // passed on for the log's sake, and not delivered
		}
		ref.Key = envKeyOf(env)
		st, seen := get[msgState](tx.Bucket(bMsg), ref.Key)
		from := hex.EncodeToString(env.From[:])
		hidden := tx.Bucket(bBlocked).Get([]byte(from)) != nil
		if seen || hidden {
			break // already here by another path, already delivered, or blocked on this server
		}
		if env.Type == envRoom {
			b := tx.Bucket(bRoom)
			n, _ := b.NextSequence()
			if q, ok := needOf(e.D, env); ok {
				ref.Q = q.id()
				q.O, q.Entry, q.EntryAt, q.Sig = e.O, e.S, e.At, e.Sig
				kept, err := s.keepNeed(tx, q, n, fx)
				if err != nil {
					return 0, err
				}
				if kept {
					exp = max(exp, q.Exp)
				}
			}
			if err := put(b, key64(n), ref); err != nil {
				return 0, err
			}
			if err := trimRoom(tx, n); err != nil {
				return 0, err
			}
			fx.Room = true
		} else {
			to := hex.EncodeToString(env.To[:])
			if room, err := makeRoom(tx, to, from); err != nil || !room {
				return exp, err
			}
			b, err := tx.Bucket(bInbox).CreateBucketIfNotExists([]byte(to))
			if err != nil {
				return 0, err
			}
			st.Seq, _ = b.NextSequence()
			if err := put(b, key64(st.Seq), ref); err != nil {
				return 0, err
			}
			fx.inbox(to)
		}
		st.Exp = exp
		if err := put(tx.Bucket(bMsg), []byte(ref.Key), st); err != nil {
			return 0, err
		}
	case "ack":
		p := strings.Split(e.D, "|")
		if len(p) != 3 || len(e.D) != 64+1+64+1+32 {
			return 0, errBadEntry
		}
		// The ack can arrive before the envelope, because they come from different logs.
		st, _ := get[msgState](tx.Bucket(bMsg), e.D)
		if b := tx.Bucket(bInbox).Bucket([]byte(p[0])); b != nil && st.Seq > 0 {
			if err := b.Delete(key64(st.Seq)); err != nil {
				return 0, err
			}
		}
		if err := put(tx.Bucket(bMsg), []byte(e.D), msgState{Acked: true, Exp: max(st.Exp, exp)}); err != nil {
			return 0, err
		}
	case "member":
		var c Card
		if json.Unmarshal([]byte(e.D), &c) != nil {
			return 0, errBadEntry
		}
		if err := saveCard(tx, c, e.O, e.O == s.id, fx); err != nil {
			return 0, err
		}
		exp = now() + memberKeep.Milliseconds()
	case "blob":
		id, num, _ := strings.Cut(e.D, "|")
		size, err := strconv.ParseInt(num, 10, 64)
		if err != nil || !blobRe.MatchString(id) || size <= 0 || size > maxBlobSize {
			return 0, errBadEntry
		}
		if _, ok := get[blobHome](tx.Bucket(bBlobIdx), id); !ok { // the first announcement wins
			if err := put(tx.Bucket(bBlobIdx), []byte(id), blobHome{Origin: e.O, Size: size, Exp: exp}); err != nil {
				return 0, err
			}
		}
	case "devs":
		l := parseDevs([]byte(e.D))
		if l == nil {
			return 0, errBadEntry
		}
		if err := s.saveDevs(tx, l, e.O == s.id, fx); err != nil {
			return 0, err
		}
		exp = now() + memberKeep.Milliseconds()
	case "merge":
		i := parseMerge([]byte(e.D))
		if i == nil {
			return 0, errBadEntry
		}
		if err := s.saveMerge(tx, i, e.O == s.id, fx); err != nil {
			return 0, err
		}
		exp = now() + memberKeep.Milliseconds()
	default:
		return 0, errBadEntry
	}
	return exp, nil
}

func envKeyOf(e *Envelope) string {
	return hex.EncodeToString(e.To[:]) + "|" + hex.EncodeToString(e.From[:]) + "|" + hex.EncodeToString(e.ID[:])
}

func saveCard(tx *Tx, c Card, via string, own bool, fx *Effects) error {
	pub := c.check()
	if pub == nil {
		return errBadEntry
	}
	id := hex.EncodeToString(pub)
	b := tx.Bucket(bMembers)
	m, ok := get[Member](b, id)
	if !ok {
		if room, err := memberRoom(tx, via, own, fx); err != nil || !room {
			return err
		}
		fx.people.n++
		m.Joined, m.Via = now(), via
	}
	if !ok || c.TS > m.TS {
		m.Card = c
		idx := tx.Bucket(bMemSeq)
		if err := idx.Delete(key64(m.Seq)); err != nil {
			return err
		}
		m.Seq, _ = idx.NextSequence()
		if err := idx.Put(key64(m.Seq), []byte(id)); err != nil {
			return err
		}
		fx.Members = true
	}
	m.Seen = now()
	if own {
		m.Announced = m.Seen
	}
	return put(b, []byte(id), m)
}

func newcomer(m Member) bool { return m.Joined <= now() && now()-m.Joined < settled.Milliseconds() }

// Newcomer tells whether this server has known the person for less than a day, or not at all.
func (s *Store) Newcomer(id string) bool { m, ok := s.Person(id); return !ok || newcomer(m) }

// rank orders senders for a full inbox: the recipient's own devices, people the recipient writes to, people known for a while, others.
func rank(tx *Tx, to, from string) int {
	if a, b := acctOf(tx, from), acctOf(tx, to); a == b {
		return 3
	} else if tx.Bucket(bMsg).Has(from+"|"+to+"|") || tx.Bucket(bMsg).Has(a+"|"+to+"|") || tx.Bucket(bMsg).Has(from+"|"+b+"|") || tx.Bucket(bMsg).Has(a+"|"+b+"|") {
		return 2
	}
	if m, ok := get[Member](tx.Bucket(bMembers), acctOf(tx, from)); ok && !newcomer(m) {
		return 1
	}
	return 0
}

// makeRoom tells whether one more message from this sender fits into the inbox. When the inbox is full,
// the newest messages of the lowest rank give way, and within a rank those of whoever has the most waiting.
func makeRoom(tx *Tx, to, from string) (bool, error) {
	b := tx.Bucket(bInbox).Bucket([]byte(to))
	if b == nil {
		return true, nil
	}
	total, who := 0, map[string]string{}
	owner := func(id string) string {
		a, ok := who[id]
		if !ok {
			a = acctOf(tx, id)
			who[id] = a
		}
		return a
	}
	by := map[string][][]byte{} // by account
	b.ForEach(func(k, v []byte) error {
		total++
		var r msgRef
		if json.Unmarshal(v, &r) == nil && len(r.Key) > 130 {
			a := owner(r.Key[65:129])
			by[a] = append(by[a], append([]byte(nil), k...))
		}
		return nil
	})
	from = owner(from)
	most := maxPerSender
	if from == owner(to) {
		most = maxOwnQueue
	}
	if len(by[from]) >= most {
		return false, nil
	}
	if total < maxQueue {
		return true, nil
	}
	worst, low := "", 0
	for id := range by {
		if id == from {
			continue
		}
		if r := rank(tx, to, id); worst == "" || r < low || r == low && len(by[id]) > len(by[worst]) {
			worst, low = id, r
		}
	}
	mine := rank(tx, to, from)
	if worst == "" || low > mine || low == mine && len(by[worst]) <= len(by[from])+1 {
		return false, nil
	}
	return true, b.Delete(by[worst][len(by[worst])-1])
}

// roster is the list of people during one transaction, for deciding who gives way when it is full.
type roster struct {
	n     int
	spare []spare
	via   map[string]int // newcomers known only through this server
}

type spare struct {
	id, via string
	class   int // 0 newcomer known through others, 1 the same for longer than a day, 2 came here only once
	seen    int64
	seq     uint64
}

// memberRoom tells whether one more person fits. When the list is full, someone who comes here in person
// replaces those known only through other servers, or else those who came only once. A card that came
// through another server replaces only a newcomer of a server that has brought more of them.
func memberRoom(tx *Tx, via string, here bool, fx *Effects) (bool, error) {
	b := tx.Bucket(bMembers)
	r := fx.people
	if r == nil {
		r = &roster{via: map[string]int{}}
		b.Keys(func([]byte) { r.n++ })
		fx.people = r
	}
	if r.n < maxMembers {
		return true, nil
	}
	if r.spare == nil {
		b.ForEach(func(k, v []byte) error {
			var m Member
			if json.Unmarshal(v, &m) != nil {
				return nil
			}
			x := spare{string(k), m.Via, 0, m.Seen, m.Seq}
			switch {
			case m.Admitted && m.Seen-m.Joined < time.Hour.Milliseconds():
				x.class = 2
			case m.Admitted:
				return nil
			case !newcomer(m):
				x.class = 1
			default:
				r.via[m.Via]++
			}
			r.spare = append(r.spare, x)
			return nil
		})
		slices.SortFunc(r.spare, func(a, b spare) int { return cmp.Or(cmp.Compare(a.class, b.class), cmp.Compare(a.seen, b.seen)) })
	}
	most := ""
	for o, n := range r.via {
		if n > r.via[most] {
			most = o
		}
	}
	at := slices.IndexFunc(r.spare, func(x spare) bool { return x.class > 0 || x.via == most })
	if at < 0 || !here && (r.spare[at].class > 0 || r.via[most] <= r.via[via]+1) {
		return false, nil
	}
	x := r.spare[at]
	r.spare = slices.Delete(r.spare, at, at+1)
	if x.class == 0 {
		r.via[x.via]--
	}
	r.n--
	if err := b.Delete([]byte(x.id)); err != nil {
		return false, err
	}
	return true, tx.Bucket(bMemSeq).Delete(key64(x.seq))
}

// Seen notes that these people are connected here.
func (s *Store) Seen(ids ...string) error {
	return s.db.Update(func(tx *Tx) error {
		b := tx.Bucket(bMembers)
		for _, id := range ids {
			if m, ok := get[Member](b, id); ok {
				m.Seen = now()
				if err := put(b, []byte(id), m); err != nil {
					return err
				}
			}
		}
		return nil
	})
}

// hole is a part of a log that was passed over, because a neighbour answered without it. It may have
// expired there, or been held back, so the other neighbours are asked too. A hole ends before anything
// that came after it expires, so an expired entry is never fetched again.
type hole struct {
	From uint64 `json:"f"`
	To   uint64 `json:"t"`
	Exp  int64  `json:"x"`
}

const maxHoles = 100 // per log

func addHole(tx *Tx, o string, h hole) error {
	b := tx.Bucket(bHoles)
	l, _ := get[[]hole](b, o)
	l = append(l, h)
	if len(l) > maxHoles { // join the two that are closest
		at := 1
		for i := 1; i < len(l); i++ {
			if l[i].From-l[i-1].To < l[at].From-l[at-1].To {
				at = i
			}
		}
		l[at-1] = hole{l[at-1].From, l[at].To, min(l[at-1].Exp, l[at].Exp)}
		l = slices.Delete(l, at, at+1)
	}
	return put(b, []byte(o), l)
}

// closeHoles shortens the holes of a log by what has arrived.
func closeHoles(tx *Tx, o string) error {
	b, log := tx.Bucket(bHoles), tx.Bucket(bLog).Bucket([]byte(o))
	l, ok := get[[]hole](b, o)
	if !ok || log == nil {
		return nil
	}
	l = slices.DeleteFunc(l, func(h hole) bool { return h.Exp < now() })
	for i := range l {
		for l[i].From <= l[i].To && log.Get(key64(l[i].From)) != nil {
			l[i].From++
		}
		for l[i].From <= l[i].To && log.Get(key64(l[i].To)) != nil {
			l[i].To--
		}
	}
	l = slices.DeleteFunc(l, func(h hole) bool { return h.From > h.To })
	if len(l) == 0 {
		return b.Delete([]byte(o))
	}
	return put(b, []byte(o), l)
}

// Holes lists what is missing in the logs.
func (s *Store) Holes() map[string][]hole {
	out := map[string][]hole{}
	s.db.View(func(tx *Tx) error {
		return tx.Bucket(bHoles).ForEach(func(k, v []byte) error {
			var l []hole
			if json.Unmarshal(v, &l) == nil {
				l = slices.DeleteFunc(l, func(h hole) bool { return h.Exp < now() })
			}
			if len(l) > 0 {
				out[string(k)] = l
			}
			return nil
		})
	})
	return out
}

// ApplyRemote stores entries of one origin received from a neighbour. upto is the neighbour's own word,
// so it moves nothing but the numbering of our own log, which only has to grow, and never past the clock.
func (s *Store) ApplyRemote(origin string, upto uint64, list []Entry, via ...string) (fx Effects, err error) {
	if len(via) > 0 {
		fx.via = via[0]
	}
	for i := range list {
		if list[i].O != origin || !list[i].valid() {
			return fx, errBadEntry
		}
	}
	err = s.update(&fx, func(tx *Tx) error {
		for _, e := range list {
			if err := s.apply(tx, e, &fx); err != nil {
				return err
			}
		}
		if fx.Filled {
			if err := closeHoles(tx, origin); err != nil {
				return err
			}
		}
		if at := vecOf(tx, origin); origin == s.id && upto > at && upto <= uint64(now()) { // our data is older than what the neighbour once saw
			if err := addHole(tx, origin, hole{at + 1, upto, now() + s.keep.Milliseconds()}); err != nil {
				return err
			}
			return tx.Bucket(bVec).Put([]byte(origin), key64(upto))
		}
		return nil
	})
	return
}

func (s *Store) Vector() map[string]uint64 {
	out := map[string]uint64{}
	s.db.View(func(tx *Tx) error {
		return tx.Bucket(bVec).ForEach(func(k, v []byte) error {
			out[string(k)] = binary.BigEndian.Uint64(v)
			return nil
		})
	})
	return out
}

// EntriesAfter returns the next batch of an origin's log, and the last seq the batch covers.
func (s *Store) EntriesAfter(origin string, after, last uint64, maxBytes int) (out []Entry, upto uint64) {
	s.db.View(func(tx *Tx) error {
		upto = min(vecOf(tx, origin), last)
		b := tx.Bucket(bLog).Bucket([]byte(origin))
		if b == nil {
			return nil
		}
		size := 0
		c := b.Cursor()
		for k, v := c.Seek(key64(after + 1)); k != nil && binary.BigEndian.Uint64(k) <= upto; k, v = c.Next() {
			if size += len(v); len(out) > 0 && (size > maxBytes || len(out) >= 200) {
				upto = out[len(out)-1].S
				return nil
			}
			var r record
			if err := json.Unmarshal(v, &r); err != nil {
				return err
			}
			out = append(out, r.Entry)
		}
		return nil
	})
	return
}

// ---- phones ----

func (s *Store) Member(id string) (m Member, ok bool) {
	s.db.View(func(tx *Tx) error { m, ok = get[Member](tx.Bucket(bMembers), id); return nil })
	return
}

func (s *Store) Blocked(id string) (yes bool) {
	s.db.View(func(tx *Tx) error { yes = tx.Bucket(bBlocked).Get([]byte(id)) != nil; return nil })
	return
}

// Login records the card of a connected person and announces it to the network when it is new or due.
// Someone who is hidden here stays so.
func (s *Store) Login(id string, c Card) (Effects, error) {
	hide := false
	s.db.View(func(tx *Tx) error {
		if d, ok := get[devAcct](tx.Bucket(bDevs), acctOf(tx, id)); ok {
			hide = d.Hide[id]
		} else {
			m, _ := get[Member](tx.Bucket(bMembers), id)
			hide = m.Hidden
		}
		return nil
	})
	return s.LoginAs(id, c, hide)
}

// LoginAs also says whether the person wants to be found. A hidden person's card stays on this server.
// For a linked device it is the person who is announced, and the device's own card goes into the list.
func (s *Store) LoginAs(id string, c Card, hide bool) (fx Effects, err error) {
	err = s.db.Update(func(tx *Tx) error {
		id, c, hide, err := s.loginDevs(tx, id, c, hide, &fx)
		if err != nil {
			return err
		}
		if err := s.loginCard(tx, id, c, hide, &fx); err != nil {
			return err
		}
		return s.renewDevs(tx, id, &fx)
	})
	return
}

func (s *Store) loginCard(tx *Tx, id string, c Card, hide bool, fx *Effects) error {
	b := tx.Bucket(bMembers)
	m, ok := get[Member](b, id)
	if hide {
		if err := saveCard(tx, c, s.id, true, fx); err != nil {
			return err
		}
		if m, ok = get[Member](b, id); !ok {
			return errFull
		}
		m.Hidden = true
		return put(b, []byte(id), m)
	}
	if m.Hidden { // announce again, as if new
		if c.TS < m.TS {
			c = m.Card
		}
		m.Hidden, m.TS, m.Announced = false, 0, 0
		if err := put(b, []byte(id), m); err != nil {
			return err
		}
	}
	if !ok {
		if room, err := memberRoom(tx, s.id, true, fx); err != nil {
			return err
		} else if !room {
			return errFull
		}
	}
	if ok && c.TS <= m.TS && now()-m.Announced < reannounce.Milliseconds() {
		m.Seen = now()
		return put(b, []byte(id), m)
	}
	if ok && c.TS < m.TS {
		c = m.Card
	}
	raw, err := json.Marshal(c)
	if err != nil {
		return err
	}
	return s.appendOwn(tx, "member", string(raw), fx)
}

// Admit remembers that this server's own join rule was met, so the person can return after the rule changes.
func (s *Store) Admit(id string) error {
	return s.db.Update(func(tx *Tx) error {
		b := tx.Bucket(bMembers)
		id := acctOf(tx, id)
		m, ok := get[Member](b, id)
		if !ok || m.Admitted {
			return nil
		}
		m.Admitted = true
		return put(b, []byte(id), m)
	})
}

// Members lists the people whom others may know about, by the order in which their cards changed.
func (s *Store) Members(after uint64) []Member {
	return slices.DeleteFunc(s.members(after, true), func(m Member) bool { return m.Hidden })
}

// MembersOld also has the linked devices that wrote in the public room, for apps that do not know lists.
func (s *Store) MembersOld(after uint64) []Member {
	return slices.DeleteFunc(s.members(after, false), func(m Member) bool { return m.Hidden })
}

// AllMembers is for the owner of this server.
func (s *Store) AllMembers(after uint64) []Member { return s.members(after, true) }

func (s *Store) members(after uint64, people bool) (out []Member) {
	s.db.View(func(tx *Tx) error {
		c := tx.Bucket(bMemSeq).Cursor()
		for k, id := c.Seek(key64(after + 1)); k != nil; k, id = c.Next() {
			if m, ok := get[Member](tx.Bucket(bMembers), string(id)); ok && tx.Bucket(bBlocked).Get(id) == nil && !(people && tx.Bucket(bDevOf).Get(id) != nil) {
				out = append(out, m)
			}
		}
		return nil
	})
	return
}

// Submit accepts an envelope from a phone. A repeated envelope is accepted but not stored twice.
// LogSize is the space that messages take on this disk.
func (s *Store) LogSize() int64 {
	fi, err := os.Stat(s.db.Path())
	if err != nil {
		return 0
	}
	return fi.Size() - int64(s.db.Stats().FreePageN)*int64(s.pageSize)
}

// Known tells whether this envelope is already stored here.
func (s *Store) Known(env *Envelope) (seen bool) {
	s.db.View(func(tx *Tx) error { _, seen = get[msgState](tx.Bucket(bMsg), envKeyOf(env)); return nil })
	return
}

func (s *Store) Submit(raw []byte, env *Envelope, near ...string) (fx Effects, err error) {
	if len(near) > 0 {
		fx.near = near[0]
	}
	err = s.update(&fx, func(tx *Tx) error {
		k := envKeyOf(env)
		if _, seen := get[msgState](tx.Bucket(bMsg), k); seen {
			return nil
		}
		if env.Type != envRoom {
			to := hex.EncodeToString(env.To[:])
			// Someone hidden is on no list, but whoever got a message from them can answer.
			if tx.Bucket(bMembers).Get([]byte(to)) == nil && tx.Bucket(bDevOf).Get([]byte(to)) == nil && !tx.Bucket(bMsg).Has(k[65:129]+"|"+to+"|") {
				return errUnknownRecipient
			}
			if room, err := makeRoom(tx, to, k[65:129]); err != nil {
				return err
			} else if !room {
				return errQueueFull
			}
		} else if err := s.showDevice(tx, k[65:129], &fx); err != nil {
			return err
		}
		return s.appendOwn(tx, "env", base64.StdEncoding.EncodeToString(raw), &fx)
	})
	return
}

type Delivery struct {
	Seq uint64
	Env string
}

// Pending returns waiting envelopes after seq: a member's inbox, or the public room when id is empty.
// The second result is the last seq looked at.
func (s *Store) Pending(id string, after uint64, limit int) (out []Delivery, last uint64) {
	return s.pending(id, after, limit, false)
}

// pending gives also what the owner hid from phones, if all is set.
func (s *Store) pending(id string, after uint64, limit int, all bool) (out []Delivery, last uint64) {
	last = after
	s.db.View(func(tx *Tx) error {
		b := tx.Bucket(bRoom)
		if id != "" {
			if b = tx.Bucket(bInbox).Bucket([]byte(id)); b == nil {
				return nil
			}
		}
		c := b.Cursor()
		for k, v := c.Seek(key64(after + 1)); k != nil && len(out) < limit; k, v = c.Next() {
			last = binary.BigEndian.Uint64(k)
			var ref msgRef
			if json.Unmarshal(v, &ref) != nil || !all && ref.Q != "" && tx.Bucket(bReqHide).Get([]byte(ref.Q)) != nil {
				continue
			}
			if l := tx.Bucket(bLog).Bucket([]byte(ref.O)); l != nil {
				if r, ok := get[record](l, string(key64(ref.S))); ok {
					out = append(out, Delivery{Seq: last, Env: r.D})
				}
			}
		}
		return nil
	})
	return
}

type carried struct {
	key string // to|from|id
	raw []byte
}

// Carry returns private messages of at most size bytes that wait for their owners and pass want, oldest first.
func (s *Store) Carry(size int, want func(key string, at int64) bool) (out []carried) {
	type found struct {
		carried
		at int64
	}
	var l []found
	s.db.View(func(tx *Tx) error {
		in := tx.Bucket(bInbox)
		return in.ForEachBucket(func(id []byte) error {
			if tx.Bucket(bDevOf).Get(id) != nil {
				return nil // only the first device of a person is worth the air
			}
			return in.Bucket(id).ForEach(func(_, v []byte) error {
				var ref msgRef
				if json.Unmarshal(v, &ref) != nil {
					return nil
				}
				o := tx.Bucket(bLog).Bucket([]byte(ref.O))
				if o == nil {
					return nil
				}
				// The record holds the envelope as text, so a long one is skipped without reading it.
				if raw := o.Get(key64(ref.S)); raw == nil || len(raw) > size*4/3+1000 {
					return nil
				}
				r, ok := get[record](o, string(key64(ref.S)))
				if !ok || !want(ref.Key, r.At) {
					return nil
				}
				if raw, err := base64.StdEncoding.DecodeString(r.D); err == nil && len(raw) <= size {
					l = append(l, found{carried{ref.Key, raw}, r.At})
				}
				return nil
			})
		})
	})
	slices.SortStableFunc(l, func(a, b found) int { return cmp.Compare(a.at, b.at) })
	for _, f := range l[:min(len(l), 100)] {
		out = append(out, f.carried)
	}
	return
}

// MemberBy finds a person by the first characters of the id.
func (s *Store) MemberBy(prefix string) (m Member, ok bool) {
	s.db.View(func(tx *Tx) error {
		b, id := tx.Bucket(bMembers), ""
		b.Keys(func(k []byte) {
			if strings.HasPrefix(string(k), prefix) && (id == "" || string(k) < id) {
				id = string(k)
			}
		})
		if id != "" {
			m, ok = get[Member](b, id)
		}
		return nil
	})
	return
}

// SeenTags returns the short fingerprint of every envelope this server knows, as phones exchange them over Bluetooth.
func (s *Store) SeenTags() map[tag]bool {
	out := map[tag]bool{}
	s.db.View(func(tx *Tx) error {
		tx.Bucket(bMsg).Keys(func(k []byte) {
			if len(k) == 162 {
				out[tagOf(string(k[65:129]), string(k[130:]))] = true
			}
		})
		return nil
	})
	return out
}

// RoomTail returns the position before the last n public messages.
func (s *Store) RoomTail(n int) (after uint64) {
	s.db.View(func(tx *Tx) error {
		c := tx.Bucket(bRoom).Cursor()
		k, _ := c.Last()
		for ; k != nil && n > 0; n-- {
			after = binary.BigEndian.Uint64(k) - 1
			k, _ = c.Prev()
		}
		return nil
	})
	return
}

// AckKey records a delivery that the recipient signed and another phone carried here.
func (s *Store) AckKey(key string) (fx Effects, err error) {
	err = s.db.Update(func(tx *Tx) error {
		if st, ok := get[msgState](tx.Bucket(bMsg), key); !ok || st.Acked {
			return nil
		}
		return s.appendOwn(tx, "ack", key, &fx)
	})
	return
}

// Ack marks an inbox item as delivered, here and on every other server.
func (s *Store) Ack(id string, seq uint64) (fx Effects, err error) {
	err = s.db.Update(func(tx *Tx) error {
		b := tx.Bucket(bInbox).Bucket([]byte(id))
		if b == nil {
			return nil
		}
		ref, ok := get[msgRef](b, string(key64(seq)))
		if !ok {
			return nil
		}
		return s.appendOwn(tx, "ack", ref.Key, &fx)
	})
	return
}

func (s *Store) SetBlocked(id string, on bool) error {
	defer s.needV.Add(1)
	return s.db.Update(func(tx *Tx) error { return s.setBlocked(tx, rootOf(tx, id), on) })
}

// setBlocked blocks a person with all their devices.
func (s *Store) setBlocked(tx *Tx, id string, on bool) error {
	b := tx.Bucket(bBlocked)
	if !on {
		if err := deleteWhere(b, func(v []byte) bool { return string(v) == id }, nil); err != nil {
			return err
		}
		return b.Delete([]byte(id))
	}
	if err := dropNeeds(tx, id); err != nil {
		return err
	}
	var devs []string
	tx.Bucket(bDevOf).Keys(func(k []byte) {
		if x := string(k); x != id && rootOf(tx, x) == id {
			devs = append(devs, x)
		}
	})
	for _, x := range devs {
		if err := blockDevice(tx, x, id); err != nil {
			return err
		}
	}
	return b.Put([]byte(id), []byte("1"))
}

func (s *Store) BlockedList() (out []Member) {
	s.db.View(func(tx *Tx) error {
		return tx.Bucket(bBlocked).ForEach(func(k, v []byte) error {
			if len(v) == 64 {
				return nil // a device, blocked with its account
			}
			m, _ := get[Member](tx.Bucket(bMembers), string(k))
			m.SignKey = string(k) // the hex id, for the control page
			out = append(out, m)
			return nil
		})
	})
	return
}

// ---- files ----

// NewBlob starts an upload. Both the person and the device are charged, so that linking again gives nothing new.
func (s *Store) NewBlob(owner, dev string, size int64) (string, error) {
	id := randomHex(16)
	if s.blobBytes()+size > maxBlobTotal {
		return "", errStorageFull
	}
	return id, s.db.Update(func(tx *Tx) error {
		b := tx.Bucket(bBlobs)
		open, mine, day := 0, size, now()-86400000
		b.ForEach(func(_, raw []byte) error {
			var m blobMeta
			if json.Unmarshal(raw, &m) == nil {
				if (m.Owner == owner || m.Dev == dev) && m.At > day {
					mine += m.Size
				}
				if (m.Owner == owner || m.Dev == dev) && !m.Done && m.At > now()-blobTicketTT.Milliseconds() {
					open++
				}
			}
			return nil
		})
		if open >= maxTickets || mine > maxBlobDaily {
			return errStorageFull
		}
		return put(b, []byte(id), blobMeta{Size: size, At: now(), Owner: owner, Dev: dev})
	})
}

// blobBytes is what files take on this disk, including the parts of unfinished uploads.
func (s *Store) blobBytes() int64 {
	_, n := s.Stats()
	parts, _ := filepath.Glob(filepath.Join(s.blobDir, "*"+partExt))
	for _, p := range parts {
		if fi, err := os.Stat(p); err == nil {
			n += fi.Size()
		}
	}
	return n
}

func (s *Store) Blob(id string) (m blobMeta, ok bool) {
	s.db.View(func(tx *Tx) error { m, ok = get[blobMeta](tx.Bucket(bBlobs), id); return nil })
	return
}

// FinishBlob makes an uploaded file available, and announces it when it was uploaded here.
func (s *Store) FinishBlob(id string, m blobMeta, announce bool) (fx Effects, err error) {
	m.Done = true
	err = s.db.Update(func(tx *Tx) error {
		if err := put(tx.Bucket(bBlobs), []byte(id), m); err != nil || !announce {
			return err
		}
		return s.appendOwn(tx, "blob", id+"|"+strconv.FormatInt(m.Size, 10), &fx)
	})
	return
}

func (s *Store) BlobHome(id string) (h blobHome, ok bool) {
	s.db.View(func(tx *Tx) error { h, ok = get[blobHome](tx.Bucket(bBlobIdx), id); return nil })
	return
}

func (s *Store) blobPath(id string) string { return filepath.Join(s.blobDir, id) }

// ---- expiry ----

func (s *Store) Sweep(t time.Time) error {
	n := t.UnixMilli()
	var files []string
	defer s.needV.Add(1)
	err := s.db.Update(func(tx *Tx) error {
		expired := func(v []byte) bool {
			var r struct {
				X int64 `json:"x"`
			}
			return json.Unmarshal(v, &r) != nil || r.X < n
		}
		logs := tx.Bucket(bLog)
		if err := logs.ForEachBucket(func(o []byte) error { return deleteWhere(logs.Bucket(o), expired, nil) }); err != nil {
			return err
		}
		gone := func(v []byte) bool {
			var r msgRef
			if json.Unmarshal(v, &r) != nil {
				return true
			}
			l := logs.Bucket([]byte(r.O))
			return l == nil || l.Get(key64(r.S)) == nil
		}
		if err := deleteWhere(tx.Bucket(bHoles), func(v []byte) bool {
			var l []hole
			return json.Unmarshal(v, &l) != nil || !slices.ContainsFunc(l, func(h hole) bool { return h.Exp >= n })
		}, nil); err != nil {
			return err
		}
		in := tx.Bucket(bInbox)
		if err := in.ForEachBucket(func(id []byte) error { return deleteWhere(in.Bucket(id), gone, nil) }); err != nil {
			return err
		}
		if err := deleteWhere(tx.Bucket(bRoom), gone, nil); err != nil {
			return err
		}
		if err := deleteWhere(tx.Bucket(bMsg), expired, nil); err != nil {
			return err
		}
		if err := deleteWhere(tx.Bucket(bBlobIdx), expired, nil); err != nil {
			return err
		}
		if err := sweepReqs(tx, n); err != nil {
			return err
		}
		if err := sweepLines(tx, n); err != nil {
			return err
		}
		if err := sweepReports(tx, t); err != nil {
			return err
		}
		var dead []uint64
		if err := deleteWhere(tx.Bucket(bMembers), func(v []byte) bool {
			var m Member
			old := json.Unmarshal(v, &m) != nil || m.Seen < t.Add(-memberKeep).UnixMilli()
			if old {
				dead = append(dead, m.Seq)
			}
			return old
		}, nil); err != nil {
			return err
		}
		for _, seq := range dead {
			if err := tx.Bucket(bMemSeq).Delete(key64(seq)); err != nil {
				return err
			}
		}
		if err := sweepMerges(tx, t); err != nil {
			return err
		}
		if err := sweepDevs(tx); err != nil {
			return err
		}
		return deleteWhere(tx.Bucket(bBlobs), func(v []byte) bool {
			var m blobMeta
			return json.Unmarshal(v, &m) != nil || m.At < t.Add(-s.keep).UnixMilli() || (!m.Done && m.At < t.Add(-blobTicketTT).UnixMilli())
		}, func(k string) { files = append(files, k) })
	})
	if err == nil {
		for _, f := range files {
			os.Remove(s.blobPath(f))
			os.Remove(s.blobPath(f) + partExt)
		}
	}
	return err
}

func deleteWhere(b *Bucket, match func([]byte) bool, onDelete func(string)) error {
	var keys [][]byte
	b.ForEach(func(k, v []byte) error {
		if v != nil && match(v) {
			keys = append(keys, append([]byte(nil), k...))
		}
		return nil
	})
	for _, k := range keys {
		if err := b.Delete(k); err != nil {
			return err
		}
		if onDelete != nil {
			onDelete(string(k))
		}
	}
	return nil
}

func (s *Store) Stats() (waiting int, blobBytes int64) {
	s.db.View(func(tx *Tx) error {
		in := tx.Bucket(bInbox)
		in.ForEachBucket(func(id []byte) error {
			waiting += in.Bucket(id).Stats().KeyN
			return nil
		})
		return tx.Bucket(bBlobs).ForEach(func(_, raw []byte) error {
			var m blobMeta
			if json.Unmarshal(raw, &m) == nil && m.Done {
				blobBytes += m.Size
			}
			return nil
		})
	})
	return
}

// reserveCopy checks that a file fetched from another server still fits.
func (s *Store) reserveCopy(size int64) error {
	if s.blobBytes()+size > maxBlobTotal {
		return errStorageFull
	}
	return nil
}
