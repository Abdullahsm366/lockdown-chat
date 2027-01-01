package main

import (
	"encoding/hex"
	"encoding/json"
	"errors"
	"log"
	"slices"
	"time"
)

// One person on several devices, on the side of the person. u.id is the identity of this device and u.acct() that of
// the account, which is the one that others know. On the primary, and without a list, both are the same.

var (
	bLists = []byte("devs") // lists of other accounts
	bHeld  = []byte("held") // messages that wait for a list
)

const (
	listOld    = 35 * dayMS // after this, only the primary gets messages
	listRenew  = 30 * dayMS
	listsMax   = maxPeople
	heldMax    = 200
	heldEach   = 20
	gapMost    = 30 * dayMS
	gapAfter   = 5 * dayMS
	aheadMost  = 10 * 60 * 1000 // a time further ahead than this counts as the time of arrival
	peopleEach = 100
	farewell   = 2 * time.Second
)

type ownDevices struct {
	List  *devList          `json:"list"`
	Cards map[string]*Card  `json:"cards"`
	Since map[string]int64  `json:"since"` // when the primary added each one, by its own clock
	Asked map[string]int64  `json:"asked"` // the last question about missed messages, from each
	Gone  bool              `json:"gone"`  // this device was removed
	Out   bool              `json:"out"`   // the primary itself said so, and the data here goes
	New   map[string]int64  `json:"new"`   // devices that were added, until the person closes the notice
	Names map[string]string `json:"names"` // what my devices call themselves

	Hist     []histFile `json:"hist"` // old messages that still have to be fetched
	HistTill int64      `json:"histTill"`

	Told uint64 `json:"told"` // the number of the last list of this account that a server took
}

type otherDevices struct {
	List  *devList         `json:"list"`
	Cards map[string]*Card `json:"cards"`
}

type heldMsg struct {
	Raw  []byte `json:"raw"`
	From string `json:"from"`
	Acct string `json:"acct"`
	At   int64  `json:"at"`
}

// asRef says for which account a device speaks.
type asRef struct {
	Acct string `json:"acct"`
	N    uint64 `json:"n"`
	To   uint64 `json:"to,omitempty"`
	M    string `json:"m,omitempty"`
}

type whoState struct {
	ID  string `json:"id"`
	OK  bool   `json:"ok,omitempty"`
	Bar string `json:"bar,omitempty"`
	TS  int64  `json:"ts"`
}

func (u *User) acct() string {
	if u.own.List != nil {
		return u.own.List.Acct
	}
	return u.id
}

// linked tells whether this is a device of an account whose key is elsewhere.
func (u *User) linked() bool { return u.acct() != u.id }

func (u *User) isMe(id string) bool {
	return id == u.id || u.own.List.has(id) && u.counts(u.own.List.Acct, id)
}

// others are the devices of mine besides this one.
func (u *User) others() (out []string) {
	if u.own.List == nil || u.own.Gone {
		return nil
	}
	for _, id := range append([]string{u.own.List.Acct}, u.devsOf(u.own.List)...) {
		if id != u.id {
			out = append(out, id)
		}
	}
	return
}

func ids(l *devList) (out []string) {
	for _, d := range l.Devs {
		out = append(out, d.ID)
	}
	return
}

func (u *User) saveOwn() error { return u.put(bMeta, []byte("own"), u.own) }

func (u *User) cardOf(id string) *Card {
	if p := u.people[id]; p != nil && p.Card != nil {
		return p.Card
	}
	if c := u.own.Cards[id]; c != nil {
		return c
	}
	if a := u.devOf[id]; a != "" {
		return u.lists[a].Cards[id]
	}
	return nil
}

func (u *User) loadDevices(tx *Tx) error {
	u.own = ownDevices{}
	if raw := tx.Bucket(bMeta).Get([]byte("own")); raw != nil && json.Unmarshal(raw, &u.own) != nil {
		return errDataKey
	}
	clear(u.lists)
	clear(u.devOf)
	clear(u.later)
	clear(u.merges)
	err := errors.Join(
		each(tx.Bucket(bMerges), func(k string, v mergeRec) { u.merges[k] = &v }),
		each(tx.Bucket(bLists), func(k string, v otherDevices) { u.lists[k] = &v }),
		each(tx.Bucket(bHeld), func(k string, v heldMsg) { u.later[tag([]byte(k))] = &v }),
	)
	for a, o := range u.lists {
		u.nameDevices(a, o.List)
	}
	return err
}

