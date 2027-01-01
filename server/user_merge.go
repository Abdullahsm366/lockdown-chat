package main

import (
	"errors"
	"log"
	"slices"
	"time"
)

// Joining two accounts, on the side of the person and of those who know them. merge.go has the statement itself.
// Until the wait is over nothing changes: a list may already name the account that goes, but it does not count.

var bMerges = []byte("merges") // the account that goes -> mergeRec

const (
	mergeHere = mergeWait + 65*time.Minute // about as long as a server waits; it does not matter who is first
	mergesMax = 2000
)

// personal tells whether an identity is somebody here. A list alone does not turn such a person into a device.
func (u *User) personal(id string) bool {
	p := u.people[id]
	return p != nil && (p.OK || p.Bar != "") || slices.ContainsFunc(u.msgs, func(m *message) bool { return m.Chat == id })
}

// counts tells whether a device in the list of acct speaks for it already.
func (u *User) counts(acct, id string) bool {
	if id == acct || acct == u.acct() && id == u.id {
		return true
	}
	if r := u.merges[id]; r != nil {
		return r.Done == acct
	}
	return acct == u.acct() || !u.personal(id)
}

// devsOf lists the devices that count.
func (u *User) devsOf(l *devList) (out []string) {
	for _, id := range ids(l) {
		if u.counts(l.Acct, id) {
			out = append(out, id)
		}
	}
	return
}

// takeMerge keeps a statement or a stop, from a server or from a device of mine.
func (u *User) takeMerge(i *mergeItem) bool {
	from, to := i.ends()
	mine := from == u.acct() || to == u.acct()
	r := u.merges[from]
	if r == nil {
		if !mine && (len(u.merges) >= mergesMax || !u.personal(from) && !u.personal(to)) {
			return false
		}
		r = &mergeRec{}
	}
	if r.Done != "" || r.has(i) || !i.check() {
		return false
	}
	n := 0
	for _, x := range r.List {
		if (x.Merge != nil) == (i.Merge != nil) {
			n++
		}
	}
	known := i.Stop != nil && slices.ContainsFunc(r.List, func(x mergeSeen) bool { return x.Merge != nil && i.Stop.stops(x.Merge) })
	if n >= mergesAll && !known || i.Merge != nil && len(r.open()) >= mergesOpen {
		return false
	}
	next := &mergeRec{List: append(slices.Clone(r.List), mergeSeen{mergeItem: *i, First: now()})}
	if u.put(bMerges, []byte(from), next) != nil {
		return false
	}
	u.merges[from] = next
	if mine {
		u.changed("devices")
	}
	return true
}

func (r *mergeRec) dueHere(t int64) bool {
	l := r.open()
	return r.Done == "" && len(l) == 1 && t-l[0].First >= mergeHere.Milliseconds()
}

// carryOut joins the accounts whose wait is over. The caller holds mu.
func (u *User) carryOut() {
	for from, r := range u.merges {
		if !r.dueHere(now()) {
			continue
		}
		to := r.open()[0].Merge.To
		if t := u.merges[to]; t != nil && t.Done != "" { // it went itself; no chains and no circles
			continue
		}
		l := u.theirs(to)
		if to == u.acct() {
			l = u.own.List
		}
		if !l.has(from) || from == u.id && u.linked() {
			continue
		}
		done := func() bool {
			next := &mergeRec{List: r.List, Done: to}
			if u.put(bMerges, []byte(from), next) != nil {
				return false
			}
			u.merges[from] = next
			return true
		}
		var err error
		switch {
		case from == u.id:
			err = u.goInto(to, l, done)
		default:
			if done() {
				err = u.joinPeople(from, to)
			}
			if to == u.acct() {
				u.own.HistTill = now() + histFor
				u.own.Since = cmpMap(u.own.Since)
				u.own.Since[from] = now()
				err = errors.Join(err, u.saveOwn())
			}
		}
		if err != nil {
			log.Print("joining accounts: ", err)
			problem("error", "merge.carry", err)
			continue
		}
		u.changed("state")
		u.changed("chat")
	}
}

