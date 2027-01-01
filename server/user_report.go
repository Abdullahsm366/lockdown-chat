package main

import (
	"context"
	"encoding/json"
	"errors"
	"log"
	"net/http"
	"slices"
	"strings"
	"time"
	"unicode/utf8"
)

// Problem reports of Lockdown Chat: what was noted in the journal (problems.go) goes to the server that this account is
// connected to, when the person says so. SPEC: docs/PROTOCOL.md, "Problem reports".

const (
	waitMax = 10
	waitAge = 30 * dayMS
	sentFor = 90 * dayMS
	noteMax = 500
)

type reportTerms struct { // of the server
	V    int  `json:"v"`
	Site bool `json:"site"` // its owner passes them on to the project's website
}

type waitingReport struct {
	Srv    string  `json:"srv"` // the server that the person saw, and no other
	Site   bool    `json:"site"`
	At     int64   `json:"at"`
	Next   int64   `json:"next"`
	Wait   int64   `json:"wait"`
	Slow   bool    `json:"slow"` // the server took enough for that day
	Report *Report `json:"report"`
}

type sentReport struct { // so that the person can ask for its removal
	ID   string `json:"id"`
	Day  string `json:"day"`
	Name string `json:"name"` // of the server
	At   int64  `json:"at"`
	No   bool   `json:"no"` // the server did not accept it
}

type draftReport struct { // not approved yet
	Report *Report `json:"report"`
	Note   string  `json:"note"`
	Site   bool    `json:"site"`
	Saved  bool    `json:"saved"` // to look at again when a server can take it
}

type userReports struct {
	Mode   string          `json:"mode"`   // ask | auto | off
	Srv    string          `json:"srv"`    // the one that automatic reports go to
	NoSite bool            `json:"noSite"` // the person's switch for the website
	Day    string          `json:"day"`    // of the last one that went by itself
	Wait   []waitingReport `json:"wait"`
	Sent   []sentReport    `json:"sent"`
	Draft  *draftReport    `json:"draft,omitempty"`
}

func (u *User) saveReports() error { return u.put(bMeta, []byte("reports"), &u.reports) }

func (u *User) loadReports(raw []byte) {
	if raw != nil && json.Unmarshal(raw, &u.reports) != nil {
		u.reports = userReports{Mode: "off"} // whatever was chosen, nothing goes out by mistake
	}
}

// newDraft makes the report that the person sees before it is sent, or gives the one that was saved.
func (u *User) newDraft() *draftReport {
	if d := u.reports.Draft; d != nil && d.Saved && d.Report != nil {
		return d
	}
	r := newReport("windows", strings.Repeat("\U0001F600", noteMax)) // leaves room for the longest note
	r.Note = ""
	u.reports.Draft = &draftReport{Report: r, Site: !u.reports.NoSite}
	return u.reports.Draft
}

// queueReport puts one in the line for a server. The oldest leaves when there are too many.
func (u *User) queueReport(r *Report, srv string, site bool) error {
	r, err := parseReport(r.encode())
	if err != nil {
		return err
	}
	w := &u.reports.Wait
	*w = append(*w, waitingReport{Srv: srv, Site: site, At: now(), Report: r})
	*w = (*w)[max(0, len(*w)-waitMax):]
	if err := u.saveReports(); err != nil {
		return err
	}
	forgetReported(r)
	signal1(u.reportNow)
	return nil
}

// takesReports is the server that a report could go to now.
func (u *User) takesReports() *server {
	if u.srv == nil || !u.srv.ready || u.srv.rep == nil {
		return nil
	}
	return u.srv
}

func (u *User) RunReports(ctx context.Context) {
	t := time.NewTicker(time.Minute)
	defer t.Stop()
	for {
		u.mu.Lock()
		u.passReports()
		u.mu.Unlock()
		select {
		case <-ctx.Done():
			return
		case <-t.C:
		case <-u.reportNow:
		}
	}
}

// passReports gives the server the next report. The caller holds the account.
func (u *User) passReports() {
	q := &u.reports
	if n := len(q.Wait) + len(q.Sent); n > 0 {
		q.Wait = slices.DeleteFunc(q.Wait, func(w waitingReport) bool { return now()-w.At > waitAge || w.Report == nil })
		q.Sent = slices.DeleteFunc(q.Sent, func(x sentReport) bool { return now()-x.At > sentFor })
		if len(q.Wait)+len(q.Sent) < n {
			u.saveReports()
			u.changed("state")
		}
	}
	if day := today(); u.reportMode() == "auto" && q.Day != day && len(problemEvents()) > 0 {
		q.Day = day
		seenCrash()
		if err := u.queueReport(newReport("windows", ""), q.Srv, !q.NoSite); err != nil {
			log.Print("problem report: ", err)
		}
	}
	s := u.takesReports()
	if s == nil || s.repID != "" && time.Since(s.repAt) < time.Minute {
		return
	}
	for _, w := range q.Wait {
		if w.Srv != s.id {
			continue
		}
		if w.Next <= now() || w.Next > now()+2*dayMS { // or the clock was set back
			s.repID, s.repAt = w.Report.ID, time.Now()
			s.tell(obj{"t": "report", "site": w.Site, "report": json.RawMessage(w.Report.encode())})
			return
		}
	}
}

