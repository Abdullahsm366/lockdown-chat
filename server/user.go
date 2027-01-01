package main

import (
	"cmp"
	"crypto/ed25519"
	"crypto/hpke"
	"encoding/base64"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"log"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"sync/atomic"
	"time"
	"unicode"
	"unicode/utf8"
)

// User is one person on this computer: the same part that a phone app plays. Their keys and messages stay in this
// process, encrypted on the disk, and the page in the browser only shows them.

const (
	weekMS    = int64(7 * 24 * time.Hour / time.Millisecond)
	dayMS     = weekMS / 7
	hourMS    = dayMS / 24
	keepKeys  = 30 * dayMS
	userTTL   = uint32(7 * 24 * 3600)
	maxPeople = 6000
	maxMsgs   = 20000 // of people I talk to; the other three kinds have places of their own (trim)
	roomMsgs  = 5000
	roomNew   = 2000 // in the public room, of people I do not talk to
	newMsgs   = 2000 // private ones of such people, when everyone may write to me
	voiceMax  = 65536

	cargoMax   = 2000 // envelopes carried for others
	cargoBytes = 24 << 20

	proofsMax = 3000
	proofsNew = 500 // for envelopes of people I do not talk to

	askPeople = 50 // message requests, PROTOCOL.md section 4
	askNew    = 35
	askEach   = 5
	askBytes  = 1500000
)

var (
	bPeople = []byte("people") // id -> person
	bMsgs   = []byte("msgs")   // number -> message
	bClips  = []byte("clips")  // number -> sound of a voice message
	bCargo  = []byte("cargo")  // tag -> envelope that travels
	bMarks  = []byte("marks")  // tag -> until when it counts as seen
	bAsks   = []byte("asks")   // id -> messages of a stranger
	bNeeds  = []byte("needs")  // sender|r -> help request
	bPlaces = []byte("places") // server id -> server
	bProofs = []byte("proofs") // key -> signed acknowledgement
	userAll = [][]byte{bMeta, bPeople, bMsgs, bClips, bCargo, bMarks, bAsks, bNeeds, bPlaces, bProofs, bLists, bHeld, bMerges}
)

type boxSeed struct {
	Seed  []byte `json:"seed"`
	Since int64  `json:"since"`
	Until int64  `json:"until,omitempty"`
}

// userSet is what the person chose, and their encryption keys. The signing key is the key of the data itself, so
// that one recovery code brings back both.
type userSet struct {
	Name      string          `json:"name"`
	TS        int64           `json:"ts"`
	Keys      []boxSeed       `json:"keys"`
	Who       string          `json:"who"` // everyone | ask | nobody
	Hidden    bool            `json:"hidden"`
	Stopped   bool            `json:"stopped"`
	Off       map[string]bool `json:"off"` // ways that are turned off: server, wifi, lan, bt
	Server    string          `json:"server"`
	Dropped   int             `json:"dropped"`
	Quiet     map[string]bool `json:"quiet"`             // kinds of requests without a sound
	Saved     bool            `json:"saved"`             // the recovery code was shown
	Linking   bool            `json:"linking,omitempty"` // no account yet: this device is going to be linked
	Back      bool            `json:"back,omitempty"`    // the account was brought back, and its list of devices is not known yet
	Seen      int64           `json:"seen,omitempty"`    // when a server was last connected
	LinkFails int             `json:"linkFails,omitempty"`
	LinkWait  int64           `json:"linkWait,omitempty"`
	At        int64           `json:"at"` // when what my devices share was last changed
}

type person struct {
	Card  *Card  `json:"card,omitempty"`
	First int64  `json:"first"`         // when the card first came here
	OK    bool   `json:"ok,omitempty"`  // may write to me
	Bar   string `json:"bar,omitempty"` // refused | blocked
	At    int64  `json:"at,omitempty"`  // when I decided that
}

type fileRef struct {
	Name  string `json:"name"`
	Mime  string `json:"mime"`
	Size  int64  `json:"size"`
	Blob  string `json:"blob"`
	Key   string `json:"key"`
	Thumb string `json:"thumb,omitempty"`
	MS    int64  `json:"ms,omitempty"`
}

type wifiCard struct {
	SSID string `json:"ssid"`
	Pass string `json:"pass"`
	Sec  string `json:"sec"`
}

type message struct {
	Seq   uint64    `json:"-"`
	ID    string    `json:"id"`
	Chat  string    `json:"chat"` // "room" or the other person
	From  string    `json:"from"`
	At    int64     `json:"at"`
	Mine  bool      `json:"mine,omitempty"`
	St    string    `json:"st,omitempty"`  // wait | near | stored | got | fail
	Why   string    `json:"why,omitempty"` // the reason of "fail"
	Via   string    `json:"via,omitempty"`
	Text  string    `json:"text,omitempty"`
	Kind  string    `json:"kind,omitempty"` // broken | unknown | missed
	File  *fileRef  `json:"file,omitempty"`
	Wifi  *wifiCard `json:"wifi,omitempty"`
	Voice int64     `json:"voice,omitempty"` // length of the sound in bytes
	MS    int64     `json:"ms,omitempty"`    // and in time
	Need  string    `json:"need,omitempty"`
	Old   bool      `json:"old,omitempty"`  // from before this device was linked
	Also  []string  `json:"also,omitempty"` // the copies for the other devices of the person
	clip  []byte    // the sound of one that is being sent
	other obj       // what the further devices get instead: a file for a long sound
}

// cargo is an envelope on its way: mine until it is confirmed, or somebody else's that this computer passes on.
type cargo struct {
	Raw   []byte `json:"raw"`
	Hops  byte   `json:"hops"`
	At    int64  `json:"at"`
	Exp   int64  `json:"exp"`
	Own   bool   `json:"own,omitempty"`
	Srv   string `json:"srv,omitempty"` // the server that has it
	env   *Envelope
	kind  string  // see cargoOf
	tried *server // refused on this connection
}

