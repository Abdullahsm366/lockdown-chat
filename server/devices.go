package main

import (
	"bytes"
	"crypto/aes"
	"crypto/cipher"
	"crypto/ed25519"
	"crypto/hpke"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"sort"
	"strconv"
	"strings"
)

// Several devices of one person. The account is the identity of the first device, the primary. It signs a list of
// the others, and each of them signs that it agrees. No private key is on two devices.

const (
	maxDevices = 4
	linkUse    = "link"
	mergeUse   = "merge"
	moveUse    = "move"
)

// devEntry is one entry of a list. Sig is the consent of the device itself.
type devEntry struct {
	ID  string `json:"id"`
	TS  int64  `json:"ts"`
	Sig string `json:"sig"`
}

// devList is the list of an account. RK is reserved for the fingerprint of a recovery key on paper.
type devList struct {
	Acct string     `json:"acct"`
	N    uint64     `json:"n"`
	TS   int64      `json:"ts"`
	RK   string     `json:"rk"`
	Devs []devEntry `json:"devs"`
	Sig  string     `json:"sig"`
}

func consentPayload(acct, id string, ts int64) []byte {
	return []byte("LDC1-dev-in\n" + acct + "\n" + id + "\n" + strconv.FormatInt(ts, 10))
}

// consent is what a device signs to become part of an account.
func consent(acct string, dev ed25519.PrivateKey, ts int64) devEntry {
	id := hex.EncodeToString(dev.Public().(ed25519.PublicKey))
	return devEntry{id, ts, base64.StdEncoding.EncodeToString(ed25519.Sign(dev, consentPayload(acct, id, ts)))}
}

// payload does not depend on the order in which the devices came.
func (l *devList) payload() []byte {
	devs := append([]devEntry(nil), l.Devs...)
	sort.Slice(devs, func(i, j int) bool { return devs[i].ID < devs[j].ID })
	var b strings.Builder
	fmt.Fprintf(&b, "LDC1-devs\n%s\n%d\n%d\n%s\n", l.Acct, l.N, l.TS, l.RK)
	for _, d := range devs {
		fmt.Fprintf(&b, "%s,%d\n", d.ID, d.TS)
	}
	return []byte(b.String())
}

func (l *devList) sign(acct ed25519.PrivateKey) {
	l.Sig = base64.StdEncoding.EncodeToString(ed25519.Sign(acct, l.payload()))
}

func goodTime(ts int64) bool { return ts > 0 && ts <= 1<<53 }

// check verifies the form first and the signatures last, because they cost the most.
func (l *devList) check() bool {
	if l == nil {
		return false
	}
	sig := decodeKey(l.Sig, 64)
	if !hexID(l.Acct, 32) || l.N < 1 || l.N > 1<<53 || !goodTime(l.TS) || l.RK != "" && !hexID(l.RK, 32) || len(l.Devs) > maxDevices || sig == nil {
		return false
	}
	seen := map[string]bool{l.Acct: true}
	for _, d := range l.Devs {
		if !hexID(d.ID, 32) || seen[d.ID] || !goodTime(d.TS) || decodeKey(d.Sig, 64) == nil {
			return false
		}
		seen[d.ID] = true
	}
	acct, _ := hex.DecodeString(l.Acct)
	if !ed25519.Verify(acct, l.payload(), sig) {
		return false
	}
	for _, d := range l.Devs {
		id, _ := hex.DecodeString(d.ID)
		if !ed25519.Verify(id, consentPayload(l.Acct, d.ID, d.TS), decodeKey(d.Sig, 64)) {
			return false
		}
	}
	return true
}

// has tells whether id is the account or one of its devices.
func (l *devList) has(id string) bool {
	if l == nil {
		return false
	}
	if id == l.Acct {
		return true
	}
	for _, d := range l.Devs {
		if d.ID == id {
			return true
		}
	}
	return false
}

// newer tells whether l takes the place of old. Both are checked lists of one account.
// A list that changes the recovery key does not count, because nothing here can check it yet.
func (l *devList) newer(old *devList) bool {
	if old == nil {
		return true
	}
	if l.Acct != old.Acct || old.RK != "" && l.RK != old.RK {
		return false
	}
	if l.N != old.N {
		return l.N > old.N
	}
	if l.TS != old.TS {
		return l.TS > old.TS
	}
	x, y := sha256.Sum256(l.payload()), sha256.Sum256(old.payload())
	return bytes.Compare(x[:], y[:]) < 0
}

// ---- linking ----

// parts joins byte strings, each after its length, so that no two different lists give the same bytes.
func parts(label string, list ...[]byte) []byte {
	b := []byte(label)
	for _, p := range list {
		b = append(binary.BigEndian.AppendUint32(b, uint32(len(p))), p...)
	}
	return b
}

func hashParts(label string, list ...[]byte) []byte {
	h := sha256.Sum256(parts(label, list...))
	return h[:]
}

