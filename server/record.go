package main

import (
	"cmp"
	"encoding/binary"
	"encoding/json"
	"log"
	"net/netip"
	"slices"
	"strings"
	"sync"
	"time"
	"unicode"
)

// Three lists for the owner of this server. They stay on this computer.
//
// The security log is always kept: who joined, refused logins, blocks, changed rules, links, updates.
// The record of calls and of devices is kept only while the owner has it on, and only about people whose app
// has told them (logTerms).

const (
	recordDays = 30
	termsV     = 1 // grows when what is recorded changes, so that everyone is asked again

	joinsPerHour  = 20 // lines from one address; the rest are counted in one line
	linesPerDay   = 200
	devicesPerDay = 20
	callIdle      = 15 * time.Second
	ringAtLeast   = 3 * time.Second
	maxTracks     = 1000
	maxTracksOne  = 5
)

// Each list has parts with their own limit, so that a flood of one kind does not push out another.
var listMax = map[string]int{"main": 4000, "joins": 2000, "refused": 1000, "calls": 5000, "devices": 5000}

type logTerms struct {
	V    int `json:"v"`
	Days int `json:"days"`
}

var terms = logTerms{termsV, recordDays}

// told tells whether these terms, which the app showed, cover what this server does.
func told(raw json.RawMessage) bool {
	var t logTerms
	return json.Unmarshal(raw, &t) == nil && t.V == termsV && t.Days >= recordDays
}

type Device struct {
	OS    string `json:"os,omitempty"`
	Model string `json:"model,omitempty"`
	App   string `json:"app,omitempty"`
}

func (d Device) clean() Device {
	f := func(s string) string {
		s = strings.TrimSpace(strings.Map(func(r rune) rune {
			if unicode.In(r, unicode.C, unicode.Zl, unicode.Zp) {
				return -1
			}
			return r
		}, s))
		if r := []rune(s); len(r) > 40 {
			s = string(r[:40])
		}
		return s
	}
	return Device{f(d.OS), f(d.Model), f(d.App)}
}

// Line is one entry of any of the lists.
type Line struct {
	At   int64  `json:"at"`
	Last int64  `json:"last"`
	Exp  int64  `json:"exp"`
	N    int    `json:"n"`
	Kind string `json:"kind"`
	ID   string `json:"id,omitempty"`
	Name string `json:"name,omitempty"`
	IP   string `json:"ip,omitempty"`
	Note string `json:"note,omitempty"`

	ToID   string `json:"toId,omitempty"` // calls
	ToName string `json:"toName,omitempty"`
	Video  bool   `json:"video,omitempty"`
	Sec    int64  `json:"sec,omitempty"`

	MAC string `json:"mac,omitempty"` // devices
	Device

	by string // who caused it, for the limits; never written down
}

// same is what makes a repeated entry the same one.
func (l Line) same() string {
	key := []string{l.Kind, l.IP, l.Note}
	switch l.Kind { // for these, whoever it was is only an example
	case "bad_code", "join_closed", "rate_limited", "bad_signature", "peer_refused", "more_joined":
	default:
		key = append(key, l.ID, l.ToID, l.MAC, l.OS, l.Model, l.App)
	}
	return strings.Join(key, "\n")
}

// window is how long after its first time an entry takes in repeats. It is counted from the first, because that
// time has to leave the record when its days are over.
func (l Line) window() int64 {
	switch l.Kind {
	case "device":
		return 24 * time.Hour.Milliseconds()
	case "missed":
		return 10 * time.Minute.Milliseconds()
	case "call":
		return 0
	}
	return time.Hour.Milliseconds()
}

func partOf(kind string) string {
	switch kind {
	case "joined", "more_joined":
		return "joins"
	case "bad_code", "join_closed", "rate_limited", "bad_signature", "blocked_try", "peer_refused", "lock_wrong":
		return "refused"
	case "devs_changed", "merge_waits", "merge_stopped", "merged":
		return "devs" // so that these cannot push out the rest
	case "call", "missed":
		return "calls"
	case "device":
		return "devices"
	}
	return "main"
}

func bucketOf(part string) []byte {
	switch part {
	case "calls":
		return bCalls
	case "devices":
		return bDevices
	}
	return bEvents
}

// Record gathers lines in memory and writes them together, so that a flood of refused logins does not wear the disk.
type Record struct {
	st    *Store
	mu    sync.Mutex
	new   []Line
	day   int64
	count map[string]int // lines in this hour or day
	calls map[string]*track
}

func newRecord(st *Store) *Record {
	return &Record{st: st, count: map[string]int{}, calls: map[string]*track{}}
}

