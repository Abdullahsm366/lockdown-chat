package main

import (
	"bytes"
	"context"
	"crypto/tls"
	"encoding/json"
	"io"
	"log"
	"math/rand/v2"
	"net/http"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Reports of errors that the apps send to this server, and that it passes on to the project's website when its owner
// turned that on. Who sent a report, and from which address, is neither stored nor logged.

const (
	reportSite = "https://lockdown.chat/api/report"

	reportDays  = 90
	reportsKept = 450 // of members
	reportsOwn  = 50  // more, of this program itself
	reportBytes = 5<<20 - reportsOwn*maxReport

	reportsPerDay  = 100 // of all members; half of it is for those who joined more than a week ago
	reportsPerAcct = 3
	mailsPerDay    = 20
	mailDelay      = 10 * time.Minute
	mailMost       = 24 * time.Hour
)

type storedReport struct {
	Seq   uint64 `json:"s"`
	Day   string `json:"d"` // when it came
	Site  bool   `json:"w"` // may go on to the website
	Own   bool   `json:"o,omitempty"`
	State string `json:"t,omitempty"` // sent | refused
	R     Report `json:"r"`
	size  int
}

func (r *storedReport) waits() bool { return r.Site && r.State == "" }

// group is the same for reports about the same error.
func (r *storedReport) group() string {
	e := r.R.Events[0]
	return strings.Join(append([]string{r.R.App, e.Kind, e.Code, e.Type, strconv.FormatInt(e.Num, 10)}, e.Stack[:min(3, len(e.Stack))]...), "\n")
}

// mailState is what the server remembers about sending to the website.
type mailState struct {
	Next  int64  `json:"next"`
	Fails int    `json:"fails"`
	Day   string `json:"day"`
	N     int    `json:"n"`
	OK    int64  `json:"ok"`
	Bad   int64  `json:"bad"`
	Why   string `json:"why"` // offline | busy | answer
}

type Reports struct {
	st     *Store
	url    string
	client *http.Client
	wake   chan struct{}

	mu    sync.Mutex
	stop  context.CancelFunc // of the request that is on its way
	draft *Report            // what the owner sees before sending
	v     int                // grows with every change
	since time.Time          // the limits count for a day from here, whatever the clock says
	acct  map[string]int
	young int // from accounts that joined less than a week ago
	all   int
}

func newReports(st *Store) *Reports {
	return &Reports{st: st, url: reportSite, wake: make(chan struct{}, 1), since: time.Now(), acct: map[string]int{}, client: &http.Client{
		Timeout:       20 * time.Second,
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
		Transport: &http.Transport{Proxy: nil, DisableKeepAlives: true, DisableCompression: true, ForceAttemptHTTP2: true, MaxResponseHeaderBytes: 16 << 10,
			TLSClientConfig: &tls.Config{MinVersion: tls.VersionTLS12}},
	}}
}

func eachReport(tx *Tx) (list []*storedReport) {
	tx.Bucket(bReports).ForEach(func(_, v []byte) error {
		r := &storedReport{size: len(v)}
		if json.Unmarshal(v, r) == nil && len(r.R.Events) > 0 {
			list = append(list, r)
		}
		return nil
	})
	slices.SortFunc(list, func(a, b *storedReport) int { return int(int64(a.Seq - b.Seq)) })
	return
}

func sweepReports(tx *Tx, t time.Time) error {
	oldest, latest := t.UTC().AddDate(0, 0, -reportDays).Format(time.DateOnly), t.UTC().AddDate(0, 0, 2).Format(time.DateOnly)
	return deleteWhere(tx.Bucket(bReports), func(v []byte) bool {
		var r storedReport
		return json.Unmarshal(v, &r) != nil || r.Day <= oldest || r.Day > latest
	}, nil)
}

func (s *Store) hasReport(id string) (ok bool) {
	s.db.View(func(tx *Tx) error { ok = tx.Bucket(bReports).Get([]byte(id)) != nil; return nil })
	return
}

// addReport stores a report. A full store makes room: first go those that the website has, then the oldest of the
// largest group of equal errors, so that a flood of one kind pushes out itself.
func (s *Store) addReport(r *Report, site, own bool) error {
	return s.db.Update(func(tx *Tx) error {
		b := tx.Bucket(bReports)
		if b.Get([]byte(r.ID)) != nil {
			return nil
		}
		n, err := b.NextSequence()
		if err != nil {
			return err
		}
		if err := put(b, []byte(r.ID), storedReport{Seq: n, Day: today(), Site: site, Own: own, R: *r}); err != nil {
			return err
		}
		size, groups, list := 0, map[string]int{}, []*storedReport{}
		for _, x := range eachReport(tx) {
			if x.Own == own {
				list = append(list, x)
				size += x.size
				groups[x.group()]++
			}
		}
		most := reportsKept
		if own {
			most = reportsOwn
		}
		for len(list) > most || !own && size > reportBytes {
			i := slices.IndexFunc(list, func(x *storedReport) bool { return x.State != "" })
			if i < 0 {
				top := 0
				for _, n := range groups {
					top = max(top, n)
				}
				i = slices.IndexFunc(list, func(x *storedReport) bool { return groups[x.group()] == top })
			}
			x := list[i]
			if err := b.Delete([]byte(x.R.ID)); err != nil {
				return err
			}
			size -= x.size
			groups[x.group()]--
			list = slices.Delete(list, i, i+1)
		}
		return nil
	})
}

// onReport answers a report that came over the encrypted port.
func (h *Hub) onReport(c *conn, raw []byte) obj {
	var m struct {
		Site   bool            `json:"site"`
		Report json.RawMessage `json:"report"`
	}
	var id struct {
		ID string `json:"id"`
	}
	if json.Unmarshal(raw, &m) == nil {
		json.Unmarshal(m.Report, &id)
	}
	if !reportID.MatchString(id.ID) {
		id.ID = ""
	}
	no := func(code string) obj { return obj{"t": "report.no", "id": id.ID, "code": code} }
	if !c.bucket.take() {
		return no("slow_down")
	}
	r, err := parseReport(m.Report)
	if err != nil || r.App == "server" {
		return no("bad_report")
	}
	if !h.st.hasReport(r.ID) {
		age := time.Duration(0)
		if p, ok := h.st.Person(c.id); ok {
			age = time.Duration(max(0, now()-p.Joined)) * time.Millisecond
		}
		if !h.reports.allow(c.person(), age) {
			return no("slow_down")
		}
		if err := h.st.addReport(r, m.Site, false); err != nil {
			log.Print("reports: ", err)
			problem("error", "reports.store", err)
			return no("slow_down")
		}
		h.reports.changed()
	}
	return obj{"t": "report.ok", "id": r.ID}
}

// allow counts a report against the limits of a day.
func (p *Reports) allow(acct string, age time.Duration) bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	if time.Since(p.since) > 24*time.Hour {
		p.since, p.young, p.all = time.Now(), 0, 0
		clear(p.acct)
	}
	most, young := reportsPerAcct, age < 7*24*time.Hour
	if age < 24*time.Hour {
		most = 1
	}
	if p.acct[acct] >= most || p.all >= reportsPerDay || young && p.young >= reportsPerDay/2 {
		return false
	}
	p.acct[acct]++
	p.all++
	if young {
		p.young++
	}
	return true
}