// goInto makes this device, which was an account, a device of the other one.
func (u *User) goInto(to string, l *devList, done func() bool) error {
	o := u.lists[to]
	card := u.cardOf(to)
	if o == nil || card == nil {
		return errors.New("the other account is not known yet")
	}
	cards := []Card{*card}
	for _, c := range o.Cards {
		cards = append(cards, *c)
	}
	if !done() {
		return errDataKey
	}
	names, was := u.own.Names, u.id
	u.own = ownDevices{}
	if err := u.joinAccount(l, cards); err != nil {
		return err
	}
	u.own.Names, u.own.HistTill = cmpMap(names), now()+histFor
	delete(u.lists, to)
	u.put(bLists, []byte(to), nil)
	for id, a := range u.devOf {
		if a == to {
			delete(u.devOf, id)
		}
	}
	for _, m := range u.msgs {
		if m.From == was {
			m.From = to
			u.saveMsg(m)
		}
	}
	u.dropChat(to) // what the two accounts wrote to each other
	delete(u.people, to)
	u.savePerson(to)
	var list []whoState
	for id, p := range u.people {
		if p.OK || p.Bar != "" {
			if list = append(list, whoState{id, p.OK, p.Bar, max(p.At, 1)}); len(list) == peopleEach {
				u.toMine([]string{to}, obj{"op": "people", "list": list})
				list = nil
			}
		}
	}
	if len(list) > 0 {
		u.toMine([]string{to}, obj{"op": "people", "list": list})
	}
	u.histAsk = to
	u.reconnect()
	return u.saveOwn()
}

func (u *User) dropChat(id string) {
	u.msgs = slices.DeleteFunc(u.msgs, func(m *message) bool {
		if m.Chat != id {
			return false
		}
		u.put(bMsgs, key64(m.Seq), nil)
		u.put(bClips, key64(m.Seq), nil)
		return true
	})
	delete(u.unread, id)
	u.put(bMeta, []byte("unread"), u.unread)
}

// joinPeople makes one conversation of two.
func (u *User) joinPeople(from, to string) error {
	mine := to == u.acct()
	if b := u.people[from]; b != nil {
		if !mine {
			a := u.who(to)
			a.OK, a.First = a.OK || b.OK, min(a.First, b.First)
			if b.Bar == "blocked" || a.Bar == "blocked" {
				a.OK, a.Bar = false, "blocked"
			} else if a.OK {
				a.Bar = ""
			}
			u.savePerson(to)
			if o := u.lists[to]; o != nil && b.Card != nil && (o.Cards[from] == nil || o.Cards[from].TS < b.Card.TS) {
				o.Cards = cmpMap(o.Cards)
				o.Cards[from] = b.Card
			}
		} else if b.Card != nil && u.own.Cards[from] == nil {
			u.own.Cards = cmpMap(u.own.Cards)
			u.own.Cards[from] = b.Card
		}
		delete(u.people, from)
		u.savePerson(from)
	}
	if mine {
		u.dropChat(from)
	}
	moved := false
	for _, m := range u.msgs {
		if m.Chat != from && m.From != from {
			continue
		}
		if m.Chat == from {
			m.Chat, moved = to, true
		}
		if m.From == from {
			m.From = to
		}
		m.Mine = m.Mine || mine
		if err := u.saveMsg(m); err != nil {
			return err
		}
	}
	if n := u.unread[from]; n > 0 {
		delete(u.unread, from)
		u.unread[to] += n
		u.put(bMeta, []byte("unread"), u.unread)
	}
	if a := u.asks[from]; a != nil {
		delete(u.asks, from)
		u.put(bAsks, []byte(from), nil)
		for _, raw := range a.List {
			if env, err := parseEnvelope(raw); err == nil && !mine {
				defer u.private(env, "")
			}
		}
	}
	if o := u.lists[to]; o != nil {
		u.nameDevices(to, o.List)
		u.put(bLists, []byte(to), o)
	}
	delete(u.lists, from)
	u.put(bLists, []byte(from), nil)
	if moved {
		if err := u.resort(); err != nil {
			return err
		}
	}
	if !mine && moved {
		u.add(&message{ID: randomHex(16), Chat: to, From: to, At: now(), Kind: "joined", Old: true}, nil)
	}
	u.release(to)
	u.changed("people")
	return nil
}

