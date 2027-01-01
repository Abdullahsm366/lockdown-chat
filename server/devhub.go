package main

import (
	"context"
	"encoding/json"
	"log"
	"regexp"
	"slices"
	"strings"
	"sync"
	"time"

	"github.com/coder/websocket"
)

// ---- people with several devices ----

const (
	devsPerDay  = 10 // changes of one account's list
	cardsPerDay = 20 // announcements of new cards of its devices
	devsPage    = 10
)

func (c *conn) person() string {
	if p := c.acct.Load(); p != nil {
		return *p
	}
	return c.id
}

// putDevs takes a list from an app, within the limits, and returns the reason if it does not.
func (h *Hub) putDevs(id string, e *devsEntry) string {
	acct := e.List.Acct
	if h.st.Blocked(id) || h.st.Blocked(acct) {
		return "blocked"
	}
	if e.List.TS < now()-devsListOld.Milliseconds() { // one from the future may be right: small boards lose their time
		return "bad_devs"
	}
	list, cards := h.st.DevsNews(e)
	if list && !h.take(h.lists, acct, devsPerDay, devsPerDay/86400.0) || !list && cards && !h.take(h.lists, "cards "+acct, cardsPerDay, cardsPerDay/86400.0) {
		return "slow_down"
	}
	before, had := h.st.Devs(acct)
	fx, err := h.st.PutDevs(id, e)
	if err != nil {
		return devsErr(err)
	}
	if list && (had || len(e.List.Devs) > 0) && !sameDevs(before.List, e.List) {
		m, _ := h.st.Member(acct)
		h.record.Add(Line{Kind: "devs_changed", ID: acct, Name: m.Name})
	}
	h.Notify(fx)
	return ""
}

func sameDevs(a, b *devList) bool {
	if a == nil {
		return len(b.Devs) == 0
	}
	return len(a.Devs) == len(b.Devs) && !slices.ContainsFunc(b.Devs, func(d devEntry) bool { return !a.has(d.ID) })
}

func devsErr(err error) string {
	switch err {
	case errDevs, errOldDevs, errIsAcct, errMerged, errCircle, errMany, errNoDevs, errUnknown, errHidden, errStopped:
		return err.Error()
	}
	return publicErr(err)
}

// getDevs answers a question about one person, with an empty list if there is nothing that the asker may know.
func (h *Hub) getDevs(c *conn, acct string) {
	out := []devsEntry{}
	if _, hidden, ok := h.st.CardOf(acct); ok && (!hidden || acct == c.person()) && !h.st.Blocked(acct) {
		if e, ok := h.st.DevsFor(acct, acct == c.person()); ok {
			out = append(out, e)
		}
	}
	c.push(obj{"t": "devs", "list": out, "id": acct})
}

func (h *Hub) onDevs(c *conn, raw json.RawMessage) {
	e := parseDevs(raw)
	if e == nil {
		c.push(errMsg("bad_devs"))
		return
	}
	code := h.putDevs(c.id, e)
	if code == "" {
		c.push(obj{"t": "devs.ok", "n": e.List.N})
		return
	}
	c.push(errMsg(code))
	if code != "old_devs" {
		return
	}
	if cur, ok := h.st.DevsFor(e.List.Acct, e.List.Acct == c.person()); ok { // it was away while the list changed
		c.push(obj{"t": "devs", "list": []devsEntry{cur}})
	}
}

func (h *Hub) onMerge(c *conn, i *mergeItem) {
	if !i.check() {
		c.push(errMsg("bad_merge"))
		return
	}
	from, to := i.ends()
	if i.Merge != nil && c.person() != from && c.person() != to || h.st.Blocked(from) || h.st.Blocked(to) {
		c.push(errMsg("bad_merge"))
		return
	}
	// Whoever asks pays, so that nobody can use up the share of another. Stops need no limit: each one needs a
	// statement that is known here, and counts once.
	if i.Merge != nil && !h.take(h.lists, "merge "+c.person(), devsPerDay, devsPerDay/86400.0) {
		c.push(errMsg("slow_down"))
		return
	}
	fx, err := h.st.PutMerge(i)
	if err != nil {
		c.push(errMsg(devsErr(err)))
		return
	}
	if fx.Log {
		kind := "merge_waits"
		if i.Stop != nil {
			kind = "merge_stopped"
		}
		m, _ := h.st.Member(from)
		h.record.Add(Line{Kind: kind, ID: from, Name: m.Name})
	}
	c.push(obj{"t": "merge.ok"})
	h.Notify(fx)
}

