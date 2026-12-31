package main

import (
	"cmp"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"slices"
	"strings"
	"time"
)

// Help requests on the side of a person (PROTOCOL.md, section 9).

const (
	needOffers  = 200
	needWords   = 30                                    // offers whose text is kept, for people new here
	finishedFor = 2 * int64(time.Hour/time.Millisecond) // an offer still counts this long after the end
)

type offer struct {
	At   int64  `json:"at"`
	Off  bool   `json:"off,omitempty"`
	Eta  int    `json:"eta,omitempty"`
	Text string `json:"text,omitempty"`
	Rang bool   `json:"rang,omitempty"`
}

type myOffer struct {
	On bool   `json:"on"`
	ID string `json:"id"`
	St string `json:"st"` // wait | stored | refused
}

type need struct {
	Need
	From    string            `json:"from"`
	ID      string            `json:"id"`
	Created int64             `json:"at"`
	Came    int64             `json:"came"`
	Place   string            `json:"place,omitempty"`
	Details string            `json:"details,omitempty"`
	St      string            `json:"st,omitempty"` // of mine: wait | stored | refused
	Reach   int               `json:"reach,omitempty"`
	Shown   int64             `json:"shown,omitempty"` // the time of a server that took mine to be wrong
	ShownID string            `json:"shownId,omitempty"`
	Hid     bool              `json:"hid,omitempty"`
	Offers  map[string]*offer `json:"offers,omitempty"`
	My      *myOffer          `json:"my,omitempty"`
	Met     []string          `json:"met,omitempty"`  // accepted only because I answered their offer
	Lent    string            `json:"lent,omitempty"` // what its owner was to me before I offered help
	Rang    bool              `json:"rang,omitempty"`
}

type ring struct {
	at            int64
	from          string
	known, friend bool
}

func (q *need) key() string { return q.From + "|" + q.R }
func (q *need) born() int64 { return min(q.Created, cmp.Or(q.Came, q.Created)) } // a date ahead gains no time
func (q *need) life() int64 { return reqLife[q.C].Milliseconds() }
func (q *need) stale() bool { return !q.ended() && now() > q.born()+q.life() }
func (q *need) late() bool {
	m := 30
	if q.E != nil {
		m = *q.E
	}
	return q.S == "helped" && now() > q.born()+int64(m)*60000
}
func (q *need) gone() bool {
	switch {
	case q.ended():
		return now() > q.born()+8*dayMS
	case q.urgent():
		return now() > q.born()+7*dayMS
	}
	return now() > q.born()+q.life()
}
func (q *need) over() bool { return q.ended() && now()-q.born() > finishedFor }

func (q *need) beats(o *need) bool {
	ahead := now() + dayMS
	if q.ended() != o.ended() {
		return q.ended()
	}
	if (q.Created > ahead) != (o.Created > ahead) {
		return o.Created > ahead
	}
	return cmp.Or(cmp.Compare(q.V, o.V), cmp.Compare(q.Created, o.Created), cmp.Compare(o.ID, q.ID)) > 0
}

func needPlace(key string) []byte { from, r, _ := strings.Cut(key, "|"); return []byte(reqID(from, r)) }

func (u *User) saveNeed(q *need) error { return u.put(bNeeds, needPlace(q.key()), q) }
func (u *User) dropNeed(key string) {
	q := u.needs[key]
	delete(u.needs, key)
	u.put(bNeeds, needPlace(key), nil)
	if q != nil {
		u.needOver(q)
	}
}

func (u *User) askedLately() bool {
	for _, q := range u.needs {
		if q.From == u.id && !q.over() {
			return true
		}
	}
	return false
}

func (u *User) sweepNeeds() {
	for key, q := range u.needs {
		if q.gone() && now() > q.born()+8*dayMS || q.gone() && !q.urgent() && !q.ended() {
			u.dropNeed(key)
		} else if q.over() && q.Offers != nil {
			q.Offers = nil
			u.saveNeed(q)
		}
	}
}

// person is the account of somebody's device. A request belongs to the device that published it.
func (u *User) person(id string) string {
	if a := u.devOf[id]; a != "" {
		return a
	}
	return id
}

// decided is called when I say myself what somebody is to me. The end of their request does not change that any more.
func (u *User) decided(id string) {
	for _, q := range u.needs {
		if u.person(q.From) == id && q.Lent != "" {
			q.Lent = ""
			u.saveNeed(q)
		}
	}
}

