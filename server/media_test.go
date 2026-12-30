package main

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"strings"
	"testing"
	"time"
)

func ticket(p *phone, size int) string {
	p.tell(map[string]any{"t": "blob.new", "req": "1", "size": size})
	return p.wait("ticket", is("blob.ticket", ""))["id"].(string)
}

func putFrom(t testing.TB, n *tnode, id, query string, data []byte) int {
	r, _ := http.NewRequest("PUT", "http://"+n.http+"/v1/blob/"+id+query, bytes.NewReader(data))
	res, err := http.DefaultClient.Do(r)
	if err != nil {
		t.Fatal(err)
	}
	res.Body.Close()
	return res.StatusCode
}

func have(t testing.TB, n *tnode, id string) (int, bool) {
	res, err := http.Get("http://" + n.http + "/v1/blob/" + id + "/have")
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	var x struct {
		Have int
		Done bool
	}
	if err := json.NewDecoder(res.Body).Decode(&x); err != nil {
		t.Fatal(err)
	}
	return x.Have, x.Done
}

// TestUploadResumes breaks an upload without closing its connection, as a phone that walks out of range does.
func TestUploadResumes(t *testing.T) {
	n := startNode(t, t.TempDir(), "", testKey)
	defer n.cancel()
	p := newPhone(t, "A")
	p.login(n, nil)
	data := bytes.Repeat([]byte("0123456789abcdef"), 1<<16) // 1 MiB
	id := ticket(p, len(data))

	c, err := net.Dial("tcp", n.http)
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	const half = 600000
	fmt.Fprintf(c, "PUT /v1/blob/%s HTTP/1.1\r\nHost: %s\r\nContent-Length: %d\r\n\r\n", id, n.http, len(data))
	c.Write(data[:half])
	eventually(t, "the first part", func() bool { h, _ := have(t, n, id); return h == half })
	if code, _ := download(n, id); code != 404 {
		t.Fatal("an unfinished file was served")
	}
	if code := putFrom(t, n, id, "?from=700000", data[700000:]); code != 416 {
		t.Fatal("a gap was accepted", code)
	}
	start := time.Now()
	if code := putFrom(t, n, id, fmt.Sprint("?from=", half), data[half:]); code != 204 {
		t.Fatal("resume", code)
	}
	if d := time.Since(start); d > 3*time.Second {
		t.Fatal("the new request waited for the dead one", d)
	}
	if code, got := download(n, id); code != 200 || !bytes.Equal(got, data) {
		t.Fatal("the file differs", code, len(got))
	}
	if h, done := have(t, n, id); h != len(data) || !done {
		t.Fatal(h, done)
	}
	r, _ := http.NewRequest("GET", "http://"+n.http+"/v1/blob/"+id, nil)
	r.Header.Set("Range", "bytes=1000000-")
	res, err := http.DefaultClient.Do(r)
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	if b, _ := io.ReadAll(res.Body); res.StatusCode != 206 || !bytes.Equal(b, data[1000000:]) {
		t.Fatal("download does not resume", res.StatusCode, len(b))
	}

	// A short upload keeps its bytes, and one without ?from starts over.
	id = ticket(p, 100)
	if code := putFrom(t, n, id, "", data[:40]); code != 400 {
		t.Fatal(code)
	}
	if h, _ := have(t, n, id); h != 40 {
		t.Fatal(h)
	}
	if code := putFrom(t, n, id, "", data[:200]); code != 400 && code != 413 {
		t.Fatal("too long", code)
	}
	if h, _ := have(t, n, id); h != 0 {
		t.Fatal("kept a wrong upload", h)
	}
	if code := putFrom(t, n, id, "", data[:60]); code != 400 {
		t.Fatal(code)
	}
	n.st.Sweep(time.Now().Add(blobTicketTT + time.Minute))
	if _, err := os.Stat(n.st.blobPath(id) + partExt); err == nil {
		t.Fatal("an abandoned part was left on disk")
	}
}

