package main

import (
	"bytes"
	"context"
	"crypto/tls"
	"encoding/json"
	"flag"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/coder/websocket"
)

func aReport(code string) *Report {
	return &Report{V: 1, ID: randomHex(16), App: "android", Ver: "0.9.0", OS: "Android 16", Model: "Google Pixel 9", Events: []Event{{Day: today(), Kind: "crash", Code: code, N: 1, Stack: []string{}}}}
}

func (p *phone) loginTLS(n *tnode) (hello map[string]any) {
	ws, _, err := websocket.Dial(context.Background(), "wss://"+n.addr+"/v1/ws", &websocket.DialOptions{HTTPClient: &http.Client{Transport: &http.Transport{TLSClientConfig: &tls.Config{InsecureSkipVerify: true}}}})
	if err != nil {
		p.t.Fatal(err)
	}
	if r := p.loginOn(ws, func(h, _ map[string]any) { hello = h }); r["t"] != "ready" {
		p.t.Fatal(r)
	}
	return
}

func (p *phone) report(r any, site bool) string {
	p.t.Helper()
	p.tell(map[string]any{"t": "report", "site": site, "report": r})
	m := p.wait("answer", func(m map[string]any) bool { return strings.HasPrefix(fmt.Sprint(m["t"]), "report.") })
	if x, ok := r.(*Report); ok && m["id"] != x.ID {
		p.t.Fatal("answer for another report: ", m)
	}
	code, _ := m["code"].(string)
	return strings.TrimPrefix(m["t"].(string), "report.") + code
}

func stored(n *tnode) (list []*storedReport) {
	n.st.db.View(func(tx *Tx) error { list = eachReport(tx); return nil })
	return
}

func TestReportsFromPhones(t *testing.T) {
	n := startNode(t, t.TempDir(), "", testKey)
	defer n.cancel()
	a, plainOne := newPhone(t, "A"), newPhone(t, "B")
	plainOne.login(n, func(h, _ map[string]any) {
		if h["rep"] != nil {
			t.Error("offered without encryption")
		}
	})
	plainOne.tell(map[string]any{"t": "report", "site": true, "report": aReport("x")})
	h := a.loginTLS(n)
	if fmt.Sprint(h["rep"]) != "map[site:false v:1]" {
		t.Fatal(h["rep"])
	}
	r := aReport("call.audio")
	if got := a.report(r, true); got != "ok" {
		t.Fatal(got)
	}
	if got := a.report(r, true); got != "ok" { // the answer was lost
		t.Fatal(got)
	}
	if got := a.report(aReport("other"), true); got != "noslow_down" { // new here, so one a day
		t.Fatal(got)
	}
	if got := a.report(map[string]any{"id": r.ID, "v": 1, "extra": 1}, true); got != "nobad_report" {
		t.Fatal(got)
	}
	own := aReport("x")
	own.App = "server"
	if got := a.report(own, true); got != "nobad_report" {
		t.Fatal(got)
	}
	l := stored(n)
	raw, _ := json.Marshal(l)
	if len(l) != 1 || !l[0].Site || l[0].R.ID != r.ID || bytes.Contains(raw, []byte(a.id())) || bytes.Contains(raw, []byte("127.0.0.1")) {
		t.Fatalf("%s", raw)
	}
}

func TestReportLimits(t *testing.T) {
	p, week := newReports(nil), 8*24*time.Hour
	count := func(acct string, age time.Duration) (n int) {
		for p.allow(acct, age) {
			n++
		}
		return
	}
	if a, b, c := count("a", time.Hour), count("b", 30*time.Hour), count("c", week); a != 1 || b != 3 || c != 3 {
		t.Fatal(a, b, c)
	}
	young, old := 0, 0
	for i := range 200 {
		young += count(fmt.Sprint("y", i), time.Hour)
	}
	for i := range 200 {
		old += count(fmt.Sprint("o", i), week)
	}
	if young != 46 || old != 47 {
		t.Fatal(young, old)
	}
	p.since = time.Now().Add(-25 * time.Hour)
	if count("a", time.Hour) != 1 {
		t.Fatal("no new day")
	}
}