type asking struct {
	At   int64    `json:"at"`
	List [][]byte `json:"list"`
}

type User struct {
	added int // messages since the start
	dir   string
	db    *DB
	sign  ed25519.PrivateKey
	id    string

	mu     sync.Mutex
	tx     *Tx // an open batch
	set    userSet
	card   Card
	boxes  []hpke.PrivateKey
	people map[string]*person
	msgs   []*message
	unread map[string]int
	cargo  map[tag]*cargo
	seen   map[tag]int64
	asks   map[string]*asking
	needs  map[string]*need
	places map[string]*place
	proofs map[string]proof
	rings  []ring

	srv     *server // the connection, or nil
	srvErr  string
	found   map[string]*nearServer
	links   map[*link]bool
	grants  map[string]grant // people who let me fetch their mail
	kick    chan struct{}    // the server loop looks again
	look    chan struct{}    // search for servers now
	wanted  time.Time        // when the page last showed the list of servers
	logAsk  *logTerms        // the record of a server that waits for my answer
	changed func(what string)
	radio   radioView
	here    bool // a server runs on this computer too, and controls the Wi-Fi
	beside  bool // and it has the Bluetooth
	started int64

	closed    atomic.Bool
	own       ownDevices
	lists     map[string]*otherDevices // by account
	devOf     map[string]string        // the account of a device
	later     map[tag]*heldMsg
	listAsk   map[string]time.Time
	gapOpen   map[string]gapAsk
	knows     map[string]uint64    // the number of my list that a device of somebody has
	merges    map[string]*mergeRec // by the account that goes
	histAsk   string               // the account that this one was joined to, and that gets the old messages
	link      *linking             // the attempt to link a device
	noList    bool                 // a server said that it knows no list of mine
	histOut   *histOut
	oldOnly   bool      // for tests: take every server for one that knows no devices
	goodbye   time.Time // until when a new list waits here
	toldAt    time.Time // when my list was last given to the server
	wasUntold bool
	histIn    chan struct{}
	reports   userReports
	reportNow chan struct{}
	calls     *calls
	gotNow    map[string][]string // messages of mine that arrived, for my other devices
}

type proof struct {
	Sig string `json:"sig"`
	At  int64  `json:"at"`
}

type grant struct {
	Card  Card   `json:"card"`
	Until int64  `json:"until"`
	Sig   string `json:"sig"`
}

// makeUser creates the account. seed is nil for a new one.
func makeUser(dir, name string, seed []byte, keys []boxSeed, ts int64) (*User, error) {
	if isUser(dir) {
		return nil, errors.New("exists")
	}
	if name = cleanName(name); name == "" {
		return nil, errors.New("bad_name")
	}
	back := seed != nil
	if seed == nil {
		seed = randomBytes(32)
	}
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return nil, err
	}
	if err := saveKey(filepath.Join(dir, userKeyFile), randomBytes(32)); err != nil {
		return nil, err
	}
	return openUser(dir, seed, &userSet{Back: back, Name: name, TS: ts, Keys: keys, Who: "ask", Off: map[string]bool{}, Quiet: map[string]bool{"water": true, "food": true, "help": true, "general": true}})
}

// openUser reads the account. A new one starts with seed, the key of the account, and first.
func openUser(dir string, seed []byte, first *userSet) (*User, error) {
	path, key, done := filepath.Join(dir, userFile), []byte(nil), func() error { return nil }
	var err error
	if first != nil {
		key, err = readKey(filepath.Join(dir, userKeyFile))
	} else {
		path, key, seed, done, err = userData(dir)
	}
	if err != nil {
		return nil, err
	}
	raw, err := openBolt(path)
	if err != nil {
		return nil, err
	}
	u := &User{dir: dir, db: &DB{raw, newVault(key)}, people: map[string]*person{}, unread: map[string]int{}, cargo: map[tag]*cargo{}, seen: map[tag]int64{},
		asks: map[string]*asking{}, needs: map[string]*need{}, places: map[string]*place{}, proofs: map[string]proof{}, links: map[*link]bool{}, grants: map[string]grant{}, found: map[string]*nearServer{}, merges: map[string]*mergeRec{}, lists: map[string]*otherDevices{}, devOf: map[string]string{}, later: map[tag]*heldMsg{}, listAsk: map[string]time.Time{}, gapOpen: map[string]gapAsk{}, knows: map[string]uint64{}, gotNow: map[string][]string{}, calls: newCalls(), histIn: make(chan struct{}, 1), reportNow: make(chan struct{}, 1), kick: make(chan struct{}, 1), look: make(chan struct{}, 1), changed: func(string) {}, started: now()}
	err = u.db.Update(func(tx *Tx) error {
		fresh := tx.Tx.Bucket(bMeta) == nil
		for _, b := range userAll {
			if _, err := tx.CreateBucketIfNotExists(b); err != nil {
				return err
			}
		}
		if fresh {
			if first == nil {
				return errDataKey
			}
			u.set = *first
			return errors.Join(putSeed(tx, seed), put(tx.Bucket(bMeta), []byte("user"), u.set))
		}
		if seed == nil {
			if raw := tx.Bucket(bMeta).Get([]byte("seed")); raw == nil || json.Unmarshal(raw, &seed) != nil || len(seed) != 32 {
				return errDataKey
			}
		}
		return u.load(tx)
	})
	if err == nil {
		u.sign = ed25519.NewKeyFromSeed(seed)
		u.id = hex.EncodeToString(u.sign.Public().(ed25519.PublicKey))
	}
	if err == nil {
		err = done()
	}
	if err == nil {
		err = u.rotate()
	}
	if err != nil {
		raw.Close()
		return nil, err
	}
	u.sweep()
	return u, nil
}

