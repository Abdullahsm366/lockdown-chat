package main

import (
	"encoding/json"
	"fmt"
	"strings"
	"testing"
	"time"
)

func lines(n *tnode, b []byte) []Line {
	n.hub.record.endCalls(time.Now().Add(time.Minute))
	n.hub.record.Flush()
	return n.st.Lines(b, 100)
}

func agree(_, auth map[string]any) {
	auth["log"] = terms
	auth["device"] = Device{OS: "Android 16", Model: "Pixel\u202e 9\n" + strings.Repeat("x", 90), App: "0.4.0"}
}

func hide(_, auth map[string]any) { auth["hide"] = true }

func TestRecord(t *testing.T) {
	n := startNode(t, t.TempDir(), "", testKey)
	defer n.cancel()
	a, b, c := newPhone(t, "A"), newPhone(t, "B"), newPhone(t, "C")
	a.login(n, func(h, auth map[string]any) {
		if h["log"] != nil {
			t.Error("the record is off at first")
		}
		agree(h, auth) // means nothing while it is off
	})
	call := func(x, y *phone, video bool) {
		x.live(y, liveSignal, []byte{0, 1})
		time.Sleep(100 * time.Millisecond)
		y.live(x, liveSignal, []byte{0, 1})
		time.Sleep(100 * time.Millisecond)
		for range 3 {
			x.live(y, liveAudio, []byte{1, 1})
			y.live(x, liveAudio, []byte{1, 1})
			x.live(y, liveAudio, []byte{3, 1})
			y.live(x, liveAudio, []byte{3, 1})
			if video {
				x.live(y, liveVideo, []byte{2, 1})
			}
			time.Sleep(400 * time.Millisecond)
		}
	}
	b.login(n, nil)
	call(a, b, true)
	if got := lines(n, bCalls); len(got) != 0 {
		t.Fatal("recorded while off: ", got)
	}
	if err := n.hub.SetRecord(true); err != nil {
		t.Fatal(err)
	}
	for _, p := range []*phone{a, b} {
		p.wait("the notice", func(m map[string]any) bool { return m["t"] == "log" && m["log"] != nil })
	}
	call(a, b, false)
	if got := append(lines(n, bCalls), lines(n, bDevices)...); len(got) != 0 {
		t.Fatal("recorded before anyone agreed: ", got)
	}
	auth := map[string]any{}
	agree(nil, auth)
	a.tell(map[string]any{"t": "log.ok", "log": map[string]any{"v": 1, "days": 7}, "device": auth["device"]}) // was told less
	a.tell(map[string]any{"t": "log.ok", "log": terms, "device": auth["device"]})
	eventually(t, "device", func() bool { return len(lines(n, bDevices)) == 1 })
	d := lines(n, bDevices)[0]
	if d.ID != a.id() || d.IP != "127.0.0.1" || d.OS != "Android 16" || !strings.HasPrefix(d.Model, "Pixel 9x") || len(d.Model) != 40 {
		t.Fatalf("%+v", d)
	}
	call(a, b, true)
	got := lines(n, bCalls)
	if len(got) != 1 || got[0].Kind != "call" || !got[0].Video || got[0].Name != "A" || got[0].ToID != "" || got[0].ToName != "" {
		t.Fatalf("someone who was not told: %+v", got)
	}
	c.login(n, agree)
	call(c, a, false)
	got = lines(n, bCalls)
	if len(got) != 2 || got[0].Video || got[0].Name != "C" || got[0].ToName != "A" || got[0].N != 1 {
		t.Fatalf("%+v", got)
	}
	// Push-to-talk goes one way and is no call; ringing without an answer is a missed one.
	for range 9 {
		c.live(a, liveSignal, []byte{0, 1})
		b.live(a, liveAudio, []byte{1, 1})
		time.Sleep(400 * time.Millisecond)
	}
	if got = lines(n, bCalls); len(got) != 3 || got[0].Kind != "missed" {
		t.Fatalf("%+v", got)
	}
	n.hub.SetRecord(false)
	call(c, a, false)
	if got = lines(n, bCalls); len(got) != 3 {
		t.Fatal("recorded after it was turned off")
	}
	if n.hub.record.Clear("calls") != nil || len(lines(n, bCalls)) != 0 || len(lines(n, bDevices)) == 0 {
		t.Fatal("erase")
	}
	if e := lines(n, bEvents); e[0].Kind != "cleared" || e[0].Note != "calls" {
		t.Fatalf("%+v", e[0])
	}
}

