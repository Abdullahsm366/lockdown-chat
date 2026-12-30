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

// TestBeaconVector keeps docs/beacon-vector.json, which the phone apps test against, equal to what this server makes.
func TestBeaconVector(t *testing.T) {
	key := ed25519.NewKeyFromSeed(bytes.Repeat([]byte{7}, 32))
	m := &beacon{App: "lockdownchat", V: 1, ID: hex.EncodeToString(key.Public().(ed25519.PublicKey)), Name: "Café Zoë House 14", IPs: []string{"192.168.8.125", "192.168.137.1"},
		TLS: 7443, HTTP: 80, FP: strings.Repeat("ab", 32), Join: "code", Host: "lockdown.local", N: "000102030405060708090a0b0c0d0e0f"}
	m.Sig = base64.StdEncoding.EncodeToString(ed25519.Sign(key, m.payload()))
	frames := []string{}
	for _, f := range bleFrames(m) {
		frames = append(frames, hex.EncodeToString(f))
	}
	got, _ := json.MarshalIndent(obj{"beacon": m, "check": checkNumber(m.ID, m.FP), "ble": frames}, "", "  ")
	const path = "docs/beacon-vector.json"
	if os.Getenv("WRITE_VECTOR") != "" {
		os.WriteFile(path, append(got, '\n'), 0o644)
	}
	if want, err := os.ReadFile(path); err != nil || !bytes.Equal(bytes.TrimSpace(want), got) {
		t.Error("the vector differs from the code", err)
	}
}