// needOver ends what an offer of mine allowed: its owner is again what they were to me before.
func (u *User) needOver(q *need) {
	was := q.Lent
	if q.Lent = ""; was == "" {
		return
	}
	for _, o := range u.needs {
		if o != q && u.person(o.From) == u.person(q.From) && o.My != nil && o.My.On && !o.ended() {
			o.Lent = cmp.Or(o.Lent, was)
			u.saveNeed(o)
			return
		}
	}
	p := u.who(u.person(q.From))
	p.OK = false
	if was != "new" {
		p.Bar = was
	}
	u.savePerson(u.person(q.From))
}

func (u *User) takeNeed(env *Envelope, n Need, place, details string) bool {
	q := &need{Need: n, From: hex.EncodeToString(env.From[:]), ID: hex.EncodeToString(env.ID[:]), Created: int64(env.Created), Came: now(), Place: place, Details: details}
	key, self, own := q.key(), q.From == u.id, u.isMe(q.From)
	old := u.needs[key]
	if self {
		q.St, q.Reach = "stored", 1
	}
	if old == nil && q.gone() || old != nil && (old.ID == q.ID || !q.beats(old)) {
		return true
	}
	if old != nil {
		q.Hid, q.Offers, q.My, q.Met, q.Lent, q.Rang = old.Hid, old.Offers, old.My, old.Met, old.Lent, old.Rang
	}
	if q.ended() {
		q.G = ""
	}
	if u.saveNeed(q) != nil {
		return false
	}
	u.needs[key] = q
	if !self {
		u.needRoom(q)
	}
	if u.needs[key] == nil {
		return true
	}
	if old == nil && !q.ended() && u.bar(u.person(q.From)) != "blocked" {
		u.add(&message{ID: q.ID, Chat: "room", From: q.From, At: min(q.Created, now()), Mine: own, Text: cmp.Or(place, details), Need: key}, nil)
	}
	if q.ended() && q.Lent != "" {
		u.needOver(q)
		u.saveNeed(q)
	}
	if !own && !q.ended() && !q.stale() && u.bar(u.person(q.From)) != "blocked" && !q.Hid && (old == nil || q.urgent() && !q.Rang) {
		u.alarm(q)
	}
	u.changed("needs")
	return true
}

// needRoom keeps three open requests of one person and 500 in all, and 20 and 2000 finished ones. An urgent one is
// never pushed out by another kind.
func (u *User) needRoom(q *need) {
	weight := func(x *need) (n int) {
		if x.urgent() && !x.ended() {
			n = 2
		}
		if u.known(u.person(x.From)) {
			n++
		}
		return
	}
	var all, his []*need
	for _, x := range u.needs {
		if x.ended() == q.ended() && x.From != u.id {
			all = append(all, x)
		}
	}
	slices.SortFunc(all, func(a, b *need) int {
		return cmp.Or(cmp.Compare(weight(a), weight(b)), cmp.Compare(a.born(), b.born()))
	})
	for _, x := range all {
		if x.From == q.From {
			his = append(his, x)
		}
	}
	one, most := reqPerson, reqOpen
	if q.ended() {
		one, most = reqDone, reqAllDone
	}
	for _, x := range append(his[:max(0, len(his)-one):max(0, len(his)-one)], all[:max(0, len(all)-most)]...) {
		if u.needs[x.key()] == x {
			u.dropNeed(x.key())
		}
	}
}

// alarm decides whether a request makes a sound: false calls must not silence real ones.
func (u *User) alarm(q *need) {
	who := u.person(q.From)
	at, known, friend := now(), u.known(who), u.isOK(who)
	if q.urgent() {
		q.Rang = true
		u.saveNeed(q)
	}
	u.rings = slices.DeleteFunc(u.rings, func(r ring) bool { return at-r.at > hourMS })
	same, burst := 0, 0
	for _, r := range u.rings {
		if r.from == who {
			same++
		}
		if at-r.at < 600_000 && r.known == known && !r.friend {
			burst++
		}
	}
	most := 1
	if known {
		most = 3
	}
	if !friend && (same >= most || burst >= 5) || u.set.Quiet[q.C] {
		u.changed("quiet:" + q.key())
		return
	}
	u.rings = append(u.rings, ring{at, who, known, friend})
	u.changed("alarm:" + q.key())
}