// nameDevices notes whose each device is. If two accounts name one, its later consent counts.
func (u *User) nameDevices(acct string, l *devList) {
	for id, a := range u.devOf {
		if a == acct && !l.has(id) {
			delete(u.devOf, id)
		}
	}
	for _, d := range l.Devs {
		if !u.counts(acct, d.ID) {
			continue
		}
		if a := u.devOf[d.ID]; a != "" && a != acct {
			if i := slices.IndexFunc(u.lists[a].List.Devs, func(x devEntry) bool { return x.ID == d.ID }); i >= 0 && u.lists[a].List.Devs[i].TS >= d.TS {
				continue
			}
		}
		u.devOf[d.ID] = acct
	}
}

// takeCards keeps the newest card of each device that is in the list.
func takeCards(have map[string]*Card, l *devList, cards []Card) (map[string]*Card, bool) {
	if have == nil {
		have = map[string]*Card{}
	}
	changed := false
	for id := range have {
		if !l.has(id) {
			delete(have, id)
			changed = true
		}
	}
	if len(cards) > maxDevices+1 {
		return have, changed
	}
	for i := range cards {
		c := &cards[i]
		pub := decodeKey(c.SignKey, 32)
		id := hex.EncodeToString(pub)
		if pub == nil || !l.has(id) || have[id] != nil && have[id].TS >= c.TS || c.check() == nil {
			continue
		}
		have[id], changed = c, true
	}
	return have, changed
}

// learnDevices takes the list of an account, with the cards of its devices.
func (u *User) learnDevices(l *devList, cards []Card) bool {
	if l == nil || !hexID(l.Acct, 32) {
		return false
	}
	mine := l.Acct == u.acct()
	old := u.lists[l.Acct]
	have := u.own.List
	if !mine {
		if have = nil; old != nil {
			have = old.List
		}
	}
	fresh := l.newer(have)
	if !fresh && (have.N != l.N || !cardsNew(u, cards)) {
		return false
	}
	if !l.check() {
		return false
	}
	if !fresh {
		l = have
	}
	for i := range cards { // the card of the account itself is that of the person
		if cards[i].SignKey == b64Key(l.Acct) && !mine {
			u.learn(&cards[i], l.Acct)
		}
	}
	if mine {
		if l.Acct == u.id && fresh && have != nil { // only this device makes them: an account that was in use elsewhere
			log.Print("devices: a newer list of this account came from the network")
			u.own.Told = l.N
		}
		u.noteNew(l)
		u.own.List = l
		u.own.Cards, _ = takeCards(u.own.Cards, l, cards)
		for i := range cards {
			if cards[i].SignKey == b64Key(l.Acct) && l.Acct != u.id && cards[i].check() != nil && (u.own.Cards[l.Acct] == nil || u.own.Cards[l.Acct].TS < cards[i].TS) {
				u.own.Cards[l.Acct] = &cards[i]
			}
		}
		if !l.has(u.id) && !u.own.Gone {
			u.own.Gone = true
			u.changed("gone")
		}
		u.saveOwn()
		u.changed("devices")
		return true
	}
	if old == nil {
		if len(u.lists) >= listsMax && !u.known(l.Acct) {
			return false
		}
		old = &otherDevices{}
		u.lists[l.Acct] = old
	}
	old.List = l
	old.Cards, _ = takeCards(old.Cards, l, cards)
	u.nameDevices(l.Acct, l)
	for _, id := range ids(l) { // a device is not a person of its own
		if p := u.people[id]; p != nil && u.devOf[id] == l.Acct {
			if p.Card != nil && (old.Cards[id] == nil || old.Cards[id].TS < p.Card.TS) {
				old.Cards[id] = p.Card
			}
			if !p.OK && p.Bar == "" && u.asks[id] == nil {
				delete(u.people, id)
				u.savePerson(id)
			}
		}
	}
	u.put(bLists, []byte(l.Acct), old)
	u.changed("people")
	u.release(l.Acct)
	return true
}

