package main

import (
	"bytes"
	"crypto/ed25519"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"os"
	"strings"
	"testing"
)

const deviceVectors = "docs/device-vectors.json"

func idOf(k ed25519.PrivateKey) string { return hex.EncodeToString(k.Public().(ed25519.PublicKey)) }

func listOf(acct ed25519.PrivateKey, n uint64, ts int64, devs ...ed25519.PrivateKey) *devList {
	l := &devList{Acct: idOf(acct), N: n, TS: ts, Devs: []devEntry{}}
	for i, d := range devs {
		l.Devs = append(l.Devs, consent(l.Acct, d, ts-int64(i)-1))
	}
	l.sign(acct)
	return l
}

func TestDeviceList(t *testing.T) {
	a, b, c, d := newStranger(), newStranger(), newStranger(), newStranger()
	good := listOf(a, 3, 1000, b, c)
	if !good.check() || !listOf(a, 1, 1000).check() || !listOf(a, 1, 1000, b, c, d, newStranger()).check() {
		t.Fatal("a good list was refused")
	}
	if !good.has(idOf(a)) || !good.has(idOf(b)) || good.has(idOf(d)) || (*devList)(nil).has(idOf(a)) || (*devList)(nil).check() {
		t.Fatal("has")
	}
	good.Devs[0], good.Devs[1] = good.Devs[1], good.Devs[0]
	if !good.check() {
		t.Fatal("the order of the devices must not matter")
	}
	bad := map[string]func(l *devList){
		"n":                 func(l *devList) { l.N++ },
		"ts":                func(l *devList) { l.TS++ },
		"rk":                func(l *devList) { l.RK = strings.Repeat("ab", 32) },
		"a device left out": func(l *devList) { l.Devs = l.Devs[1:] },
		// from here on the account signs again: it is the account that cheats
		"!no consent":              func(l *devList) { l.Devs[0].Sig = l.Devs[1].Sig },
		"!consent to another":      func(l *devList) { l.Devs[0] = consent(idOf(d), b, 5) },
		"!consent at another time": func(l *devList) { l.Devs[0].TS++ },
		"!twice":                   func(l *devList) { l.Devs[1] = l.Devs[0] },
		"!itself":                  func(l *devList) { l.Devs[0] = consent(l.Acct, a, 5) },
		"!five":                    func(l *devList) { l.Devs = listOf(a, 1, 1000, b, c, d, newStranger(), newStranger()).Devs },
		"!upper case":              func(l *devList) { l.Devs[0].ID = strings.ToUpper(l.Devs[0].ID) },
		"!n is zero":               func(l *devList) { l.N = 0 },
		"!n too large":             func(l *devList) { l.N = 1<<53 + 1 },
		"!ts is zero":              func(l *devList) { l.TS = 0 },
		"!rk is no fingerprint":    func(l *devList) { l.RK = "x\n1" },
	}
	for name, f := range bad {
		l := listOf(a, 3, 1000, b, c)
		f(l)
		if strings.HasPrefix(name, "!") {
			l.sign(a)
		}
		if l.check() {
			t.Error("accepted: ", name)
		}
	}
	other := listOf(b, 3, 1000, c)
	other.Acct = idOf(a)
	if other.check() {
		t.Error("signed by someone else")
	}
}

func TestDeviceListNewer(t *testing.T) {
	a, b := newStranger(), newStranger()
	one, two := listOf(a, 1, 9000, b), listOf(a, 2, 1000)
	if !one.newer(nil) || !two.newer(one) || one.newer(two) || one.newer(one) || listOf(b, 9, 1).newer(one) {
		t.Fatal("n")
	}
	late := listOf(a, 1, 9001)
	if !late.newer(one) || one.newer(late) {
		t.Fatal("ts")
	}
	twin := listOf(a, 1, 9000)
	if twin.newer(one) == one.newer(twin) {
		t.Fatal("two lists with the same n and ts must have one winner")
	}
	kept := listOf(a, 3, 1)
	kept.RK = strings.Repeat("ab", 32)
	if !kept.newer(two) || listOf(a, 4, 1).newer(kept) {
		t.Fatal("rk")
	}
}

type twoEnds struct{ n, p *linkEnd }

func newPair(t *testing.T, use, scanned string, p ed25519.PrivateKey) (twoEnds, []byte) {
	t.Helper()
	srv := hex.EncodeToString(fill(8))
	x, err := newLinkEnd(use, srv, true, newStranger())
	y, err2 := newLinkEnd(use, srv, false, p)
	if err != nil || err2 != nil {
		t.Fatal(err, err2)
	}
	c, err := x.Commit(scanned)
	if err != nil {
		t.Fatal(err)
	}
	return twoEnds{x, y}, c
}