func (u *User) takeOffer(env *Envelope, from string, p *payload) bool {
	if u.isOK(from) {
		u.receipt(hex.EncodeToString(env.From[:]), from, hex.EncodeToString(env.ID[:]), 0) // nobody else learns that it was read
	}
	q := u.needs[u.id+"|"+p.R]
	if q == nil || q.over() {
		return true
	}
	if q.Offers == nil {
		q.Offers = map[string]*offer{}
	}
	was, at := q.Offers[from], int64(env.Created)
	if was != nil && was.At >= at {
		return true
	}
	known := func(id string) bool { return u.known(id) }
	if was == nil && len(q.Offers) >= needOffers {
		last := ""
		for id, o := range q.Offers {
			if !known(id) && (last == "" || o.At > q.Offers[last].At) {
				last = id
			}
		}
		if last == "" || !known(from) {
			return true
		}
		delete(q.Offers, last)
	}
	o := &offer{At: at, Off: p.S == "off"}
	if !o.Off {
		if p.Eta >= 1 && p.Eta <= 240 && p.Eta == float64(int(p.Eta)) {
			o.Eta = int(p.Eta)
		}
		full := 0
		for _, x := range q.Offers {
			if x.Text != "" {
				full++
			}
		}
		if p.Text != nil && (full < needWords || known(from)) {
			if r := []rune(plainLine(*p.Text)); len(r) > 0 {
				o.Text = string(r[:min(len(r), 200)])
			}
		}
	}
	o.Rang = was != nil && was.Rang
	ringIt := false
	if !o.Off && !o.Rang && !q.ended() && q.urgent() {
		rang := 0
		for id, x := range q.Offers {
			if x.Rang && !known(id) {
				rang++
			}
		}
		if ringIt = known(from) || rang < 3; ringIt {
			o.Rang = true
		}
	}
	q.Offers[from] = o
	if u.saveNeed(q) != nil {
		return false
	}
	u.changed("needs")
	if ringIt {
		u.changed("offer:" + q.key())
	}
	return true
}

// ---- what I publish ----

func cutLine(s string, n int) string {
	return strings.TrimSpace(cutUTF8(plainLine(strings.Join(strings.Fields(s), " ")), n))
}

var needWord = map[string]string{"rescue": "Rescue", "medical": "Medical", "water": "Water", "food": "Food", "help": "Help", "general": "General"}

func (q *need) body(words func(string) string) []byte {
	text := ""
	if q.ended() {
		text = strings.Replace(words("{0}: finished"), "{0}", words(needWord[q.C]), 1)
	} else {
		text = words(needWord[q.C])
		if q.N != nil {
			text += fmt.Sprintf(" (%d)", *q.N)
		}
		text = strings.TrimRight(text+"\n"+q.Place+"\n"+q.Details, "\n")
	}
	var b strings.Builder
	e := json.NewEncoder(&b)
	e.SetEscapeHTML(false)
	e.Encode(struct {
		K    string `json:"k"`
		Text string `json:"text"`
		Req  Need   `json:"req"`
	}{"text", text, q.Need})
	return []byte(strings.TrimSpace(b.String()))
}

var built = time.Date(2026, 12, 31, 0, 0, 0, 0, time.UTC).UnixMilli()

// publish sends the next state of a request of mine.
func (u *User) publish(q *need, words func(string) string) error {
	if u.set.Hidden {
		return errors.New("hidden")
	}
	if now() < built { // servers and phones would refuse it
		return errors.New("bad_time")
	}
	if q.V = min(reqMaxV, q.V+1); q.S != "helped" {
		q.E = nil
	}
	if q.ended() {
		q.Place, q.Details, q.G = "", "", ""
	}
	for len(q.body(words)) > reqBody && q.Details != "" {
		r := []rune(q.Details)
		q.Details = strings.TrimSpace(string(r[:len(r)-1]))
	}
	q.St, q.Reach, q.Shown, q.ShownID = "wait", 0, 0, ""
	id := hex16()
	q.ID, q.Created, q.Came = hex.EncodeToString(id[:]), now(), now()
	raw, err := u.seal2(q.body(words), id, q.Created)
	if err != nil {
		return err
	}
	env, _ := parseEnvelope(raw)
	if _, _, _, ok := parseNeed(env); !ok {
		return errors.New("bad_request")
	}
	if err := u.saveNeed(q); err != nil {
		return err
	}
	for k, c := range u.cargo { // the state before is not needed any more
		if n, _, _, ok := parseNeed(c.env); ok && c.Own && n.R == q.R {
			delete(u.cargo, k)
			u.put(bCargo, k[:], nil)
		}
	}
	u.needs[q.key()] = q
	u.changed("needs")
	return u.launch(raw)
}

