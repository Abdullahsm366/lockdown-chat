package main

import (
	"crypto/ed25519"
	"encoding/base64"
	"encoding/hex"
	"strconv"
	"time"
)

// Two accounts of one person become one: From goes and becomes a device of To. Both sign it, and it counts only
// after a wait, during which either of them can stop it.

const mergeWait = 72 * time.Hour // from when this server or app first saw it

type mergeStmt struct {
	From    string `json:"from"`
	To      string `json:"to"`
	TS      int64  `json:"ts"`
	SigFrom string `json:"sigFrom"`
	SigTo   string `json:"sigTo"`
}

type mergeStop struct {
	From string `json:"from"`
	To   string `json:"to"`
	TS   int64  `json:"ts"` // of the statement
	By   string `json:"by"`
	Sig  string `json:"sig"`
}

func mergeText(label, from, to string, ts int64) []byte {
	return []byte(label + "\n" + from + "\n" + to + "\n" + strconv.FormatInt(ts, 10))
}

func signMerge(from, to ed25519.PrivateKey, ts int64) *mergeStmt {
	m := &mergeStmt{From: hex.EncodeToString(from.Public().(ed25519.PublicKey)), To: hex.EncodeToString(to.Public().(ed25519.PublicKey)), TS: ts}
	text := mergeText("LDC1-merge", m.From, m.To, ts)
	m.SigFrom, m.SigTo = base64.StdEncoding.EncodeToString(ed25519.Sign(from, text)), base64.StdEncoding.EncodeToString(ed25519.Sign(to, text))
	return m
}

// signMergeFrom is the first half of a statement, from the account that goes; signMergeTo adds the other.
func signMergeFrom(from ed25519.PrivateKey, to string, ts int64) *mergeStmt {
	m := &mergeStmt{From: hex.EncodeToString(from.Public().(ed25519.PublicKey)), To: to, TS: ts}
	m.SigFrom = base64.StdEncoding.EncodeToString(ed25519.Sign(from, mergeText("LDC1-merge", m.From, to, ts)))
	return m
}

func signMergeTo(half *mergeStmt, to ed25519.PrivateKey) *mergeStmt {
	m := *half
	m.SigTo = base64.StdEncoding.EncodeToString(ed25519.Sign(to, mergeText("LDC1-merge", m.From, m.To, m.TS)))
	if !m.check() {
		return nil
	}
	return &m
}

func (m *mergeStmt) stop(by ed25519.PrivateKey) *mergeStop {
	return &mergeStop{m.From, m.To, m.TS, hex.EncodeToString(by.Public().(ed25519.PublicKey)),
		base64.StdEncoding.EncodeToString(ed25519.Sign(by, mergeText("LDC1-merge-stop", m.From, m.To, m.TS)))}
}

func signedBy(id string, text []byte, sig string) bool {
	pub, err := hex.DecodeString(id)
	s := decodeKey(sig, 64)
	return err == nil && len(pub) == ed25519.PublicKeySize && s != nil && ed25519.Verify(pub, text, s)
}

func (m *mergeStmt) check() bool {
	if m == nil || !hexID(m.From, 32) || !hexID(m.To, 32) || m.From == m.To || !goodTime(m.TS) {
		return false
	}
	text := mergeText("LDC1-merge", m.From, m.To, m.TS)
	return signedBy(m.From, text, m.SigFrom) && signedBy(m.To, text, m.SigTo)
}

func (s *mergeStop) check() bool {
	return s != nil && hexID(s.From, 32) && hexID(s.To, 32) && s.From != s.To && goodTime(s.TS) && (s.By == s.From || s.By == s.To) &&
		signedBy(s.By, mergeText("LDC1-merge-stop", s.From, s.To, s.TS), s.Sig)
}

func (s *mergeStop) stops(m *mergeStmt) bool { return s.From == m.From && s.To == m.To && s.TS == m.TS }