// carryOut joins accounts whose wait is over.
func (h *Hub) carryOut(passed time.Duration) {
	done, fx, err := h.st.CarryOut(passed)
	if err != nil {
		log.Print("merge: ", err)
		problem("error", "store.merge", err)
		return
	}
	for _, m := range done {
		h.record.Add(Line{Kind: "merged", ID: m.To, Name: m.Name})
	}
	h.Notify(fx)
}

// personOf finds out for whom an identity logs in. A device can bring the list that says so.
func (h *Hub) personOf(id string, e *devsEntry) (acct, code string) {
	acct = h.st.Account(id)
	if e == nil || acct == e.List.Acct {
		return acct, ""
	}
	if acct != id || !e.List.has(id) {
		return id, "bad_devs"
	}
	if cur, ok := h.st.Devs(e.List.Acct); ok && !cur.List.has(id) && !e.List.newer(cur.List) {
		return id, "device_removed"
	}
	if e.List.TS < now()-devsListOld.Milliseconds() {
		return id, "old_devs"
	}
	return e.List.Acct, ""
}

// enter stores a login: the person, then the list the app brought, then the device.
func (h *Hub) enter(id, acct string, m clientMsg, e *devsEntry) string {
	if id != acct {
		if _, ok := h.st.Member(acct); !ok {
			c, ok := Card{}, false
			if e != nil {
				c, ok = e.card(acct)
			}
			if !ok {
				return "bad_devs"
			}
			fx, err := h.st.LoginAs(acct, c, m.Hide)
			if err != nil {
				return h.loginErr(err)
			}
			h.Notify(fx)
		}
	}
	login := func() string {
		fx, err := h.st.LoginAs(id, m.Card, m.Hide)
		if err != nil {
			return h.loginErr(err)
		}
		h.Notify(fx)
		return ""
	}
	if id == acct { // the list needs the card
		if code := login(); code != "" {
			return code
		}
	}
	if e != nil {
		if code := h.putDevs(id, e); code != "" && h.st.Account(id) != acct {
			return code
		}
	}
	if h.st.Account(id) != acct {
		return "bad_devs"
	}
	if id != acct {
		if code := login(); code != "" {
			return code
		}
	}
	if err := h.st.Admit(acct); err != nil {
		return h.loginErr(err)
	}
	return ""
}

func (h *Hub) loginErr(err error) string {
	if err == errFull {
		return err.Error()
	}
	log.Print("login: ", err)
	problem("error", "store.login", err)
	return "server_error"
}

// regroup brings the connections of a person, or of everyone, up to date after a list or the wish to be found
// has changed.
func (h *Hub) regroup(person string) {
	h.mu.Lock()
	list := make([]*conn, 0, len(h.conns))
	for _, c := range h.conns {
		if person == "" || c.person() == person {
			list = append(list, c)
		}
	}
	h.mu.Unlock()
	type state struct {
		acct         string
		hidden, many bool
		merged       bool
	}
	next := map[*conn]state{}
	for _, c := range list {
		acct := h.st.Account(c.id)
		m, _ := h.st.Member(acct)
		e, ok := h.st.Devs(acct)
		next[c] = state{acct, m.Hidden, ok && len(e.List.Devs) > 0, h.st.MergedInto(c.id) != ""}
	}
	h.mu.Lock()
	for c, s := range next {
		c.acct.Store(&s.acct)
		c.hidden = s.hidden
		c.many.Store(s.many)
		c.merged.Store(s.merged)
	}
	h.mu.Unlock()
}

// showPresence tells the connected apps which people came or went. A person is there while any device is.
func (h *Hub) showPresence() {
	h.mu.Lock()
	defer h.mu.Unlock()
	here := h.visible()
	tell := func(id string, on bool) {
		for _, c := range h.conns {
			if c.person() != id {
				c.push(obj{"t": "presence", "id": id, "on": on})
			}
		}
	}
	changed := false
	for id := range here {
		if !h.shown[id] {
			tell(id, true)
			changed = true
		}
	}
	for id := range h.shown {
		if !here[id] {
			tell(id, false)
			changed = true
		}
	}
	h.shown = here
	if changed && h.mesh != nil {
		h.mesh.PeopleChanged()
	}
}

