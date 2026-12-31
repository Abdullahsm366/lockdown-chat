package main

import (
	"encoding/hex"
	"encoding/json"
	"errors"
	"maps"
	"slices"
	"time"
)

// What the server keeps about people with several devices. The account is the person: it is the one in the
// list of members, and limits, blocks and the join rule count for it. A device has only its own mail.

var (
	bDevs   = []byte("devs")   // account -> devAcct
	bDevSeq = []byte("devseq") // devAcct.Seq -> account
	bDevOf  = []byte("devof")  // device -> devOwner

	errDevs    = errors.New("bad_devs")
	errOldDevs = errors.New("old_devs")
	errIsAcct  = errors.New("is_account")
)

const (
	devsMax     = 32 << 10
	devsListOld = 35 * 24 * time.Hour
	maxOwnQueue = 2000 // between the devices of one account
)

// devsEntry is what travels between servers and to apps: a list, and the cards of those in it.
type devsEntry struct {
	List  *devList `json:"list"`
	Cards []Card   `json:"cards"`

	Merges []mergeItem `json:"merges,omitempty"` // only towards apps; between servers they have entries of their own
}

type devAcct struct {
	devsEntry
	Seq       uint64          `json:"seq"`
	Merging   bool            `json:"merging,omitempty"` // there are statements about it
	Announced int64           `json:"announced"`         // when this server last wrote it to its log
	Hide      map[string]bool `json:"hide,omitempty"`    // which of the devices ask not to be found
}

type devOwner struct {
	Acct string `json:"acct"`
	TS   int64  `json:"ts"` // of the consent
}

// check verifies everything that does not depend on what is stored here. Sizes come before signatures.
func (e *devsEntry) check() bool {
	if e.List == nil || len(e.Cards) > maxDevices+1 {
		return false
	}
	seen := map[string]bool{}
	for _, c := range e.Cards {
		id := cardID(c)
		if !e.List.has(id) || seen[id] {
			return false
		}
		seen[id] = true
	}
	if !e.List.check() {
		return false
	}
	return !slices.ContainsFunc(e.Cards, func(c Card) bool { return c.check() == nil })
}

func parseDevs(raw []byte) *devsEntry {
	var e devsEntry
	if len(raw) > devsMax || json.Unmarshal(raw, &e) != nil || !e.check() {
		return nil
	}
	return &e
}

func cardID(c Card) string { return hex.EncodeToString(decodeKey(c.SignKey, 32)) }

func (e *devsEntry) card(id string) (c Card, ok bool) {
	i := slices.IndexFunc(e.Cards, func(c Card) bool { return cardID(c) == id })
	if i < 0 {
		return c, false
	}
	return e.Cards[i], true
}

// merge returns the newer of the two lists with the newest card of each of its devices.
func (d devsEntry) merge(e *devsEntry) (out devsEntry, list, cards bool) {
	out.List = d.List
	if e.List.newer(d.List) {
		out.List, list = e.List, true
	}
	for _, x := range out.List.Devs {
		a, had := d.card(x.ID)
		if b, ok := e.card(x.ID); ok && (!had || b.TS > a.TS) {
			a, had, cards = b, true, true
		}
		if had {
			out.Cards = append(out.Cards, a)
		}
	}
	return
}

// ownerOf names the account whose list an identity is in, which is itself for most.
func ownerOf(tx *Tx, id string) string {
	if o, ok := get[devOwner](tx.Bucket(bDevOf), id); ok {
		return o.Acct
	}
	return id
}

// mergedForever is the time in devOwner of an account that became part of another one.
const mergedForever = 1 << 53

// acctOf names the person: also the account that the owner itself was merged into. A merged account whose device
// was removed counts for itself again. It does not log in, but mail that it signed can still come by other ways,
// and must not use up what the person may send.
func acctOf(tx *Tx, id string) string {
	return climb(tx, id, func(id string, o devOwner) bool {
		if o.TS != mergedForever {
			return true
		}
		d, ok := get[devAcct](tx.Bucket(bDevs), o.Acct)
		return ok && d.List.has(id)
	})
}

