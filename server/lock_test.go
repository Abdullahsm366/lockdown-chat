package main

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"io"
	"net/http"
	"strings"
	"testing"
	"time"
)

type lockPage struct {
	t    *testing.T
	n    *tnode
	host string
	key  string
}

func (p *lockPage) do(method, path string, body any, used bool) (int, string) {
	p.t.Helper()
	raw, _ := json.Marshal(body)
	r, _ := http.NewRequest(method, "http://"+p.n.http+path, strings.NewReader(string(raw)))
	r.Host = p.host
	r.Header.Set("X-LDC-Admin", "1")
	r.Header.Set("X-LDC-Key", p.key)
	if used {
		r.Header.Set("X-LDC-Used", "1")
	}
	res, err := http.DefaultClient.Do(r)
	if err != nil {
		p.t.Fatal(err)
	}
	defer res.Body.Close()
	out, _ := io.ReadAll(res.Body)
	return res.StatusCode, strings.TrimSpace(string(out))
}

// lock runs a lock action, keeps the token, and wants this answer: "" for success or the error's code.
func (p *lockPage) lock(action string, body obj, want string) obj {
	p.t.Helper()
	code, text := p.do("POST", "/admin/lock/"+action, body, true)
	if want != "" {
		if code < 400 || text != want {
			p.t.Fatal(action, "gave", code, text, "wanted", want)
		}
		return nil
	}
	var o obj
	if code != 200 || json.Unmarshal([]byte(text), &o) != nil {
		p.t.Fatal(action, code, text)
	}
	if k, ok := o["key"].(string); ok {
		p.key = k
	}
	return o
}

func (p *lockPage) opens(want bool) {
	p.t.Helper()
	for _, c := range [][2]string{{"GET", "/admin/api/state"}, {"POST", "/admin/api/lines"}} {
		if code, text := p.do(c[0], c[1], obj{"mode": "events"}, false); (code == 200) != want || !want && code != 401 {
			p.t.Fatal(c, code, text)
		}
	}
}

func lockNode(t *testing.T) (*tnode, *lockPage, *time.Time) {
	n := startNode(t, t.TempDir(), "127.0.0.1:0", "AAAABBBBCCCCDDDD")
	at := time.Now()
	n.lock.clock = func() time.Time { return at }
	return n, &lockPage{t: t, n: n, host: "localhost" + n.http[strings.LastIndex(n.http, ":"):]}, &at
}

func TestLockPin(t *testing.T) {
	n, p, at := lockNode(t)
	other := &lockPage{t: t, n: n, host: p.host}
	p.opens(true) // off until it is turned on
	p.lock("pin", obj{"pin": "408215"}, "code_first")
	n.st.UpdateSettings(func(s *Settings) { s.CodeSeen = true })
	for _, x := range []string{"", "12", "40821", "40821x", "a408215"} {
		p.lock("pin", obj{"pin": x}, "pin_short")
	}
	for _, x := range []string{"123456", "987654", "111111", "123123", "121212", "4444444"} {
		p.lock("pin", obj{"pin": x}, "pin_easy")
	}
	p.lock("pin", obj{"pin": "short", "word": true}, "word_short")
	p.lock("pin", obj{"pin": "Password", "word": true}, "pin_easy")
	p.opens(true)
	p.lock("pin", obj{"pin": "\u0664\u0660\u0668\u0662\u0661\u0665"}, "")
	p.opens(true)
	other.opens(false)
	for _, c := range [][2]string{{"GET", "/admin/api/qr?ip=10.0.0.1"}, {"POST", "/admin/update"}, {"POST", "/admin/api/stop"}, {"POST", "/admin/api/recovery"}, {"POST", "/admin/api/update"}} {
		if code, _ := other.do(c[0], c[1], obj{}, true); code != 401 {
			t.Fatal("open while locked:", c, code)
		}
	}
	for _, a := range []string{"off", "pin", "bio.on", "bio.off"} {
		other.lock(a, obj{"pin": "775301"}, "locked")
	}
	other.lock("ask", obj{"new": true}, "locked")
	other.lock("open", obj{"pin": "408216"}, "wrong_pin")
	other.lock("open", obj{"pin": "408215"}, "")
	other.opens(true)
	other.lock("leave", obj{}, "")
	other.opens(false)

	// Only use counts, not the page asking by itself.
	*at = at.Add(14 * time.Minute)
	p.opens(true)
	*at = at.Add(2 * time.Minute)
	p.opens(false)
	p.lock("open", obj{"pin": "408215"}, "")
	*at = at.Add(14 * time.Minute)
	p.do("GET", "/admin/api/state", nil, true)
	*at = at.Add(14 * time.Minute)
	p.opens(true)

	// Lasting changes need the PIN again.
	p.lock("off", obj{}, "sure")
	p.lock("pin", obj{"pin": "775301"}, "sure")
	p.lock("after", obj{"minutes": 60}, "sure")
	if code, text := p.do("POST", "/admin/api/recovery", obj{}, true); code != 400 || text != "sure" {
		t.Fatal("the recovery code was shown", code, text)
	}
	p.lock("after", obj{"minutes": 5}, "")
	p.lock("open", obj{"pin": "408215"}, "")
	p.lock("after", obj{"minutes": 7}, "bad_request")
	other.lock("open", obj{"pin": "408215"}, "")
	p.lock("pin", obj{"pin": "a long sentence", "word": true}, "")
	other.opens(false)
	other.lock("open", obj{"pin": "408215"}, "wrong_pin")
	p.lock("off", obj{}, "")
	other.opens(true)
	if n.lock.set.On || n.lock.set.Hash != nil {
		t.Fatal("the PIN was kept")
	}
}

