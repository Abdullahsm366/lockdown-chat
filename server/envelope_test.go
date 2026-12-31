package main

import (
	"bytes"
	"crypto/ed25519"
	"crypto/hpke"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"os"
	"strings"
	"testing"

	"golang.org/x/crypto/chacha20poly1305"
)

var sealedNames = []string{"private", "receipt", "offer", "offerOff"}

const vectorFile = "docs/test-vectors.json"

func fill(b byte) []byte { return bytes.Repeat([]byte{b}, 32) }

func boxFrom(t testing.TB, seed []byte) hpke.PrivateKey {
	k, err := boxKEM.NewPrivateKey(seed)
	if err != nil {
		t.Fatal(err)
	}
	return k
}

// fixedVectors are the values that every implementation must reproduce exactly.
func fixedVectors(t testing.TB) map[string]any {
	enc := base64.StdEncoding.EncodeToString
	aSign, bSign := ed25519.NewKeyFromSeed(fill(1)), ed25519.NewKeyFromSeed(fill(2))
	aPub, bPub := aSign.Public().(ed25519.PublicKey), bSign.Public().(ed25519.PublicKey)
	aBox, bBox := boxFrom(t, fill(3)), boxFrom(t, fill(4))
	nonce, sid, code := hex.EncodeToString(fill(9)), hex.EncodeToString(fill(8)), "ABCDEFGHJKMN"
	card := Card{SignKey: enc(aPub), BoxKey: enc(aBox.PublicKey().Bytes()), Name: "Zoë 東京", TS: 1798656000000}
	card.Sig = enc(ed25519.Sign(aSign, cardPayload(card)))
	if card.check() == nil {
		t.Fatal("card")
	}
	room := `{"k":"text","text":"Hello everyone, こんにちは"}`
	e := Envelope{Type: envRoom, Created: 1798656000000, TTL: 604800}
	copy(e.ID[:], bytes.Repeat([]byte{0x33}, 16))
	roomRaw, err := seal(e, aSign, nil, []byte(room))
	if err != nil {
		t.Fatal(err)
	}
	ackKey := hex.EncodeToString(aPub) + "|" + hex.EncodeToString(bPub) + "|" + hex.EncodeToString(bytes.Repeat([]byte{0x11}, 16))
	sc, _ := chacha20poly1305.New(fill(6))
	return map[string]any{
		"aliceSignSeed": hex.EncodeToString(fill(1)), "aliceSignPub": hex.EncodeToString(aPub),
		"aliceBoxSeed": hex.EncodeToString(fill(3)), "aliceBoxPub": hex.EncodeToString(aBox.PublicKey().Bytes()),
		"bobSignSeed": hex.EncodeToString(fill(2)), "bobSignPub": hex.EncodeToString(bPub),
		"bobBoxSeed": hex.EncodeToString(fill(4)), "bobBoxPub": hex.EncodeToString(bBox.PublicKey().Bytes()),
		"createdMs": int64(1798656000000), "ttlSeconds": 604800,
		"room": map[string]any{"plaintext": room, "envelope": hex.EncodeToString(roomRaw)},
		"card": card,
		"auth": map[string]any{"serverId": sid, "nonce": nonce, "joinCode": code,
			"sig": enc(ed25519.Sign(aSign, authPayload(sid, nonce))), "fp": hex.EncodeToString(fill(7)), "sigTLS": enc(ed25519.Sign(aSign, authPayloadTLS(sid, nonce, hex.EncodeToString(fill(7))))), "joinProof": joinProof(nonce, code, enc(aPub))},
		"proxy":        map[string]any{"courier": hex.EncodeToString(bPub), "until": int64(1798659600000), "sig": enc(ed25519.Sign(aSign, proxyPayload(hex.EncodeToString(bPub), 1798659600000)))},
		"ackFor":       map[string]any{"key": ackKey, "sig": enc(ed25519.Sign(aSign, ackPayload(ackKey)))},
		"requests":     requestVectors(t),
		"safetyNumber": safetyNumber(aPub, bPub),
		"file":         map[string]any{"key": hex.EncodeToString(fill(6)), "plaintext": hex.EncodeToString([]byte("file")), "blob": hex.EncodeToString(sc.Seal(nil, make([]byte, 12), []byte("file"), nil))},
	}
}

