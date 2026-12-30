package main

import (
	"bytes"
	"context"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"net"
	"strings"
	"sync"
	"testing"
	"time"
)

func signalApp(t *testing.T) *App {
	st, err := openStore(t.TempDir(), time.Hour)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.db.Close() })
	hub := newHub(st)
	a := &App{st: st, hub: hub, mesh: newMesh(st, hub, strings.Repeat("ab", 32)), httpPort: 7480, tlsPort: 7443, certFP: strings.Repeat("ab", 32), announce: true}
	a.mdns = &Discovery{app: a}
	c, err := net.ListenUDP("udp4", nil)
	if err != nil {
		t.Fatal(err)
	}
	a.beacon = &Beacon{app: a, port: c.LocalAddr().(*net.UDPAddr).Port}
	c.Close()
	return a
}

func question(n int) []byte {
	return append([]byte(beaconAsk+"0123456789abcdef"), make([]byte, n-len(beaconAsk)-16)...)
}

func TestBeaconAnswers(t *testing.T) {
	a := signalApp(t)
	name := strings.Repeat("é", 40) // the longest name, two bytes a letter
	a.st.UpdateSettings(func(s *Settings) { s.Name = name })
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan bool)
	go func() { a.beacon.Run(ctx); close(done) }()
	c, _ := net.DialUDP("udp4", nil, &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: a.beacon.port})
	defer c.Close()
	ask := func(p []byte) *beacon {
		time.Sleep(100 * time.Millisecond)
		c.Write(p)
		buf := make([]byte, 2048)
		c.SetReadDeadline(time.Now().Add(400 * time.Millisecond))
		n, err := c.Read(buf)
		if err != nil {
			return nil
		}
		if n > len(p) {
			t.Error("the answer is longer than the question")
		}
		m := new(beacon)
		if json.Unmarshal(buf[:n], m) != nil {
			t.Fatal(string(buf[:n]))
		}
		return m
	}
	m := ask(question(beaconAskMin))
	if m == nil || !m.valid() || m.Name != name || m.N != hex.EncodeToString([]byte("0123456789abcdef")) || m.ID != a.st.id || m.TLS != 7443 {
		t.Fatal("bad answer: ", m)
	}
	for _, change := range []func(*beacon){func(b *beacon) { b.Name = "x" }, func(b *beacon) { b.IPs = []string{"10.0.0.9"} }, func(b *beacon) { b.FP = strings.Repeat("cd", 32) }, func(b *beacon) { b.N = "" }, func(b *beacon) { b.TLS++ }} {
		x := *m
		if change(&x); x.valid() {
			t.Error("a changed signal was accepted")
		}
	}
	if ask(question(200)) != nil {
		t.Error("a short question was answered")
	}
	if ask(bytes.Repeat([]byte("x"), 900)) != nil {
		t.Error("noise was answered")
	}
	a.st.UpdateSettings(func(s *Settings) { s.HideName = true })
	if m = ask(question(beaconAskMin)); m == nil || m.Name != "" || !m.valid() {
		t.Error("the hidden name went out: ", m)
	}
	a.st.UpdateSettings(func(s *Settings) { s.Quiet = true })
	if ask(question(beaconAskMin)) != nil {
		t.Error("a quiet server answered")
	}
	if len(a.castFrames()) != 0 || a.signalView()["on"] != false {
		t.Error("a quiet server advertises")
	}
	a.st.UpdateSettings(func(s *Settings) { s.Quiet = false })
	got := 0
	for range 30 {
		c.Write(question(beaconAskMin))
	}
	buf := make([]byte, 2048)
	for c.SetReadDeadline(time.Now().Add(500 * time.Millisecond)); ; got++ {
		if _, err := c.Read(buf); err != nil {
			break
		}
	}
	if got == 0 || got > 12 {
		t.Error("answers to a burst of 30: ", got)
	}
	cancel()
	<-done
}

func TestBeaconTXT(t *testing.T) {
	a := signalApp(t)
	a.st.UpdateSettings(func(s *Settings) { s.Name = "Home = 1" })
	f := map[string]string{}
	for _, x := range a.mdns.txt() {
		if len(x) > 255 {
			t.Error("too long for one record: ", x)
		}
		k, v, _ := strings.Cut(x, "=")
		f[k] = v
	}
	m := &beacon{ID: f["id"], FP: f["fp"], Name: f["name"], IPs: strings.Split(f["ip"], ","), TLS: 7443, HTTP: 7480, Join: f["join"], Host: f["host"], Sig: f["sig"]}
	if !m.valid() || m.Name != "Home = 1" {
		t.Error("the records do not add up to a signed signal: ", f)
	}
}