func b64Key(id string) string { b, _ := hex.DecodeString(id); return text64(b) }

func cardsNew(u *User, cards []Card) bool {
	return slices.ContainsFunc(cards, func(c Card) bool {
		pub := decodeKey(c.SignKey, 32)
		have := u.cardOf(hex.EncodeToString(pub))
		return pub != nil && (have == nil || have.TS < c.TS)
	})
}

// account finds the person behind a device. wait means that a newer list has to come first.
func (u *User) account(from string, p *payload) (acct string, wait, ok bool) {
	if p == nil || p.As == nil {
		if a := u.devOf[from]; a != "" { // receipts say only which envelope arrived
			return a, false, true
		}
		return from, false, true
	}
	a := p.As
	if !hexID(a.Acct, 32) || a.M != "" && !hexID(a.M, 16) || a.N < 1 && a.Acct != from || a.N > 1<<53 {
		return "", false, false
	}
	if p.Devs != nil && p.Devs.Acct == a.Acct && p.Devs.has(from) {
		cards := p.Cards
		if p.Card != nil {
			cards = append(slices.Clone(cards), *p.Card)
		}
		u.learnDevices(p.Devs, cards)
	}
	if a.N == 0 {
		return from, false, true
	}
	var l *devList
	if a.Acct == u.acct() {
		l = u.own.List
	} else if o := u.lists[a.Acct]; o != nil {
		l = o.List
	}
	if l == nil || l.N < a.N {
		u.askList(a.Acct)
		return a.Acct, a.Acct != from, true
	}
	if l.has(from) && !u.counts(a.Acct, from) { // it may count the days ahead of me: until then it is who it was
		return from, false, true
	}
	return a.Acct, false, l.has(from) && (from == a.Acct || a.Acct == u.acct() || u.devOf[from] == a.Acct)
}

// knownBy notes which list of mine a device has, so that it is not sent with every message.
func (u *User) knownBy(dev string, p *payload) {
	if l := u.own.List; l != nil && p != nil && p.As != nil && p.As.To > u.knows[dev] && p.As.To <= l.N {
		if len(u.knows) > 10000 {
			clear(u.knows)
		}
		u.knows[dev] = p.As.To
	}
}

// askList asks the server for a list, at most once a minute for each account.
func (u *User) askList(acct string) {
	if u.srv == nil || !u.srv.ready || !u.srv.dev || time.Since(u.listAsk[acct]) < time.Minute {
		return
	}
	if len(u.listAsk) > 1000 {
		clear(u.listAsk)
	}
	u.listAsk[acct] = time.Now()
	u.srv.tell(obj{"t": "devs.get", "id": acct})
}

// hold keeps a message until the list of its account comes. Nothing of it is shown.
func (u *User) hold(env *Envelope, from, acct string) bool {
	n := 0
	for _, h := range u.later {
		if h.From == from {
			n++
		}
	}
	if n >= heldEach || len(u.later) >= heldMax {
		return u.lose(1)
	}
	k := envTag(env)
	h := &heldMsg{env.raw, from, acct, now()}
	if u.put(bHeld, k[:], h) != nil {
		return false
	}
	u.later[k] = h
	return true
}

func (u *User) release(acct string) {
	var list []*heldMsg
	for k, h := range u.later {
		if h.Acct == acct {
			list = append(list, h)
			delete(u.later, k)
			u.put(bHeld, k[:], nil)
		}
	}
	slices.SortFunc(list, func(a, b *heldMsg) int { return int(a.At - b.At) })
	for _, h := range list {
		if env, err := parseEnvelope(h.Raw); err == nil {
			u.private(env, "")
		}
	}
}

// ---- sending ----

// theirs is the list by which I write to a person, or nil when only the primary can be reached.
func (u *User) theirs(acct string) *devList {
	if o := u.lists[acct]; o != nil {
		return o.List
	}
	return nil
}