// rootOf also follows merges whose device was removed.
func rootOf(tx *Tx, id string) string {
	return climb(tx, id, func(string, devOwner) bool { return true })
}

func climb(tx *Tx, id string, ok func(string, devOwner) bool) string {
	for range 4 {
		o, had := get[devOwner](tx.Bucket(bDevOf), id)
		if !had || !ok(id, o) {
			break
		}
		id = o.Acct
	}
	return id
}

// Listed tells whether a device is still in the list that it belongs to. A merged account stays part of the other
// one also when its device was removed.
func (s *Store) Listed(id string) (yes bool) {
	s.db.View(func(tx *Tx) error {
		o := ownerOf(tx, id)
		d, ok := get[devAcct](tx.Bucket(bDevs), o)
		yes = o == id || ok && d.List.has(id)
		return nil
	})
	return
}

// Removed tells whether an identity belongs to an account that became part of another one, and is no longer in the
// list of that one. It does not get in, whatever list it brings.
func (s *Store) Removed(id string) bool { return s.MergedInto(s.Account(id)) != "" }

func (s *Store) Account(id string) (acct string) {
	s.db.View(func(tx *Tx) error { acct = acctOf(tx, id); return nil })
	return
}

// Root is the account that counts for blocks: that of a merged account also after its device was removed.
func (s *Store) Root(id string) (root string) {
	s.db.View(func(tx *Tx) error { root = rootOf(tx, id); return nil })
	return
}

// Person is the member that an identity belongs to.
func (s *Store) Person(id string) (m Member, ok bool) {
	s.db.View(func(tx *Tx) error { m, ok = get[Member](tx.Bucket(bMembers), acctOf(tx, id)); return nil })
	return
}

// CardOf gives the card of a person or of a linked device.
func (s *Store) CardOf(id string) (c Card, hidden, ok bool) {
	s.db.View(func(tx *Tx) error {
		acct := acctOf(tx, id)
		m, known := get[Member](tx.Bucket(bMembers), acct)
		if acct == id {
			c, hidden, ok = m.Card, m.Hidden, known
			return nil
		}
		d, _ := get[devAcct](tx.Bucket(bDevs), ownerOf(tx, id))
		c, ok = d.card(id)
		if x, had := get[Member](tx.Bucket(bMembers), id); had && x.TS > c.TS {
			c, ok = x.Card, true
		}
		hidden = m.Hidden
		return nil
	})
	return
}

// Devs gives the list of an account as it is known here.
func (s *Store) Devs(acct string) (e devsEntry, ok bool) { return s.DevsFor(acct, false) }

// DevsFor gives it as the account itself may see it, or as others may.
func (s *Store) DevsFor(acct string, own bool) (e devsEntry, ok bool) {
	s.db.View(func(tx *Tx) error {
		d, had := get[devAcct](tx.Bucket(bDevs), acct)
		e, ok = d.devsEntry, had
		if had && d.Merging {
			e.Merges = mergesOf(tx, loadMerges(tx), acct, own)
		}
		return nil
	})
	return
}

// DevsAfter returns lists in the order in which they changed: those of people who may be found, and that of the asker.
func (s *Store) DevsAfter(after uint64, mine string, limit int) (out []devsEntry, last uint64, more bool) {
	last = after
	s.db.View(func(tx *Tx) error {
		c := tx.Bucket(bDevSeq).Cursor()
		var merges map[string]mergeRec
		for k, acct := c.Seek(key64(after + 1)); k != nil; k, acct = c.Next() {
			if len(out) == limit {
				more = true
				return nil
			}
			d, ok := get[devAcct](tx.Bucket(bDevs), string(acct))
			if !ok {
				continue
			}
			last = d.Seq
			m, known := get[Member](tx.Bucket(bMembers), string(acct))
			if string(acct) == mine || known && !m.Hidden && tx.Bucket(bBlocked).Get(acct) == nil {
				if d.Merging {
					if merges == nil {
						merges = loadMerges(tx)
					}
					d.Merges = mergesOf(tx, merges, string(acct), string(acct) == mine)
				}
				out = append(out, d.devsEntry)
			}
		}
		return nil
	})
	return
}