func each[T any](b *Bucket, f func(k string, v T)) error {
	return b.ForEach(func(k, raw []byte) error {
		var v T
		if raw == nil || json.Unmarshal(raw, &v) != nil {
			return errDataKey
		}
		f(string(k), v)
		return nil
	})
}

func (u *User) load(tx *Tx) error {
	raw := tx.Bucket(bMeta).Get([]byte("user"))
	if raw == nil || json.Unmarshal(raw, &u.set) != nil {
		return errDataKey
	}
	if u.set.Off == nil {
		u.set.Off = map[string]bool{}
	}
	if u.set.Quiet == nil {
		u.set.Quiet = map[string]bool{}
	}
	u.loadReports(tx.Bucket(bMeta).Get([]byte("reports")))
	var unread map[string]int
	if raw := tx.Bucket(bMeta).Get([]byte("unread")); raw != nil && json.Unmarshal(raw, &unread) == nil && unread != nil {
		u.unread = unread
	}
	return errors.Join(
		each(tx.Bucket(bPeople), func(k string, v person) { u.people[k] = &v }),
		each(tx.Bucket(bMsgs), func(k string, v message) { v.Seq = binary.BigEndian.Uint64([]byte(k)); u.msgs = append(u.msgs, &v) }),
		each(tx.Bucket(bCargo), func(k string, v cargo) {
			if env, err := parseEnvelope(v.Raw); err == nil {
				v.env = env
				v.kind, _ = cargoOf(env)
				u.cargo[envTag(env)] = &v
			}
		}),
		each(tx.Bucket(bMarks), func(k string, v int64) { u.seen[tag([]byte(k))] = v }),
		each(tx.Bucket(bAsks), func(k string, v asking) { u.asks[k] = &v }),
		each(tx.Bucket(bNeeds), func(k string, v need) { u.needs[v.From+"|"+v.R] = &v }),
		each(tx.Bucket(bPlaces), func(k string, v place) { u.places[k] = &v }),
		each(tx.Bucket(bProofs), func(k string, v proof) { u.proofs[k] = v }),
		u.loadDevices(tx),
	)
}

func (u *User) Close() {
	u.closed.Store(true)
	u.db.DB.Close()
}

// write changes the data: at once, or together with others while a batch is open. The caller holds mu.
func (u *User) write(f func(*Tx) error) error {
	if u.tx != nil {
		return f(u.tx)
	}
	return u.db.Update(f)
}

// batch stores everything that f does in one step, because a disk needs a moment for each.
func (u *User) batch(f func()) error {
	t, err := u.db.DB.Begin(true)
	if err != nil {
		return err
	}
	u.tx = &Tx{t, u.db.v}
	defer func() { u.tx = nil; t.Rollback() }()
	f()
	if err = t.Commit(); err != nil { // go back to what the disk has, or a message that is sent again would be taken for a known one
		if err := u.again(); err != nil {
			log.Print("data: ", err)
			problem("error", "store.open", err)
		}
	}
	return err
}

// again reads everything from the disk once more.
func (u *User) again() error {
	u.msgs, u.set = nil, userSet{}
	clear(u.people)
	clear(u.unread)
	clear(u.cargo)
	clear(u.seen)
	clear(u.asks)
	clear(u.needs)
	clear(u.places)
	clear(u.proofs)
	return u.db.View(u.load)
}

// put stores one thing. The caller holds mu. A full disk is reported to the caller, so that nothing is confirmed
// to the network before it is safe here.
func (u *User) put(bucket []byte, k []byte, v any) error {
	err := u.write(func(tx *Tx) error {
		if v == nil {
			return tx.Bucket(bucket).Delete(k)
		}
		return put(tx.Bucket(bucket), k, v)
	})
	if err != nil {
		log.Print("data: ", err)
		problem("error", "store.write", err)
	}
	return err
}

func (u *User) saveSet() error { return u.put(bMeta, []byte("user"), u.set) }

func (u *User) savePerson(id string) error {
	if p := u.people[id]; p != nil {
		return u.put(bPeople, []byte(id), p)
	}
	return u.put(bPeople, []byte(id), nil)
}

// rotate makes a new encryption key every week and erases the old ones 30 days after they were replaced.
func (u *User) rotate() error {
	at, s := now(), &u.set
	if len(s.Keys) == 0 || at-s.Keys[0].Since > weekMS {
		if len(s.Keys) > 0 {
			s.Keys[0].Until = at + keepKeys
		}
		s.Keys = append([]boxSeed{{Seed: randomBytes(32), Since: at}}, s.Keys...)
		s.TS = max(at, s.TS+1)
	}
	if s.Name == placeholder {
		s.TS = 1 // older than the card from before, so that no server puts this one in its place
	}
	s.Keys = slices.DeleteFunc(s.Keys, func(k boxSeed) bool { return k.Until > 0 && k.Until < at })
	u.boxes = nil
	for _, k := range s.Keys {
		p, err := boxKEM.NewPrivateKey(k.Seed)
		if err != nil {
			return err
		}
		u.boxes = append(u.boxes, p)
	}
	u.makeCard()
	return u.saveSet()
}

func (u *User) makeCard() {
	c := Card{SignKey: base64.StdEncoding.EncodeToString(u.sign.Public().(ed25519.PublicKey)), BoxKey: base64.StdEncoding.EncodeToString(u.boxes[0].PublicKey().Bytes()), Name: u.set.Name, TS: u.set.TS}
	c.Sig = base64.StdEncoding.EncodeToString(ed25519.Sign(u.sign, cardPayload(c)))
	u.card = c
}