// as signs a body for my account, and brings my list to somebody who may not have it.
func (u *User) as(body obj, dev, m string, to uint64) obj {
	l := u.own.List
	if l == nil && to == 0 && m == "" {
		return body
	}
	out := obj{}
	for k, v := range body {
		out[k] = v
	}
	if l == nil { // no list of my own, but they have to know which copies belong together
		out["as"] = asRef{u.id, 0, to, m}
		return out
	}
	out["as"] = asRef{l.Acct, l.N, to, m}
	if dev != "room" && u.knows[dev] < l.N {
		out["devs"], out["card"] = l, u.card
	}
	return out
}

func (u *User) sayAs(id [16]byte, chat string, body obj, m message) error {
	at, name := now(), hex.EncodeToString(id[:])
	m.ID, m.Chat, m.From, m.At, m.Mine, m.St = name, chat, u.acct(), at, true, "wait"
	if chat == "room" {
		raw, err := u.seal(envRoom, "", u.as(body, chat, "", 0), id, at)
		if err == nil {
			err = u.add(&m, m.clip)
		}
		if err == nil {
			err = u.launch(raw)
		}
		return err
	}
	l := u.theirs(chat)
	if u.linked() && l == nil { // their app would take this device for a stranger
		m.Why = "primary"
		if err := u.add(&m, m.clip); err != nil {
			return err
		}
		return u.toMine([]string{u.acct()}, obj{"op": "send", "to": chat, "m": name, "ts": at, "body": body})
	}
	devs, to := []string{}, uint64(0)
	if l != nil && now()-l.TS < listOld {
		to = l.N
		for _, d := range u.devsOf(l) {
			if u.cardOf(d) == nil { // then their primary passes it on
				to = 0
				continue
			}
			devs = append(devs, d)
		}
	}
	first, err := u.seal(envPrivate, chat, u.as(body, chat, "", to), id, at)
	if err != nil {
		return err
	}
	list := [][]byte{first}
	for _, d := range devs {
		c := hex16()
		text := body
		if m.other != nil {
			text = m.other
		}
		raw, err := u.seal(envPrivate, d, u.as(text, d, name, to), c, at)
		if err != nil {
			log.Print("a copy for a device: ", err)
			problem("error", "devices.copy", err)
			continue
		}
		m.Also = append(m.Also, hex.EncodeToString(c[:]))
		list = append(list, raw)
	}
	if m.other != nil {
		body = m.other
	}
	if err := u.add(&m, m.clip); err != nil {
		return err
	}
	for _, raw := range list {
		if err := u.launch(raw); err != nil {
			return err
		}
	}
	return u.toMine(u.others(), obj{"op": "sent", "to": chat, "m": name, "ts": at, "body": body})
}

// toMine sends something between my own devices.
func (u *User) toMine(to []string, body obj) error {
	body["k"] = "self"
	var errs error
	for _, d := range to {
		raw, err := u.seal(envPrivate, d, body, hex16(), now())
		if err == nil {
			err = u.launch(raw)
		}
		errs = errors.Join(errs, err)
	}
	return errs
}

func (u *User) tellMine(body obj) {
	if list := u.others(); len(list) > 0 {
		if err := u.toMine(list, body); err != nil {
			log.Print("my devices: ", err)
			problem("error", "devices.tell", err)
		}
	}
}

// shareWho tells my devices what I decided about a person.
func (u *User) shareWho(id string) {
	p := u.who(id)
	p.At = now()
	u.savePerson(id)
	u.tellMine(obj{"op": "people", "list": []whoState{{id, p.OK, p.Bar, p.At}}})
}

func (u *User) shareSet() {
	if u.own.List != nil {
		u.own.Asked = cmpMap(u.own.Asked)
		u.set.At = now()
		u.saveSet()
		u.tellMine(obj{"op": "set", "ts": u.set.At, "name": u.set.Name, "who": u.set.Who, "hidden": u.set.Hidden})
	}
}

func cmpMap[V any](m map[string]V) map[string]V {
	if m == nil {
		return map[string]V{}
	}
	return m
}

// ---- receiving from my own devices ----