func TestLockWaits(t *testing.T) {
	n, p, at := lockNode(t)
	n.st.UpdateSettings(func(s *Settings) { s.CodeSeen = true })
	p.lock("pin", obj{"pin": "408215"}, "")
	p.key = ""
	for range freeTries {
		p.lock("open", obj{"pin": "555666"}, "wrong_pin")
	}
	p.lock("open", obj{"pin": "408215"}, "wait")
	was := *at
	n.lock = newLock(n.st, n.hub.record) // a restart gives no new attempts
	n.lock.clock = func() time.Time { return *at }
	p.lock("open", obj{"pin": "408215"}, "wait")
	*at = was.Add(31 * time.Second)
	p.lock("open", obj{"pin": "555666"}, "wrong_pin")
	*at = at.Add(31 * time.Second)
	p.lock("open", obj{"pin": "408215"}, "wait")
	*at = at.Add(-48 * time.Hour) // the clock was set back
	if w := n.lock.wait(); w > time.Minute {
		t.Fatal("shut out for", w)
	}
	*at = at.Add(48*time.Hour + time.Minute)
	p.lock("open", obj{"pin": "408215"}, "")
	if n.lock.set.Wrong != 0 {
		t.Fatal("still counting")
	}

	n.lock.set.Wrong, n.lock.set.Until = 50, at.Add(time.Hour).UnixMilli()
	p.key = ""
	p.lock("rescue", obj{"code": "WRONG"}, "wrong_code")
	p.lock("rescue", obj{"code": recoveryCode(make([]byte, 32))}, "wrong_code")
	p.opens(false)
	p.lock("rescue", obj{"code": strings.ToLower(recoveryCode(n.st.db.v.key))}, "")
	p.opens(true)

	n.hub.record.Flush()
	kinds := map[string]int{}
	for _, x := range n.st.Lines(bEvents, 100) {
		kinds[x.Kind] = x.N
	}
	if kinds["lock_on"] != 1 || kinds["lock_wrong"] != 6 || kinds["lock_rescued"] != 1 {
		t.Fatal(kinds)
	}

	n.st.db.Update(func(tx *Tx) error { return tx.Bucket(bMeta).Put([]byte("lock"), []byte("{")) })
	if l := newLock(n.st, nil); !l.set.On || l.Pass("", true) {
		t.Fatal("damaged settings opened the page")
	}
}