func (r *Record) Add(l Line) {
	if r == nil {
		return
	}
	l.At = cmp.Or(l.At, now())
	l.Last = max(l.Last, l.At)
	l.Exp = l.At + recordDays*24*time.Hour.Milliseconds()
	l.N = 1
	r.mu.Lock()
	defer r.mu.Unlock()
	if d := l.At / time.Hour.Milliseconds(); d/24 != r.day/24 {
		clear(r.count)
		r.day = d
	} else if d != r.day {
		for k := range r.count {
			if strings.HasPrefix(k, "hour ") {
				delete(r.count, k)
			}
		}
		r.day = d
	}
	over := func(key string, limit int) bool { r.count[key]++; return r.count[key] > limit }
	switch {
	case l.Kind == "joined" && over("hour "+l.IP, joinsPerHour):
		l.Kind, l.ID, l.Name = "more_joined", "", ""
	case partOf(l.Kind) == "calls" && over("calls "+cmp.Or(l.by, l.ID, l.ToID), linesPerDay), l.Kind == "device" && over("devices "+l.ID, devicesPerDay):
		return
	}
	if partOf(l.Kind) == "joins" {
		l.IP = "" // only for counting: addresses are kept of refused logins, and of people who agreed to the record
	}
	same, from := l.same(), l.At-l.window()
	for i := range r.new {
		if x := &r.new[i]; l.window() > 0 && x.At >= from && x.same() == same {
			x.N, x.Last = x.N+1, l.Last
			return
		}
	}
	if len(r.new) < 2000 {
		r.new = append(r.new, l)
	}
}

func (r *Record) Flush() {
	r.mu.Lock()
	list := r.new
	r.new = nil
	r.mu.Unlock()
	if len(list) == 0 {
		return
	}
	if err := r.st.addLines(list); err != nil {
		log.Print("record: ", err)
		problem("error", "store.record", err)
	}
}

func (r *Record) Run(done <-chan struct{}) {
	t := time.NewTicker(2 * time.Second)
	defer t.Stop()
	for {
		select {
		case <-done:
			r.endCalls(time.Time{})
			r.Flush()
			return
		case at := <-t.C:
			r.endCalls(at)
			r.Flush()
		}
	}
}

// Started notes that the program started, and whether it is another version than before.
func (r *Record) Started() {
	before := ""
	r.st.db.Update(func(tx *Tx) error {
		m := tx.Bucket(bMeta)
		before = string(m.Get([]byte("ran")))
		return m.Put([]byte("ran"), []byte(version))
	})
	if before != version {
		r.Add(Line{Kind: "version", Note: version})
	}
	r.Add(Line{Kind: "started"})
}

func (s *Store) addLines(list []Line) error {
	return s.db.Update(func(tx *Tx) error {
		for _, l := range list {
			part := partOf(l.Kind)
			b, err := tx.Bucket(bucketOf(part)).CreateBucketIfNotExists([]byte(part))
			if err != nil {
				return err
			}
			merged := false
			if w := l.window(); w > 0 {
				c, same := b.Cursor(), l.same()
				k, v := c.Last()
				for i := 0; k != nil && i < 100; i++ {
					var x Line
					if json.Unmarshal(v, &x) == nil && x.At >= l.At-w && x.same() == same {
						x.N, x.Last = x.N+l.N, max(x.Last, l.Last)
						if err := put(b, k, x); err != nil {
							return err
						}
						merged = true
						break
					}
					k, v = c.Prev()
				}
			}
			if merged {
				continue
			}
			n, _ := b.NextSequence()
			if err := put(b, key64(n), l); err != nil {
				return err
			}
			if most := uint64(listMax[part]); n > most {
				if err := b.Delete(key64(n - most)); err != nil {
					return err
				}
			}
		}
		return nil
	})
}

// Lines gives the newest entries of a list, newest first.
func (s *Store) Lines(list []byte, limit int) []Line {
	out := []Line{}
	s.db.View(func(tx *Tx) error {
		top := tx.Bucket(list)
		return top.ForEachBucket(func(part []byte) error {
			c := top.Bucket(part).Cursor()
			i := 0
			for k, v := c.Last(); k != nil && i < limit; k, v = c.Prev() {
				var l Line
				if json.Unmarshal(v, &l) == nil && l.Exp > now() {
					out = append(out, l)
				}
				i++
			}
			return nil
		})
	})
	slices.SortStableFunc(out, func(a, b Line) int { return cmp.Compare(b.Last, a.Last) })
	return out[:min(len(out), limit)]
}