func TestFullReportStore(t *testing.T) {
	n := startNode(t, t.TempDir(), "", testKey)
	defer n.cancel()
	own, good, sent := aReport("own"), aReport("good"), aReport("sent")
	n.st.addReport(own, true, true)
	n.st.addReport(good, true, false)
	n.st.addReport(sent, true, false)
	n.st.db.Update(func(tx *Tx) error {
		x, _ := get[storedReport](tx.Bucket(bReports), sent.ID)
		x.State = "sent"
		return put(tx.Bucket(bReports), []byte(sent.ID), x)
	})
	big := strings.Repeat("a", 480)
	last := ""
	for range reportsKept + 20 {
		r := aReport("flood")
		r.Note, last = big, r.ID
		for range 28 {
			r.Events[0].Stack = append(r.Events[0].Stack, strings.Repeat("b.", 75))
		}
		r.Events = append(r.Events, r.Events[0], r.Events[0])[:2]
		if err := n.st.addReport(r, true, false); err != nil {
			t.Fatal(err)
		}
	}
	l, size := stored(n), 0
	for _, r := range l {
		size += r.size
	}
	if !n.st.hasReport(own.ID) || !n.st.hasReport(good.ID) || n.st.hasReport(sent.ID) || !n.st.hasReport(last) || len(l) > reportsKept+1 || size > 5<<20 {
		t.Fatal(len(l), size)
	}
	t.Log(len(l), size)
	if err := n.st.Sweep(time.Now().AddDate(0, 0, reportDays+1)); err != nil || len(stored(n)) != 0 {
		t.Fatal("old reports stay")
	}
}

func TestReportsToSite(t *testing.T) {
	n := startNode(t, t.TempDir(), "", testKey)
	defer n.cancel()
	var got []*Report
	status, body, head := 200, `{"ok":true}`, ""
	site := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		raw, _ := io.ReadAll(r.Body)
		x, err := parseReport(raw)
		if err != nil || r.Method != "POST" || r.Header.Get("Content-Type") != "application/json" || r.UserAgent() != "LockdownChat" || r.Header.Get("Cookie") != "" || len(r.Header) != 4 {
			t.Error(err, r.Header)
		}
		got = append(got, x)
		if head != "" {
			w.Header().Set("Retry-After", head)
			w.Header().Set("Location", "/elsewhere")
		}
		w.WriteHeader(status)
		io.WriteString(w, body)
	}))
	defer site.Close()
	p := n.hub.reports
	p.url = site.URL
	due := func() { p.setMail(func(m *mailState) { m.Next = 1 }) }
	step := func() time.Duration { return p.step(context.Background()) }

	if step() != -1 || p.mail().Next != 0 {
		t.Fatal("something to do")
	}
	keep := aReport("keep")
	n.st.addReport(keep, false, false)
	if step() != -1 {
		t.Fatal("would send what must stay")
	}
	flood1, flood2, other, own := aReport("flood"), aReport("flood"), aReport("other"), aReport("own")
	for _, r := range []*Report{flood1, flood2, other} {
		n.st.addReport(r, true, false)
	}
	n.st.addReport(own, true, true)
	due()
	if step(); len(got) != 0 {
		t.Fatal("sent while the switch is off")
	}
	p.SetSite(true)
	if d := step(); d <= 0 || d > mailDelay || len(got) != 0 {
		t.Fatal("no delay: ", d)
	}
	for i, c := range []struct {
		status     int
		body, head string
		min, max   time.Duration
	}{
		{200, "<html>welcome to the hotel", "", time.Hour, time.Hour},
		{503, "", "", 2 * time.Hour, 2 * time.Hour},
		{429, "", "60", 10 * time.Minute, 10 * time.Minute},
		{429, "", "99999999", 7 * 24 * time.Hour, 7 * 24 * time.Hour},
		{302, "", "1", 16 * time.Hour, 16 * time.Hour},
		{200, `{"ok":false}`, "", mailMost, mailMost},
		{200, `{"ok":true,"x":1}` + strings.Repeat(" ", 5000), "", mailMost, mailMost},
	} {
		status, body, head = c.status, c.body, c.head
		due()
		if d := step(); d < c.min || d > c.max || len(got) != i+1 || got[i].ID != own.ID {
			t.Fatal(i, d, len(got))
		}
	}
	status, body, head, got = 200, `{"ok":true}`, "", nil
	for range 5 {
		due()
		step()
	}
	if len(got) != 4 || got[0].ID != own.ID || got[1].ID != flood1.ID || got[2].ID != other.ID || got[3].ID != flood2.ID || p.mail().OK == 0 || p.mail().Next > 1 {
		t.Fatal(len(got), p.mail())
	}
	status = 400
	bad := aReport("bad")
	n.st.addReport(bad, true, false)
	due()
	step()
	if step() != -1 || len(got) != 5 {
		t.Fatal("a refused one is sent again")
	}
	status = 200
	for i := range 20 {
		n.st.addReport(aReport(fmt.Sprint("m", i)), true, false)
		due()
		step()
	}
	if m := p.mail(); m.N != mailsPerDay || time.Until(time.UnixMilli(m.Next)) > 25*time.Hour || len(got) != mailsPerDay-8 {
		t.Fatal(m, len(got))
	}
	site.Close()
	p.setMail(func(m *mailState) { m.N, m.Fails, m.Next = 0, 0, 1 })
	if d := step(); d != time.Hour || p.mail().Why != "offline" {
		t.Fatal(d, p.mail())
	}
}