// linkReveal is the third message: what the new device committed to in the first.
type linkReveal struct {
	E  []byte `json:"e"`
	ID []byte `json:"id"`
	R  []byte `json:"r"`
}

func linkCommit(use, srv string, v linkReveal) []byte {
	return hashParts("LDC1-link-1", []byte(use), []byte(srv), v.E, v.ID, v.R)
}

func linkTranscript(use, srv string, commit, idP, rP []byte, v linkReveal) []byte {
	return hashParts("LDC1-link-2", []byte(use), []byte(srv), commit, idP, rP, v.E, v.ID, v.R)
}

func sixDigits(label string, t []byte) string {
	return fmt.Sprintf("%06d", binary.BigEndian.Uint64(hashParts(label, t))%1000000)
}

type linkKeys struct {
	KP  []byte `json:"kP"`
	KN  []byte `json:"kN"`
	Sig []byte `json:"sig"`
}

func linkPayload(t, kP, kN []byte) []byte {
	return []byte("LDC1-link\n" + hex.EncodeToString(hashParts("", t, kP, kN)))
}

// linkEnd is one side of the exchange. N is the new device and P the primary. Each step can be taken once and in
// order, and any fault ends it.
type linkEnd struct {
	use, srv     string
	new          bool
	sign         ed25519.PrivateKey
	box          hpke.PrivateKey
	want         []byte // the primary that a scanned code named
	commit       []byte
	rP, idP      []byte
	reveal       linkReveal
	t            []byte
	step         int
	tries        int
	mine, theirs cipher.AEAD
	out, in      uint64
}

var errLink = errors.New("link_failed")

const (
	linkDead = iota
	linkStart
	linkCommitted
	linkChosen
	linkShown // both have the transcript, and the digits are being typed
	linkProved
	linkOpen
)

func newLinkEnd(use, srv string, isNew bool, sign ed25519.PrivateKey) (*linkEnd, error) {
	if use != linkUse && use != mergeUse && use != moveUse || !hexID(srv, 32) {
		return nil, errLink
	}
	return &linkEnd{use: use, srv: srv, new: isNew, sign: sign, step: linkStart}, nil
}

func (l *linkEnd) at(isNew bool, step int) error {
	if l.new != isNew || l.step != step {
		return l.fail()
	}
	return nil
}

func (l *linkEnd) fail() error {
	l.step, l.box, l.mine, l.theirs = linkDead, nil, nil, nil
	return errLink
}

// Commit is the first message, from N. scanned is the account in a code that P showed, or empty.
func (l *linkEnd) Commit(scanned string) ([]byte, error) {
	if err := l.at(true, linkStart); err != nil {
		return nil, err
	}
	if scanned != "" {
		if !hexID(scanned, 32) {
			return nil, l.fail()
		}
		l.want, _ = hex.DecodeString(scanned)
	}
	box, err := boxKEM.GenerateKey()
	if err != nil {
		return nil, l.fail()
	}
	return l.commitWith(box, randomBytes(32)), nil
}

func (l *linkEnd) commitWith(box hpke.PrivateKey, r []byte) []byte {
	l.box, l.reveal = box, linkReveal{box.PublicKey().Bytes(), l.sign.Public().(ed25519.PublicKey), r}
	l.commit, l.step = linkCommit(l.use, l.srv, l.reveal), linkCommitted
	return l.commit
}

// Choose is the second message, from P: its identity and a random value.
func (l *linkEnd) Choose(commit []byte) (idP, rP []byte, err error) {
	if err := l.at(false, linkStart); err != nil {
		return nil, nil, err
	}
	if len(commit) != 32 {
		return nil, nil, l.fail()
	}
	return l.chooseWith(commit, randomBytes(32))
}

func (l *linkEnd) chooseWith(commit, r []byte) (idP, rP []byte, err error) {
	l.commit, l.idP, l.rP, l.step = bytes.Clone(commit), l.sign.Public().(ed25519.PublicKey), r, linkChosen
	return l.idP, l.rP, nil
}

// Reveal is the third message, from N.
func (l *linkEnd) Reveal(idP, rP []byte) (linkReveal, error) {
	if err := l.at(true, linkCommitted); err != nil {
		return linkReveal{}, err
	}
	if len(idP) != 32 || len(rP) != 32 || l.want != nil && !bytes.Equal(idP, l.want) || bytes.Equal(idP, l.reveal.ID) {
		return linkReveal{}, l.fail()
	}
	l.idP, l.rP = bytes.Clone(idP), bytes.Clone(rP)
	l.t, l.step = linkTranscript(l.use, l.srv, l.commit, l.idP, l.rP, l.reveal), linkShown
	return l.reveal, nil
}