// sweep erases what has run out.
func (u *User) sweep() {
	u.mu.Lock()
	defer u.mu.Unlock()
	at := now()
	err := u.write(func(tx *Tx) error {
		for k, until := range u.seen {
			if until < at {
				delete(u.seen, k)
				tx.Bucket(bMarks).Delete(k[:])
			}
		}
		for k, c := range u.cargo {
			if c.Exp < at {
				delete(u.cargo, k)
				tx.Bucket(bCargo).Delete(k[:])
			}
		}
		for k, p := range u.proofs {
			if at-p.At > 9*dayMS {
				delete(u.proofs, k)
				tx.Bucket(bProofs).Delete([]byte(k))
			}
		}
		for id, a := range u.asks {
			if at-a.At > 30*dayMS {
				delete(u.asks, id)
				tx.Bucket(bAsks).Delete([]byte(id))
			}
		}
		return u.trim(tx)
	})
	if err != nil {
		log.Print("sweep: ", err)
		problem("error", "store.sweep", err)
	}
	u.sweepNeeds()
	u.sweepDevices()
	if at-u.set.Keys[0].Since > weekMS {
		if err := u.rotate(); err != nil {
			log.Print("keys: ", err)
			problem("error", "keys.rotate", err)
		}
		u.reconnect()
	}
}

// trim keeps the messages within limits. Public ones never push out private ones, and strangers push out only
// strangers. Whoever has the most in a kind loses the oldest first.
func (u *User) trim(tx *Tx) error {
	type group struct {
		name string
		most int
	}
	kind := func(m *message) (g group, of string) {
		mine := m.Mine || u.isOK(m.From)
		switch {
		case m.Chat == "room" && mine:
			return group{"room", roomMsgs}, m.From
		case m.Chat == "room":
			return group{"room, new", roomNew}, m.From
		case mine || u.isOK(m.Chat):
			return group{"private", maxMsgs}, m.Chat
		}
		return group{"private, new", newMsgs}, m.Chat
	}
	each, drop := map[group]map[string]int{}, map[group]map[string]int{}
	for _, m := range u.msgs {
		g, of := kind(m)
		if each[g] == nil {
			each[g], drop[g] = map[string]int{}, map[string]int{}
		}
		each[g][of]++
	}
	full := false
	for g, list := range each {
		n := 0
		for _, k := range list {
			n += k
		}
		for ; n > g.most; n-- {
			top := ""
			for of, k := range list {
				if k > list[top] {
					top = of
				}
			}
			list[top]--
			drop[g][top]++
			full = true
		}
	}
	if !full {
		return nil
	}
	left := make([]*message, 0, len(u.msgs))
	for _, m := range u.msgs {
		if g, of := kind(m); drop[g][of] > 0 {
			drop[g][of]--
			if err := errors.Join(tx.Bucket(bMsgs).Delete(key64(m.Seq)), tx.Bucket(bClips).Delete(key64(m.Seq))); err != nil {
				return err
			}
			continue
		}
		left = append(left, m)
	}
	u.msgs = left
	return nil
}

// ---- people ----

func (u *User) who(id string) *person {
	p := u.people[id]
	if p == nil {
		p = &person{First: now()}
		u.people[id] = p
	}
	return p
}

func (u *User) isOK(id string) bool { p := u.people[id]; return p != nil && p.OK && p.Bar == "" }
func (u *User) bar(id string) string {
	if p := u.people[id]; p != nil {
		return p.Bar
	}
	return ""
}
func (u *User) isNew(id string) bool {
	p := u.people[id]
	return p == nil || p.Card == nil || now()-p.First < dayMS
}
func (u *User) known(id string) bool { return u.isOK(id) || !u.isNew(id) }
func (u *User) nameOf(id string) string {
	if u.isMe(id) {
		return u.set.Name
	}
	if a := u.devOf[id]; a != "" {
		id = a
	}
	if p := u.people[id]; p != nil && p.Card != nil {
		return p.Card.Name
	}
	return ""
}

// learn takes a card. It gives false for one that is wrong, or that does not fit.
func (u *User) learn(c *Card, id string) bool {
	if c == nil {
		return false
	}
	pub := c.check()
	if pub == nil || id != "" && hex.EncodeToString(pub) != id {
		return false
	}
	id = hex.EncodeToString(pub)
	if id == u.id {
		if c.TS > u.set.TS { // this account was in use elsewhere: its name comes back, and my key has to count as the newer one
			u.set.TS = max(now(), c.TS+1)
			if u.set.Name == placeholder {
				u.set.Name = c.Name
				u.changed("state")
			}
			u.makeCard()
			u.saveSet()
			u.reconnect()
		}
		return true
	}
	if a := u.devOf[id]; a != "" || u.own.List.has(id) { // a device of somebody is not a person of its own
		l := u.own.List
		if a != "" {
			l = u.lists[a].List
		}
		u.learnDevices(l, []Card{*c})
		return true
	}
	p := u.people[id]
	if p != nil && p.Card != nil && p.Card.TS >= c.TS {
		return true
	}
	if p == nil {
		if len(u.people) >= maxPeople && !u.forgetOne() {
			return false
		}
		p = u.who(id)
	}
	if p.Card == nil {
		p.First = now()
	}
	p.Card = c
	u.savePerson(id)
	u.changed("people")
	return true
}

const placeholder = "Lockdown" // the name of a recovered account until its old card comes back

// forgetOne makes a place among the people, from the newest stranger.
func (u *User) forgetOne() bool {
	talk := map[string]bool{}
	for _, m := range u.msgs {
		talk[m.Chat] = true
		talk[m.From] = true
	}
	for _, n := range u.needs {
		talk[n.From] = true
	}
	last := ""
	for id, p := range u.people {
		if !p.OK && p.Bar == "" && !talk[id] && u.asks[id] == nil && (last == "" || p.First > u.people[last].First) {
			last = id
		}
	}
	if last == "" {
		return false
	}
	delete(u.people, last)
	u.savePerson(last)
	return true
}