// The real client must not follow a proxy of the environment, nor accept a certificate that the system does not know.
func TestSiteClient(t *testing.T) {
	site := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { io.WriteString(w, `{"ok":true}`) }))
	defer site.Close()
	p := newReports(nil)
	if p.url != "https://lockdown.chat/api/report" || p.client.Transport.(*http.Transport).Proxy != nil {
		t.Fatal(p.url)
	}
	p.url = site.URL
	if state, why, _ := p.post(context.Background(), []byte("{}")); state != "" || why != "offline" {
		t.Fatal("a wrong certificate was accepted")
	}
}

func TestOwnReports(t *testing.T) {
	n := startNode(t, t.TempDir(), "", testKey)
	defer n.cancel()
	openJournal(t, t.TempDir())
	ask := func(action string, in obj, want int) map[string]any {
		t.Helper()
		raw, _ := json.Marshal(in)
		r, _ := http.NewRequest("POST", "http://"+n.http+"/admin/reports/"+action, bytes.NewReader(raw))
		r.Header.Set("X-LDC-Admin", "1")
		res, err := http.DefaultClient.Do(r)
		if err != nil {
			t.Fatal(err)
		}
		defer res.Body.Close()
		m := map[string]any{}
		json.NewDecoder(res.Body).Decode(&m)
		if res.StatusCode != want {
			t.Fatal(action, res.StatusCode)
		}
		return m
	}
	problem("crash", "store.write", nil)
	if !n.hub.reports.View()["crash"].(bool) {
		t.Fatal("the owner is not told")
	}
	ask("page", obj{"id": "TypeError", "note": "admin.js", "line": 3}, 200)
	first := ask("draft", obj{}, 200)
	d := ask("draft", obj{"note": "it\nbroke\u202e"}, 200)
	ask("send", obj{"id": first["id"], "on": true}, 400) // no longer what is shown
	ask("send", obj{"id": d["id"], "on": true}, 200)
	l := stored(n)
	if len(l) != 1 || !l[0].Own || !l[0].Site || l[0].R.Note != "it\nbroke" || len(l[0].R.Events) != 2 || pretty(&l[0].R) != d["text"] || len(problemEvents()) != 0 || hasCrash() {
		t.Fatalf("%+v", l)
	}
	if g := ask("get", obj{"id": d["id"]}, 200); g["text"] != d["text"] {
		t.Fatal(g)
	}
	problem("error", "later", nil)
	ask("own", obj{"id": "auto", "on": false}, 200)
	for range 2 {
		if n.hub.reports.auto() != nil {
			t.Fatal("auto")
		}
		problem("error", "more", nil)
	}
	if l = stored(n); len(l) != 2 || l[1].Site || l[1].R.Note != "" {
		t.Fatalf("%+v", l)
	}
	ask("own", obj{"id": "off"}, 200)
	if l = stored(n); len(l) != 1 {
		t.Fatal("waiting ones stay")
	}
	ask("own", obj{"id": "?"}, 400)
	ask("clear", obj{}, 200)
	if len(stored(n)) != 0 {
		t.Fatal("not erased")
	}
}

// A second start of a server that is running leaves the files of its journal alone.
func TestSecondStart(t *testing.T) {
	dir := t.TempDir()
	st, err := openStore(dir, time.Hour)
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	os.WriteFile(filepath.Join(dir, "crash.txt"), []byte("of the running one"), 0o600)
	os.WriteFile(filepath.Join(dir, "port"), []byte("1"), 0o600)
	c := exec.Command(os.Args[0], "-test.run=^TestSecondStartChild$")
	c.Env = append(os.Environ(), "LDC_SECOND="+dir)
	if out, err := c.CombinedOutput(); err != nil || !bytes.Contains(out, []byte("Already running")) {
		t.Fatal(err, string(out))
	}
	raw, _ := os.ReadFile(filepath.Join(dir, "crash.txt"))
	if _, err := os.Stat(filepath.Join(dir, "problems.json")); err == nil || string(raw) != "of the running one" {
		t.Fatal("touched")
	}
}

func TestSecondStartChild(t *testing.T) {
	dir := os.Getenv("LDC_SECOND")
	if dir == "" {
		t.Skip("only for TestSecondStart")
	}
	os.Args = []string{"server", "-data", dir, "-no-browser"}
	flag.CommandLine = flag.NewFlagSet("server", flag.ExitOnError)
	if err := run(); err != nil {
		t.Fatal(err)
	}
}
