package main

import (
	"encoding/json"
	"errors"
	"slices"
	"strconv"
	"strings"
	"time"
)

var (
	bMerge = []byte("merge") // the account that goes -> mergeRec

	errMerged  = errors.New("is_merged")
	errCircle  = errors.New("merge_circle")
	errMany    = errors.New("slow_down")
	errNoDevs  = errors.New("no_devs")
	errUnknown = errors.New("unknown_merge")
	errStopped = errors.New("merge_stopped")
	errHidden  = errors.New("hidden")
)

const (
	mergesOpen  = 5                  // statements about one account that stand at the same time
	mergesAll   = 20                 // with those that were stopped
	stopsEarly  = 10                 // stops that came before their statement, of the account itself and of others
	mergesNew   = 2000               // accounts with statements, before those that nobody here knows are turned away
	mergeNews   = 7 * 24 * time.Hour // for the card of an account to arrive
	mergeForget = 400 * 24 * time.Hour
)

// mergeItem is one statement or one stop, as it travels between servers and to apps.
type mergeItem struct {
	Merge *mergeStmt `json:"merge,omitempty"`
	Stop  *mergeStop `json:"stop,omitempty"`
}

func (i *mergeItem) check() bool {
	return i.Merge != nil && i.Stop == nil && i.Merge.check() || i.Merge == nil && i.Stop.check()
}

func (i *mergeItem) ends() (from, to string) {
	if i.Merge != nil {
		return i.Merge.From, i.Merge.To
	}
	return i.Stop.From, i.Stop.To
}

type mergeSeen struct {
	mergeItem
	First     int64 `json:"first"`  // by the clock of this server, only for tidying up
	Waited    int64 `json:"waited"` // milliseconds that really passed here since
	Counting  bool  `json:"counting"`
	Announced int64 `json:"announced"`
}

type mergeRec struct {
	List []mergeSeen `json:"list"`
	Past []string    `json:"past,omitempty"` // what was stopped long ago, so that it cannot be sent again
	Done string      `json:"done,omitempty"` // it was carried out, for good
	At   int64       `json:"at,omitempty"`   // and when
}

// open lists the statements that nobody has stopped.
func (r *mergeRec) open() (out []mergeSeen) {
	for _, m := range r.List {
		if m.Merge != nil && !slices.ContainsFunc(r.List, func(s mergeSeen) bool { return s.Stop != nil && s.Stop.stops(m.Merge) }) {
			out = append(out, m)
		}
	}
	return
}

// mark is the short form of a statement or stop in mergeRec.Past.
func (i *mergeItem) mark() string {
	_, to := i.ends()
	ts := int64(0)
	if i.Merge != nil {
		ts = i.Merge.TS
	} else {
		ts = i.Stop.TS
	}
	return to[:16] + strconv.FormatInt(ts, 36)
}

// stopped tells whether a consent came with a statement for this account that was stopped, or before it.
func (r *mergeRec) stopped(acct string, ts int64) bool {
	return slices.ContainsFunc(r.List, func(x mergeSeen) bool { return x.Stop != nil && x.Stop.To == acct && ts <= x.Stop.TS }) ||
		slices.ContainsFunc(r.Past, func(m string) bool {
			t, err := strconv.ParseInt(strings.TrimPrefix(m, acct[:16]), 36, 64)
			return strings.HasPrefix(m, acct[:16]) && err == nil && ts <= t
		})
}

func (r *mergeRec) past(i *mergeItem) bool { return slices.Contains(r.Past, i.mark()) }

func (r *mergeRec) has(i *mergeItem) bool {
	return slices.ContainsFunc(r.List, func(m mergeSeen) bool {
		if i.Merge != nil {
			return m.Merge != nil && m.Merge.To == i.Merge.To && m.Merge.TS == i.Merge.TS
		}
		return m.Stop != nil && m.Stop.To == i.Stop.To && m.Stop.TS == i.Stop.TS && m.Stop.By == i.Stop.By
	})
}

func parseMerge(raw []byte) *mergeItem {
	var i mergeItem
	if len(raw) > 2000 || json.Unmarshal(raw, &i) != nil || !i.check() {
		return nil
	}
	return &i
}