type selfMsg struct {
	Op     string          `json:"op"`
	To     string          `json:"to"`
	From   string          `json:"from"`
	M      string          `json:"m"`
	TS     int64           `json:"ts"`
	Body   json.RawMessage `json:"body"`
	IDs    []string        `json:"ids"`
	List   []whoState      `json:"list"`
	Name   string          `json:"name"`
	Who    string          `json:"who"`
	Hidden bool            `json:"hidden"`
	Blob   string          `json:"blob"`
	Key    string          `json:"key"`
	Size   int64           `json:"size"`

	Names map[string]string `json:"names"`
}

func fromNow(ts int64) int64 {
	if ts > now()+aheadMost {
		return now()
	}
	return ts
}

// fromMine carries out what one of my devices says. Being mine is not enough: a stolen device must not be able to
// put words into the mouth of others.
func (u *User) fromMine(from string, body []byte) bool {
	var s selfMsg
	if u.own.Gone || u.own.List == nil || !u.isMe(from) || json.Unmarshal(body, &s) != nil {
		return true
	}
	primary := u.acct()
	switch s.Op {
	case "in":
		note := ""
		if r := u.merges[from]; u.id == primary && r != nil && r.Done == primary {
			note = "device"
		} else if u.id == primary { // only what I asked for, and only from the time I asked about
			if g := u.gapOpen[from]; g.until < now() || s.TS < g.since {
				return true
			}
			note = "device"
		} else if from != primary {
			if r := u.merges[from]; r == nil || r.Done != primary { // mail that people still send to the account it was
				return true
			}
			note = "device"
		}
		return u.takeCopy(s, false, note)
	case "sent":
		return u.takeCopy(s, true, "")
	case "send":
		if u.id != primary || !hexID(s.To, 32) || !hexID(s.M, 16) || u.isMe(s.To) || u.has(primary, s.M) {
			return true
		}
		m, p, clip := message{Chat: s.To}, payload{}, []byte(nil)
		var b obj
		if json.Unmarshal(s.Body, &p) != nil || json.Unmarshal(s.Body, &b) != nil || !slices.Contains([]string{"text", "file", "wifi", "voice"}, p.K) {
			return true
		}
		if clip = fillMsg(&m, &p); m.Kind != "" || u.bar(s.To) == "blocked" {
			return true
		}
		for _, k := range []string{"as", "devs", "card", "cards"} {
			delete(b, k)
		}
		if m.clip = clip; clip == nil && m.Voice > 0 {
			return true
		}
		var id [16]byte
		hex.Decode(id[:], []byte(s.M))
		u.accept(s.To)
		if err := u.sayAs(id, s.To, b, m); err != nil {
			log.Print("for my device: ", err)
			problem("error", "devices.say", err)
		}
	case "got":
		for _, m := range u.msgs {
			if m.Mine && m.Chat == s.To && m.St != "got" && slices.Contains(s.IDs, m.ID) {
				m.St, m.Why = "got", ""
				u.saveMsg(m)
			}
		}
		u.changed("chat")
	case "gap":
		u.answerGap(from, s.TS)
	case "read":
		if s.To == "room" || hexID(s.To, 32) {
			delete(u.unread, s.To)
			u.put(bMeta, []byte("unread"), u.unread)
			u.changed("chat")
		}
	case "people":
		for _, w := range s.List[:min(len(s.List), peopleEach)] {
			u.takeWho(w)
		}
		u.changed("people")
	case "set":
		ts := fromNow(s.TS)
		if ts <= u.set.At {
			return true
		}
		u.set.At = ts
		if n := cleanName(s.Name); n != "" && n != u.set.Name {
			u.set.Name, u.set.TS = n, max(now(), u.set.TS+1)
			u.makeCard()
		}
		if slices.Contains([]string{"everyone", "ask", "nobody"}, s.Who) {
			u.set.Who = s.Who
		}
		if s.Hidden && !u.set.Hidden { // turning it off takes a press on this device
			u.set.Hidden = true
			u.dropLinks("")
			u.reconnect()
		}
		u.saveSet()
		u.changed("state")
	case "hist":
		if r := u.merges[from]; from == primary && u.id != primary || u.id == primary && r != nil && r.Done == primary {
			s.From = from
			return u.takeHist(s)
		}
	case "dev":
		if from == primary {
			u.takeNames(s.Names)
		} else if n := s.Names[from]; n != "" {
			u.takeNames(map[string]string{from: n})
		}
		u.saveOwn()
		u.changed("devices")
	case "out":
		if from == primary && u.id != primary {
			u.own.Gone, u.own.Out = true, true
			u.saveOwn()
			u.changed("gone")
		}
	}
	return true
}