// requestVectors are the states of one help request, in an order that a network could deliver them in.
// "current" names the state that counts after each one.
func requestVectors(t testing.TB) map[string]any {
	const base, minute = 1798656000000, 60000
	long := func(n int) string { return strings.Repeat("x", n) }
	body := func(text, req string) string { return `{"k":"text","text":"` + text + `","req":` + req + `}` }
	full := body(`Rescue\nHouse 14\n`+long(240), `{"r":"9f2c51aa07be4d13","v":5,"c":"rescue","s":"open","n":3,"g":"24.71362,46.67530,20"}`)
	full = strings.Replace(full, "House 14", "House 14"+long(72), 1)
	full = strings.Replace(full, "Rescue", "Rescue "+long(reqBody-len(full)-1), 1)
	state := func(name string, id, signer byte, at int64, plain, current string) map[string]any {
		e := Envelope{Type: envRoom, Created: uint64(base + at*minute), TTL: 604800}
		copy(e.ID[:], bytes.Repeat([]byte{id}, 16))
		raw, err := seal(e, ed25519.NewKeyFromSeed(fill(signer)), nil, []byte(plain))
		if err != nil {
			t.Fatal(err)
		}
		return map[string]any{"name": name, "plaintext": plain, "envelope": hex.EncodeToString(raw), "current": current}
	}
	accepted := func(why, plain, c, s, place string) map[string]any {
		return map[string]any{"why": why, "plaintext": plain, "v": 1, "c": c, "s": s, "place": place}
	}
	refused := []map[string]any{}
	refuse := func(why, plain string) {
		refused = append(refused, map[string]any{"why": why, "plaintext": plain})
	}
	ok := `{"r":"9f2c51aa07be4d13","v":1,"c":"food","s":"open"}`
	change := func(from, to string) string { return strings.Replace(ok, from, to, 1) }
	refuse("r is not 16 hex characters in lower case", body("Food", change("9f2c", "9F2C")))
	refuse("v is 0", body("Food", change(`"v":1`, `"v":0`)))
	refuse("v is above 1000", body("Food", change(`"v":1`, `"v":1001`)))
	refuse("unknown state", body("Food", change("open", "arrived")))
	refuse("e without helped", body("Food", change(`"open"`, `"open","e":10`)))
	refuse("e is above 240", body("Food", change(`"open"`, `"helped","e":241`)))
	refuse("n is above 999", body("Food", change(`"open"`, `"open","n":1000`)))
	refuse("g is out of range", body("Food", change(`"open"`, `"open","g":"91.00000,46.67530,20"`)))
	refuse("four lines", body(`Food\nHouse 14\nBread\nHelp has arrived`, ok))
	refuse("the place has 81 bytes", body(`Food\n`+long(81), ok))
	refuse("the details have 241 bytes", body(`Food\n\n`+long(241), ok))
	refuse("a finished request with a place", body(`Food: finished\nHouse 14`, change("open", "done")))
	refuse("v is true", body("Food", change(`"v":1`, `"v":true`)))
	refuse("v is a text", body("Food", change(`"v":1`, `"v":"1"`)))
	refuse("v is not a whole number", body("Food", change(`"v":1`, `"v":1.5`)))
	refuse("REQ instead of req", strings.Replace(body("Food", ok), `"req"`, `"REQ"`, 1))
	refuse("Text instead of text", strings.Replace(body("Food", ok), `"text":"Food"`, `"Text":"Food"`, 1))
	refuse("S instead of s", body("Food", change(`"s"`, `"S"`)))
	refuse("g with an exponent", body("Food", change(`"open"`, `"open","g":"1e1,46.67530,20"`)))
	refuse("g in hexadecimal", body("Food", change(`"open"`, `"open","g":"10,0x1p3,20"`)))
	refuse("g with a plus sign", body("Food", change(`"open"`, `"open","g":"10,46.67530,+5"`)))
	refuse("the body has 501 bytes", strings.Replace(full, "Rescue ", "Rescue x", 1))
	return map[string]any{
		"key": hex.EncodeToString(ed25519.NewKeyFromSeed(fill(1)).Public().(ed25519.PublicKey)) + "|9f2c51aa07be4d13",
		"states": []map[string]any{
			state("open", 0x41, 1, 0, body(`Rescue, 3 people\nHouse 14, third street\nThe stairs fell, we are on the second floor`, `{"r":"9f2c51aa07be4d13","v":1,"c":"rescue","s":"open","n":3,"g":"24.71362,46.67530,20"}`), "open"),
			state("helped", 0x42, 1, 5, body(`Rescue, 3 people\nHouse 14, third street\nThe stairs fell, we are on the second floor`, `{"r":"9f2c51aa07be4d13","v":2,"c":"rescue","s":"helped","e":10,"n":3}`), "helped"),
			state("same v, created earlier", 0x43, 1, 4, body(`Rescue\n家 14\n`, `{"r":"9f2c51aa07be4d13","v":2,"c":"rescue","s":"open"}`), "helped"),
			state("same v and time, larger id", 0x44, 1, 5, body(`Rescue\n\n`, `{"r":"9f2c51aa07be4d13","v":2,"c":"rescue","s":"open"}`), "helped"),
			state("500 bytes", 0x45, 1, 20, full, "500 bytes"),
			state("done, signed by someone else", 0x46, 2, 21, body("Rescue: finished", `{"r":"9f2c51aa07be4d13","v":9,"c":"rescue","s":"done"}`), "500 bytes"),
			state("done with a smaller v", 0x47, 1, 25, body("Rescue: finished", `{"r":"9f2c51aa07be4d13","v":3,"c":"rescue","s":"done"}`), "done with a smaller v"),
			state("open after the end", 0x48, 1, 30, body(`Rescue\nHouse 14\n`, `{"r":"9f2c51aa07be4d13","v":6,"c":"rescue","s":"open"}`), "done with a smaller v"),
		},
		"unknownCategory": map[string]any{"plaintext": body("Fuel", change("food", "fuel")), "shownAs": "general"},
		"accepted": []map[string]any{ // odd ways of writing that every reader takes alike
			accepted("v is written 1.0", body(`Food\nHouse 14`, change(`"v":1`, `"v":1.0`)), "food", "open", "House 14"),
			accepted("v is written 1e0", body(`Food\nHouse 14`, change(`"v":1`, `"v":1e0`)), "food", "open", "House 14"),
			accepted("a category named constructor", body(`Food\nHouse 14`, change("food", "constructor")), "general", "open", "House 14"),
			accepted("a category named __proto__", body(`Food\nHouse 14`, change("food", "__proto__")), "general", "open", "House 14"),
			accepted("Req beside req", strings.TrimSuffix(body(`Food\nHouse 14`, ok), "}")+`,"Req":{"s":"done"}}`, "food", "open", "House 14"),
			accepted("Text beside text", strings.TrimSuffix(body(`Food\nHouse 14`, ok), "}")+`,"Text":"Food\nHouse 99"}`, "food", "open", "House 14"),
			accepted("V and S beside v and s", body(`Food\nHouse 14`, strings.TrimSuffix(ok, "}")+`,"V":9,"S":"done"}`), "food", "open", "House 14"),
			accepted("a name twice, the last one counts", body(`Food\nHouse 14`, strings.TrimSuffix(ok, "}")+`,"s":"helped"}`), "food", "helped", "House 14"),
			accepted("an unknown name with a number out of range", body(`Food\nHouse 14`, strings.TrimSuffix(ok, "}")+`,"z":1e999}`), "food", "open", "House 14"),
		},
		"plainText": refused,
	}
}