// Check is P's reading of the third message.
func (l *linkEnd) Check(v linkReveal) error {
	if err := l.at(false, linkChosen); err != nil {
		return err
	}
	if len(v.E) != boxKeySize || len(v.ID) != 32 || len(v.R) != 32 || bytes.Equal(v.ID, l.idP) || subtle.ConstantTimeCompare(linkCommit(l.use, l.srv, v), l.commit) != 1 {
		return l.fail()
	}
	l.reveal = v
	l.t, l.step = linkTranscript(l.use, l.srv, l.commit, l.idP, l.rP, v), linkShown
	return nil
}

// Digits is what this side shows. N shows them at once, P only after its own check.
func (l *linkEnd) Digits() string {
	switch {
	case l.new && l.step == linkShown:
		return sixDigits("LDC1-link-sas", l.t)
	case !l.new && l.step >= linkProved:
		return sixDigits("LDC1-link-sas2", l.t)
	}
	return ""
}

// NeedsDigits tells N whether the person has to type what P shows. A scanned code already named P.
func (l *linkEnd) NeedsDigits() bool { return !l.new || l.want == nil }

// Typed takes what the person typed. After three wrong entries the attempt is over.
func (l *linkEnd) Typed(digits string) (bool, error) {
	if l.step != linkShown {
		return false, l.fail()
	}
	label := "LDC1-link-sas"
	if l.new {
		label = "LDC1-link-sas2"
	}
	digits = strings.Map(func(r rune) rune {
		switch {
		case r >= '0' && r <= '9':
			return r
		case r >= '\u0660' && r <= '\u0669':
			return r - '\u0660' + '0'
		case r >= '\u06F0' && r <= '\u06F9':
			return r - '\u06F0' + '0'
		}
		return -1
	}, digits)
	if subtle.ConstantTimeCompare([]byte(digits), []byte(sixDigits(label, l.t))) == 1 {
		l.step = linkProved
		return true, nil
	}
	if l.tries++; l.tries >= 3 {
		return false, l.fail()
	}
	return false, nil
}

// Keys is the message with the keys of the channel, from P.
func (l *linkEnd) Keys() ([]byte, error) {
	if err := l.at(false, linkProved); err != nil {
		return nil, err
	}
	pub, err := boxKEM.NewPublicKey(l.reveal.E)
	if err != nil {
		return nil, l.fail()
	}
	k := linkKeys{KP: randomBytes(32), KN: randomBytes(32)}
	k.Sig = ed25519.Sign(l.sign, linkPayload(l.t, k.KP, k.KN))
	enc, s, err := hpke.NewSender(pub, boxKDF, boxAEAD, []byte("LDC2-link"))
	if err != nil {
		return nil, l.fail()
	}
	raw, _ := json.Marshal(k)
	ct, err := s.Seal(l.t, raw)
	if err != nil {
		return nil, l.fail()
	}
	l.open(k.KP, k.KN)
	return append(enc, ct...), nil
}

// TakeKeys is N's reading of them. With a scanned code it needs no digits; otherwise they come first.
func (l *linkEnd) TakeKeys(msg []byte) error {
	if l.new && l.step == linkShown && l.want != nil {
		l.step = linkProved
	}
	if err := l.at(true, linkProved); err != nil {
		return err
	}
	if len(msg) <= encSize {
		return l.fail()
	}
	r, err := hpke.NewRecipient(msg[:encSize], l.box, boxKDF, boxAEAD, []byte("LDC2-link"))
	if err != nil {
		return l.fail()
	}
	raw, err := r.Open(l.t, msg[encSize:])
	var k linkKeys
	if err != nil || json.Unmarshal(raw, &k) != nil || len(k.KP) != 32 || len(k.KN) != 32 || !ed25519.Verify(l.idP, linkPayload(l.t, k.KP, k.KN), k.Sig) {
		return l.fail()
	}
	l.open(k.KN, k.KP)
	return nil
}

func gcm(key []byte) cipher.AEAD {
	c, _ := aes.NewCipher(key) // 32 bytes, checked by the callers
	a, _ := cipher.NewGCM(c)
	return a
}

func (l *linkEnd) open(mine, theirs []byte) {
	l.mine, l.theirs, l.box, l.step = gcm(mine), gcm(theirs), nil, linkOpen
}

func linkNonce(n uint64) []byte { return binary.BigEndian.AppendUint64(make([]byte, 4, 12), n) }

// Seal and Open carry the rest: the account, the consent and the list. The counter travels in front.
func (l *linkEnd) Seal(plain []byte) ([]byte, error) {
	if l.step != linkOpen {
		return nil, l.fail()
	}
	b := l.mine.Seal(binary.BigEndian.AppendUint64(nil, l.out), linkNonce(l.out), plain, l.t)
	l.out++
	return b, nil
}

func (l *linkEnd) Open(msg []byte) ([]byte, error) {
	if l.step != linkOpen || len(msg) < 8+16 || binary.BigEndian.Uint64(msg) != l.in {
		return nil, l.fail()
	}
	plain, err := l.theirs.Open(nil, linkNonce(l.in), msg[8:], l.t)
	if err != nil {
		return nil, l.fail()
	}
	l.in++
	return plain, nil
}