func (u *User) takeWho(w whoState) {
	if !hexID(w.ID, 32) || u.isMe(w.ID) || w.Bar != "" && w.Bar != "blocked" && w.Bar != "refused" {
		return
	}
	old := u.people[w.ID]
	if old == nil && len(u.people) >= maxPeople && !u.forgetOne() {
		return
	}
	ts, p := fromNow(w.TS), u.who(w.ID)
	if ts < p.At || ts == p.At && w.Bar != "blocked" {
		return
	}
	switch {
	case w.Bar != "":
		u.refuse(w.ID, w.Bar)
	case w.OK:
		u.accept(w.ID)
	default:
		p.OK, p.Bar = false, ""
	}
	p.At = ts
	u.savePerson(w.ID)
}

// takeCopy files a message that another device of mine sent or received.
func (u *User) takeCopy(s selfMsg, mine bool, note string) bool {
	chat, author := s.From, s.From
	if mine {
		chat, author = s.To, u.acct()
	}
	if !hexID(chat, 32) || !hexID(s.M, 16) || s.TS <= 0 || u.isMe(chat) {
		return true
	}
	if m := u.mineBy(s.M); mine && m != nil && m.Chat == chat && m.St == "wait" && m.Why == "primary" { // the primary sent it for me
		m.St, m.Why = "stored", ""
		u.saveMsg(m)
		u.changed("chat")
	}
	if u.has(author, s.M) {
		return true
	}
	var p payload
	if json.Unmarshal(s.Body, &p) != nil {
		return true
	}
	m := &message{ID: s.M, Chat: chat, From: author, At: min(s.TS, now()), Mine: mine, Via: note}
	if mine {
		m.St = "stored"
	}
	clip := fillMsg(m, &p)
	if m.Kind == "broken" {
		return true
	}
	if mine && u.bar(chat) == "" {
		u.accept(chat)
	}
	return u.add(m, clip) == nil
}

// bodyOf writes a stored message again as it was said.
func (u *User) bodyOf(m *message) obj {
	switch {
	case m.Voice > 0:
		if b := u.clip(m.Seq); b != nil {
			return obj{"k": "voice", "id": m.ID, "ms": m.MS, "data": text64(b)}
		}
		if f := m.File; f != nil {
			return obj{"k": "voice", "id": m.ID, "ms": m.MS, "blob": f.Blob, "key": f.Key, "size": f.Size}
		}
	case m.File != nil:
		f := m.File
		return obj{"k": "file", "name": f.Name, "mime": f.Mime, "size": f.Size, "blob": f.Blob, "key": f.Key, "thumb": f.Thumb, "ms": f.MS}
	case m.Wifi != nil:
		return obj{"k": "wifi", "ssid": m.Wifi.SSID, "pass": m.Wifi.Pass, "sec": m.Wifi.Sec}
	case m.Kind == "" && m.Text != "":
		return obj{"k": "text", "text": m.Text}
	}
	return nil
}

func (u *User) passOn(m *message, body obj) {
	u.tellMine(obj{"op": "in", "from": m.From, "m": m.ID, "ts": m.At, "body": body})
}

type gapAsk struct{ since, until int64 }

// askGap asks for what this device missed: a linked one asks the primary, and the primary asks the others.
func (u *User) askGap(since int64) {
	list := u.others()
	if len(list) == 0 {
		return
	}
	if u.linked() {
		list = list[:1]
	}
	since = max(since, now()-gapMost)
	for _, id := range list {
		u.gapOpen[id] = gapAsk{since, now() + dayMS}
	}
	if err := u.toMine(list, obj{"op": "gap", "ts": since}); err != nil {
		log.Print("missed messages: ", err)
		problem("error", "devices.gap", err)
	}
}