func (u *User) seal2(body []byte, id [16]byte, at int64) ([]byte, error) {
	return seal(Envelope{Type: envRoom, ID: id, Created: uint64(at), TTL: userTTL}, u.sign, nil, body)
}

func (u *User) newNeed(c, place, details string, n int, words func(string) string) (string, error) {
	if reqLife[c] == 0 {
		return "", errors.New("bad_request")
	}
	q := &need{Need: Need{R: randomHex(8), C: c, S: "open"}, From: u.id, Place: cutLine(place, reqPlace), Details: cutLine(details, reqDetails)}
	if n > 0 {
		n = min(n, 999)
		q.N = &n
	}
	if err := u.publish(q, words); err != nil {
		return "", err
	}
	u.add(&message{ID: q.ID, Chat: "room", From: u.id, At: now(), Mine: true, Text: cmp.Or(q.Place, q.Details), Need: q.key()}, nil)
	return q.key(), nil
}

// metBy notes that somebody becomes accepted only because I answer their offer.
func (u *User) metBy(id string) {
	if u.isOK(id) {
		return
	}
	for _, q := range u.needs {
		if q.From == u.id && !q.ended() && q.Offers[id] != nil && !slices.Contains(q.Met, id) {
			q.Met = append(q.Met, id)
			u.saveNeed(q)
			return
		}
	}
}

func (u *User) offerHelp(key string, on bool, eta int, text string) error {
	q := u.needs[key]
	if q == nil || u.isMe(q.From) {
		return errors.New("bad_request")
	}
	who, n := u.person(q.From), uint64(0)
	if l := u.theirs(who); l != nil {
		n = l.N
	}
	body := obj{"k": "offer", "r": q.R, "s": "off"}
	if on {
		body["s"] = "on"
		if eta > 0 {
			body["eta"] = min(eta, 240)
		}
		if r := []rune(plainLine(text)); len(r) > 0 {
			body["text"] = string(r[:min(len(r), 200)])
		}
	}
	id := hex16()
	raw, err := u.seal(envPrivate, q.From, u.as(body, q.From, "", n), id, now())
	if err != nil {
		return err
	}
	if on && !u.isOK(who) && q.Lent == "" { // they may answer until their request ends
		q.Lent = cmp.Or(u.bar(who), "new")
	}
	if on {
		u.accept(who)
	}
	q.My = &myOffer{On: on, ID: hex.EncodeToString(id[:]), St: "wait"}
	if !on {
		u.needOver(q)
	}
	if err := u.saveNeed(q); err != nil {
		return err
	}
	u.changed("needs")
	return u.launch(raw)
}

// needAnswer takes what a server says about a request or an offer of mine.
func (u *User) needAnswer(id, code string, serverNow int64) bool {
	for _, q := range u.needs {
		if q.My != nil && q.My.ID == id {
			if q.My.St = "stored"; code != "" {
				q.My.St = "refused"
			}
			u.saveNeed(q)
			u.changed("needs")
			return true
		}
		if q.From != u.id || q.ID != id && q.ShownID != id {
			continue
		}
		switch {
		case code == "":
			q.St, q.Reach = "stored", max(q.Reach, 1)
		case (code == "expired" || code == "bad_time") && q.ShownID == "" && u.srv != nil:
			// Its clock may be the wrong one: the same state once more with its time, for this server alone.
			nid := hex16()
			c := u.cargo[tagOf(u.id, q.ID)]
			if c == nil {
				break
			}
			raw, err := u.seal2(c.env.Body, nid, serverNow)
			if err != nil {
				break
			}
			q.Shown, q.ShownID = serverNow, hex.EncodeToString(nid[:])
			u.srv.tell(obj{"t": "send", "env": text64(raw)})
		default:
			q.St = "refused"
		}
		u.saveNeed(q)
		u.changed("needs")
		return true
	}
	return false
}
