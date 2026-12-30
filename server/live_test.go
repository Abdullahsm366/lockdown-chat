package main

import (
	"encoding/base64"
	"encoding/binary"
	"fmt"
	"io"
	"net"
	"testing"
	"time"
)

func line(t *testing.T, n int) []*tnode {
	var ns []*tnode
	for i := range n {
		var peers []string
		if i > 0 {
			peers = []string{ns[i-1].addr}
		}
		ns = append(ns, startNode(t, t.TempDir(), "", testKey, peers...))
	}
	return ns
}

func (p *phone) live(to *phone, prio int, data []byte) {
	p.tell(map[string]any{"t": "live", "to": to.id(), "p": prio, "data": b64(data)})
}

func listed(m map[string]any, key, id string) bool {
	l, _ := m[key].([]any)
	for _, x := range l {
		if x == id {
			return true
		}
	}
	return false
}

func TestLiveAcrossServers(t *testing.T) {
	ns := line(t, 6)
	defer func() {
		for _, n := range ns {
			n.cancel()
		}
	}()
	a, b := newPhone(t, "A"), newPhone(t, "B")
	a.login(ns[0], nil)
	b.login(ns[5], nil)
	a.wait("B appears", func(m map[string]any) bool { return m["t"] == "area" && listed(m, "on", b.id()) })
	b.wait("A appears", func(m map[string]any) bool { return m["t"] == "area" && listed(m, "on", a.id()) })
	eventually(t, "6 servers counted", func() bool { s, _, known := ns[0].mesh.Area(); return len(s) == 5 && known >= 2 })
	if s, _, _ := ns[0].mesh.Area(); s[4]["hops"] != 5 || s[4]["fp"] != ns[5].certFP || !fpSigned(ns[5].st.id, ns[5].certFP, s[4]["fpSig"].(string)) {
		t.Fatal("hops", s)
	}
	a.live(b, liveSignal, []byte("ring"))
	m := b.wait("live", is("live", ""))
	if m["from"] != a.id() || m["data"] != b64([]byte("ring")) {
		t.Fatal(m)
	}
	b.live(a, liveAudio, []byte("voice"))
	a.wait("live back", is("live", ""))
	eventually(t, "links are measured", func() bool {
		a.tell(map[string]any{"t": "path", "to": b.id()})
		l := a.wait("path", is("path", ""))["links"].([]any)
		if len(l) != 7 { // phone, five server links, phone
			t.Fatal("path length", l)
		}
		for _, x := range l {
			if x.(map[string]any)["ms"].(float64) < 0 {
				time.Sleep(200 * time.Millisecond)
				return false
			}
		}
		return true
	})
	a.live(newPhone(t, "X"), liveSignal, []byte("x"))
	a.wait("not_online", func(m map[string]any) bool { return m["code"] == "not_online" })
	if w, _ := ns[5].st.Stats(); w != 0 || len(ns[5].st.Vector()) != 2 {
		t.Fatal("live traffic was stored")
	}
	b.ws.CloseNow()
	a.wait("B leaves", func(m map[string]any) bool { return m["t"] == "area" && listed(m, "off", b.id()) })
}

// slowLink forwards one TCP link at a limited speed, like a weak Wi-Fi hop.
func slowLink(t *testing.T, target string, bytesPerSec int) string {
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { l.Close() })
	pipe := func(dst, src net.Conn) {
		defer dst.Close()
		buf := make([]byte, 4096)
		for {
			n, err := src.Read(buf)
			if n > 0 {
				time.Sleep(time.Duration(n) * time.Second / time.Duration(bytesPerSec))
				if _, err := dst.Write(buf[:n]); err != nil {
					return
				}
			}
			if err == io.EOF || err != nil {
				return
			}
		}
	}
	go func() {
		for {
			c, err := l.Accept()
			if err != nil {
				return
			}
			d, err := net.Dial("tcp", target)
			if err != nil {
				c.Close()
				continue
			}
			for _, x := range []net.Conn{c, d} {
				x.(*net.TCPConn).SetReadBuffer(16 << 10)
				x.(*net.TCPConn).SetWriteBuffer(16 << 10)
			}
			go pipe(c, d)
			go pipe(d, c)
		}
	}()
	return l.Addr().String()
}

// TestCrowdedLink: video needs about 2 Mbit/s but the link between the servers carries 1.
// Chat and voice must still pass, and video must lose frames.
func TestCrowdedLink(t *testing.T) {
	n1 := startNode(t, t.TempDir(), "", testKey)
	defer n1.cancel()
	n2 := startNode(t, t.TempDir(), "", testKey, slowLink(t, n1.addr, 125000))
	defer n2.cancel()
	a, b := newPhone(t, "A"), newPhone(t, "B")
	a.login(n1, nil)
	b.login(n2, nil)
	a.wait("B appears", func(m map[string]any) bool { return m["t"] == "area" && listed(m, "on", b.id()) })
	eventually(t, "card", knows(n1, b))

	const secs = 8
	stamp := func(size int) []byte {
		d := make([]byte, size)
		binary.BigEndian.PutUint64(d, uint64(time.Now().UnixMicro()))
		return d
	}
	go func() {
		start := time.Now()
		for i := 0; time.Since(start) < secs*time.Second; i++ {
			a.live(b, liveVideo, stamp(8000)) // 25 per second
			if i%25 == 12 {
				_, raw := a.make(envPrivate, b, "chat")
				a.send(raw)
			}
			a.live(b, liveAudio, stamp(240))
			time.Sleep(40 * time.Millisecond)
		}
	}()
	var audio, video, chat int
	var audioLate, chatLate time.Duration
	end := time.After((secs + 3) * time.Second)
	for done := false; !done; {
		select {
		case m := <-b.got:
			switch m["t"] {
			case "live":
				d, _ := base64.StdEncoding.DecodeString(m["data"].(string))
				late := time.Since(time.UnixMicro(int64(binary.BigEndian.Uint64(d))))
				if m["p"] == float64(liveAudio) {
					audio++
					audioLate = max(audioLate, late)
				} else {
					video++
				}
			case "env":
				raw, _ := base64.StdEncoding.DecodeString(m["env"].(string))
				if e, err := parseEnvelope(raw); err == nil {
					chat++
					chatLate = max(chatLate, time.Since(time.UnixMilli(int64(e.Created))))
				}
			}
		case <-end:
			done = true
		}
	}
	sent := secs * 1000 / 40
	report := fmt.Sprintf("of about %d frames each: audio %d (worst delay %v), video %d; chat %d (worst delay %v)", sent, audio, audioLate.Round(time.Millisecond), video, chat, chatLate.Round(time.Millisecond))
	t.Log(report)
	if audio < sent*85/100 || video > sent*80/100 || chat < secs-1 || chatLate > 3*time.Second {
		t.Fatal(report)
	}
}
