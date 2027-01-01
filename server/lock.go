package main

import (
	"bytes"
	"crypto"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/rsa"
	"crypto/sha256"
	"crypto/subtle"
	"crypto/x509"
	"encoding/base64"
	"encoding/json"
	"errors"
	"log"
	"net/http"
	"slices"
	"strings"
	"sync"
	"time"
	"unicode/utf8"

	"golang.org/x/crypto/argon2"
)

// The lock of the control page. It is off until the owner turns it on, and it only covers the page: a locked
// server goes on working, also after a power cut. It keeps out other people at this computer. It is no protection
// against someone who can change this program or its files, which whoever uses the same account can.

const (
	lockRP     = "localhost" // browsers do not allow a passkey for an address made of numbers
	pinLeast   = 6
	wordLeast  = 8
	pinMost    = 128
	maxDoors   = 8               // open pages at once
	maxBio     = 5               // passkeys: one for each browser
	sureFor    = 5 * time.Minute // after the PIN, changes to the lock need no new proof for this long
	askFor     = 3 * time.Minute // for the system's own window
	freeTries  = 5
	defaultOut = 15
)

var (
	lockWaits = []time.Duration{30 * time.Second, time.Minute, 5 * time.Minute, 15 * time.Minute}
	lockTimes = []int{5, 15, 60} // minutes without use

	errLocked   = errors.New("locked")
	errSure     = errors.New("sure") // the PIN is needed again
	errPin      = errors.New("wrong_pin")
	errPinShort = errors.New("pin_short") // a PIN is digits only
	errWord     = errors.New("word_short")
	errPinEasy  = errors.New("pin_easy")
	errWait     = errors.New("wait")
	errCode     = errors.New("wrong_code")
	errCodeSeen = errors.New("code_first")
	errBio      = errors.New("bio_failed")
	errLockBad  = errors.New("bad_request")
)

type bioKey struct {
	ID    []byte `json:"id"`
	Key   []byte `json:"key"` // PKIX
	Count uint32 `json:"count"`
}

// lockSet is stored among the encrypted data.
type lockSet struct {
	On      bool     `json:"on"`
	Word    bool     `json:"word,omitempty"` // a password, not a PIN
	Salt    []byte   `json:"salt,omitempty"`
	Hash    []byte   `json:"hash,omitempty"`
	Bio     []bioKey `json:"bio,omitempty"`
	Minutes int      `json:"minutes,omitempty"`
	Wrong   int      `json:"wrong,omitempty"`
	Until   int64    `json:"until,omitempty"` // no attempts before
}

type door struct{ used, sure time.Time }

type bioAsk struct {
	at   time.Time
	make bool // a new passkey, not a login
	door string
}

type Lock struct {
	st     *Store
	code   []byte // what the recovery code holds
	record *Record
	try    sync.Mutex // one attempt at a time
	mu     sync.Mutex
	set    lockSet
	doors  map[string]*door // by the hash of the token
	asks   map[string]bioAsk
	clock  func() time.Time
}

func newLock(st *Store, record *Record) *Lock {
	l := &Lock{st: st, code: st.db.v.key, record: record, doors: map[string]*door{}, asks: map[string]bioAsk{}, clock: time.Now}
	err := st.db.View(func(tx *Tx) error {
		raw := tx.Bucket(bMeta).Get([]byte("lock"))
		if raw == nil {
			return nil
		}
		return json.Unmarshal(raw, &l.set)
	})
	if err != nil { // stay locked: the recovery code opens it
		log.Print("lock: ", err)
		problem("error", "lock.save", err)
		l.set = lockSet{On: true}
	}
	return l
}

// save stores the new state first. The caller holds mu.
func (l *Lock) save(next lockSet) error {
	if err := l.st.db.Update(func(tx *Tx) error { return put(tx.Bucket(bMeta), []byte("lock"), next) }); err != nil {
		return err
	}
	l.set = next
	return nil
}

func doorKey(token string) string {
	sum := sha256.Sum256([]byte(token))
	return string(sum[:])
}

// since counts the time that the computer slept too, and does not go back with its clock.
func (l *Lock) since(t time.Time) time.Duration {
	n := l.clock()
	return max(n.Sub(t), n.Round(0).Sub(t.Round(0)))
}