// saveDevs keeps a checked list and draws the consequences. The account has to be known here: whoever announces a
// list announces the card before it.
func (s *Store) saveDevs(tx *Tx, e *devsEntry, own bool, fx *Effects) error {
	acct := e.List.Acct
	m, known := get[Member](tx.Bucket(bMembers), acct)
	if !known {
		return errBadEntry
	}
	b := tx.Bucket(bDevs)
	d, had := get[devAcct](b, acct)
	next, list, cards := d.merge(e)
	if had && !list && !cards && !own {
		return nil
	}
	if !had && m.Hidden {
		d.Hide = map[string]bool{acct: true}
	}
	if list && had {
		for _, x := range d.List.Devs {
			if next.List.has(x.ID) {
				continue
			}
			delete(d.Hide, x.ID)
			if o, ok := get[devOwner](tx.Bucket(bDevOf), x.ID); ok && o.Acct == acct {
				if r, _ := get[mergeRec](tx.Bucket(bMerge), x.ID); r.Done != "" {
					fx.Gone = append(fx.Gone, x.ID) // it does not become a person again
					if err := emptyInbox(tx, x.ID); err != nil {
						return err
					}
					continue
				}
				if err := forgetDevice(tx, x.ID, fx); err != nil {
					return err
				}
			}
		}
	}
	if !had {
		for from, r := range loadMerges(tx) {
			d.Merging = d.Merging || slices.ContainsFunc(r.List, func(x mergeSeen) bool { _, to := x.ends(); return from == acct || to == acct })
		}
	}
	blocked := tx.Bucket(bBlocked).Get([]byte(acct)) != nil
	if list {
		for _, x := range next.List.Devs {
			o, taken := get[devOwner](tx.Bucket(bDevOf), x.ID)
			if taken && o.Acct != acct && (o.TS > x.TS || o.TS == x.TS && o.Acct < acct) {
				continue // the later consent counts
			}
			if r, had := get[mergeRec](tx.Bucket(bMerge), x.ID); had && (r.Done != "" || len(r.open()) > 0 || r.stopped(acct, x.TS)) {
				continue // a merge counts only after its wait, and not if it was stopped
			}
			if p, ok := get[Member](tx.Bucket(bMembers), x.ID); ok && p.Admitted {
				continue // a person of their own here
			}
			if err := put(tx.Bucket(bDevOf), []byte(x.ID), devOwner{acct, x.TS}); err != nil {
				return err
			}
			if blocked && tx.Bucket(bBlocked).Get([]byte(x.ID)) == nil {
				if err := blockDevice(tx, x.ID, acct); err != nil {
					return err
				}
			}
		}
	}
	if list || cards || d.Announced == 0 {
		d.List = next.List
		if err := moveDevs(tx, &d); err != nil {
			return err
		}
		fx.Devs = true
	}
	d.devsEntry = next
	if own {
		d.Announced = now()
	}
	return put(b, []byte(acct), d)
}

// forgetDevice ends what a device had through its account, with the mail that waits for it.
func forgetDevice(tx *Tx, id string, fx *Effects) error {
	if err := tx.Bucket(bDevOf).Delete([]byte(id)); err != nil {
		return err
	}
	fx.Gone = append(fx.Gone, id)
	if err := emptyInbox(tx, id); err != nil {
		return err
	}
	m, ok := get[Member](tx.Bucket(bMembers), id) // there if it wrote in the public room
	if !ok || m.Admitted {
		return nil
	}
	if err := tx.Bucket(bMemSeq).Delete(key64(m.Seq)); err != nil {
		return err
	}
	return tx.Bucket(bMembers).Delete([]byte(id))
}

func emptyInbox(tx *Tx, id string) error {
	b := tx.Bucket(bInbox).Bucket([]byte(id))
	if b == nil {
		return nil
	}
	return deleteWhere(b, func([]byte) bool { return true }, nil)
}