func sealedVector(t testing.TB, typ, id byte, plain string) map[string]any {
	e := Envelope{Type: typ, Created: 1798656000000, TTL: 604800}
	copy(e.ID[:], bytes.Repeat([]byte{id}, 16))
	copy(e.To[:], ed25519.NewKeyFromSeed(fill(2)).Public().(ed25519.PublicKey))
	raw, err := seal(e, ed25519.NewKeyFromSeed(fill(1)), boxFrom(t, fill(4)).PublicKey(), []byte(plain))
	if err != nil {
		t.Fatal(err)
	}
	return map[string]any{"plaintext": plain, "envelope": hex.EncodeToString(raw)}
}

// TestVectors keeps the published vectors and the code identical. Run with UPDATE_VECTORS=1 to rewrite them.
// Sealed envelopes contain fresh randomness, so for those the test is that they still open.
func TestVectors(t *testing.T) {
	fixed := fixedVectors(t)
	if os.Getenv("UPDATE_VECTORS") != "" {
		var before map[string]any
		if raw, err := os.ReadFile(vectorFile); err == nil {
			json.Unmarshal(raw, &before)
		}
		fixed["private"] = sealedVector(t, envPrivate, 0x11, `{"k":"text","text":"Hello Bob, 你好"}`)
		fixed["receipt"] = sealedVector(t, envReceipt, 0x22, `{"k":"receipt","ids":["11111111111111111111111111111111"]}`)
		fixed["offer"] = sealedVector(t, envPrivate, 0x51, `{"k":"offer","r":"9f2c51aa07be4d13","s":"on","eta":10,"text":"I have a ladder"}`)
		fixed["offerOff"] = sealedVector(t, envPrivate, 0x52, `{"k":"offer","r":"9f2c51aa07be4d13","s":"off"}`)
		for _, k := range sealedNames { // these stay as they were published
			if before[k] != nil {
				fixed[k] = before[k]
			}
		}
		raw, _ := json.MarshalIndent(fixed, "", "  ")
		if err := os.WriteFile(vectorFile, raw, 0o644); err != nil {
			t.Fatal(err)
		}
		for _, k := range sealedNames {
			delete(fixed, k)
		}
	}
	raw, err := os.ReadFile(vectorFile)
	if err != nil {
		t.Fatal(err)
	}
	var file map[string]any
	if err := json.Unmarshal(raw, &file); err != nil {
		t.Fatal(err)
	}
	for _, k := range sealedNames {
		v := file[k].(map[string]any)
		env, _ := hex.DecodeString(v["envelope"].(string))
		if got, err := open(env, boxFrom(t, fill(4))); err != nil || string(got) != v["plaintext"] {
			t.Fatal("published envelope no longer opens: ", k, err)
		}
		delete(file, k)
	}
	got, _ := json.Marshal(fixed)
	want, _ := json.Marshal(file)
	var norm map[string]any
	json.Unmarshal(got, &norm)
	if got, _ = json.Marshal(norm); !bytes.Equal(got, want) {
		t.Fatal("test vectors changed: this breaks the mobile apps")
	}
}

