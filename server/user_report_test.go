package main

import (
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestReportsWaitAndGo(t *testing.T) {
	dir := t.TempDir()
	if err := openProblems(dir); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(forgetProblems)
	forgetProblems()
	a := startUser(t, dir, "Anna")
	do := func(name string, in userIn) (any, error) {
		a.mu.Lock()
		defer a.mu.Unlock()
		return userDo[name](a.User, &in)
	}
	must := func(name string, in userIn) any {
		t.Helper()
		out, err := do(name, in)
		if err != nil {
			t.Fatal(name, ": ", err)
		}
		return out
	}
	fresh := func(id string, rep *reportTerms) *server {
		return &server{u: a.User, id: id, name: "House " + id, ready: true, rep: rep, out: make(chan any, 9), stop: func(error) {}}
	}
	sent := func(s *server) *Report { // what the server gets now
		t.Helper()
		a.mu.Lock()
		a.srv = s
		a.passReports()
		a.mu.Unlock()
		select {
		case m := <-s.out:
			raw, _ := json.Marshal(m.(obj)["report"])
			r, err := parseReport(raw)
			if err != nil {
				t.Fatal(string(raw), err)
			}
			return r
		default:
			return nil
		}
	}
	answer := func(s *server, m serverMsg) { a.mu.Lock(); a.reported(s, m); a.mu.Unlock() }
	draft := func() *draftReport { t.Helper(); return must("report.new", userIn{}).(*draftReport) }
	terms := &reportTerms{V: 1}

	problem("error", "store.write", errors.New("SECRET /home/anna 192.168.1.5"))
	d := draft()
	if r := d.Report; r.App != "windows" || len(r.Events) != 1 || r.Events[0].Code != "store.write" || strings.Contains(string(r.encode()), "SECRET") {
		t.Fatalf("%+v", r)
	}
	id := d.Report.ID

	// Without a server that takes reports it is only saved, and goes nowhere.
	for _, s := range []*server{nil, fresh("one", nil)} {
		a.srv = s
		if _, err := do("report.send", userIn{ID: id, Key: "one"}); err == nil {
			t.Error("approved for nobody")
		}
	}
	must("report.save", userIn{ID: id, Text: "it stopped", On: true})
	if len(problemEvents()) != 0 || sent(fresh("one", terms)) != nil {
		t.Error("a saved one was sent")
	}
	if d = draft(); d.Report.ID != id || d.Note != "it stopped" {
		t.Error("the saved one does not come back")
	}
	for _, in := range []userIn{{ID: "another", Key: "one"}, {ID: id, Key: "two"}, {ID: id, Key: "one", Text: strings.Repeat("x", noteMax+1)}} {
		if _, err := do("report.send", in); err == nil {
			t.Error("not what was shown: ", in.ID, in.Key)
		}
	}
	must("report.send", userIn{ID: id, Key: "one", Text: strings.Repeat("\U0001F600", noteMax), On: true})

	if sent(fresh("one", nil)) != nil || sent(fresh("two", terms)) != nil {
		t.Error("another server got the report")
	}
	s := fresh("one", terms)
	if r := sent(s); r == nil || r.ID != id || len([]rune(r.Note)) != noteMax {
		t.Fatal(r)
	}
	if sent(s) != nil {
		t.Error("sent again before the answer")
	}
	answer(s, serverMsg{T: "report.no", ID: id, Code: "slow_down"})
	if w := a.reports.Wait[0]; w.Next < now()+hourMS-5000 || !w.Slow || a.reportsView()["slow"] != true || sent(s) != nil {
		t.Error("it does not wait")
	}
	a.reports.Wait[0].Next = 0
	sent(s)
	answer(s, serverMsg{T: "report.no", ID: id, Code: "slow_down"})
	if a.reports.Wait[0].Wait != 2*hourMS {
		t.Error("the wait does not grow")
	}
	a.reports.Wait[0].Next = 0
	if r := sent(fresh("one", terms)); r == nil || r.ID != id {
		t.Error("another id on another connection")
	}
	sent(s)
	answer(s, serverMsg{T: "report.ok", ID: id})
	if len(a.reports.Wait) != 0 || len(a.reports.Sent) != 1 || a.reports.Sent[0].ID != id {
		t.Error("not marked as sent")
	}

	// A refused one is dropped for good, and the person can see that.
	problem("error", "store.write", nil)
	d = draft()
	a.srv = s
	must("report.send", userIn{ID: d.Report.ID, Key: "one"})
	sent(s)
	answer(s, serverMsg{T: "report.no", ID: d.Report.ID, Code: "bad_report"})
	if x := a.reports.Sent; len(a.reports.Wait) != 0 || len(x) != 2 || x[0].No || !x[1].No || x[1].ID != d.Report.ID || sent(s) != nil {
		t.Error("the refused one: ", x)
	}
	a.reports.Sent = a.reports.Sent[:1]

	// It is limited in number and in time, and turning it off empties the line.
	approve := func() {
		t.Helper()
		a.srv = fresh("one", terms)
		must("report.send", userIn{ID: draft().Report.ID, Key: "one"})
	}
	for range waitMax + 3 {
		approve()
	}
	if len(a.reports.Wait) != waitMax || a.reports.Wait[0].Report.Events[0].Code != "person.report" {
		t.Error("kept: ", len(a.reports.Wait), a.reports.Wait[0].Report.Events[0].Code)
	}
	a.reports.Wait[0].At, a.reports.Sent[0].At = now()-waitAge-1, now()-sentFor-1
	sent(fresh("two", nil))
	var again userReports
	a.db.View(func(tx *Tx) error { return json.Unmarshal(tx.Bucket(bMeta).Get([]byte("reports")), &again) })
	if len(again.Wait) != waitMax-1 || len(again.Sent) != 0 || !again.NoSite {
		t.Error("not on the disk, or an old one stays")
	}
	must("report.mode", userIn{S: "off"})
	problem("error", "store.write", nil)
	if len(a.reports.Wait) != 0 || sent(fresh("one", terms)) != nil {
		t.Error("something goes out after it was turned off")
	}

	// By itself: at most one a day, without a note, and only to the server for which it was chosen.
	a.srv = nil
	if _, err := do("report.mode", userIn{S: "auto", Key: "one"}); err == nil {
		t.Error("automatic without a server")
	}
	a.srv, a.set.Server = fresh("one", terms), "one"
	must("report.mode", userIn{S: "auto", Key: "one"})
	a.set.Server = "two"
	if sent(fresh("two", terms)) != nil || a.reportsView()["mode"] != "ask" {
		t.Error("another server got an automatic report")
	}
	a.set.Server = "one"
	s = fresh("one", terms)
	r := sent(s)
	if r == nil || r.Note != "" {
		t.Fatal(r)
	}
	answer(s, serverMsg{T: "report.ok", ID: r.ID})
	problem("error", "store.open", nil)
	if sent(s) != nil || len(problemEvents()) != 1 {
		t.Error("a second one on the same day")
	}
	a.reports.Day = time.Now().UTC().AddDate(0, 0, -1).Format(time.DateOnly)
	if sent(s) == nil {
		t.Error("none on the next day")
	}
	a.srv = nil
}

// Removing the account takes along the journal, the logs and what waited to be sent.
func TestErasingTakesReports(t *testing.T) {
	dir := t.TempDir()
	if err := openProblems(dir); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(forgetProblems)
	for range 3 {
		f, err := keptLog(dir, userLog)
		if err != nil {
			t.Fatal(err)
		}
		defer f.Close()
		f.Write([]byte("10.0.0.7 Anna\n"))
	}
	u, err := makeUser(dir, "Anna", nil, nil, 0)
	if err != nil {
		t.Fatal(err)
	}
	problem("error", "store.write", nil)
	flushProblems()
	if v := u.reportsView(); v["mode"] != "ask" { // a new account, before any restart
		t.Error(v["mode"])
	}
	u.newDraft().Saved = true
	u.saveReports()
	a := newUserApp(t.Context(), dir)
	a.u, a.engine = u, func() {}
	if err := a.erase(u, true); err != nil {
		t.Fatal(err)
	}
	if len(problemEvents()) != 0 || isUser(dir) {
		t.Error("something is kept")
	}
	files, _ := os.ReadDir(dir)
	for _, f := range files {
		if raw, _ := os.ReadFile(filepath.Join(dir, f.Name())); strings.Contains(string(raw), "Anna") || strings.Contains(string(raw), "store.write") {
			t.Error(f.Name(), " still holds it")
		}
	}
}