func TestLockBio(t *testing.T) {
	n, p, at := lockNode(t)
	n.st.UpdateSettings(func(s *Settings) { s.CodeSeen = true })
	p.lock("pin", obj{"pin": "408215"}, "")
	key, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	der, _ := x509.MarshalPKIXPublicKey(&key.PublicKey)
	id, count := []byte("passkey-1"), uint32(0)

	type opt struct {
		kind, origin, rp string
		flags            byte
		key              *ecdsa.PrivateKey
		challenge        any
	}
	do := func(fresh bool, o opt) obj {
		t.Helper()
		if o.challenge == nil {
			o.challenge = p.lock("ask", obj{"new": fresh}, "")["challenge"]
		}
		raw, _ := base64.StdEncoding.DecodeString(o.challenge.(string))
		if o.kind == "" {
			o.kind = map[bool]string{true: "webauthn.create", false: "webauthn.get"}[fresh]
		}
		if o.origin == "" {
			o.origin = "http://" + p.host
		}
		if o.rp == "" {
			o.rp = "localhost"
		}
		if o.flags == 0 {
			o.flags = 5
		}
		if o.key == nil {
			o.key = key
		}
		client, _ := json.Marshal(obj{"type": o.kind, "challenge": base64.RawURLEncoding.EncodeToString(raw), "origin": o.origin})
		rp := sha256.Sum256([]byte(o.rp))
		auth := append(rp[:], o.flags)
		auth = binary.BigEndian.AppendUint32(auth, count)
		if fresh {
			auth[32] |= 0x40
			auth = append(auth, make([]byte, 16)...)
			auth = append(binary.BigEndian.AppendUint16(auth, uint16(len(id))), id...)
		}
		sum := sha256.Sum256(client)
		sum = sha256.Sum256(append(append([]byte{}, auth...), sum[:]...))
		sig, _ := ecdsa.SignASN1(rand.Reader, o.key, sum[:])
		return obj{"bio": obj{"id": id, "client": client, "auth": auth, "sig": sig, "key": der}}
	}
	p.lock("ask", obj{}, "bad_request") // none yet
	p.lock("bio.on", do(true, opt{flags: 1}), "bio_failed")
	p.lock("bio.on", do(true, opt{origin: "http://evil.example"}), "bio_failed")
	good := do(true, opt{})
	p.lock("bio.on", good, "")
	p.lock("bio.on", good, "bio_failed") // each question once
	own := p.key

	wrong, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	p.key = ""
	n.lock.set.Wrong, n.lock.set.Until = 9, at.Add(time.Minute).UnixMilli() // no hindrance
	for _, o := range []opt{{flags: 1}, {flags: 4}, {rp: "evil.example"}, {origin: "http://localhost:1"}, {kind: "webauthn.create"}, {key: wrong}, {challenge: base64.StdEncoding.EncodeToString(make([]byte, 32))}} {
		p.lock("open.bio", do(false, o), "bio_failed")
	}
	late := do(false, opt{})
	*at = at.Add(askFor + time.Second)
	p.lock("open.bio", late, "bio_failed")
	in := do(false, opt{})
	p.lock("open.bio", in, "")
	p.opens(true)
	p.lock("open.bio", in, "bio_failed")
	count = 7
	p.lock("open.bio", do(false, opt{}), "")
	p.lock("open.bio", do(false, opt{}), "bio_failed") // a copied passkey: the counter stands still

	p.key = own // a question of one page is no use to another
	n.lock.set.Wrong = 0
	p.lock("open", obj{"pin": "408215"}, "")
	x := do(true, opt{})
	p.key = ""
	p.lock("open", obj{"pin": "408215"}, "")
	p.lock("bio.on", x, "bio_failed")
	count = 9
	p.lock("bio.off", obj{}, "")
	p.lock("ask", obj{}, "bad_request")
}

func TestLockClock(t *testing.T) {
	n, p, at := lockNode(t)
	n.st.UpdateSettings(func(s *Settings) { s.CodeSeen = true })
	p.lock("pin", obj{"pin": "408215"}, "")
	p.key = ""
	for _, m := range []int{5, 15, 60} {
		p.lock("after", obj{"minutes": m}, "locked")
	}
	for range freeTries {
		p.lock("open", obj{"pin": "555666"}, "wrong_pin")
	}
	*at = at.Add(-365 * 24 * time.Hour) // an empty clock battery
	p.lock("open", obj{"pin": "408215"}, "wait")
	*at = at.Add(31 * time.Second)
	p.lock("open", obj{"pin": "408215"}, "")

	// Sleep moves the clock, but not the time that the program counts.
	d := n.lock.doors[doorKey(p.key)]
	d.used = d.used.Round(0)
	*at = at.Round(0).Add(16 * time.Minute)
	p.opens(false)
}