func (u *User) accept(id string) {
	p := u.who(id)
	if p.OK && p.Bar == "" {
		return
	}
	p.OK, p.Bar = true, ""
	u.savePerson(id)
	a := u.asks[id]
	if a == nil {
		return
	}
	delete(u.asks, id)
	u.put(bAsks, []byte(id), nil)
	for _, raw := range a.List {
		if env, err := parseEnvelope(raw); err == nil {
			u.private(env, "")
		}
	}
}

func (u *User) refuse(id, how string) {
	u.decided(id)
	u.who(id).Bar = how
	u.savePerson(id)
	if u.asks[id] != nil {
		delete(u.asks, id)
		u.put(bAsks, []byte(id), nil)
	}
	for l := range u.links {
		if how == "blocked" && l.peer == id {
			l.stop(errLinkRefused)
		}
	}
}

// ---- sending ----

func (u *User) seal(kind byte, to string, body any, id [16]byte, at int64) ([]byte, error) {
	return u.sealFor(userTTL, kind, to, body, id, at)
}

func (u *User) sealFor(ttl uint32, kind byte, to string, body any, id [16]byte, at int64) ([]byte, error) {
	e := Envelope{Type: kind, ID: id, Created: uint64(at), TTL: ttl}
	var box hpke.PublicKey
	if kind != envRoom {
		card := u.cardOf(to)
		if card == nil {
			return nil, errors.New("unknown_recipient")
		}
		pub, err := hex.DecodeString(to)
		if err != nil {
			return nil, err
		}
		copy(e.To[:], pub)
		if box, err = boxKEM.NewPublicKey(decodeKey(card.BoxKey, boxKeySize)); err != nil {
			return nil, errors.New("unknown_recipient")
		}
		if m, ok := body.(obj); ok && u.set.Hidden { // no server hands it out
			m["card"] = u.card
		}
	}
	plain, err := json.Marshal(body)
	if err != nil {
		return nil, err
	}
	raw, err := seal(e, u.sign, box, plain)
	if err == nil && len(raw) > envMax {
		err = errors.New("too_long")
	}
	return raw, err
}

// launch stores an envelope of mine and sends it by every way that is open now.
func (u *User) launch(raw []byte) error {
	env, err := parseEnvelope(raw)
	if err != nil {
		return err
	}
	k := envTag(env)
	c := &cargo{Raw: raw, Hops: linkHops, At: now(), Exp: now() + weekMS, Own: true, env: env}
	if err := u.put(bCargo, k[:], c); err != nil {
		return err
	}
	u.cargo[k] = c
	u.mark(k, c.Exp)
	u.pass(c, nil)
	return nil
}

func (u *User) mark(k tag, exp int64) error {
	u.seen[k] = exp + 2*dayMS
	return u.put(bMarks, k[:], u.seen[k])
}

// pass offers an envelope to the server and to everyone linked directly, except where it came from.
func (u *User) pass(c *cargo, from *link) {
	if u.srv != nil && u.srv.ready && c.Srv != u.srv.id && c.tried != u.srv {
		u.srv.submit(c)
	}
	for l := range u.links {
		if l != from && l.peer != "" {
			l.offer(c)
		}
	}
}

func hex16() (id [16]byte) { copy(id[:], randomBytes(16)); return }

// say sends a message to a person or to the public room.
func (u *User) say(chat string, body obj, m message) error {
	if u.own.Gone {
		return errors.New("removed")
	}
	if chat == "room" {
		if u.set.Hidden {
			return errors.New("hidden")
		}
	} else if u.isMe(chat) {
		return errors.New("bad_request")
	}
	if chat != "room" { // whoever I write to may answer
		if u.cardOf(chat) == nil {
			return errors.New("unknown_recipient")
		}
		if u.bar(chat) == "blocked" {
			return errors.New("blocked_by_me")
		}
	}
	id := hex16()
	if err := u.sayAs(id, chat, body, m); err != nil || chat == "room" {
		return err
	}
	u.metBy(chat)
	if !u.isOK(chat) {
		u.accept(chat)
		u.shareWho(chat)
	}
	u.decided(chat)
	return nil
}

// receipt confirms an envelope to the device that sent it. knows is the number of my list that it used.
func (u *User) receipt(to, acct, id string, knows uint64) {
	body := obj{"k": "receipt", "ids": []string{id}}
	if l := u.own.List; l != nil && knows < l.N {
		body["devs"], body["card"] = l, u.card
	}
	if l := u.theirs(acct); l != nil { // so that they need not send it again
		body["as"] = obj{"to": l.N}
	}
	raw, err := u.seal(envReceipt, to, body, hex16(), now())
	if err == nil {
		err = u.launch(raw)
	}
	if err != nil {
		log.Print("receipt: ", err)
		problem("error", "message.receipt", err)
	}
}

// ---- receiving ----