// TestSizeLimit: large messages use up the sender's share, and repeats and other people do not.
func TestSizeLimit(t *testing.T) {
	n := startNode(t, t.TempDir(), "", testKey)
	defer n.cancel()
	a, b, c := newPhone(t, "A"), newPhone(t, "B"), newPhone(t, "C")
	for _, p := range []*phone{b, a, c} {
		p.login(n, nil)
	}
	voice := strings.Repeat("x", 85000)
	answer := func(p *phone, id string, raw []byte) string {
		p.send(raw)
		m := p.wait("answer", func(m map[string]any) bool { return (m["t"] == "stored" || m["t"] == "error") && m["id"] == id })
		if m["t"] == "error" {
			return m["code"].(string)
		}
		return "stored"
	}
	firstID, first := a.make(envPrivate, b, voice)
	sent := 0
	for ; sent < 100; sent++ {
		id, raw := firstID, first
		if sent > 0 {
			id, raw = a.make(envPrivate, b, voice)
		}
		if r := answer(a, id, raw); r == "slow_down" {
			break
		} else if r != "stored" {
			t.Fatal(r)
		}
	}
	if sent < 45 || sent > 52 {
		t.Fatal("full voice messages before the limit:", sent)
	}
	if r := answer(a, firstID, first); r != "stored" {
		t.Fatal("a repeat was refused:", r)
	}
	if id, raw := c.make(envPrivate, b, voice); answer(c, id, raw) != "stored" {
		t.Fatal("another person was refused")
	}
	n.st.maxLog = 1
	if id, raw := c.make(envPrivate, b, voice); answer(c, id, raw) != "storage_full" {
		t.Fatal("a large message was accepted on a full server")
	}
	if id, raw := c.make(envPrivate, b, "text"); answer(c, id, raw) != "stored" {
		t.Fatal("a full server refused text")
	}
	n.st.maxLog = 4 << 30
	// A carrier brings it: the limit follows the sender, not the connection.
	if id, raw := a.make(envPrivate, b, voice); answer(c, id, raw) != "slow_down" {
		t.Fatal("the limit was avoided through another phone")
	}
}

// TestFiftyVoice measures what full voice messages cost a neighbourhood of 50 servers.
func TestFiftyVoice(t *testing.T) {
	if testing.Short() {
		t.Skip()
	}
	const N, P, M = 50, 100, 200
	ns := make([]*tnode, N)
	for i := range ns {
		ns[i] = startNode(t, t.TempDir(), "", testKey)
		defer ns[i].cancel()
	}
	for _, n := range ns {
		for _, o := range ns {
			n.mesh.Found(o.st.id, []string{o.addr})
		}
	}
	ps := make([]*phone, P)
	for i := range ps {
		ps[i] = newPhone(t, fmt.Sprint("P", i))
		if r := ps[i].login(ns[i%N], nil); r["t"] != "ready" {
			t.Fatal(r)
		}
	}
	for _, n := range ns {
		eventually(t, "every server knows everyone", func() bool { return len(n.st.Members(0)) == P })
	}
	size := func() (sum int64) {
		for _, n := range ns {
			fi, err := os.Stat(n.st.db.Path())
			if err != nil {
				t.Fatal(err)
			}
			sum += fi.Size()
		}
		return sum / N
	}
	before, voice := size(), strings.Repeat("x", 84000)
	var worst, sum time.Duration
	envs := make([]*Envelope, M)
	for i := 0; i < M; i++ {
		x, y := ps[i%P], ps[(i*7+1)%P]
		text := fmt.Sprint(i, voice)
		_, raw := x.make(envPrivate, y, text)
		envs[i], _ = parseEnvelope(raw)
		s := time.Now()
		x.send(raw)
		y.text(text)
		d := time.Since(s)
		sum, worst = sum+d, max(worst, d)
	}
	for _, n := range ns {
		eventually(t, "a copy on every server", func() bool {
			for _, e := range envs {
				if !n.st.Known(e) {
					return false
				}
			}
			return true
		})
	}
	t.Logf("%d voice messages: average %v, worst %v, %d KB each on every server's disk", M, (sum / M).Round(time.Millisecond), worst.Round(time.Millisecond), (size()-before)/M/1024)
}