// saveMerge keeps a checked statement or stop. It changes nothing else until the wait is over.
func (s *Store) saveMerge(tx *Tx, i *mergeItem, own bool, fx *Effects) error {
	from, to := i.ends()
	b := tx.Bucket(bMerge)
	r, _ := get[mergeRec](b, from)
	if r.has(i) {
		if own {
			for k := range r.List {
				if x := &r.List[k]; (x.Merge != nil) == (i.Merge != nil) && (&mergeRec{List: []mergeSeen{*x}}).has(i) {
					x.Announced = now()
				}
			}
			return put(b, []byte(from), r)
		}
		return nil
	}
	if r.past(i) {
		return nil
	}
	if r.Done != "" {
		return nil // the first that was carried out is the only one
	}
	if len(r.List) == 0 && tx.Bucket(bMembers).Get([]byte(from)) == nil && countKeys(b, mergesNew) >= mergesNew {
		return nil // the card of that account can come later, but not of any number
	}
	stated := i.Stop != nil && slices.ContainsFunc(r.List, func(x mergeSeen) bool { return x.Merge != nil && i.Stop.stops(x.Merge) })
	switch {
	case i.Merge != nil:
		n := 0
		for _, x := range r.List {
			if x.Merge != nil {
				n++
			}
		}
		if len(r.open()) >= mergesOpen || n >= mergesAll {
			return nil
		}
	case !stated: // from another log, ahead of its statement
		var early []int
		for k, x := range r.List {
			if x.Stop == nil || (x.Stop.By == from) != (i.Stop.By == from) {
				continue // those of the account itself are not pushed out by those of others
			}
			if !slices.ContainsFunc(r.List, func(m mergeSeen) bool { return m.Merge != nil && x.Stop.stops(m.Merge) }) {
				early = append(early, k)
			}
		}
		if len(early) >= stopsEarly {
			r.List = slices.Delete(r.List, early[0], early[0]+1)
		}
	}
	x := mergeSeen{mergeItem: *i, First: now()}
	if own {
		x.Announced = now()
	}
	r.List = append(r.List, x)
	if err := put(b, []byte(from), r); err != nil {
		return err
	}
	if o, ok := get[devOwner](tx.Bucket(bDevOf), from); ok && o.Acct == to && i.Merge != nil {
		if err := tx.Bucket(bDevOf).Delete([]byte(from)); err != nil { // the list came first, and has to wait too
			return err
		}
	}
	return s.touchDevs(tx, fx, from, to)
}

// touchDevs sends the lists of these accounts to the apps again.
func (s *Store) touchDevs(tx *Tx, fx *Effects, accts ...string) error {
	fx.Devs = true
	for _, a := range accts {
		d, ok := get[devAcct](tx.Bucket(bDevs), a)
		if !ok {
			continue
		}
		d.Merging = true
		if err := moveDevs(tx, &d); err != nil {
			return err
		}
		if err := put(tx.Bucket(bDevs), []byte(a), d); err != nil {
			return err
		}
	}
	return nil
}

// moveDevs puts a list at the end of the order in which lists changed.
func moveDevs(tx *Tx, d *devAcct) error {
	idx := tx.Bucket(bDevSeq)
	if err := idx.Delete(key64(d.Seq)); err != nil {
		return err
	}
	d.Seq, _ = idx.NextSequence()
	return idx.Put(key64(d.Seq), []byte(d.List.Acct))
}

// mergesOf gives what is known about an account, whether it goes or stays. Others do not learn of someone hidden.
func mergesOf(tx *Tx, all map[string]mergeRec, acct string, own bool) (out []mergeItem) {
	for from, r := range all {
		for _, x := range r.List {
			if _, to := x.ends(); (from == acct || to == acct) && (r.Done == "" || r.Done == to) && (own || !anyHidden(tx, from, to)) {
				out = append(out, x.mergeItem)
			}
		}
	}
	return
}

func anyHidden(tx *Tx, ids ...string) bool {
	return slices.ContainsFunc(ids, func(id string) bool {
		m, _ := get[Member](tx.Bucket(bMembers), id)
		return m.Hidden
	})
}