// receive takes an envelope from any way. It gives false when it could not be stored, so that it is not confirmed.
func (u *User) receive(raw []byte, hops byte, via string, from *link) bool {
	env, err := parseEnvelope(raw)
	if err != nil {
		return true
	}
	k, src, to := envTag(env), hex.EncodeToString(env.From[:]), hex.EncodeToString(env.To[:])
	mine := env.Type != envRoom && to == u.id
	if u.seen[k] != 0 || src == u.id {
		if src == u.id && env.Type == envRoom && u.seen[k] == 0 {
			if n, place, details, ok := parseNeed(env); ok { // published before this computer lost its data
				u.takeNeed(env, n, place, details)
				u.mark(k, now()+weekMS)
			}
		}
		if mine && via != "server" { // it came again, so the proof did not get through
			u.prove(env, from)
		}
		return true
	}
	exp := min(int64(env.Created)+int64(min(env.TTL, userTTL))*1000, now()+weekMS)
	if exp < now() {
		if _, _, _, ok := parseNeed(env); !ok || exp < now()-weekMS {
			return true
		}
	}
	ok := true
	switch {
	case mine:
		ok = u.private(env, via)
	case env.Type == envRoom:
		ok = u.room(env, via)
	case via == "server":
		return true
	}
	if !ok {
		return false
	}
	if u.mark(k, max(exp, now())) != nil {
		return false
	}
	if mine {
		if via != "server" {
			u.prove(env, from)
		}
		return true
	}
	if hops = min(hops, linkHops); hops <= 1 && via != "server" {
		return true
	}
	if via != "server" {
		hops--
	}
	c := &cargo{Raw: append([]byte(nil), raw...), Hops: hops, At: now(), Exp: exp, env: env}
	if via == "server" && u.srv != nil {
		c.Srv = u.srv.id
	}
	if u.stow(c) {
		u.pass(c, from)
	}
	return true
}

// cargoOf is what an envelope counts as, and its share of the place in parts of ten. Requests, public words and private
// mail each have their own, so that none of them can keep the others from being carried.
func cargoOf(env *Envelope) (kind string, share int) {
	if env.Type != envRoom {
		return "private", 5
	}
	if _, _, _, ok := parseNeed(env); ok {
		return "need", 3
	}
	return "room", 2
}

// stow keeps somebody else's envelope, within limits. The oldest of its kind goes first. A request stays for a day,
// except that one of a stranger makes room for one of somebody known.
func (u *User) stow(c *cargo) bool {
	n, size := 0, 0
	kind, share := cargoOf(c.env)
	c.kind = kind
	for _, x := range u.cargo {
		if !x.Own && x.kind == kind {
			n, size = n+1, size+len(x.Raw)
		}
	}
	friend := func(x *cargo) bool { return u.known(hex.EncodeToString(x.env.From[:])) }
	for n >= cargoMax*share/10 || size+len(c.Raw) > cargoBytes*share/10 {
		var k tag
		var old *cargo
		for t, x := range u.cargo {
			if x.Own || x.kind != kind || old != nil && x.At >= old.At || kind == "need" && x.At > now()-dayMS && (friend(x) || !friend(c)) {
				continue
			}
			k, old = t, x
		}
		if old == nil {
			return false
		}
		delete(u.cargo, k)
		u.put(bCargo, k[:], nil)
		n, size = n-1, size-len(old.Raw)
	}
	k := envTag(c.env)
	u.cargo[k] = c
	return u.put(bCargo, k[:], c) == nil
}

// prove signs that a message arrived, so that nobody has to carry it any longer.
func (u *User) prove(env *Envelope, from *link) {
	key := envKeyOf(env)
	p, had := u.proofs[key]
	if !had {
		u.proofRoom(hex.EncodeToString(env.From[:]))
		p = proof{Sig: base64.StdEncoding.EncodeToString(ed25519.Sign(u.sign, ackPayload(key))), At: now()}
		u.proofs[key] = p
		u.put(bProofs, []byte(key), p)
	}
	a := []linkAck{{key, p.Sig}}
	for l := range u.links {
		if l.peer != "" && (!had || l == from) {
			l.push(jsonFrame(linkAcks, a), nil)
		}
	}
	if !had && u.srv != nil && u.srv.ready {
		u.srv.proof(key)
	}
}

// proved takes such a proof from somebody else.
func (u *User) proved(a linkAck, from *link) {
	part := strings.Split(a.Key, "|")
	if len(part) != 3 || len(a.Key) != 162 || u.proofs[a.Key].Sig != "" {
		return
	}
	to, err := hex.DecodeString(part[0])
	if err != nil || len(to) != 32 || !ed25519.Verify(to, ackPayload(a.Key), decodeKey(a.Sig, 64)) {
		return
	}
	k := tagOf(part[1], part[2])
	c := u.cargo[k]
	if c == nil { // nothing here depends on it
		return
	}
	delete(u.cargo, k)
	u.put(bCargo, k[:], nil)
	u.proofRoom(part[1])
	u.proofs[a.Key] = proof{a.Sig, now()}
	u.put(bProofs, []byte(a.Key), u.proofs[a.Key])
	for l := range u.links {
		if l != from && l.peer != "" {
			l.push(jsonFrame(linkAcks, []linkAck{a}), nil)
		}
	}
	if u.srv != nil && u.srv.ready {
		u.srv.proof(a.Key)
	}
}

// proofRoom makes a place for a proof about an envelope of this sender. Strangers have few, and take them from each other.
func (u *User) proofRoom(from string) {
	ok, most := u.isOK(from), proofsNew
	if ok {
		most = proofsMax
	}
	if len(u.proofs) < proofsNew {
		return
	}
	n, last := 0, ""
	for k, p := range u.proofs {
		if part := strings.Split(k, "|"); len(part) == 3 && u.isOK(part[1]) == ok {
			if n++; last == "" || p.At < u.proofs[last].At {
				last = k
			}
		}
	}
	if n >= most {
		delete(u.proofs, last)
		u.put(bProofs, []byte(last), nil)
	}
}