func (p *Reports) changed() {
	p.mu.Lock()
	p.v++
	p.mu.Unlock()
	signal1(p.wake)
}

// ---- to the website ----

var bMail = []byte("mail")

func (p *Reports) mail() (m mailState) {
	p.st.db.View(func(tx *Tx) error { m, _ = get[mailState](tx.Bucket(bMeta), string(bMail)); return nil })
	return
}

func (p *Reports) setMail(f func(*mailState)) error {
	return p.st.db.Update(func(tx *Tx) error {
		m, _ := get[mailState](tx.Bucket(bMeta), string(bMail))
		f(&m)
		return put(tx.Bucket(bMeta), bMail, m)
	})
}

// first gives the report that goes next: this program's own, then one of each group of equal errors, then the rest.
func (p *Reports) first() (best *storedReport) {
	p.st.db.View(func(tx *Tx) error {
		list, had, top := eachReport(tx), map[string]bool{}, 0
		for _, r := range list {
			had[r.group()] = had[r.group()] || r.State != ""
		}
		for _, r := range list {
			rank := 1
			if r.Own {
				rank = 3
			} else if !had[r.group()] {
				rank = 2
			}
			if r.waits() && rank > top {
				best, top = r, rank
			}
		}
		return nil
	})
	return
}

// Run sends what waits, and makes the reports that the owner wants to be made by themselves.
func (p *Reports) Run(ctx context.Context) {
	for ctx.Err() == nil {
		if err := p.auto(); err != nil {
			log.Print("reports: ", err)
		}
		d := time.Hour
		if p.st.Settings().RepSite {
			if x := p.step(ctx); x >= 0 {
				d = min(d, x)
			}
		}
		t := time.NewTimer(max(d, time.Second))
		select {
		case <-ctx.Done():
		case <-t.C:
		case <-p.wake:
		}
		t.Stop()
	}
}

