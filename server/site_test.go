package main

import (
	"context"
	"os"
	"testing"
)

// With LDC_SITE set to the address of the website's own program, running on this computer, reports really go there.
func TestRealSite(t *testing.T) {
	url := os.Getenv("LDC_SITE")
	if url == "" {
		t.Skip("LDC_SITE is not set")
	}
	n := startNode(t, t.TempDir(), "", testKey)
	defer n.cancel()
	openJournal(t, t.TempDir())
	p := n.hub.reports
	p.url = url
	p.SetSite(true)
	problem("error", "store.write", os.ErrPermission)
	own := newReport("server", "a note\nwith <b>two</b> lines \u200c\U0001F600")
	p.keepOwn(own, true)
	for _, f := range fixtures(t, "valid.json") {
		r, err := parseReport(f.Report)
		if err != nil {
			t.Fatal(err)
		}
		n.st.addReport(r, true, false)
	}
	again := *own
	for range len(stored(n)) {
		p.setMail(func(m *mailState) { m.Next = 1 })
		p.step(context.Background())
	}
	for _, r := range stored(n) {
		if r.State != "sent" {
			t.Errorf("%s %s %q %+v", r.R.App, r.R.ID, r.State, p.mail())
		}
	}
	if state, why, _ := p.post(context.Background(), again.encode()); state != "sent" {
		t.Error("the same report again: ", why)
	}
	if state, _, _ := p.post(context.Background(), []byte(`{"v":1}`)); state != "refused" {
		t.Error("a broken one: ", state)
	}
	t.Log(len(stored(n)), " reports, ", p.mail().N, " requests")
}