// find gives the open door of a token. The caller holds mu.
func (l *Lock) find(token string) *door {
	k := doorKey(token)
	d := l.doors[k]
	if d != nil && l.since(d.used) >= time.Duration(l.minutes())*time.Minute {
		delete(l.doors, k)
		return nil
	}
	return d
}

func (l *Lock) minutes() int {
	if slices.Contains(lockTimes, l.set.Minutes) {
		return l.set.Minutes
	}
	return defaultOut
}

// Pass tells whether a request may go on. The page asks by itself every few seconds, so only what a person did counts as use.
func (l *Lock) Pass(token string, used bool) bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	if !l.set.On {
		return true
	}
	d := l.find(token)
	if d != nil && used {
		d.used = l.clock()
	}
	return d != nil
}

// Sure tells whether the PIN or the passkey was given a short while ago, for what would give lasting access.
func (l *Lock) Sure(token string) error {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.sure(token)
}

func (l *Lock) sure(token string) error {
	if !l.set.On {
		return nil
	}
	d := l.find(token)
	if d == nil {
		return errLocked
	}
	if l.since(d.sure) > sureFor {
		return errSure
	}
	return nil
}

// enter opens a door, or makes the present one sure. The caller holds mu.
func (l *Lock) enter(token string) string {
	t := l.clock()
	if d := l.find(token); d != nil {
		d.used, d.sure = t, t
		return token
	}
	if len(l.doors) >= maxDoors {
		var old string
		for k, d := range l.doors {
			if old == "" || d.used.Before(l.doors[old].used) {
				old = k
			}
		}
		delete(l.doors, old)
	}
	raw := make([]byte, 32)
	rand.Read(raw)
	token = base64.RawURLEncoding.EncodeToString(raw)
	l.doors[doorKey(token)] = &door{t, t}
	return token
}

func (l *Lock) Leave(token string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	delete(l.doors, doorKey(token))
}

// ---- PIN ----

// plainPin turns digits of other scripts into 0-9, so that the keyboard's language does not matter.
func plainPin(s string) string {
	return strings.Map(func(r rune) rune {
		for _, zero := range []rune{0x660, 0x6F0, 0x966} {
			if r >= zero && r <= zero+9 {
				return '0' + r - zero
			}
		}
		return r
	}, s)
}

func checkPin(s string, word bool) error {
	r := []rune(s)
	if word && (!utf8.ValidString(s) || len(r) < wordLeast || len(r) > pinMost) {
		return errWord
	}
	if !word && (len(r) < pinLeast || len(r) > pinMost || strings.Trim(s, "0123456789") != "") {
		return errPinShort
	}
	step := r[1] - r[0]
	line := step >= -1 && step <= 1
	for i := 2; i < len(r); i++ {
		line = line && r[i]-r[i-1] == step
	}
	for p := 1; p <= len(r)/2; p++ { // 121212, 123123
		same := true
		for i := p; i < len(r) && same; i++ {
			same = r[i] == r[i-p]
		}
		line = line || same
	}
	if line || slices.Contains([]string{"password", "passwort", "password1", "qwerty", "qwertyuiop", "azerty", "1234567890", "0987654321", "112233", "123321", "lockdown"}, strings.ToLower(s)) {
		return errPinEasy
	}
	return nil
}

func hashPin(pin string, salt []byte) []byte {
	return argon2.IDKey([]byte(pin), salt, 2, 19*1024, 1, 32)
}

// wait is the time until the next attempt. The caller holds mu.
func (l *Lock) wait() time.Duration {
	if l.set.Wrong < freeTries {
		return 0
	}
	most := lockWaits[min(l.set.Wrong-freeTries, len(lockWaits)-1)]
	if left := time.UnixMilli(l.set.Until).Sub(l.clock()); left <= most {
		return max(0, left)
	}
	next := l.set // the clock was set back: the wait starts again, and does not last until the clock has caught up
	next.Until = l.clock().Add(most).UnixMilli()
	if err := l.save(next); err != nil {
		log.Print("lock: ", err)
		problem("error", "lock.save", err)
		l.set = next
	}
	return most
}

