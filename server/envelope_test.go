package main

import (
	"bytes"
	"crypto/ed25519"
	"crypto/hpke"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"os"
	"testing"

	"golang.org/x/crypto/chacha20poly1305"
)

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
		"safetyNumber": safetyNumber(aPub, bPub),
		"file":         map[string]any{"key": hex.EncodeToString(fill(6)), "plaintext": hex.EncodeToString([]byte("file")), "blob": hex.EncodeToString(sc.Seal(nil, make([]byte, 12), []byte("file"), nil))},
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
		fixed["private"] = sealedVector(t, envPrivate, 0x11, `{"k":"text","text":"Hello Bob, 你好"}`)
		fixed["receipt"] = sealedVector(t, envReceipt, 0x22, `{"k":"receipt","ids":["11111111111111111111111111111111"]}`)
		raw, _ := json.MarshalIndent(fixed, "", "  ")
		if err := os.WriteFile(vectorFile, raw, 0o644); err != nil {
			t.Fatal(err)
		}
		delete(fixed, "private")
		delete(fixed, "receipt")
	}
	raw, err := os.ReadFile(vectorFile)
	if err != nil {
		t.Fatal(err)
	}
	var file map[string]any
	if err := json.Unmarshal(raw, &file); err != nil {
		t.Fatal(err)
	}
	for _, k := range []string{"private", "receipt"} {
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