// reported is the server's answer.
func (u *User) reported(s *server, m serverMsg) {
	q := &u.reports
	i := slices.IndexFunc(q.Wait, func(w waitingReport) bool { return w.Report.ID == m.ID })
	if i < 0 || s.repID != m.ID {
		return
	}
	s.repID = ""
	if m.T == "report.ok" || m.Code == "bad_report" {
		q.Sent = append(q.Sent, sentReport{m.ID, today(), s.name, now(), m.T != "report.ok"})
		q.Sent = q.Sent[max(0, len(q.Sent)-100):]
		q.Wait = slices.Delete(q.Wait, i, i+1)
	} else {
		w := &q.Wait[i]
		w.Wait = min(max(2*w.Wait, hourMS), dayMS)
		w.Next = now() + w.Wait
		w.Slow = m.Code == "slow_down"
	}
	u.saveReports()
	u.changed("state")
	signal1(u.reportNow)
}

// reportMode is what the person chose. Automatic reports are for the server of that time, not for any that comes after it.
func (u *User) reportMode() string {
	if q := &u.reports; q.Mode == "off" || q.Mode == "auto" && q.Srv == u.set.Server {
		return q.Mode
	}
	return "ask"
}

func (u *User) reportsView() obj {
	q, mode := &u.reports, u.reportMode()
	out := obj{"mode": mode, "site": !q.NoSite, "wait": len(q.Wait), "slow": slices.ContainsFunc(q.Wait, func(w waitingReport) bool { return w.Slow }), "crash": mode == "ask" && hasCrash(), "draft": q.Draft != nil && q.Draft.Saved, "sent": q.Sent, "server": nil}
	if s := u.takesReports(); s != nil {
		out["server"] = obj{"id": s.id, "name": s.name, "site": s.rep.Site}
	}
	return out
}

// shownDraft is the report that the page showed, with what the person wrote and chose there.
func (u *User) shownDraft(in *userIn) (*draftReport, error) {
	d := u.reports.Draft
	if d == nil || d.Report.ID != in.ID {
		return nil, errIn
	}
	if d.Note, d.Site = strings.TrimSpace(in.Text), in.On; utf8.RuneCountInString(d.Note) > noteMax {
		return nil, errors.New("too_long")
	}
	u.reports.NoSite = !in.On
	return d, nil
}

func init() {
	userDo["report.new"] = func(u *User, _ *userIn) (any, error) { return u.newDraft(), nil }
	userDo["report.send"] = func(u *User, in *userIn) (any, error) {
		s := u.takesReports()
		if s == nil || s.id != in.Key { // it goes only to the server that the page named
			return nil, errors.New("no_server_now")
		}
		d, err := u.shownDraft(in)
		if err != nil {
			return nil, err
		}
		r := *d.Report
		r.Note = d.Note
		was := u.reports.Draft
		u.reports.Draft = nil
		if err := u.queueReport(&r, s.id, d.Site); err != nil {
			u.reports.Draft = was
			return nil, errIn
		}
		return nil, nil
	}
	userDo["report.save"] = func(u *User, in *userIn) (any, error) {
		d, err := u.shownDraft(in)
		if err != nil {
			return nil, err
		}
		d.Saved = true
		if err := u.saveReports(); err != nil {
			return nil, err
		}
		forgetReported(d.Report)
		return nil, nil
	}
	userDo["report.drop"] = func(u *User, in *userIn) (any, error) {
		if d := u.reports.Draft; d != nil && d.Report.ID == in.ID {
			u.reports.Draft = nil
			forgetReported(d.Report)
		}
		return nil, u.saveReports()
	}
	userDo["report.later"] = func(u *User, _ *userIn) (any, error) { seenCrash(); return nil, nil }
	userDo["report.mode"] = func(u *User, in *userIn) (any, error) {
		if !slices.Contains([]string{"ask", "auto", "off"}, in.S) {
			return nil, errIn
		}
		if s := u.takesReports(); in.S != "auto" {
			u.reports.Srv = ""
		} else if s == nil || s.id != in.Key {
			return nil, errors.New("no_server_now")
		} else {
			u.reports.Srv, u.reports.NoSite = s.id, !in.On
		}
		u.reports.Mode = in.S
		if in.S == "off" {
			u.reports.Wait, u.reports.Draft = nil, nil
		}
		signal1(u.reportNow)
		return nil, u.saveReports()
	}
	// An error in the page. It sends the kind of error, its own file and the line, and never the text.
	userSlow["problem"] = func(_ *UserApp, _ *User, in *userIn, _ *http.Request) (any, error) {
		if !slices.Contains([]string{"user.js", "link.js", "call.js", "media.js", "need.js", "ogg.js", "i18n.js", "lang.js"}, in.Page) {
			in.Page, in.N = "", 0
		}
		pageProblem("page.user", in.Name, in.Page, in.N)
		return nil, nil
	}
}
