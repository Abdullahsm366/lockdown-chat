package main

import (
	"bytes"
	"crypto/ed25519"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/base64"
	"encoding/binary"
	"encoding/hex"
	"fmt"
	"strconv"
	"strings"
	"unicode"
)

// Card is a person's identity: the public key is the identity, and the owner signs the rest,
// so no server or relaying phone can change a name or an encryption key.
type Card struct {
	SignKey string `json:"signKey"`
	BoxKey  string `json:"boxKey"`
	Name    string `json:"name"`
	TS      int64  `json:"ts"`
	Sig     string `json:"sig"`
}

func cardPayload(c Card) []byte {
	return []byte("LDC1-card\n" + c.BoxKey + "\n" + strconv.FormatInt(c.TS, 10) + "\n" + c.Name)
}

// check returns the public key, or nil if the card is malformed or not signed by its owner.
func (c Card) check() ed25519.PublicKey {
	sk, sig := decodeKey(c.SignKey, 32), decodeKey(c.Sig, 64)
	if sk == nil || sig == nil || decodeKey(c.BoxKey, boxKeySize) == nil || c.TS <= 0 || c.TS > 1<<53 || c.Name == "" || cleanName(c.Name) != c.Name {
		return nil
	}
	if !ed25519.Verify(sk, cardPayload(c), sig) {
		return nil
	}
	return sk
}

// authPayloadTLS also names the certificate the phone sees, so the signature is good on that connection only.
func authPayloadTLS(serverID, nonce, fp string) []byte {
	return []byte("LDC1-auth-tls\n" + serverID + "\n" + nonce + "\n" + fp)
}

func authPayload(serverID, nonce string) []byte {
	return []byte("LDC1-auth\n" + serverID + "\n" + nonce)
}

func mac(key, msg string) string {
	m := hmac.New(sha256.New, []byte(key))
	m.Write([]byte(msg))
	return hex.EncodeToString(m.Sum(nil))
}

func joinProof(nonce, code, signKey string) string {
	return mac(code, "LDC1-join\n"+nonce+"\n"+signKey)
}

// safetyNumber is what two people compare to be sure no one swapped their keys.
func safetyNumber(a, b []byte) string {
	if bytes.Compare(a, b) > 0 {
		a, b = b, a
	}
	h := sha256.Sum256(append(append([]byte("LDC1-safety"), a...), b...))
	out := make([]string, 6)
	for i := range out {
		out[i] = fmt.Sprintf("%05d", binary.BigEndian.Uint32(h[4*i:])%100000)
	}
	return strings.Join(out, " ")
}

func cleanName(s string) string {
	s = strings.Map(func(r rune) rune {
		if unicode.IsControl(r) || unicode.In(r, unicode.Cf) {
			return -1
		}
		return r
	}, s)
	r := []rune(strings.TrimSpace(s))
	if len(r) > 40 {
		r = []rune(strings.TrimSpace(string(r[:40])))
	}
	return string(r)
}

func decodeKey(s string, n int) []byte {
	b, err := base64.StdEncoding.DecodeString(s)
	if err != nil || len(b) != n {
		return nil
	}
	return b
}