// Try checks the PIN. A wrong one is written down before the answer, so that ending the program does not give new attempts.
func (l *Lock) Try(token, pin string) (string, error) {
	pin = plainPin(pin)
	l.try.Lock()
	defer l.try.Unlock()
	l.mu.Lock()
	set, wait := l.set, l.wait()
	l.mu.Unlock()
	if !set.On {
		return "", errLockBad
	}
	if wait > 0 {
		return "", errWait
	}
	right := len(set.Hash) == 32 && len(pin) <= 4*pinMost && subtle.ConstantTimeCompare(hashPin(pin, set.Salt), set.Hash) == 1
	l.mu.Lock()
	defer l.mu.Unlock()
	if !l.set.On || !bytes.Equal(l.set.Hash, set.Hash) {
		return "", errLockBad // changed meanwhile
	}
	next := l.set
	if !right {
		next.Wrong++
		if next.Wrong >= freeTries {
			next.Until = l.clock().Add(lockWaits[min(next.Wrong-freeTries, len(lockWaits)-1)]).UnixMilli()
		}
		if err := l.save(next); err != nil {
			return "", err
		}
		l.record.Add(Line{Kind: "lock_wrong"})
		return "", errPin
	}
	if next.Wrong > 0 {
		next.Wrong, next.Until = 0, 0
		if err := l.save(next); err != nil {
			return "", err
		}
	}
	return l.enter(token), nil
}

// SetPin turns the lock on, or changes the PIN or password. Other open pages are closed.
func (l *Lock) SetPin(token, pin string, word bool) (string, error) {
	pin = plainPin(pin)
	if err := checkPin(pin, word); err != nil {
		return "", err
	}
	if !l.st.Settings().CodeSeen {
		return "", errCodeSeen
	}
	if err := l.Sure(token); err != nil {
		return "", err
	}
	l.try.Lock()
	defer l.try.Unlock()
	salt := make([]byte, 16)
	rand.Read(salt)
	hash := hashPin(pin, salt)
	l.mu.Lock()
	defer l.mu.Unlock()
	if err := l.sure(token); err != nil {
		return "", err
	}
	next, kind := l.set, "lock_pin"
	if !next.On {
		next, kind = lockSet{On: true, Minutes: defaultOut}, "lock_on"
	}
	next.Word, next.Salt, next.Hash, next.Wrong, next.Until = word, salt, hash, 0, 0
	if err := l.save(next); err != nil {
		return "", err
	}
	clear(l.doors)
	l.record.Add(Line{Kind: kind})
	return l.enter(""), nil
}

// open forgets the PIN and the passkeys. The caller holds mu.
func (l *Lock) open(kind string) error {
	if err := l.save(lockSet{}); err != nil {
		return err
	}
	clear(l.doors)
	clear(l.asks)
	l.record.Add(Line{Kind: kind})
	return nil
}

func (l *Lock) Off(token string) error {
	l.mu.Lock()
	defer l.mu.Unlock()
	if err := l.sure(token); err != nil || !l.set.On {
		return err
	}
	return l.open("lock_off")
}