// step sends one report if it is time, and gives the time until the next, or -1. When nothing waits, nothing goes out
// to the internet at all.
func (p *Reports) step(ctx context.Context) time.Duration {
	r := p.first()
	if r == nil {
		return -1
	}
	at, m := time.Now(), p.mail()
	if next := time.UnixMilli(m.Next); m.Next == 0 || next.Sub(at) > 8*24*time.Hour { // the clock was set back
		m.Next = at.Add(rand.N(mailDelay)).UnixMilli()
		if p.setMail(func(x *mailState) { x.Next = m.Next }) != nil {
			return mailMost
		}
	}
	if wait := time.UnixMilli(m.Next).Sub(at); wait > 0 {
		return wait
	}
	day := today()
	if m.Day == day && m.N >= mailsPerDay {
		tomorrow := at.UTC().Truncate(24 * time.Hour).Add(24*time.Hour + rand.N(time.Hour))
		p.setMail(func(x *mailState) { x.Next = tomorrow.UnixMilli() })
		return tomorrow.Sub(at)
	}
	// Counted before it goes out, so that no failure here can send without end.
	if p.setMail(func(x *mailState) {
		if x.Day != day {
			x.Day, x.N = day, 0
		}
		x.N++
		x.Next = at.Add(time.Hour).UnixMilli()
	}) != nil {
		return mailMost
	}
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	p.mu.Lock()
	p.stop = cancel
	p.mu.Unlock()
	if !p.st.Settings().RepSite { // turned off meanwhile
		return -1
	}
	state, why, after := p.post(ctx, r.R.encode())
	if ctx.Err() != nil {
		return -1
	}
	at = time.Now()
	var next time.Duration
	err := p.setMail(func(x *mailState) {
		if state != "" {
			next = 2*time.Second + rand.N(8*time.Second)
			x.Fails = 0
			if state == "sent" {
				x.OK, x.Why = at.UnixMilli(), ""
			}
		} else {
			next = min(time.Hour<<min(x.Fails, 5), mailMost)
			if after > 0 {
				next = after
			}
			x.Fails++
		}
		if why != "" {
			x.Bad, x.Why = at.UnixMilli(), why
		}
		x.Next = at.Add(next).UnixMilli()
	})
	if err == nil && state != "" {
		err = p.st.db.Update(func(tx *Tx) error {
			b := tx.Bucket(bReports)
			x, ok := get[storedReport](b, r.R.ID)
			if !ok {
				return nil // the owner deleted it
			}
			x.State = state
			return put(b, []byte(r.R.ID), x)
		})
		if p.first() == nil {
			p.setMail(func(x *mailState) { x.Next = 0 })
		}
	}
	if err != nil {
		log.Print("reports: ", err)
		problem("error", "reports.store", err)
		return mailMost
	}
	p.mu.Lock()
	p.v++
	p.mu.Unlock()
	return next
}

// post sends one report. The state is sent, refused, or empty when it has to be tried again.
func (p *Reports) post(ctx context.Context, body []byte) (state, why string, after time.Duration) {
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, p.url, bytes.NewReader(body))
	if err != nil {
		return "", "offline", 0
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("User-Agent", "LockdownChat")
	res, err := p.client.Do(req)
	if err != nil {
		return "", "offline", 0
	}
	defer res.Body.Close()
	raw, _ := io.ReadAll(io.LimitReader(res.Body, 1024))
	switch res.StatusCode {
	case http.StatusOK: // the page of a hotel network answers 200 too
		if m, ok := exactly(raw, "ok", ""); ok && string(m["ok"]) == "true" {
			return "sent", "", 0
		}
	case http.StatusBadRequest, http.StatusRequestEntityTooLarge:
		return "refused", "refused", 0
	case http.StatusTooManyRequests, http.StatusServiceUnavailable:
		if s := res.Header.Get("Retry-After"); s != "" {
			if n, err := strconv.ParseUint(s, 10, 31); err == nil {
				after = time.Duration(n) * time.Second
			} else if t, err := http.ParseTime(s); err == nil {
				after = time.Until(t)
			} else {
				return "", "busy", 0
			}
			after = min(max(after, 10*time.Minute), 7*24*time.Hour)
		}
		return "", "busy", after
	}
	return "", "answer", 0
}

// SetSite turns the sending to the website on or off. Turning it off also stops a request that is on its way.
func (p *Reports) SetSite(on bool) error {
	if err := p.st.UpdateSettings(func(s *Settings) { s.RepSite = on }); err != nil {
		return err
	}
	p.mu.Lock()
	if p.stop != nil && !on {
		p.stop()
	}
	p.mu.Unlock()
	err := p.setMail(func(m *mailState) { m.Next, m.Fails = 0, 0 })
	p.changed()
	return err
}

// ---- for the owner ----