// shown takes a twoEnds to the point where the digits are on the screens.
func shown(t *testing.T, scanned string, p ed25519.PrivateKey) twoEnds {
	t.Helper()
	q, c := newPair(t, linkUse, scanned, p)
	id, r, err := q.p.Choose(c)
	if err != nil {
		t.Fatal(err)
	}
	v, err := q.n.Reveal(id, r)
	if err != nil {
		t.Fatal(err)
	}
	if err := q.p.Check(v); err != nil {
		t.Fatal(err)
	}
	return q
}

func wrong(d string) string { return string('0'+(d[0]-'0'+1)%10) + d[1:] }

func TestLinking(t *testing.T) {
	acct := newStranger()
	for _, scanned := range []string{"", idOf(acct)} {
		q := shown(t, scanned, acct)
		if q.p.Digits() != "" || len(q.n.Digits()) != 6 || q.n.NeedsDigits() != (scanned == "") {
			t.Fatal("P must not show digits before its own check")
		}
		if ok, err := q.p.Typed(wrong(q.n.Digits())); ok || err != nil {
			t.Fatal("wrong digits", err)
		}
		spaced := q.n.Digits()[:3] + " " + q.n.Digits()[3:]
		if ok, err := q.p.Typed(spaced); !ok || err != nil {
			t.Fatal("right digits", err)
		}
		msg, err := q.p.Keys()
		if err != nil {
			t.Fatal(err)
		}
		if scanned == "" {
			if q.p.Digits() == q.n.Digits() {
				t.Fatal("the two numbers must differ")
			}
			if ok, _ := q.n.Typed(q.p.Digits()); !ok {
				t.Fatal("N's check")
			}
		}
		if err := q.n.TakeKeys(msg); err != nil {
			t.Fatal(err)
		}
		for i := range 3 {
			for _, way := range [][2]*linkEnd{{q.n, q.p}, {q.p, q.n}} {
				b, _ := way[0].Seal([]byte{byte(i)})
				if got, err := way[1].Open(b); err != nil || !bytes.Equal(got, []byte{byte(i)}) {
					t.Fatal("channel", err)
				}
				if i == 2 {
					if _, err := way[1].Open(b); err == nil {
						t.Fatal("a repeat was taken")
					}
					break
				}
			}
		}
	}
}

func TestLinkAttacks(t *testing.T) {
	acct, thief := newStranger(), newStranger()
	fails := func(name string, err error) {
		t.Helper()
		if err == nil {
			t.Error("accepted: ", name)
		}
	}
	// Someone takes the place of P towards N alone, with their own account and the same name.
	q := shown(t, "", thief)
	q.p.step = linkProved
	msg, _ := q.p.Keys()
	fails("keys before the person typed anything into N", q.n.TakeKeys(msg))

	q, c := newPair(t, linkUse, idOf(acct), thief)
	id, r, _ := q.p.Choose(c)
	_, err := q.n.Reveal(id, r)
	fails("another primary than the one in the scanned code", err)

	// A changed key after the commitment.
	for i := range 3 {
		q, c = newPair(t, linkUse, "", acct)
		id, r, _ = q.p.Choose(c)
		v, _ := q.n.Reveal(id, r)
		v = linkReveal{bytes.Clone(v.E), bytes.Clone(v.ID), bytes.Clone(v.R)}
		[][]byte{v.E, v.ID, v.R}[i][0] ^= 1
		fails("a changed reveal", q.p.Check(v))
	}

	// A code for linking used for a merge, or on another server.
	for i := range 2 {
		q, c = newPair(t, linkUse, "", acct)
		if i == 0 {
			q.p.use = mergeUse
		} else {
			q.p.srv = hex.EncodeToString(fill(7))
		}
		id, r, _ = q.p.Choose(c)
		v, _ := q.n.Reveal(id, r)
		fails("another purpose or server", q.p.Check(v))
	}

	// Someone in the middle runs one exchange with each side: the numbers differ.
	left, right := shown(t, "", thief), shown(t, "", acct)
	if left.n.Digits() == right.n.Digits() {
		t.Error("the same digits in two exchanges")
	}
	// The keys of one exchange do not open in another.
	right.p.Typed(right.n.Digits())
	msg, _ = right.p.Keys()
	left.n.step = linkProved
	fails("keys from another exchange", left.n.TakeKeys(msg))

	// Someone who can encrypt to N, but has not the key of the account.
	q = shown(t, "", acct)
	q.p.Typed(q.n.Digits())
	q.p.sign = thief
	msg, _ = q.p.Keys()
	q.n.Typed(q.p.Digits())
	fails("keys signed by someone else", q.n.TakeKeys(msg))

	// Three wrong entries end it, on both sides.
	q = shown(t, "", acct)
	good := q.n.Digits()
	for range 2 {
		q.p.Typed(wrong(good))
	}
	if _, err := q.p.Typed(wrong(good)); err == nil {
		t.Error("a fourth try is possible")
	}
	if ok, _ := q.p.Typed(good); ok || q.p.Digits() != "" {
		t.Error("the attempt went on after three wrong entries")
	}

	// Steps out of order, and an attempt with itself.
	q, _ = newPair(t, linkUse, "", acct)
	_, err = q.p.Keys()
	fails("keys first", err)
	_, _, err = q.p.Choose(fill(1))
	fails("going on after a fault", err)
	same, _ := newLinkEnd(linkUse, hex.EncodeToString(fill(8)), true, acct)
	same.Commit("")
	_, err = same.Reveal(acct.Public().(ed25519.PublicKey), fill(1))
	fails("the account linked to itself", err)
	_, err = newLinkEnd("other", hex.EncodeToString(fill(8)), true, acct)
	fails("an unknown purpose", err)
}

