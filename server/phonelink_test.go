package main

import (
	"context"
	"crypto/ed25519"
	"encoding/base64"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"net"
	"os"
	"os/exec"
	"slices"
	"sync/atomic"
	"testing"
	"time"
)

// tcpRadio stands in for Bluetooth: each phone is a TCP address, and each chunk has a 2-byte length.
// A write waits for one byte back, as a Bluetooth write waits for its answer.
type tcpRadio struct {
	phones func() []string
	chunk  int
	dials  atomic.Int32
}

type tcpWire struct {
	c     net.Conn
	chunk int
	ack   chan struct{}
	dead  atomic.Bool
}

func (r *tcpRadio) Scan(ctx context.Context, found func(sighting)) error {
	for ctx.Err() == nil {
		for _, p := range r.phones() {
			found(sighting{Key: p, Addr: p, RSSI: -50})
		}
		time.Sleep(100 * time.Millisecond)
	}
	return ctx.Err()
}

func (r *tcpRadio) Connect(addr string, recv func([]byte)) (wire, error) {
	r.dials.Add(1)
	c, err := net.Dial("tcp", addr)
	if err != nil {
		return nil, err
	}
	w := &tcpWire{c: c, chunk: r.chunk, ack: make(chan struct{}, 1)}
	go func() {
		defer w.dead.Store(true)
		for {
			var n [2]byte
			if _, err := io.ReadFull(c, n[:]); err != nil {
				return
			}
			if n == [2]byte{} {
				w.ack <- struct{}{}
				continue
			}
			b := make([]byte, binary.BigEndian.Uint16(n[:]))
			if _, err := io.ReadFull(c, b); err != nil {
				return
			}
			recv(b)
			c.Write([]byte{0, 0}) // the answer that the phone waits for
		}
	}()
	return w, nil
}

func (w *tcpWire) Chunk() int  { return w.chunk }
func (w *tcpWire) Alive() bool { return !w.dead.Load() }
func (w *tcpWire) Close()      { w.c.Close() }
func (w *tcpWire) Write(p []byte) error {
	if len(p) > w.chunk {
		return errors.New("chunk larger than the link allows")
	}
	if _, err := w.c.Write(append(binary.BigEndian.AppendUint16(nil, uint16(len(p))), p...)); err != nil {
		return err
	}
	select {
	case <-w.ack:
		return nil
	case <-time.After(5 * time.Second):
		return errors.New("no answer")
	}
}

// runBridge joins the server and the Bluetooth process code through pipes, as the real program does.
func runBridge(t *testing.T, b *Bridge, r radio) {
	r1, w1 := io.Pipe()
	r2, w2 := io.Pipe()
	done := make(chan struct{}, 2)
	go func() { serveRadio(r1, w2, r, false); w2.Close(); done <- struct{}{} }()
	go func() { b.attach(context.Background(), r2, w1); done <- struct{}{} }()
	t.Cleanup(func() { w1.Close(); r2.Close(); <-done; <-done })
}

func TestFrameChunks(t *testing.T) {
	for _, size := range []int{20, 182, 512} {
		for _, n := range []int{1, 9, 10, 1000, 100_000} {
			f := randomBytes(n)
			var j joiner
			parts := splitFrame(f, size)
			for i, c := range parts {
				if len(c) > size {
					t.Fatal("chunk too large")
				}
				got := j.add(c)
				if (i == len(parts)-1) != (got != nil) || got != nil && !slices.Equal(got, f) {
					t.Fatalf("size %d, frame %d, chunk %d", size, n, i)
				}
			}
		}
	}
	parts := splitFrame(randomBytes(500), 100)
	var j joiner
	for i, c := range parts {
		if i != 2 && j.add(c) != nil {
			t.Fatal("a frame with a gap was accepted")
		}
	}
}