func TestSecurityLog(t *testing.T) {
	n := startNode(t, t.TempDir(), "", testKey)
	defer n.cancel()
	n.st.UpdateSettings(func(s *Settings) { s.Join = "code" })
	for range 5 {
		newPhone(t, "guess").login(n, func(_, auth map[string]any) { auth["joinProof"] = "x" })
	}
	kinds := func() (out string) {
		for _, l := range lines(n, bEvents) {
			out += l.Kind + " "
		}
		return
	}
	got := lines(n, bEvents)
	if len(got) != 1 || got[0].Kind != "bad_code" || got[0].N != 5 || got[0].IP != "127.0.0.1" {
		t.Fatalf("%+v", got)
	}
	n.st.UpdateSettings(func(s *Settings) { s.Join = "open" })
	p := newPhone(t, "P")
	p.login(n, nil)
	n.hub.Block(p.id())
	p.login(n, nil)
	if k := kinds(); !strings.Contains(k, "joined") || !strings.Contains(k, "blocked ") || !strings.Contains(k, "blocked_try") {
		t.Fatal(k)
	}
	// A flood of new people is one line, and entries end after their time.
	for i := range 100 {
		n.hub.record.Add(Line{Kind: "joined", ID: strings.Repeat("a", i+1), IP: "10.0.0.9"})
	}
	many := 0
	for _, l := range lines(n, bEvents) {
		if partOf(l.Kind) == "joins" && l.IP != "" {
			t.Fatalf("keeps the address of someone who was let in: %+v", l)
		}
	}
	for _, l := range lines(n, bEvents) {
		if l.Kind == "more_joined" {
			many += l.N
		}
	}
	if many != 100-joinsPerHour {
		t.Fatal(many)
	}
	n.hub.record.Add(Line{Kind: "linked", At: now() - (recordDays+1)*86400000, Name: "old"})
	n.hub.record.Flush()
	if err := n.st.Sweep(time.Now()); err != nil {
		t.Fatal(err)
	}
	n.st.db.View(func(tx *Tx) error {
		tx.Bucket(bEvents).Bucket([]byte("main")).ForEach(func(_, v []byte) error {
			if strings.Contains(string(v), `"old"`) {
				t.Error("kept too long")
			}
			return nil
		})
		return nil
	})
}