func countKeys(b *Bucket, max int) (n int) {
	c := b.Cursor()
	for k, _ := c.First(); k != nil && n < max; k, _ = c.Next() {
		n++
	}
	return
}

func loadMerges(tx *Tx) map[string]mergeRec {
	out := map[string]mergeRec{}
	tx.Bucket(bMerge).ForEach(func(k, v []byte) error {
		var r mergeRec
		if json.Unmarshal(v, &r) == nil {
			out[string(k)] = r
		}
		return nil
	})
	return out
}

// merging tells whether a list may name an account that is a person here: only with a statement that still stands.
func merging(tx *Tx, from, to string) bool {
	r, _ := get[mergeRec](tx.Bucket(bMerge), from)
	return r.Done == to || r.Done == "" && slices.ContainsFunc(r.open(), func(m mergeSeen) bool { return m.Merge.To == to })
}

// PutMerge takes a checked statement or stop from an app.
func (s *Store) PutMerge(i *mergeItem) (fx Effects, err error) {
	err = s.db.Update(func(tx *Tx) error {
		from, to := i.ends()
		r, _ := get[mergeRec](tx.Bucket(bMerge), from)
		switch {
		case r.has(i):
			return nil
		case r.Done != "":
			return errMerged
		case r.past(i) && i.Stop != nil:
			return nil
		case r.past(i):
			return errStopped
		}
		if i.Merge != nil {
			if tx.Bucket(bDevs).Get([]byte(from)) == nil || tx.Bucket(bDevs).Get([]byte(to)) == nil {
				return errNoDevs // the other apps of both have to know lists
			}
			if anyHidden(tx, from, to) {
				return errHidden // the statement goes to everyone
			}
			if ownerOf(tx, to) != to || acctOf(tx, from) != from {
				return errCircle
			}
		}
		if i.Stop != nil && !slices.ContainsFunc(r.List, func(x mergeSeen) bool { return x.Merge != nil && i.Stop.stops(x.Merge) }) {
			return errUnknown
		}
		raw, err := json.Marshal(i)
		if err != nil {
			return err
		}
		if err := s.appendOwn(tx, "merge", string(raw), &fx); err != nil {
			return err
		}
		if r, _ = get[mergeRec](tx.Bucket(bMerge), from); !r.has(i) {
			return errMany
		}
		return nil
	})
	return
}

// renewMerges announces them again with the lists, because older servers forget them.
func (s *Store) renewMerges(tx *Tx, acct string, fx *Effects) error {
	for from, r := range loadMerges(tx) {
		for _, x := range r.List {
			if _, to := x.ends(); from != acct && to != acct || anyHidden(tx, from, to) || now()-x.Announced < reannounce.Milliseconds() {
				continue
			}
			raw, err := json.Marshal(x.mergeItem)
			if err != nil {
				return err
			}
			if err := s.appendOwn(tx, "merge", string(raw), fx); err != nil {
				return err
			}
		}
	}
	return nil
}

// MergedInto names the account that this one became part of.
func (s *Store) MergedInto(id string) (to string) {
	s.db.View(func(tx *Tx) error { r, _ := get[mergeRec](tx.Bucket(bMerge), id); to = r.Done; return nil })
	return
}

// Merged is an account that became part of another one just now.
type Merged struct{ From, To, Name string }