func TestEnvelopeRejectsAnyChange(t *testing.T) {
	raw, _ := hex.DecodeString(sealedVector(t, envPrivate, 1, "x")["envelope"].(string))
	if _, err := parseEnvelope(raw); err != nil {
		t.Fatal(err)
	}
	for i := range raw {
		c := append([]byte{}, raw...)
		c[i] ^= 1
		if _, err := parseEnvelope(c); err == nil {
			t.Fatalf("accepted a change at byte %d", i)
		}
		if _, err := parseEnvelope(raw[:i]); err == nil {
			t.Fatalf("accepted a cut at %d", i)
		}
	}
	if _, err := open(raw, boxFrom(t, fill(3))); err == nil {
		t.Fatal("opened with another person's key")
	}
}

// The states of the published request, read by this program.
func TestRequestVectors(t *testing.T) {
	v := requestVectors(t)
	var top *request
	name := ""
	for _, st := range v["states"].([]map[string]any) {
		raw, _ := hex.DecodeString(st["envelope"].(string))
		env, err := parseEnvelope(raw)
		if err != nil {
			t.Fatal(err)
		}
		q, ok := needOf("", env)
		if !ok {
			t.Fatal("refused: ", st["name"])
		}
		if q.From+"|"+q.R == v["key"] && (top == nil || q.beats(top)) {
			top, name = q, st["name"].(string)
		}
		if name != st["current"] {
			t.Fatalf("after %q the current state is %q", st["name"], name)
		}
	}
	for _, x := range v["plainText"].([]map[string]any) {
		if _, _, _, ok := parseNeed(&Envelope{Type: envRoom, Body: []byte(x["plaintext"].(string))}); ok {
			t.Error("accepted: ", x["why"])
		}
	}
	for _, x := range v["accepted"].([]map[string]any) {
		n, place, _, ok := parseNeed(&Envelope{Type: envRoom, Body: []byte(x["plaintext"].(string))})
		if !ok || n.V != 1 || n.C != x["c"] || n.S != x["s"] || place != x["place"] {
			t.Error("read in another way: ", x["why"], ok, n, place)
		}
	}
	odd := v["unknownCategory"].(map[string]any)
	if n, _, _, ok := parseNeed(&Envelope{Type: envRoom, Body: []byte(odd["plaintext"].(string))}); !ok || n.C != odd["shownAs"] {
		t.Error("unknown category")
	}
}