func TestHidden(t *testing.T) {
	x := startNode(t, t.TempDir(), "", testKey)
	defer x.cancel()
	y := startNode(t, t.TempDir(), "", testKey, x.addr)
	defer y.cancel()
	eventually(t, "link", func() bool { l, _, _ := x.mesh.Area(); return len(l) == 1 })
	h, a, b := newPhone(t, "Hidden"), newPhone(t, "A"), newPhone(t, "B")
	a.login(x, nil)
	h.login(x, hide)
	b.login(y, nil)
	eventually(t, "B on X", func() bool { _, on, _ := x.mesh.Area(); return on[b.id()] && knows(x, b)() })
	// An open sign of life after H: whatever would show H has had its chance by then.
	quiet := func(p *phone) {
		t.Helper()
		_, raw := p.make(envRoom, nil, `{"k":"text"}`)
		p.send(raw)
		p.wait("own message", func(m map[string]any) bool {
			if m["t"] != "env" && m["t"] != "live" && strings.Contains(js(m), h.id()) || strings.Contains(js(m), h.card.SignKey) {
				t.Fatal("shows the hidden person: ", js(m))
			}
			return m["t"] == "room"
		})
	}
	quiet(a)
	quiet(b)
	if len(x.st.Members(0)) != 2 || len(x.st.AllMembers(0)) != 3 || knows(y, h)() {
		t.Fatal("members")
	}
	a.live(h, liveSignal, []byte{0, 1})
	a.wait("as if away", func(m map[string]any) bool { return m["code"] == "not_online" })
	h.wait("the missed call", func(m map[string]any) bool { return m["t"] == "live" })
	// B cannot write to H before H has written to B.
	_, raw := b.make(envPrivate, h, "who?")
	b.send(raw)
	b.wait("unknown", func(m map[string]any) bool { return m["code"] == "unknown_recipient" })
	_, raw = h.make(envPrivate, b, "hello")
	h.send(raw)
	b.text("hello")
	_, raw = b.make(envPrivate, h, "answer")
	b.send(raw)
	h.text("answer")
	// A call from H works in both directions, over two servers.
	b.live(h, liveSignal, []byte{0, 1})
	b.wait("away", func(m map[string]any) bool { return m["code"] == "not_online" })
	h.live(b, liveSignal, []byte{0, 1})
	b.wait("the call", func(m map[string]any) bool { return m["t"] == "live" })
	b.live(h, liveAudio, []byte{1, 7})
	h.wait("the answer", func(m map[string]any) bool { return m["t"] == "live" && m["p"] == float64(liveAudio) })
	// Out of hiding, and back.
	h.tell(map[string]any{"t": "hide", "on": false})
	a.wait("the card", func(m map[string]any) bool { return m["t"] == "members" && strings.Contains(js(m), h.card.SignKey) })
	eventually(t, "Y learns H", knows(y, h))
	eventually(t, "Y sees H", func() bool { _, on, _ := y.mesh.Area(); return on[h.id()] })
	h.tell(map[string]any{"t": "hide", "on": true})
	a.wait("gone", func(m map[string]any) bool { return m["t"] == "presence" && m["id"] == h.id() && m["on"] == false })
	eventually(t, "Y sees H leave", func() bool { _, on, _ := y.mesh.Area(); return !on[h.id()] })
}

func js(v any) string { raw, _ := json.Marshal(v); return string(raw) }

func TestRecordLimits(t *testing.T) {
	n := startNode(t, t.TempDir(), "", testKey)
	defer n.cancel()
	day := 24 * time.Hour.Milliseconds()
	for d := int64(0); d <= 40; d++ { // someone who connects every day
		at := now() - 40*day + d*(day-60000)
		if err := n.st.addLines([]Line{{Kind: "device", ID: "x", At: at, Last: at, Exp: at + recordDays*day, N: 1}}); err != nil {
			t.Fatal(err)
		}
	}
	for _, l := range n.st.Lines(bDevices, 100) {
		if l.At < now()-(recordDays+1)*day {
			t.Fatal("the first connection is still there: ", l)
		}
	}
	for range linesPerDay + 100 {
		n.hub.record.Add(Line{Kind: "call", ToID: "v", by: "a"})
	}
	n.hub.record.Add(Line{Kind: "call", ToID: "real", by: "b"})
	n.hub.record.Flush()
	got := n.st.Lines(bCalls, 1000)
	if len(got) != linesPerDay+1 || strings.Contains(js(got), `"by"`) {
		t.Fatal(len(got))
	}
}

func TestHiddenAgain(t *testing.T) {
	n := startNode(t, t.TempDir(), "", testKey)
	defer n.cancel()
	a, h := newPhone(t, "A"), newPhone(t, "H")
	a.login(n, nil)
	h.login(n, nil)
	a.wait("on", func(m map[string]any) bool { return m["t"] == "presence" && m["id"] == h.id() && m["on"] == true })
	again := *h // the earlier connection still hangs
	again.login(n, hide)
	a.wait("off", func(m map[string]any) bool { return m["t"] == "presence" && m["id"] == h.id() && m["on"] == false })
	again.tell(map[string]any{"t": "live", "to": strings.Repeat("x", 1000), "p": 1, "data": []byte{1}})
	again.wait("refused", func(m map[string]any) bool { return m["code"] == "bad_request" })
	for i := range 3 * maxWays {
		n.hub.openWay(h.id(), fmt.Sprint(i), "s")
	}
	if len(n.hub.ways[h.id()]) != maxWays || n.hub.wayBack(h.id(), fmt.Sprint(3*maxWays-1)) != "s" {
		t.Fatal("ways")
	}
}