func (h *Hub) visible() map[string]bool {
	out := map[string]bool{}
	for _, c := range h.conns {
		if !c.hidden {
			out[c.person()] = true
			if c.merged.Load() { // older apps know the person under this identity
				out[c.id] = true
			}
		}
	}
	return out
}

// takeAll charges several allowances, or none of them if one is used up.
func (h *Hub) takeAll(m map[string]*bucket, keys []string, n, max, perSec float64) bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	if len(m) > 10000 {
		clear(m)
	}
	list := make([]*bucket, len(keys))
	for i, k := range keys {
		if m[k] == nil {
			b := newBucket(max, perSec)
			m[k] = &b
		}
		list[i] = m[k]
		if list[i].takeN(0); list[i].tokens < n {
			return false
		}
	}
	for _, b := range list {
		b.tokens -= n
	}
	return true
}

// both names the allowances of an identity: its own and that of its person.
func both(id, acct string) []string {
	if id == acct {
		return []string{id}
	}
	return []string{id, acct}
}

func (h *Hub) sendDevs(ctx context.Context, c *conn) bool {
	if !c.dev {
		return true
	}
	list, last, more := h.st.DevsAfter(c.devsAfter, c.person(), devsPage)
	if last == c.devsAfter {
		return true
	}
	c.devsAfter = last
	if list == nil {
		list = []devsEntry{}
	}
	if more {
		c.poke()
	}
	return writeJSON(ctx, c.ws, obj{"t": "devs", "list": list, "seq": last}) == nil
}

// ---- the meeting place for linking ----

// A new device and the first device of a person meet here under a short code. The server passes on what they
// say and keeps nothing. What protects the person is the exchange itself, and not this place.

const (
	maxPlaces    = 100
	maxStrangers = 50 // of which opened by devices that are not members
	maxLinkData  = 64 << 10
	maxLinkBytes = 4 << 20
	linkTries    = 60 // in 10 minutes from one address
	maxLinkConns = 200
	maxLinkEach  = 5 // from one address
)

var (
	linkWait = 2 * time.Minute  // for the second device
	linkTime = 10 * time.Minute // for the exchange
	linkIdle = 30 * time.Second // before a new device has to name its place

	linkCode = regexp.MustCompile(`^[ABCDEFGHJKMNPQRSTUVWXYZ2-9]{8}$`)
)

type linkPlace struct {
	code  string
	ends  [2]*conn // the new device, and the one that has the account
	first int
	bytes int
	timer *time.Timer
}

type meeting struct {
	mu     sync.Mutex
	places map[string]*linkPlace
	at     map[*conn]*linkPlace
	conns  int
	from   map[string]int // connections of new devices, by address
}

func newMeeting() *meeting {
	return &meeting{places: map[string]*linkPlace{}, at: map[*conn]*linkPlace{}, from: map[string]int{}}
}

func sideOf(c *conn) int {
	if c.link {
		return 0
	}
	return 1
}

func (h *Hub) openPlace(c *conn, code, w string) string {
	side := sideOf(c)
	switch {
	case !linkCode.MatchString(code) || w != []string{"new", "has"}[side]:
		return "bad_request"
	case side == 1 && (h.st.Blocked(c.id) || h.st.Blocked(c.person())):
		return "blocked"
	case side == 1 && c.person() != c.id:
		return "not_primary"
	case !h.take(h.links, c.ip, linkTries, linkTries/600.0):
		return "slow_down"
	}
	m := h.meet
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.at[c] != nil {
		return "bad_request"
	}
	p := m.places[code]
	if p == nil {
		strangers := 0
		for _, x := range m.places {
			strangers += 1 - x.first
		}
		if len(m.places) >= maxPlaces || side == 0 && strangers >= maxStrangers {
			return "link_full"
		}
		p = &linkPlace{code: code, first: side}
		p.timer = time.AfterFunc(linkWait, func() { m.close(p, "time") })
		m.places[code] = p
	} else if p.ends[side] != nil {
		return "link_busy"
	} else if !p.timer.Stop() {
		return "link_busy" // it is closing at this moment
	} else {
		p.timer = time.AfterFunc(linkTime, func() { m.close(p, "time") })
	}
	p.ends[side], m.at[c] = c, p
	met := p.ends[1-side] != nil
	for _, x := range p.ends {
		if x != nil {
			x.push(obj{"t": "link.open", "r": code, "met": met})
		}
	}
	return ""
}