type payload struct {
	K     string   `json:"k"`
	As    *asRef   `json:"as"`
	Devs  *devList `json:"devs"`
	Cards []Card   `json:"cards"`
	raw   []byte
	Text  *string  `json:"text"`
	IDs   []string `json:"ids"`
	Card  *Card    `json:"card"`
	Name  string   `json:"name"`
	Mime  string   `json:"mime"`
	Size  int64    `json:"size"`
	Blob  string   `json:"blob"`
	Key   string   `json:"key"`
	Thumb string   `json:"thumb"`
	MS    float64  `json:"ms"`
	Data  string   `json:"data"`
	SSID  string   `json:"ssid"`
	Pass  string   `json:"pass"`
	Sec   string   `json:"sec"`
	R     string   `json:"r"`
	S     string   `json:"s"`
	Eta   float64  `json:"eta"`
}

func (u *User) unseal(env *Envelope, raw []byte) *payload {
	body := env.Body
	if env.Type != envRoom {
		body = nil
		for _, b := range u.boxes {
			if plain, err := open(raw, b); err == nil {
				body = plain
				break
			}
		}
	}
	var p payload
	if body == nil || json.Unmarshal(body, &p) != nil {
		return nil
	}
	p.raw = body
	return &p
}

// private takes a message or receipt for me. The network learns the same whatever happens to it here.
func (u *User) private(env *Envelope, via string) bool {
	from := hex.EncodeToString(env.From[:])
	if u.bar(from) != "" {
		return true
	}
	raw := env.raw
	p := u.unseal(env, raw)
	if p != nil && p.K == "self" {
		return env.Type != envPrivate || u.fromMine(from, p.raw)
	}
	if u.isMe(from) {
		return true
	}
	if env.Type == envReceipt {
		if p == nil || p.K != "receipt" {
			return true
		}
		if p.Devs != nil && p.Devs.has(from) {
			cards := p.Cards
			if p.Card != nil {
				cards = append(slices.Clone(cards), *p.Card)
			}
			u.learnDevices(p.Devs, cards)
		}
		u.learn(p.Card, from)
		u.knownBy(from, p)
		who, _, _ := u.account(from, nil)
		return u.arrived(who, p.IDs)
	}
	who, wait, ok := u.account(from, p)
	if !ok || u.bar(who) != "" {
		return true
	}
	if wait {
		return u.hold(env, from, who)
	}
	if p != nil && p.K == "offer" && (u.isOK(who) || u.askedLately()) {
		u.learn(p.Card, from)
		return u.takeOffer(env, who, p)
	}
	knows, name := uint64(0), hex.EncodeToString(env.ID[:])
	if p != nil && p.As != nil {
		if knows = p.As.To; p.As.M != "" {
			name = p.As.M
		}
	}
	if !u.isOK(who) && u.set.Who != "everyone" {
		if u.set.Who == "nobody" || p == nil {
			return true
		}
		return u.ask(who, raw)
	}
	u.knownBy(from, p)
	if u.has(who, name) {
		if u.isOK(who) { // it came through another device of mine first
			u.receipt(from, who, hex.EncodeToString(env.ID[:]), knows)
		}
		return true
	}
	m := &message{ID: name, Chat: who, From: who, At: min(int64(env.Created), now()), Via: via}
	var clip []byte
	if p != nil {
		u.learn(p.Card, from)
		clip = fillMsg(m, p)
	} else {
		m.Kind = "broken"
	}
	if u.add(m, clip) != nil {
		return false
	}
	if m.Kind != "broken" && u.isOK(who) {
		u.receipt(from, who, hex.EncodeToString(env.ID[:]), knows)
	}
	if l := u.own.List; l != nil && !u.linked() && knows != l.N && m.Kind == "" || l != nil && u.linked() && u.merges[u.id] != nil && knows == 0 && m.Kind == "" { // the sender did not write to all my devices
		var body obj
		if json.Unmarshal(p.raw, &body) == nil {
			for _, k := range []string{"as", "devs", "card", "cards"} {
				delete(body, k)
			}
			u.passOn(m, body)
		}
	}
	return true
}

// arrived marks messages of mine as received.
func (u *User) arrived(who string, ids []string) bool {
	for _, m := range u.msgs {
		if !m.Mine || m.Chat != who || !slices.ContainsFunc(ids, func(id string) bool { return id == m.ID || slices.Contains(m.Also, id) }) {
			continue
		}
		if m.St != "got" {
			if m.St, m.Why = "got", ""; u.saveMsg(m) != nil {
				return false
			}
			if len(u.others()) > 0 {
				if u.gotNow[who] == nil {
					time.AfterFunc(3*time.Second, func() { u.tellGot(who) })
				}
				u.gotNow[who] = append(u.gotNow[who], m.ID)
			}
		}
		for _, id := range ids {
			if id == m.ID || slices.Contains(m.Also, id) {
				k := tagOf(u.id, id)
				delete(u.cargo, k)
				u.put(bCargo, k[:], nil)
			}
		}
	}
	u.changed("chat")
	return true
}

// tellGot tells my other devices together what arrived within a moment.
func (u *User) tellGot(who string) {
	u.mu.Lock()
	defer u.mu.Unlock()
	list := u.gotNow[who]
	delete(u.gotNow, who)
	if len(list) > 0 && !u.closed.Load() {
		u.tellMine(obj{"op": "got", "to": who, "ids": list})
	}
}