// CarryOut joins the accounts whose wait is over. If two statements stand against each other, neither counts.
// passed is the time since the last call by a clock that only runs forward. The first call after a statement came
// is not counted, because the statement did not wait for all of it.
func (s *Store) CarryOut(passed time.Duration) (done []Merged, fx Effects, err error) {
	waits := false
	s.db.View(func(tx *Tx) error {
		for _, r := range loadMerges(tx) {
			waits = waits || r.Done == "" && len(r.open()) > 0
		}
		return nil
	})
	if !waits {
		return
	}
	err = s.db.Update(func(tx *Tx) error {
		for from, r := range loadMerges(tx) {
			if r.Done != "" || len(r.open()) == 0 {
				continue
			}
			open := r.open()
			for k := range r.List {
				x := &r.List[k]
				if x.Merge == nil || !slices.ContainsFunc(open, func(o mergeSeen) bool { return *o.Merge == *x.Merge }) {
					continue
				}
				if x.Counting {
					x.Waited = min(x.Waited+passed.Milliseconds(), mergeWait.Milliseconds())
				} else {
					x.Counting = true
				}
			}
			if err := put(tx.Bucket(bMerge), []byte(from), r); err != nil {
				return err
			}
			if !r.due() {
				continue
			}
			to := r.open()[0].Merge.To
			a, known := get[Member](tx.Bucket(bMembers), to)
			d, listed := get[devAcct](tx.Bucket(bDevs), to)
			if !known || rootOf(tx, to) == from || !listed || !d.List.has(from) {
				continue // without a place in the list the account that goes would be shut out
			}
			r.Done, r.At = to, now()
			if err := put(tx.Bucket(bMerge), []byte(from), r); err != nil {
				return err
			}
			if err := s.join(tx, from, to, a, &fx); err != nil {
				return err
			}
			done = append(done, Merged{from, to, a.Name})
		}
		return nil
	})
	return
}

func (r *mergeRec) due() bool {
	l := r.open()
	return r.Done == "" && len(l) == 1 && l[0].Waited >= mergeWait.Milliseconds()
}

// sweepMerges forgets what was stopped, and what concerns nobody here. A merge that was carried out stays much
// longer, so that the account does not come back as a person.
func sweepMerges(tx *Tx, t time.Time) error {
	b, members := tx.Bucket(bMerge), tx.Bucket(bMembers)
	old := t.Add(-memberKeep).UnixMilli()
	for from, r := range loadMerges(tx) {
		known := members.Get([]byte(from)) != nil
		if r.Done != "" {
			if known || members.Get([]byte(r.Done)) != nil || r.At > t.Add(-mergeForget).UnixMilli() {
				continue
			}
			if err := tx.Bucket(bDevOf).Delete([]byte(from)); err != nil {
				return err
			}
		} else if known {
			// A statement and its stops go together, and leave a mark.
			keep := map[string]bool{}
			for _, x := range r.List {
				if x.First >= old {
					keep[x.mark()] = true
				}
			}
			for _, x := range r.open() {
				keep[x.mark()] = true
			}
			n := len(r.List)
			r.List = slices.DeleteFunc(r.List, func(x mergeSeen) bool {
				m := x.mark()
				if !keep[m] && !slices.Contains(r.Past, m) {
					r.Past = append(r.Past, m)
				}
				return !keep[m]
			})
			if len(r.List) < n {
				if err := put(b, []byte(from), r); err != nil {
					return err
				}
			}
			continue
		} else if slices.ContainsFunc(r.List, func(x mergeSeen) bool { return x.First > t.Add(-mergeNews).UnixMilli() }) {
			continue
		}
		if err := b.Delete([]byte(from)); err != nil {
			return err
		}
	}
	return nil
}

func (s *Store) join(tx *Tx, from, to string, a Member, fx *Effects) error {
	b, members := tx.Bucket(bBlocked), tx.Bucket(bMembers)
	if err := put(tx.Bucket(bDevOf), []byte(from), devOwner{to, mergedForever}); err != nil {
		return err
	}
	root := rootOf(tx, to)
	if root != to {
		if m, ok := get[Member](members, root); ok {
			a = m
		}
	}
	if m, ok := get[Member](members, from); ok {
		a.Admitted, a.Joined = a.Admitted || m.Admitted, min(a.Joined, m.Joined)
		m.Admitted = false // from now on it is let in as a device
		if err := put(members, []byte(from), m); err != nil {
			return err
		}
	}
	if members.Get([]byte(root)) != nil {
		if err := put(members, []byte(root), a); err != nil {
			return err
		}
	}
	if b.Get([]byte(from)) != nil || b.Get([]byte(root)) != nil { // blocked in one means blocked in both
		if err := s.setBlocked(tx, root, true); err != nil {
			return err
		}
	}
	return s.touchDevs(tx, fx, from, to)
}