// Rescue turns the lock off with the recovery code. The code is a 256-bit key, so guessing it needs no limit.
func (l *Lock) Rescue(code string) error {
	key := parseRecovery(strings.ToUpper(plainPin(code)))
	if key == nil || subtle.ConstantTimeCompare(key, l.code) != 1 {
		return errCode
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	if !l.set.On {
		return nil
	}
	return l.open("lock_rescued")
}

func (l *Lock) After(token string, minutes int) error {
	if !slices.Contains(lockTimes, minutes) {
		return errLockBad
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	if !l.set.On {
		return errLockBad
	}
	if l.find(token) == nil {
		return errLocked
	}
	if minutes > l.minutes() {
		if err := l.sure(token); err != nil {
			return err
		}
	}
	next := l.set
	next.Minutes = minutes
	return l.save(next)
}

// ---- face or fingerprint: a passkey of this computer ----

// bioIn is what the browser gives back.
type bioIn struct {
	ID     []byte `json:"id"`
	Client []byte `json:"client"`
	Auth   []byte `json:"auth"`
	Sig    []byte `json:"sig"`
	Key    []byte `json:"key"`
}

// Ask starts a new passkey, or a login with one.
func (l *Lock) Ask(token string, fresh bool) (obj, error) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if !l.set.On {
		return nil, errLockBad
	}
	if fresh {
		if err := l.sure(token); err != nil {
			return nil, err
		}
	} else if len(l.set.Bio) == 0 {
		return nil, errLockBad
	}
	t := l.clock()
	for k, a := range l.asks {
		if l.since(a.at) > askFor {
			delete(l.asks, k)
		}
	}
	if len(l.asks) >= 20 {
		for k := range l.asks {
			delete(l.asks, k)
			break
		}
	}
	raw := make([]byte, 32)
	rand.Read(raw)
	a := bioAsk{at: t, make: fresh}
	if fresh {
		a.door = doorKey(token)
	}
	l.asks[string(raw)] = a
	ids := [][]byte{}
	for _, b := range l.set.Bio {
		ids = append(ids, b.ID)
	}
	return obj{"challenge": raw, "ids": ids}, nil
}

// proof checks what a login and a new passkey have in common, and uses up the question. The caller holds mu.
func (l *Lock) proof(in bioIn, kind, host string) (ask bioAsk, count uint32, err error) {
	var c struct {
		Type      string `json:"type"`
		Challenge string `json:"challenge"`
		Origin    string `json:"origin"`
		Cross     bool   `json:"crossOrigin"`
	}
	if json.Unmarshal(in.Client, &c) != nil {
		return ask, 0, errBio
	}
	raw, err := base64.RawURLEncoding.DecodeString(c.Challenge)
	ask, ok := l.asks[string(raw)]
	delete(l.asks, string(raw))
	name, _, _ := strings.Cut(host, ":")
	rp := sha256.Sum256([]byte(lockRP))
	const present, verified = 1, 4
	if err != nil || !ok || l.since(ask.at) > askFor || c.Type != kind || c.Cross || name != lockRP || c.Origin != "http://"+host ||
		len(in.Auth) < 37 || !bytes.Equal(in.Auth[:32], rp[:]) || in.Auth[32]&present == 0 || in.Auth[32]&verified == 0 {
		return ask, 0, errBio
	}
	return ask, uint32(in.Auth[33])<<24 | uint32(in.Auth[34])<<16 | uint32(in.Auth[35])<<8 | uint32(in.Auth[36]), nil
}

func bioPublic(der []byte) (any, error) {
	k, err := x509.ParsePKIXPublicKey(der)
	if err != nil {
		return nil, errBio
	}
	switch k := k.(type) {
	case *ecdsa.PublicKey:
		if k.Curve == elliptic.P256() {
			return k, nil
		}
	case *rsa.PublicKey:
		if n := k.N.BitLen(); n >= 2048 && n <= 4096 {
			return k, nil
		}
	}
	return nil, errBio
}

func (l *Lock) AddBio(token string, in bioIn, host string) error {
	l.mu.Lock()
	defer l.mu.Unlock()
	if err := l.sure(token); err != nil {
		return err
	}
	ask, count, err := l.proof(in, "webauthn.create", host)
	if err != nil {
		return err
	}
	if _, err := bioPublic(in.Key); err != nil {
		return err
	}
	// The passkey's id is in the signed part too: 16 bytes of the maker, two of length, the id.
	if !l.set.On || !ask.make || ask.door != doorKey(token) || len(in.ID) == 0 || len(in.ID) > 1023 || len(in.Auth) < 55+len(in.ID) || in.Auth[32]&0x40 == 0 ||
		int(in.Auth[53])<<8|int(in.Auth[54]) != len(in.ID) || !bytes.Equal(in.Auth[55:55+len(in.ID)], in.ID) {
		return errBio
	}
	next := l.set
	next.Bio = slices.DeleteFunc(slices.Clone(next.Bio), func(b bioKey) bool { return bytes.Equal(b.ID, in.ID) })
	if len(next.Bio) >= maxBio {
		next.Bio = next.Bio[1:]
	}
	next.Bio = append(next.Bio, bioKey{in.ID, in.Key, count})
	if err := l.save(next); err != nil {
		return err
	}
	l.record.Add(Line{Kind: "lock_bio_on"})
	return nil
}

func (l *Lock) DropBio(token string) error {
	l.mu.Lock()
	defer l.mu.Unlock()
	if err := l.sure(token); err != nil {
		return err
	}
	if len(l.set.Bio) == 0 {
		return nil
	}
	next := l.set
	next.Bio = nil
	if err := l.save(next); err != nil {
		return err
	}
	l.record.Add(Line{Kind: "lock_bio_off"})
	return nil
}

// TryBio opens the page with a passkey. It cannot be guessed, so the wait after wrong PINs does not hold it up.
func (l *Lock) TryBio(token string, in bioIn, host string) (string, error) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if !l.set.On {
		return "", errLockBad
	}
	ask, count, err := l.proof(in, "webauthn.get", host)
	i := slices.IndexFunc(l.set.Bio, func(b bioKey) bool { return bytes.Equal(b.ID, in.ID) })
	if err != nil || ask.make || i < 0 {
		return "", errBio
	}
	key, err := bioPublic(l.set.Bio[i].Key)
	if err != nil {
		return "", err
	}
	sum := sha256.Sum256(in.Client)
	sum = sha256.Sum256(append(bytes.Clone(in.Auth), sum[:]...))
	good := false
	switch k := key.(type) {
	case *ecdsa.PublicKey:
		good = ecdsa.VerifyASN1(k, sum[:], in.Sig)
	case *rsa.PublicKey:
		good = rsa.VerifyPKCS1v15(k, crypto.SHA256, sum[:], in.Sig) == nil
	}
	if had := l.set.Bio[i].Count; !good || (had > 0 || count > 0) && count <= had {
		return "", errBio
	}
	if count != l.set.Bio[i].Count {
		next := l.set
		next.Bio = slices.Clone(next.Bio)
		next.Bio[i].Count = count
		if err := l.save(next); err != nil {
			return "", err
		}
	}
	return l.enter(token), nil
}