// TestDeviceVectors keeps the values that every app must reproduce. LDC_WRITE=1 writes them anew.
func TestDeviceVectors(t *testing.T) {
	enc := base64.StdEncoding.EncodeToString
	acct, dev := ed25519.NewKeyFromSeed(fill(1)), ed25519.NewKeyFromSeed(fill(2))
	const at = 1798656000000
	l := &devList{Acct: idOf(acct), N: 2, TS: at, Devs: []devEntry{consent(idOf(acct), dev, at-1000)}}
	l.sign(acct)
	srv := hex.EncodeToString(fill(8))
	n, _ := newLinkEnd(linkUse, srv, true, dev)
	p, _ := newLinkEnd(linkUse, srv, false, acct)
	c := n.commitWith(boxFrom(t, fill(4)), fill(5))
	id, r, _ := p.chooseWith(c, fill(6))
	v, err := n.Reveal(id, r)
	if err != nil || p.Check(v) != nil || !l.check() {
		t.Fatal(err)
	}
	fixed := map[string]any{
		"accountSeed": hex.EncodeToString(fill(1)), "deviceSeed": hex.EncodeToString(fill(2)),
		"list": l, "listText": string(l.payload()), "consentText": string(consentPayload(l.Acct, l.Devs[0].ID, l.Devs[0].TS)),
		"use": linkUse, "srv": srv, "eSeed": hex.EncodeToString(fill(4)), "rN": enc(fill(5)), "rP": enc(fill(6)),
		"commit": enc(c), "T": enc(n.t), "digitsForP": n.Digits(), "digitsForN": sixDigits("LDC1-link-sas2", n.t),
		"merge": signMerge(dev, acct, at), "mergeText": string(mergeText("LDC1-merge", idOf(dev), idOf(acct), at)),
		"stop": signMerge(dev, acct, at).stop(dev), "stopText": string(mergeText("LDC1-merge-stop", idOf(dev), idOf(acct), at)),
		"recoverySeed": hex.EncodeToString(acct.Seed()), "recoveryCode": recoveryCode(acct.Seed()),
	}
	var file map[string]any
	raw, err := os.ReadFile(deviceVectors)
	if os.Getenv("LDC_WRITE") == "1" {
		p.Typed(n.Digits())
		keys, _ := p.Keys()
		first, _ := p.Seal([]byte("hello"))
		fixed["keysToOpen"], fixed["firstToOpen"], fixed["firstText"] = enc(keys), enc(first), "hello"
		raw, _ = json.MarshalIndent(fixed, "", "  ")
		if err := os.WriteFile(deviceVectors, append(raw, '\n'), 0o644); err != nil {
			t.Fatal(err)
		}
	} else if err != nil {
		t.Fatal(err)
	}
	json.Unmarshal(raw, &file)
	for k, want := range fixed {
		x, _ := json.Marshal(want)
		var y any
		json.Unmarshal(x, &y)
		x, _ = json.Marshal(y)
		if got, _ := json.Marshal(file[k]); !bytes.Equal(got, x) {
			t.Errorf("%s: %s, not %s", k, got, x)
		}
	}
	take := func(k string) []byte { b, _ := base64.StdEncoding.DecodeString(file[k].(string)); return b }
	n.Typed(file["digitsForN"].(string))
	if err := n.TakeKeys(take("keysToOpen")); err != nil {
		t.Fatal("keys", err)
	}
	if got, err := n.Open(take("firstToOpen")); err != nil || string(got) != file["firstText"] {
		t.Fatal("first message", err)
	}
}