// answerGap sends one device what it missed, but nothing from before it was linked: that takes a decision on the primary.
func (u *User) answerGap(to string, since int64) {
	u.own.Asked = cmpMap(u.own.Asked)
	if u.linked() && to != u.acct() || now()-u.own.Asked[to] < 60*60*1000 {
		return
	}
	u.own.Asked[to] = now()
	u.saveOwn()
	since = max(since, now()-gapMost)
	if !u.linked() {
		at, ok := u.own.Since[to]
		if !ok {
			return
		}
		since = max(since, at)
	}
	for _, m := range u.msgs {
		if m.Chat == "room" || m.At < since || m.Via == "device" {
			continue
		}
		body := u.bodyOf(m)
		if body == nil {
			continue
		}
		o := obj{"op": "in", "from": m.From, "m": m.ID, "ts": m.At, "body": body}
		if m.Mine {
			delete(o, "from")
			o["op"], o["to"] = "sent", m.Chat
		}
		if err := u.toMine([]string{to}, o); err != nil {
			log.Print("missed messages: ", err)
			problem("error", "devices.gap", err)
			return
		}
	}
}

// ---- the list of my account ----

func (u *User) signList(devs []devEntry) error {
	if u.linked() {
		return errors.New("not_primary")
	}
	l := &devList{Acct: u.id, N: 1, TS: now(), Devs: devs}
	if old := u.own.List; old != nil {
		l.N, l.TS, l.RK = old.N+1, max(now(), old.TS+1), old.RK
	} else if u.set.Back { // there may have been lists before the recovery, and only a larger number counts
		l.N = uint64(now() / 1000)
	}
	l.sign(u.sign)
	if !l.check() {
		return errors.New("bad_request")
	}
	u.noteNew(l)
	u.own.List = l
	u.own.Cards, _ = takeCards(u.own.Cards, l, nil)
	u.own.Since = cmpMap(u.own.Since)
	for id := range u.own.Since {
		if !l.has(id) {
			delete(u.own.Since, id)
		}
	}
	if err := u.saveOwn(); err != nil {
		return err
	}
	u.publish1()
	u.changed("devices")
	return nil
}

// noteNew remembers which devices a list adds. Every device of mine shows that for at least a day, because one
// minute with an open phone would be enough to read along for good.
func (u *User) noteNew(l *devList) {
	u.own.New = cmpMap(u.own.New)
	for _, id := range ids(l) {
		if !u.own.List.has(id) {
			u.own.New[id] = now()
			u.changed("device")
		}
	}
	for id := range u.own.New {
		if !l.has(id) {
			delete(u.own.New, id)
		}
	}
}

// publish1 gives the list to the server, with the cards of all devices.
func (u *User) publish1() {
	if s := u.srv; s != nil && s.ready && s.dev && u.own.List != nil && !u.own.Gone && !time.Now().Before(u.goodbye) {
		s.tell(obj{"t": "devs.put", "list": u.own.List, "cards": u.myCards()})
		u.toldAt = time.Now()
	}
}

const (
	putWait  = 6 * time.Second
	putAgain = 10 * time.Minute // servers count the lists of a day
)

// untold tells whether servers still go by an older list. A device that was removed may then still get messages.
func (u *User) untold() bool {
	l := u.own.List
	return l != nil && !u.linked() && l.N > u.own.Told && (l.N > 1 || len(l.Devs) > 0) && now()-l.TS > putWait.Milliseconds()
}

// putList looks from time to time whether the server took the list, and says it again if not.
func (u *User) putList() {
	if un := u.untold(); un != u.wasUntold {
		u.wasUntold = un
		u.changed("devices")
	}
	if u.wasUntold && time.Since(u.toldAt) > putAgain {
		u.publish1()
	}
}

func (u *User) listTold(n uint64, ok bool) {
	was := u.own.Told
	if l := u.own.List; l == nil || u.linked() {
		return
	} else if !ok {
		u.own.Told = 0
	} else if n <= l.N {
		u.own.Told = max(was, n)
	}
	if was != u.own.Told {
		u.saveOwn()
		u.changed("devices")
	}
}