// Clear erases a list, and leaves a line in the security log that says so.
func (r *Record) Clear(list string) error {
	names := map[string][]byte{"events": bEvents, "calls": bCalls, "devices": bDevices}
	name, ok := names[list]
	if !ok {
		return errBadEntry
	}
	r.mu.Lock()
	r.new = slices.DeleteFunc(r.new, func(l Line) bool { return string(bucketOf(partOf(l.Kind))) == string(name) })
	r.mu.Unlock()
	err := r.st.db.Update(func(tx *Tx) error {
		top := tx.Bucket(name)
		var parts [][]byte
		top.ForEachBucket(func(k []byte) error { parts = append(parts, k); return nil })
		for _, p := range parts {
			if err := top.b.DeleteBucket(p); err != nil {
				return err
			}
		}
		return nil
	})
	if err == nil {
		r.Add(Line{Kind: "cleared", Note: list})
	}
	return err
}

func sweepLines(tx *Tx, n int64) error {
	for _, name := range [][]byte{bEvents, bCalls, bDevices} {
		top := tx.Bucket(name)
		err := top.ForEachBucket(func(part []byte) error {
			return deleteWhere(top.Bucket(part), func(v []byte) bool {
				var l Line
				return json.Unmarshal(v, &l) != nil || l.Exp <= n
			}, nil)
		})
		if err != nil {
			return err
		}
	}
	return nil
}

// ---- calls ----

// track is a call as this server sees it: signals, then reports in both directions.
type track struct {
	from, to    string // from sent the first signal
	first, last time.Time
	start       time.Time // both sides report
	reports     [2]bool   // of from, of to
	media       bool      // sound or video in any direction
	video       bool      // seen while the call runs
	who         [2]*Line  // only those who were told: id and name
}

func pair(a, b string) string { return min(a, b) + "|" + max(a, b) }

// Live looks at a frame that passes. Its first byte says what it is: 0 a signal, 1 sound, 2 video, 3 a report. who gives the name of a person who may be recorded, or nil.
func (r *Record) Live(from, to string, data []byte, who func(string) *Line) {
	if r == nil || len(data) == 0 {
		return
	}
	t := time.Now()
	r.mu.Lock()
	defer r.mu.Unlock()
	key := pair(from, to)
	c := r.calls[key]
	if c == nil {
		if data[0] != 0 || len(r.calls) >= maxTracks {
			return
		}
		mine := 0
		for _, x := range r.calls {
			if x.from == from {
				mine++
			}
		}
		a, b := who(from), who(to)
		if mine >= maxTracksOne || a == nil && b == nil {
			return
		}
		r.calls[key] = &track{from: from, to: to, first: t, last: t, who: [2]*Line{a, b}}
		return
	}
	c.last = t
	switch {
	case data[0] == 0:
	case data[0] == 3:
		side := 0
		if from == c.to {
			side = 1
		}
		if c.reports[side] = true; c.reports[0] && c.reports[1] && c.start.IsZero() {
			c.start = t
		}
	default:
		c.media, c.video = true, c.video || data[0] == 2
	}
}

func (r *Record) endCalls(at time.Time) {
	r.mu.Lock()
	var done []*track
	for k, c := range r.calls {
		if at.IsZero() || at.Sub(c.last) > callIdle {
			done = append(done, c)
			delete(r.calls, k)
		}
	}
	r.mu.Unlock()
	for _, c := range done {
		l := Line{Kind: "call", Video: c.video, by: c.from}
		switch {
		case !c.start.IsZero():
			l.At, l.Last, l.Sec = c.start.UnixMilli(), c.last.UnixMilli(), int64(c.last.Sub(c.start).Seconds())
		case !c.media && c.last.Sub(c.first) >= ringAtLeast:
			l.Kind, l.At, l.Last = "missed", c.first.UnixMilli(), c.last.UnixMilli()
		default:
			continue // push-to-talk, or a call that broke off at once
		}
		if a := c.who[0]; a != nil {
			l.ID, l.Name = a.ID, a.Name
		}
		if b := c.who[1]; b != nil {
			l.ToID, l.ToName = b.ID, b.Name
		}
		r.Add(l)
	}
}

// StopCalls forgets the calls that are running, when the owner turns the record off.
func (r *Record) StopCalls() { r.mu.Lock(); clear(r.calls); r.mu.Unlock() }

// macFor asks this computer's own network for the hardware address behind an IP address. It is often not known.
func macFor(ip string) string {
	a, err := netip.ParseAddr(ip)
	if err != nil {
		return ""
	}
	a = a.Unmap()
	if !a.Is4() || a.IsLoopback() {
		return ""
	}
	m := systemMAC(a)
	if m == "00:00:00:00:00:00" {
		return ""
	}
	return m
}

func num32(a netip.Addr) uint32 { b := a.As4(); return binary.LittleEndian.Uint32(b[:]) }