func (m *meeting) close(p *linkPlace, why string) {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.end(p, why)
}

// end closes a place. The lock is held.
func (m *meeting) end(p *linkPlace, why string) {
	if m.places[p.code] != p {
		return
	}
	delete(m.places, p.code)
	p.timer.Stop()
	for _, x := range p.ends {
		if x != nil {
			delete(m.at, x)
			x.push(obj{"t": "link.end", "why": why})
		}
	}
}

func (m *meeting) leave(c *conn, why string) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if p := m.at[c]; p != nil {
		m.end(p, why)
	}
}

func (m *meeting) pass(c *conn, data []byte) {
	m.mu.Lock()
	defer m.mu.Unlock()
	p := m.at[c]
	if p == nil {
		c.push(obj{"t": "link.end", "why": "closed"}) // it closed while this was on its way
		return
	}
	other := p.ends[1-sideOf(c)]
	p.bytes += len(data)
	switch {
	case other == nil || len(data) == 0 || len(data) > maxLinkData:
		m.end(p, "bad_request")
	case p.bytes > maxLinkBytes:
		m.end(p, "too_much")
	default:
		other.push(obj{"t": "link", "data": data})
	}
}

// onLink handles the frames of the meeting place, and tells whether it was one.
func (h *Hub) onLink(c *conn, m clientMsg) bool {
	switch m.T {
	case "link.open":
		if code := h.openPlace(c, string(m.R), m.W); code != "" {
			c.push(errMsg(code))
		}
	case "link":
		h.meet.pass(c, m.Data)
	case "link.end":
		why := m.Why
		if len(why) > 40 || strings.ContainsFunc(why, func(r rune) bool { return (r < 'a' || r > 'z') && r != '_' }) {
			why = ""
		}
		h.meet.leave(c, why)
	default:
		return false
	}
	return true
}

// serveLink is the whole life of a connection that is only for linking. Nothing about it is stored.
func (h *Hub) serveLink(ctx context.Context, cancel context.CancelFunc, c *conn) {
	h.meet.mu.Lock()
	full := h.meet.conns >= maxLinkConns || h.meet.from[c.ip] >= maxLinkEach
	if !full {
		h.meet.conns++
		h.meet.from[c.ip]++
	}
	h.meet.mu.Unlock()
	if full {
		writeJSON(ctx, c.ws, errMsg("link_full"))
		return
	}
	defer func() {
		h.meet.leave(c, "left")
		h.meet.mu.Lock()
		h.meet.conns--
		if h.meet.from[c.ip]--; h.meet.from[c.ip] <= 0 {
			delete(h.meet.from, c.ip)
		}
		h.meet.mu.Unlock()
	}()
	if writeJSON(ctx, c.ws, obj{"t": "ready", "id": c.id, "name": h.st.Settings().PublicName(), "link": 1}) != nil {
		return
	}
	go keepAlive(ctx, c.ws, 20*time.Second, &c.rtt, cancel)
	idle := time.AfterFunc(linkIdle, func() {
		c.push(obj{"t": "link.end", "why": "time"})
	})
	defer idle.Stop()
	go func() {
		defer cancel()
		for {
			_, raw, err := c.ws.Read(ctx)
			var m clientMsg
			if err != nil || json.Unmarshal(raw, &m) != nil {
				return
			}
			if m.T == "link.open" {
				idle.Stop()
			}
			if !h.onLink(c, m) {
				return
			}
		}
	}()
	for {
		select {
		case <-ctx.Done():
			return
		case v := <-c.out:
			if writeJSON(ctx, c.ws, v) != nil {
				return
			}
			if m := v.(obj); m["t"] == "link.end" || m["t"] == "error" {
				c.ws.Close(websocket.StatusNormalClosure, "")
				return
			}
		}
	}
}