// auto makes the report of the day out of the journal, if the owner chose that.
func (p *Reports) auto() error {
	s := p.st.Settings()
	if s.RepOwn != "auto" || s.RepDay == today() || len(problemEvents()) == 0 {
		return nil
	}
	if err := p.st.UpdateSettings(func(s *Settings) { s.RepDay = today() }); err != nil {
		return err
	}
	return p.keepOwn(newReport("server", ""), !s.RepHere)
}

func (p *Reports) keepOwn(r *Report, site bool) error {
	if err := p.st.addReport(r, site, true); err != nil {
		return err
	}
	forgetReported(r)
	seenCrash()
	p.changed()
	return nil
}

func (p *Reports) deleteAll(match func(*storedReport) bool) error {
	err := p.st.db.Update(func(tx *Tx) error {
		return deleteWhere(tx.Bucket(bReports), func(v []byte) bool {
			var r storedReport
			return json.Unmarshal(v, &r) != nil || match(&r)
		}, nil)
	})
	p.changed()
	return err
}

// View is the short form for the state of the control page.
func (p *Reports) View() obj {
	s, m := p.st.Settings(), p.mail()
	p.mu.Lock()
	defer p.mu.Unlock()
	return obj{"site": s.RepSite, "own": s.RepOwn, "here": s.RepHere, "v": p.v, "crash": hasCrash() && s.RepOwn == "", "noted": len(problemEvents()), "ok": m.OK, "bad": m.Bad, "why": m.Why}
}

// codeErr is an answer to the control page, and no fault.
type codeErr string

func (e codeErr) Error() string { return string(e) }

// act does what the owner asks for on the control page.
func (p *Reports) act(action, id, note string, on bool) (out any, err error) {
	switch action {
	case "list":
		return p.list(), nil
	case "site":
		return nil, p.SetSite(on)
	case "get":
		var r storedReport
		ok := false
		p.st.db.View(func(tx *Tx) error { r, ok = get[storedReport](tx.Bucket(bReports), id); return nil })
		if !ok {
			return nil, codeErr("gone")
		}
		return obj{"text": pretty(&r.R), "note": r.R.Note}, nil
	case "del":
		ids := strings.Split(id, " ")
		return nil, p.deleteAll(func(r *storedReport) bool { return slices.Contains(ids, r.R.ID) })
	case "clear":
		return nil, p.deleteAll(func(*storedReport) bool { return true })
	case "own":
		if !slices.Contains([]string{"", "auto", "off"}, id) {
			return nil, codeErr("bad_mode")
		}
		if err := p.st.UpdateSettings(func(s *Settings) { s.RepOwn, s.RepHere = id, !on }); err != nil {
			return nil, err
		}
		if id == "off" {
			return nil, p.deleteAll(func(r *storedReport) bool { return r.Own && r.waits() })
		}
		signal1(p.wake)
		return nil, nil
	case "draft":
		r := newReport("server", note)
		p.mu.Lock()
		p.draft = r
		p.mu.Unlock()
		return obj{"id": r.ID, "text": pretty(r)}, nil
	case "send", "drop":
		p.mu.Lock()
		r := p.draft
		if r != nil && r.ID == id {
			p.draft = nil
		}
		p.mu.Unlock()
		if r == nil || r.ID != id { // only what was shown
			return nil, codeErr("gone")
		}
		if action == "send" {
			return nil, p.keepOwn(r, on)
		}
		forgetReported(r)
		seenCrash()
		return nil, nil
	case "later":
		seenCrash()
		return nil, nil
	}
	return nil, codeErr("unknown")
}

// pretty shows exactly what is sent, in lines.
func pretty(r *Report) string {
	var b bytes.Buffer
	json.Indent(&b, r.encode(), "", "  ")
	return b.String()
}

// list groups the reports by error, the newest group first.
func (p *Reports) list() []obj {
	var all []*storedReport
	p.st.db.View(func(tx *Tx) error { all = eachReport(tx); return nil })
	groups, order := map[string][]obj{}, []string{}
	for _, r := range slices.Backward(all) {
		g := r.group()
		if groups[g] == nil {
			order = append(order, g)
		}
		groups[g] = append(groups[g], obj{"id": r.R.ID, "day": r.Day, "ver": r.R.Ver, "os": r.R.OS, "model": r.R.Model, "note": r.R.Note != "", "site": r.Site, "state": r.State, "own": r.Own})
	}
	out := []obj{}
	for _, g := range order {
		f := strings.SplitN(g, "\n", 6)
		where := ""
		if len(f) > 5 {
			where, _, _ = strings.Cut(f[5], "\n")
		}
		out = append(out, obj{"app": f[0], "kind": f[1], "code": f[2], "type": f[3], "num": f[4], "where": where, "list": groups[g]})
	}
	return out
}