func (u *User) myCards() []Card {
	out := []Card{u.card}
	for _, id := range u.others() {
		if c := u.own.Cards[id]; c != nil {
			out = append(out, *c)
		}
	}
	return out
}

// addDevice puts a device that signed its consent into the list, and gives it what it needs to begin.
func (u *User) addDevice(d devEntry, c Card) error {
	pub := c.check()
	if pub == nil || hex.EncodeToString(pub) != d.ID || u.isMe(d.ID) {
		return errors.New("bad_request")
	}
	devs := []devEntry{}
	if u.own.List != nil {
		devs = slices.Clone(u.own.List.Devs)
	}
	if len(devs) >= maxDevices {
		return errors.New("too_many")
	}
	if err := u.signList(append(devs, d)); err != nil {
		return err
	}
	u.own.Cards[d.ID], u.own.Since[d.ID] = &c, now()
	if err := u.saveOwn(); err != nil {
		return err
	}
	u.publish1()
	var list []whoState
	send := func() {
		if len(list) > 0 {
			if err := u.toMine([]string{d.ID}, obj{"op": "people", "list": list}); err != nil {
				log.Print("a new device: ", err)
				problem("error", "devices.people", err)
			}
		}
		list = nil
	}
	for id, p := range u.people {
		if p.OK || p.Bar != "" {
			if list = append(list, whoState{id, p.OK, p.Bar, max(p.At, 1)}); len(list) == peopleEach {
				send()
			}
		}
	}
	send()
	return u.toMine([]string{d.ID}, obj{"op": "set", "ts": max(u.set.At, 1), "name": u.set.Name, "who": u.set.Who, "hidden": u.set.Hidden})
}

func (u *User) removeDevice(id string) error {
	if u.own.List == nil || id == u.id || !u.own.List.has(id) {
		return errors.New("bad_request")
	}
	if err := u.toMine([]string{id}, obj{"op": "out"}); err != nil {
		log.Print("removing a device: ", err)
		problem("error", "devices.remove", err)
	}
	for k, c := range u.cargo { // what still waits here for it, except the farewell
		if c.Own && hex.EncodeToString(c.env.To[:]) == id && now()-c.At > 1000 {
			delete(u.cargo, k)
			u.put(bCargo, k[:], nil)
		}
	}
	u.goodbye = time.Now().Add(farewell) // the server cuts it off as soon as it has the list, so the farewell goes first
	time.AfterFunc(farewell, func() {
		u.mu.Lock()
		defer u.mu.Unlock()
		if !u.closed.Load() {
			u.publish1()
		}
	})
	return u.signList(slices.DeleteFunc(slices.Clone(u.own.List.Devs), func(d devEntry) bool { return d.ID == id }))
}

// join makes this device part of an account, by the list that its primary signed.
func (u *User) joinAccount(l *devList, cards []Card) error {
	if u.own.List != nil || !l.check() || !l.has(u.id) || l.Acct == u.id {
		return errors.New("bad_request")
	}
	c, _ := takeCards(nil, l, cards)
	for i := range cards {
		if cards[i].SignKey == b64Key(l.Acct) && cards[i].check() != nil {
			c[l.Acct] = &cards[i]
		}
	}
	if c[l.Acct] == nil {
		return errors.New("bad_request")
	}
	u.own = ownDevices{List: l, Cards: c, New: map[string]int64{u.id: now()}}
	u.set.Name, u.set.TS = c[l.Acct].Name, max(now(), u.set.TS+1)
	u.makeCard()
	return errors.Join(u.saveOwn(), u.saveSet())
}

// sweepDevices renews my list and drops what waited too long. The caller holds mu.
func (u *User) sweepDevices() {
	u.carryOut()
	for k, h := range u.later {
		if now()-h.At > weekMS {
			delete(u.later, k)
			u.put(bHeld, k[:], nil)
		}
	}
	if l := u.own.List; l != nil && !u.linked() && now()-l.TS > listRenew {
		if err := u.signList(l.Devs); err != nil {
			log.Print("devices: ", err)
			problem("error", "devices.list", err)
		}
	}
}