// announceDevs writes a list to the log that neighbours copy, or keeps it here if the account is hidden.
func (s *Store) announceDevs(tx *Tx, e *devsEntry, fx *Effects) error {
	m, _ := get[Member](tx.Bucket(bMembers), e.List.Acct)
	if m.Hidden {
		return s.saveDevs(tx, e, false, fx)
	}
	raw, err := json.Marshal(e)
	if err != nil {
		return err
	}
	return s.appendOwn(tx, "devs", string(raw), fx)
}

// DevsNews tells what a list would change here.
func (s *Store) DevsNews(e *devsEntry) (list, cards bool) {
	d, _ := s.Devs(e.List.Acct)
	_, list, cards = d.merge(e)
	return
}

// PutDevs takes a checked list from the app of one of its devices.
func (s *Store) PutDevs(id string, e *devsEntry) (fx Effects, err error) {
	err = s.db.Update(func(tx *Tx) error {
		d, had := get[devAcct](tx.Bucket(bDevs), e.List.Acct)
		next, list, cards := d.merge(e)
		if had && !list && string(d.List.payload()) != string(e.List.payload()) {
			return errOldDevs
		}
		if !next.List.has(id) && acctOf(tx, id) != e.List.Acct {
			return errDevs
		}
		if !list && !cards {
			return nil
		}
		for _, x := range e.List.Devs {
			if p, ok := get[Member](tx.Bucket(bMembers), x.ID); ok && p.Admitted && !d.List.has(x.ID) && !merging(tx, x.ID, e.List.Acct) { // one that a stopped statement left behind changes nothing
				return errIsAcct
			}
		}
		return s.announceDevs(tx, &next, &fx)
	})
	if err == errBadEntry {
		err = errDevs
	}
	return
}

// loginDevs does what a login changes for an account with a list, and returns whose card has to be announced.
func (s *Store) loginDevs(tx *Tx, id string, c Card, hide bool, fx *Effects) (string, Card, bool, error) {
	acct, owner := acctOf(tx, id), ownerOf(tx, id)
	d, ok := get[devAcct](tx.Bucket(bDevs), acct)
	if !ok && acct == id {
		return id, c, hide, nil
	}
	if !ok || acct != id && tx.Bucket(bMembers).Get([]byte(acct)) == nil {
		return id, c, hide, errDevs
	}
	if d.Hide == nil {
		d.Hide = map[string]bool{}
	}
	d.Hide[id] = hide
	maps.DeleteFunc(d.Hide, func(id string, on bool) bool { return !on || acctOf(tx, id) != acct })
	if len(d.Hide) > 0 { // one of them is enough
		hide, d.Announced = true, 0
	}
	if err := put(tx.Bucket(bDevs), []byte(acct), d); err != nil {
		return id, c, hide, err
	}
	if acct == id {
		return id, c, hide, nil
	}
	if err := s.keepDeviceCard(tx, owner, c, hide, fx); err != nil {
		return id, c, hide, err
	}
	if r, _ := get[mergeRec](tx.Bucket(bMerge), id); r.Done != "" && !hide { // older apps still write to it
		if err := s.showCard(tx, id, c, fx); err != nil {
			return id, c, hide, err
		}
	}
	m, _ := get[Member](tx.Bucket(bMembers), acct)
	return acct, m.Card, hide, nil
}

func (s *Store) keepDeviceCard(tx *Tx, acct string, c Card, hide bool, fx *Effects) error {
	d, ok := get[devAcct](tx.Bucket(bDevs), acct)
	if !ok {
		return nil
	}
	next, _, cards := d.merge(&devsEntry{List: d.List, Cards: []Card{c}})
	if !cards {
		return nil
	}
	if hide {
		return s.saveDevs(tx, &next, false, fx)
	}
	return s.announceDevs(tx, &next, fx)
}