// mergeNow signs the statement that the other side signed first, and gives it to the server before the list.
func (u *User) mergeNow(m *mergeStmt, d devEntry, c Card) error {
	full := signMergeTo(m, u.sign)
	if full == nil || full.To != u.id || full.From != d.ID || full.TS != d.TS { // a stop also ends the consent, which it finds by the time
		return errLink
	}
	if u.merges[full.From] == nil || !u.merges[full.From].has(&mergeItem{Merge: full}) {
		if !u.takeMerge(&mergeItem{Merge: full}) {
			return errors.New("bad_merge")
		}
	}
	*m = *full
	u.tellMerges()
	u.learn(&c, d.ID)
	devs := slices.DeleteFunc(slices.Clone(u.own.List.Devs), func(x devEntry) bool { return x.ID == d.ID })
	if len(devs) >= maxDevices {
		return errors.New("too_many")
	}
	if err := u.signList(append(devs, d)); err != nil {
		return err
	}
	u.own.Cards = cmpMap(u.own.Cards)
	u.own.Cards[d.ID] = &c
	u.publish1()
	return u.saveOwn()
}

// tellMerges gives my open statements to the server. It does no harm to say them again.
func (u *User) tellMerges() {
	s := u.srv
	if s == nil || !s.ready || !s.dev {
		return
	}
	for _, r := range u.merges {
		if r.Done != "" {
			continue
		}
		for _, x := range r.List {
			from, to := x.ends()
			if from != u.id && to != u.id {
				continue
			}
			if x.Merge != nil {
				if slices.ContainsFunc(r.open(), func(o mergeSeen) bool { return o.Merge.TS == x.Merge.TS && o.Merge.To == x.Merge.To }) {
					s.tell(obj{"t": "merge.put", "merge": x.Merge})
				}
			} else {
				s.tell(obj{"t": "merge.stop", "stop": x.Stop})
			}
		}
	}
}

// stopMerge ends a statement for good. Either account can do that during the wait.
func (u *User) stopMerge(from string) error {
	r := u.merges[from]
	if r == nil || r.Done != "" || u.linked() {
		return errIn
	}
	some := false
	for _, x := range r.open() {
		if x.Merge.From == u.id || x.Merge.To == u.id {
			some = u.takeMerge(&mergeItem{Stop: x.Merge.stop(u.sign)}) || some
		}
	}
	if !some {
		return errIn
	}
	u.tellMerges()
	return u.dropStopped()
}

// dropStopped takes accounts out of my list whose statement was stopped, on whichever side. Left there they would
// be shown nowhere, and a server refuses a list with a person in it whom no statement joins.
func (u *User) dropStopped() error {
	if u.linked() || u.own.List == nil {
		return nil
	}
	stopped := func(d devEntry) bool {
		r := u.merges[d.ID]
		if r == nil || r.Done != "" {
			return false
		}
		is := func(x mergeSeen) bool { return x.Merge != nil && x.Merge.To == u.id && x.Merge.TS == d.TS }
		return slices.ContainsFunc(r.List, is) && !slices.ContainsFunc(r.open(), is)
	}
	if !slices.ContainsFunc(u.own.List.Devs, stopped) {
		return nil
	}
	return u.signList(slices.DeleteFunc(slices.Clone(u.own.List.Devs), stopped))
}

// mergesView is what the page says about accounts of mine that are going to be joined.
func (u *User) mergesView() []obj {
	out := []obj{}
	for from, r := range u.merges {
		if r.Done != "" {
			continue
		}
		l := r.open()
		for _, x := range l {
			if from != u.acct() && x.Merge.To != u.acct() {
				continue
			}
			out = append(out, obj{"from": from, "goes": from == u.acct(), "fromName": u.nameOf(from), "toName": u.nameOf(x.Merge.To), "at": x.First + mergeHere.Milliseconds(), "two": len(l) > 1, "can": !u.linked()})
		}
	}
	return out
}
