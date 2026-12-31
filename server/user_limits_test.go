package main

import (
	"context"
	"crypto/ed25519"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"net/http/httptest"
	"slices"
	"testing"
	"time"
)

func strangerSays(t testing.TB, k ed25519.PrivateKey, body string) []byte {
	t.Helper()
	raw, err := seal(Envelope{Type: envRoom, ID: hex16(), Created: uint64(now()), TTL: userTTL}, k, nil, []byte(body))
	if err != nil {
		t.Fatal(err)
	}
	return raw
}

func newStranger() ed25519.PrivateKey { return ed25519.NewKeyFromSeed(randomBytes(32)) }

// Whatever strangers send, it pushes out only what strangers sent.
func TestUserStrangersPushOutStrangers(t *testing.T) {
	a, b, c := startUser(t, t.TempDir(), "Anna"), startUser(t, t.TempDir(), "Ben"), startUser(t, t.TempDir(), "Cara")
	a.do(func() error { a.learn(&b.card, ""); return nil })
	a.says(b.id, "private words")
	b.do(func() error { b.learn(&c.card, ""); return nil })
	b.says(c.id, "for Cara")
	var mail []byte
	for _, x := range b.cargo {
		mail = x.Raw
	}
	k := newStranger()
	a.do(func() error {
		return a.batch(func() {
			for i := range roomNew + 1000 {
				a.receive(strangerSays(t, k, `{"k":"text","text":"x"}`), 7, "lan", nil)
				if i < 1000 {
					a.receive(strangerSays(t, newStranger(), fmt.Sprintf(`{"k":"text","text":"x","req":{"r":"%s","v":1,"c":"general","s":"open"}}`, randomHex(8))), 7, "lan", nil)
				}
			}
			a.receive(mail, 7, "lan", nil)
		})
	})
	a.sweep()
	n := 0
	for _, m := range a.msgs {
		if m.Chat == "room" {
			n++
		}
	}
	if n > roomNew || n < roomNew/2 {
		t.Error("public messages kept: ", n)
	}
	if !slices.ContainsFunc(a.msgs, func(m *message) bool { return m.Text == "private words" }) {
		t.Error("a private message is gone")
	}
	env, _ := parseEnvelope(mail)
	if a.cargo[envTag(env)] == nil {
		t.Error("the mail of two others is not carried")
	}
	for range proofsNew + 200 {
		a.proofRoom(hex.EncodeToString(randomBytes(32)))
		key := fmt.Sprintf("%s|%s|%s", a.id, randomHex(32), randomHex(16))
		a.proofs[key] = proof{"x", now()}
	}
	if len(a.proofs) > proofsNew+1 {
		t.Error("proofs kept: ", len(a.proofs))
	}
}

// Announcements cannot make this computer call the internet or itself, or too many at a time.
func TestUserCallsOnlyNearAddresses(t *testing.T) {
	a := startUser(t, t.TempDir(), "Anna")
	n := &lan{u: a.User, live: map[[8]byte]*stream{}, busy: map[string]time.Time{}}
	for i := range n.token {
		n.token[i] = 255 // it waits before it calls
	}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	for _, far := range []string{"8.8.8.8:1", "127.0.0.1:1", "[::1]:1", "x:1", ""} {
		if n.met(ctx, [8]byte(randomBytes(8)), far); n.call != 0 {
			t.Fatal("called ", far)
		}
	}
	for i := range 100 {
		n.met(ctx, [8]byte(randomBytes(8)), fmt.Sprintf("10.9.8.%d:1", i+1))
	}
	if n.call != lanCalls {
		t.Error("calls: ", n.call)
	}
}

// A page can tell the program that let it in from another one on the same port.
func TestUserPageKnowsItsProgram(t *testing.T) {
	a, other := newUserApp(context.Background(), t.TempDir()), newUserApp(context.Background(), t.TempDir())
	enter := func(a *UserApp) string {
		a.tickets["x"] = time.Now()
		k, err := a.enter("x")
		if err != nil {
			t.Fatal(err)
		}
		return k
	}
	key, nonce := enter(a), randomHex(32)
	enter(other)
	m := hmac.New(sha256.New, []byte(hash(key)))
	m.Write([]byte("LDC1-alive\n" + nonce))
	for _, x := range []*UserApp{a, other} {
		w := httptest.NewRecorder()
		x.alive(w, httptest.NewRequest("GET", "/u/alive?n="+nonce, nil))
		var list []string
		if json.Unmarshal(w.Body.Bytes(), &list) != nil || len(list) != 1 {
			t.Fatal(w.Body)
		}
		if slices.Contains(list, hex.EncodeToString(m.Sum(nil))) != (x == a) {
			t.Error("the wrong program proves itself, or the right one does not")
		}
	}
	if newUserApp(context.Background(), a.dir).knows(key) {
		t.Error("a session outlives the program")
	}
}