// renewDevs announces the list again from time to time, because older servers forget what they do not know.
func (s *Store) renewDevs(tx *Tx, acct string, fx *Effects) error {
	d, ok := get[devAcct](tx.Bucket(bDevs), acct)
	m, _ := get[Member](tx.Bucket(bMembers), acct)
	if !ok || m.Hidden || now()-d.Announced < reannounce.Milliseconds() {
		return nil
	}
	if err := s.announceDevs(tx, &d.devsEntry, fx); err != nil {
		return err
	}
	return s.renewMerges(tx, acct, fx)
}

// showDevice makes the card of a device that writes in the public room known to those who do not know lists.
func (s *Store) showDevice(tx *Tx, id string, fx *Effects) error {
	acct := acctOf(tx, id)
	if acct == id {
		return nil
	}
	p, _ := get[Member](tx.Bucket(bMembers), acct)
	d, _ := get[devAcct](tx.Bucket(bDevs), ownerOf(tx, id))
	c, ok := d.card(id)
	if !ok || p.Hidden {
		return nil
	}
	return s.showCard(tx, id, c, fx)
}

func (s *Store) showCard(tx *Tx, id string, c Card, fx *Effects) error {
	m, had := get[Member](tx.Bucket(bMembers), id)
	if had && c.TS <= m.TS && now()-m.Announced < reannounce.Milliseconds() {
		return nil
	}
	raw, err := json.Marshal(c)
	if err != nil {
		return err
	}
	return s.appendOwn(tx, "member", string(raw), fx)
}

// blockDevice marks a device as blocked because of its account.
func blockDevice(tx *Tx, id, acct string) error {
	if err := dropNeeds(tx, id); err != nil {
		return err
	}
	return tx.Bucket(bBlocked).Put([]byte(id), []byte(acct))
}

// readDevs runs once: lists that arrived before this version stand in the log unread.
func (s *Store) readDevs(tx *Tx) error {
	meta := tx.Bucket(bMeta)
	if meta.Get([]byte("devs")) != nil {
		return nil
	}
	logs := tx.Bucket(bLog)
	err := logs.ForEachBucket(func(o []byte) error {
		var list []string
		if err := logs.Bucket(o).ForEach(func(_, v []byte) error {
			var r record
			if json.Unmarshal(v, &r) == nil && (r.K == "devs" || r.K == "merge") {
				list = append(list, r.D)
			}
			return nil
		}); err != nil {
			return err
		}
		for _, raw := range list {
			if i := parseMerge([]byte(raw)); i != nil {
				if err := s.saveMerge(tx, i, false, &Effects{}); err != nil {
					return err
				}
			}
			if e := parseDevs([]byte(raw)); e != nil {
				if err := s.saveDevs(tx, e, false, &Effects{}); err != nil && err != errBadEntry {
					return err
				}
			}
		}
		return nil
	})
	if err != nil {
		return err
	}
	return meta.Put([]byte("devs"), []byte("1"))
}

// sweepDevs forgets the lists of people who are gone.
func sweepDevs(tx *Tx) error {
	var gone []devAcct
	if err := tx.Bucket(bDevs).ForEach(func(acct, v []byte) error {
		var d devAcct
		if tx.Bucket(bMembers).Get(acct) == nil && json.Unmarshal(v, &d) == nil {
			gone = append(gone, d)
		}
		return nil
	}); err != nil {
		return err
	}
	for _, d := range gone {
		for _, x := range d.List.Devs {
			if r, _ := get[mergeRec](tx.Bucket(bMerge), x.ID); r.Done != "" {
				continue
			}
			if o, ok := get[devOwner](tx.Bucket(bDevOf), x.ID); ok && o.Acct == d.List.Acct {
				if err := tx.Bucket(bDevOf).Delete([]byte(x.ID)); err != nil {
					return err
				}
			}
		}
		if err := tx.Bucket(bDevSeq).Delete(key64(d.Seq)); err != nil {
			return err
		}
		if err := tx.Bucket(bDevs).Delete([]byte(d.List.Acct)); err != nil {
			return err
		}
	}
	return nil
}