// fillMsg reads what a message says. It gives the sound of a voice message.
func fillMsg(m *message, p *payload) (clip []byte) {
	switch p.K {
	case "text":
		if p.Text == nil {
			m.Kind = "broken"
			return
		}
		m.Text = *p.Text
	case "file":
		if !hexID(p.Blob, 16) || decodeKey(p.Key, 32) == nil || p.Size < 0 {
			m.Kind = "broken"
			return
		}
		m.File = &fileRef{Name: cutUTF8(plainLine(p.Name), 200), Mime: cutUTF8(p.Mime, 100), Size: p.Size, Blob: p.Blob, Key: p.Key, MS: int64(p.MS)}
		if len(p.Thumb) <= 8192 {
			m.File.Thumb = p.Thumb
		}
	case "voice":
		m.MS = int64(max(0, min(p.MS, 60_000)))
		if p.Data == "" && hexID(p.Blob, 16) && decodeKey(p.Key, 32) != nil && p.Size > 0 && p.Size <= voiceMax { // for further devices of a person
			m.Voice, m.File = p.Size, &fileRef{Name: "voice", Blob: p.Blob, Key: p.Key, Size: p.Size}
			return
		}
		b, err := base64.StdEncoding.DecodeString(p.Data)
		if err != nil || len(b) == 0 || len(b) > voiceMax {
			m.Kind = "broken"
			return
		}
		m.Voice = int64(len(b))
		return b
	case "wifi":
		w := wifiCard{p.SSID, p.Pass, p.Sec}
		if m.Chat == "room" || !w.good() {
			m.Kind = "broken"
			return
		}
		m.Wifi = &w
	case "missed":
		m.Kind = "missed"
	default:
		m.Kind = "unknown"
	}
	return
}

func hexID(s string, n int) bool {
	b, err := hex.DecodeString(s)
	return err == nil && len(b) == n && strings.ToLower(s) == s
}

func (w *wifiCard) good() bool {
	odd := func(s string) bool { return strings.ContainsFunc(s, unicode.IsControl) || !utf8.ValidString(s) }
	if w.SSID == "" || len(w.SSID) > 32 || odd(w.SSID) {
		return false
	}
	if w.Sec == "open" {
		w.Pass = ""
		return true
	}
	return (w.Sec == "wpa" || w.Sec == "sae") && w.Pass != "" && len(w.Pass) <= 128 && !odd(w.Pass)
}

func (u *User) room(env *Envelope, via string) bool {
	from := hex.EncodeToString(env.From[:])
	if n, place, details, ok := parseNeed(env); ok {
		return u.takeNeed(env, n, place, details)
	}
	if u.bar(from) == "blocked" {
		return true
	}
	p := u.unseal(env, nil)
	if p != nil && p.K == "wifi" { // a password never belongs in the public room
		return true
	}
	if p != nil && p.As != nil {
		if who, wait, ok := u.account(from, p); ok && !wait {
			if from = who; u.bar(from) == "blocked" {
				return true
			}
		}
	}
	m := &message{ID: hex.EncodeToString(env.ID[:]), Chat: "room", From: from, Mine: u.isMe(from), At: min(int64(env.Created), now()), Via: via}
	if p == nil || p.K == "voice" || p.K == "missed" {
		m.Kind = "unknown"
	} else {
		fillMsg(m, p)
	}
	return u.add(m, nil) == nil
}

func (u *User) has(from, id string) bool {
	for _, m := range u.msgs {
		if m.ID == id && m.From == from {
			return true
		}
	}
	return false
}

func (u *User) add(m *message, clip []byte) error {
	err := u.write(func(tx *Tx) error {
		n, err := tx.Bucket(bMsgs).NextSequence()
		if err != nil {
			return err
		}
		m.Seq = n
		if clip != nil {
			if err := tx.Bucket(bClips).Put(key64(n), clip); err != nil {
				return err
			}
		}
		if !m.Mine && !m.Old {
			u.unread[m.Chat]++
			if err := put(tx.Bucket(bMeta), []byte("unread"), u.unread); err != nil {
				return err
			}
		}
		return put(tx.Bucket(bMsgs), key64(n), m)
	})
	if err != nil {
		log.Print("message: ", err)
		problem("error", "store.message", err)
		return err
	}
	u.msgs = append(u.msgs, m)
	if u.added++; u.added%500 == 0 {
		if err := u.write(u.trim); err != nil {
			log.Print("messages: ", err)
			problem("error", "store.trim", err)
		}
	}
	u.changed("chat")
	return nil
}

func (u *User) saveMsg(m *message) error { return u.put(bMsgs, key64(m.Seq), m) }

func (u *User) mineBy(id string) *message {
	for i := len(u.msgs) - 1; i >= 0; i-- {
		if m := u.msgs[i]; m.Mine && m.ID == id {
			return m
		}
	}
	return nil
}

func (u *User) clip(seq uint64) (b []byte) {
	u.db.View(func(tx *Tx) error { b = tx.Bucket(bClips).Get(key64(seq)); return nil })
	return
}

// ---- message requests ----

func (u *User) lose(n int) bool {
	u.set.Dropped += n
	u.saveSet()
	u.changed("people")
	return true
}

func (u *User) ask(from string, raw []byte) bool {
	a := u.asks[from]
	if a != nil && len(a.List) >= askEach {
		return u.lose(1)
	}
	size := len(raw)
	for _, x := range u.asks {
		for _, r := range x.List {
			size += len(r)
		}
	}
	if size > askBytes {
		return u.lose(1)
	}
	if a == nil {
		var young []string
		for id := range u.asks {
			if u.isNew(id) {
				young = append(young, id)
			}
		}
		if len(u.asks) >= askPeople || u.isNew(from) && len(young) >= askNew {
			if len(young) == 0 {
				return u.lose(1)
			}
			old := slices.MinFunc(young, func(a, b string) int { return cmp.Compare(u.asks[a].At, u.asks[b].At) })
			n := len(u.asks[old].List)
			delete(u.asks, old)
			u.put(bAsks, []byte(old), nil)
			u.lose(n)
		}
		a = &asking{At: now()}
	}
	next := &asking{At: a.At, List: append(slices.Clone(a.List), raw)}
	if u.put(bAsks, []byte(from), next) != nil {
		return false
	}
	u.asks[from] = next
	u.changed("people")
	return true
}