// ---- requests ----

func lockToken(r *http.Request) string { return r.Header.Get("X-LDC-Key") }

// unlocked is for everything on the control page that shows or changes something.
func (a *App) unlocked(next http.HandlerFunc) http.HandlerFunc {
	return a.localOnly(func(w http.ResponseWriter, r *http.Request) {
		if !a.lock.Pass(lockToken(r), r.Header.Get("X-LDC-Used") == "1") {
			http.Error(w, errLocked.Error(), http.StatusUnauthorized)
			return
		}
		next(w, r)
	})
}

// View says how the page can be opened.
func (l *Lock) View(token string) obj {
	l.mu.Lock()
	defer l.mu.Unlock()
	return obj{"on": l.set.On, "open": !l.set.On || l.find(token) != nil, "word": l.set.Word, "bio": len(l.set.Bio) > 0, "minutes": l.minutes(), "wait": int((l.wait() + time.Second - 1) / time.Second)}
}

// lockView is for anyone at this computer.
func (a *App) lockView(w http.ResponseWriter, r *http.Request) {
	v := a.lock.View(lockToken(r))
	v["name"] = a.st.Settings().PublicName()
	reply(w, v)
}

func (a *App) lockAction(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Pin     string `json:"pin"`
		Code    string `json:"code"`
		Word    bool   `json:"word"`
		New     bool   `json:"new"`
		Minutes int    `json:"minutes"`
		Bio     bioIn  `json:"bio"`
	}
	if json.NewDecoder(http.MaxBytesReader(w, r.Body, 16<<10)).Decode(&in) != nil {
		http.Error(w, "bad json", http.StatusBadRequest)
		return
	}
	l, token, out := a.lock, lockToken(r), obj{"ok": true}
	var err error
	key := func(t string, e error) {
		if err = e; e == nil {
			out["key"] = t
		}
	}
	switch r.PathValue("action") {
	case "open":
		key(l.Try(token, in.Pin))
	case "open.bio":
		key(l.TryBio(token, in.Bio, r.Host))
	case "ask":
		var o obj
		if o, err = l.Ask(token, in.New); err == nil {
			out = o
		}
	case "rescue":
		err = l.Rescue(in.Code)
	case "leave":
		l.Leave(token)
	case "pin":
		key(l.SetPin(token, in.Pin, in.Word))
	case "off":
		err = l.Off(token)
	case "bio.on":
		err = l.AddBio(token, in.Bio, r.Host)
	case "bio.off":
		err = l.DropBio(token)
	case "after":
		err = l.After(token, in.Minutes)
	default:
		http.NotFound(w, r)
		return
	}
	switch {
	case err == nil:
		reply(w, out)
	case errors.Is(err, errLocked):
		http.Error(w, err.Error(), http.StatusUnauthorized)
	case slices.ContainsFunc([]error{errSure, errPin, errPinShort, errWord, errPinEasy, errWait, errCode, errCodeSeen, errBio, errLockBad}, func(e error) bool { return errors.Is(err, e) }):
		http.Error(w, err.Error(), http.StatusBadRequest)
	default:
		log.Print("lock: ", err)
		problem("error", "lock.save", err)
		http.Error(w, "internal", http.StatusInternalServerError)
	}
}