func TestBleFrames(t *testing.T) {
	m := &beacon{ID: "0123456789abcdef", Name: "Café Zoë at the far end of the long street, second house", IPs: []string{"192.168.8.125", "192.168.137.1", "10.0.0.1"}, TLS: 7443, Join: "code"}
	got := bleFrames(m)
	if len(got) != 5 || hex.EncodeToString(got[0]) != "4c444101234567c0a8087d1d1301" {
		t.Fatalf("%d %x", len(got), got)
	}
	name := ""
	for i, f := range got {
		if len(f) > 22 {
			t.Error("too long for one advertisement: ", len(f))
		}
		if f[2] == 'N' {
			if f[7] != byte((i-2)<<4|3) {
				t.Errorf("part %x", f[7])
			}
			name += string(f[8:])
		}
	}
	if !strings.HasPrefix(m.Name, name) || len(name) < 40 || !strings.HasPrefix(name, "Café Zoë") {
		t.Error(name)
	}
	if n := bleFrames(&beacon{ID: "01234567", TLS: 1}); len(n) != 0 {
		t.Error(n)
	}
	if s := hotspotName(Settings{Name: strings.Repeat("é", 40)}); len(s) > 32 || !strings.HasPrefix(s, "Lockdown é") {
		t.Error(s)
	}
}

type fakeCast struct {
	noRadio
	mu   sync.Mutex
	sent [][]byte
	fail bool
}
type noRadio struct{}

func (noRadio) Scan(ctx context.Context, _ func(sighting)) error { <-ctx.Done(); return nil }
func (noRadio) Connect(string, func([]byte)) (wire, error)       { return nil, errors.New("none") }

type fakeCaster struct {
	r      *fakeCast
	frames [][]byte
	at     int
}

func (r *fakeCast) Cast(f [][]byte) (caster, error) {
	if r.fail {
		return nil, errors.New("this radio cannot advertise")
	}
	return &fakeCaster{r: r, frames: f}, nil
}
func (c *fakeCaster) Next() error {
	c.r.mu.Lock()
	defer c.r.mu.Unlock()
	c.r.sent = append(c.r.sent, c.frames[c.at%len(c.frames)])
	c.at++
	return nil
}
func (c *fakeCaster) Stop() {}

func TestCastLoop(t *testing.T) {
	r, in, done := &fakeCast{}, make(chan []byte), make(chan bool)
	go func() { castLoop(r, in, 10*time.Millisecond); close(done) }()
	in <- []byte(`["` + base64.StdEncoding.EncodeToString([]byte("one")) + `","` + base64.StdEncoding.EncodeToString([]byte("two")) + `"]`)
	time.Sleep(100 * time.Millisecond)
	in <- []byte(`[]`)
	time.Sleep(20 * time.Millisecond)
	r.mu.Lock()
	n := len(r.sent)
	if n < 4 || string(r.sent[0]) != "one" || string(r.sent[1]) != "two" || string(r.sent[2]) != "one" {
		t.Errorf("%q", r.sent)
	}
	r.mu.Unlock()
	time.Sleep(50 * time.Millisecond)
	r.mu.Lock()
	if len(r.sent) != n {
		t.Error("it goes on after it was told to stop")
	}
	r.mu.Unlock()
	close(in)
	<-done
	go castLoop(noRadio{}, make(chan []byte), time.Millisecond) // a radio that cannot advertise is no fault
	castDead := make(chan []byte)
	go castLoop(&fakeCast{fail: true}, castDead, time.Millisecond)
	castDead <- []byte(`["AA=="]`)
	time.Sleep(20 * time.Millisecond)
	close(castDead)
}

func TestVirtualCards(t *testing.T) {
	for _, c := range []struct {
		name, kind    string
		routed, wants bool
	}{
		{"Ethernet 2", kindVirtual, false, true}, // VirtualBox on Windows: only the description tells
		{"Ethernet", "wired", true, false},
		{"Wi-Fi", "wifi", false, false},
		{"vboxnet0", "", false, true},
		{"vEthernet (WSL)", kindVirtual, false, true},
		{"vEthernet (LAN)", kindVirtual, true, false}, // Hyper-V sharing the real card
		{"Tunnel", kindVirtual, true, true},
	} {
		if virtualCard(c.name, c.kind, c.routed) != c.wants {
			t.Error(c)
		}
	}
}