func TestPhoneLinkRefusesBadInput(t *testing.T) {
	st, err := openStore(t.TempDir(), 24*time.Hour)
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	h := newHub(st)
	h.mesh = newMesh(st, h, "")
	b, err := newBridge(h)
	if err != nil {
		t.Fatal(err)
	}
	h.bridge = b
	if b.card().check() == nil {
		t.Fatal("the server's own card is not valid")
	}
	try := func(frames ...func(nonce []byte) []byte) error {
		in, out := make(chan []byte, 10), make(chan []byte, 100)
		res := make(chan error, 1)
		go func() {
			res <- b.Talk(context.Background(), in, func(f []byte) error { out <- f; return nil }, func(*phoneTalk) {})
		}()
		nonce := (<-out)[1:]
		for _, f := range frames {
			in <- f(nonce)
		}
		close(in)
		return <-res
	}
	_, key, _ := ed25519.GenerateKey(nil)
	card := Card{SignKey: base64.StdEncoding.EncodeToString(key.Public().(ed25519.PublicKey)), BoxKey: b.box, Name: "Zoë", TS: now()}
	card.Sig = base64.StdEncoding.EncodeToString(ed25519.Sign(key, cardPayload(card)))
	auth := func(over []byte) []byte {
		return jsonFrame(linkAuth, obj{"card": card, "sig": base64.StdEncoding.EncodeToString(ed25519.Sign(key, linkChallenge(over)))})
	}
	id := hex.EncodeToString(key.Public().(ed25519.PublicKey))
	hello := func([]byte) []byte { return append([]byte{linkHello}, randomBytes(32)...) }
	if err := try(hello, func([]byte) []byte { return auth(randomBytes(32)) }); err != errLinkRefused {
		t.Fatal("a signature over another challenge: ", err)
	}
	if err := try(hello, hello); err != errLinkRefused {
		t.Fatal("two hellos: ", err)
	}
	if _, ok := st.Member(id); ok {
		t.Fatal("a refused phone became a member")
	}
	st.UpdateSettings(func(s *Settings) { s.Join = "code" })
	if err := try(hello, auth); err != errLinkRefused {
		t.Fatal("an unknown phone passed a closed door: ", err)
	}
	st.Login(id, card) // known through a neighbour, but never let in here
	if err := try(hello, auth); err != errLinkRefused {
		t.Fatal("a neighbour's member passed a closed door: ", err)
	}
	st.UpdateSettings(func(s *Settings) { s.Join = "open" })
	junk := func([]byte) []byte { return append([]byte{randomBytes(1)[0]%6 + 3}, randomBytes(150)...) }
	if err := try(hello, auth, junk, junk, junk, junk, junk, junk); err == errLinkRefused {
		t.Fatal("a good phone was refused")
	}
	if _, ok := st.Member(id); !ok {
		t.Fatal("the phone did not become a member")
	}
	st.SetBlocked(id, true)
	if err := try(hello, auth); err != errLinkRefused {
		t.Fatal("a blocked phone passed: ", err)
	}
}

// TestKotlinPhone runs the Android app's own link code against this server. See dev/kotlin-link.
func TestKotlinPhone(t *testing.T) {
	jar := os.Getenv("LDC_KOTLIN_PHONE")
	if jar == "" {
		t.Skip("LDC_KOTLIN_PHONE is not set")
	}
	st, err := openStore(t.TempDir(), 24*time.Hour)
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	h := newHub(st)
	h.mesh = newMesh(st, h, "")
	b, err := newBridge(h)
	if err != nil {
		t.Fatal(err)
	}
	h.bridge = b
	cmd := exec.Command("java", "-cp", jar, "chat.lockdown.core.PhoneSimKt")
	cmd.Stderr = os.Stderr
	out, _ := cmd.StdoutPipe()
	if err := cmd.Start(); err != nil {
		t.Fatal(err)
	}
	defer cmd.Process.Kill()
	dec := json.NewDecoder(out)
	var first struct{ Phones []string }
	if err := dec.Decode(&first); err != nil {
		t.Fatal(err)
	}
	runBridge(t, b, &tcpRadio{phones: func() []string { return first.Phones }, chunk: 182})
	var res struct {
		OK   bool
		Note string
	}
	for dec.Decode(&res) == nil {
		t.Log(res.Note)
		if !res.OK {
			t.Fatal(res.Note)
		}
		if res.Note == "done" {
			if n, _ := st.Stats(); n != 0 {
				t.Fatalf("%d messages still wait although all were received", n)
			}
			return
		}
	}
	t.Fatal("the phones stopped early")
}
