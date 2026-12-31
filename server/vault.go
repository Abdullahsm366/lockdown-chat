package main

import (
	"bytes"
	"crypto/aes"
	"crypto/cipher"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/base32"
	"encoding/hex"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"

	bolt "go.etcd.io/bbolt"
)

// The database is encrypted entry by entry. A value is sealed with AES-256-GCM together with its place, so that
// it cannot be moved to another one. A person's or server's id inside a key is encrypted so that the same id gives
// the same bytes (as in SIV), because entries are looked up by it. Numbers, sizes and times of change stay visible.

const (
	keyFile      = "data.key"
	recoveryFile = "recovery.txt"
	hiddenID     = 16 + 32
)

var errDataKey = errors.New("the key of the stored data cannot be opened")

type vault struct {
	key  []byte
	aead cipher.AEAD
	mac  []byte
	ctr  cipher.Block
}

func newVault(key []byte) *vault {
	sub := func(use string) []byte {
		h := hmac.New(sha256.New, key)
		h.Write([]byte("LDC1-disk\n" + use))
		return h.Sum(nil)
	}
	block := func(k []byte) cipher.Block {
		b, err := aes.NewCipher(k)
		if err != nil {
			panic(err)
		}
		return b
	}
	aead, err := cipher.NewGCM(block(sub("values")))
	if err != nil {
		panic(err)
	}
	return &vault{key: key, aead: aead, mac: sub("id mac"), ctr: block(sub("ids"))}
}

func (v *vault) seal(place, plain []byte) []byte {
	n := randomBytes(v.aead.NonceSize())
	return v.aead.Seal(n, n, plain, place)
}

func (v *vault) open(place, sealed []byte) []byte {
	n := v.aead.NonceSize()
	if len(sealed) < n {
		return nil
	}
	out, err := v.aead.Open([]byte{}, sealed[:n], sealed[n:], place)
	if err != nil {
		return nil
	}
	return out
}

func (v *vault) hideID(out, id []byte) []byte {
	h := hmac.New(sha256.New, v.mac)
	h.Write(id)
	iv := h.Sum(nil)[:16]
	body := make([]byte, 32)
	cipher.NewCTR(v.ctr, iv).XORKeyStream(body, id)
	return append(append(out, iv...), body...)
}

func (v *vault) showID(in []byte) string {
	body := make([]byte, 32)
	cipher.NewCTR(v.ctr, in[:16]).XORKeyStream(body, in[16:hiddenID])
	return hex.EncodeToString(body)
}

// hide turns the ids of a key into ciphertext: "id", "id|id|" (the start of one) and "id|id|message".
func (v *vault) hide(k []byte) []byte {
	if len(k) != 64 && len(k) != 130 && len(k) != 162 {
		return k
	}
	raw := make([]byte, 0, 80)
	for _, p := range bytes.Split(k, []byte("|")) {
		b, err := hex.AppendDecode(nil, p)
		if err != nil || !bytes.Equal(hex.AppendEncode(nil, b), p) {
			return k // not an id
		}
		raw = append(raw, b...)
	}
	switch {
	case len(k) == 64 && len(raw) == 32:
		return v.hideID(nil, raw)
	case len(raw) == 64 || len(raw) == 80:
		return append(v.hideID(v.hideID(nil, raw[:32]), raw[32:64]), raw[64:]...)
	}
	return k
}

func (v *vault) show(k []byte) []byte {
	switch len(k) {
	case hiddenID:
		return []byte(v.showID(k))
	case 2*hiddenID + 16:
		return []byte(v.showID(k) + "|" + v.showID(k[hiddenID:]) + "|" + hex.EncodeToString(k[2*hiddenID:]))
	}
	return append([]byte(nil), k...)
}

// DB, Tx, Bucket and Cursor are those of bbolt, with everything encrypted on the way.
type DB struct {
	*bolt.DB
	v *vault
}

type Tx struct {
	*bolt.Tx
	v *vault
}

type Bucket struct {
	b    *bolt.Bucket
	v    *vault
	name []byte // the path, as part of each value's place
}

type Cursor struct {
	c *bolt.Cursor
	b *Bucket
}

func (d *DB) Update(f func(*Tx) error) error {
	return d.DB.Update(func(t *bolt.Tx) error { return f(&Tx{t, d.v}) })
}

func (d *DB) View(f func(*Tx) error) error {
	return d.DB.View(func(t *bolt.Tx) error { return f(&Tx{t, d.v}) })
}

func (t *Tx) wrap(b *bolt.Bucket, name []byte) *Bucket {
	if b == nil {
		return nil
	}
	return &Bucket{b, t.v, append([]byte(nil), name...)}
}

func (t *Tx) Bucket(name []byte) *Bucket { return t.wrap(t.Tx.Bucket(name), name) }

func (t *Tx) CreateBucketIfNotExists(name []byte) (*Bucket, error) {
	b, err := t.Tx.CreateBucketIfNotExists(name)
	return t.wrap(b, name), err
}

func (b *Bucket) place(k []byte) []byte {
	return append(fmt.Appendf(nil, "%d %d ", len(b.name), len(k)), append(append([]byte(nil), b.name...), k...)...)
}

func (b *Bucket) inner(k []byte, x *bolt.Bucket) *Bucket {
	if x == nil {
		return nil
	}
	return &Bucket{x, b.v, append(append(append([]byte(nil), b.name...), '/'), k...)}
}

func (b *Bucket) Bucket(name []byte) *Bucket {
	k := b.v.hide(name)
	return b.inner(k, b.b.Bucket(k))
}

func (b *Bucket) CreateBucketIfNotExists(name []byte) (*Bucket, error) {
	k := b.v.hide(name)
	x, err := b.b.CreateBucketIfNotExists(k)
	return b.inner(k, x), err
}

func (b *Bucket) value(k, raw []byte) []byte {
	if raw == nil {
		return nil
	}
	return b.v.open(b.place(k), raw)
}

func (b *Bucket) Get(k []byte) []byte {
	k = b.v.hide(k)
	return b.value(k, b.b.Get(k))
}

func (b *Bucket) Put(k, val []byte) error {
	k = b.v.hide(k)
	return b.b.Put(k, b.v.seal(b.place(k), val))
}

func (b *Bucket) Delete(k []byte) error         { return b.b.Delete(b.v.hide(k)) }
func (b *Bucket) NextSequence() (uint64, error) { return b.b.NextSequence() }
func (b *Bucket) Sequence() uint64              { return b.b.Sequence() }
func (b *Bucket) SetSequence(n uint64) error    { return b.b.SetSequence(n) }
func (b *Bucket) Stats() bolt.BucketStats       { return b.b.Stats() }
func (b *Bucket) Cursor() *Cursor               { return &Cursor{b.b.Cursor(), b} }

func (b *Bucket) ForEach(f func(k, v []byte) error) error {
	return b.b.ForEach(func(k, v []byte) error { return f(b.v.show(k), b.value(k, v)) })
}

// Keys is ForEach for when the values are not needed.
func (b *Bucket) Keys(f func(k []byte)) {
	b.b.ForEach(func(k, _ []byte) error { f(b.v.show(k)); return nil })
}

func (b *Bucket) ForEachBucket(f func(k []byte) error) error {
	return b.b.ForEachBucket(func(k []byte) error { return f(b.v.show(k)) })
}

func (c *Cursor) out(k, v []byte) ([]byte, []byte) {
	if k == nil {
		return nil, nil
	}
	return c.b.v.show(k), c.b.value(k, v)
}

func (c *Cursor) First() ([]byte, []byte) { return c.out(c.c.First()) }
func (c *Cursor) Last() ([]byte, []byte)  { return c.out(c.c.Last()) }
func (c *Cursor) Next() ([]byte, []byte)  { return c.out(c.c.Next()) }
func (c *Cursor) Prev() ([]byte, []byte)  { return c.out(c.c.Prev()) }

// Seek works for numbers. Ids are not in order any more; for those, use Has.
func (c *Cursor) Seek(k []byte) ([]byte, []byte) { return c.out(c.c.Seek(k)) }

// Has tells whether a key begins with "id|id|".
func (b *Bucket) Has(prefix string) bool {
	p := b.v.hide([]byte(prefix))
	k, _ := b.b.Cursor().Seek(p)
	return k != nil && bytes.HasPrefix(k, p)
}

// ---- the key ----

const recoveryLetters = "ABCDEFGHJKMNPQRSTVWXYZ0123456789"

var recoveryCoding = base32.NewEncoding(recoveryLetters).WithPadding(base32.NoPadding)

func recoverySum(key []byte) []byte {
	sum := sha256.Sum256(append([]byte("LDC1-recovery\n"), key...))
	return sum[:3]
}

// recoveryCode is the key in letters, with a check at the end, in groups of four.
func recoveryCode(key []byte) string {
	s := recoveryCoding.EncodeToString(append(append([]byte(nil), key...), recoverySum(key)...))
	out := []string{}
	for ; s != ""; s = s[4:] {
		out = append(out, s[:4])
	}
	return strings.Join(out, "-")
}

func parseRecovery(text string) []byte {
	text = strings.NewReplacer("O", "0", "I", "1", "L", "1").Replace(strings.ToUpper(text))
	raw, err := recoveryCoding.DecodeString(strings.Map(func(r rune) rune {
		if strings.ContainsRune(recoveryLetters, r) {
			return r
		}
		return -1
	}, text))
	if err != nil || len(raw) != 35 || !bytes.Equal(recoverySum(raw[:32]), raw[32:]) {
		return nil
	}
	return raw[:32]
}

// writeWhole replaces a file so that a power cut leaves either the old or the new one.
func writeWhole(path string, raw []byte) error {
	f, err := os.OpenFile(path+".tmp", os.O_CREATE|os.O_TRUNC|os.O_WRONLY, 0o600)
	if err != nil {
		return err
	}
	_, err = f.Write(raw)
	err = errors.Join(err, f.Sync(), f.Close())
	if err == nil {
		err = os.Rename(path+".tmp", path)
	}
	return err
}

// dataKey reads the key, or makes one when there is no encrypted data yet. A recovery code in the folder goes first.
// The caller calls done once the data has opened.
func dataKey(dir string, fresh bool) (key []byte, done func() error, err error) {
	path, rescue := filepath.Join(dir, keyFile), filepath.Join(dir, recoveryFile)
	if text, rerr := os.ReadFile(rescue); rerr == nil {
		if key = parseRecovery(string(text)); key != nil {
			return key, func() error { return errors.Join(saveKey(path, key), wipe(rescue)) }, nil
		}
		return nil, nil, fmt.Errorf("the recovery code in %s has a typing error", rescue)
	}
	done = func() error { return nil }
	raw, err := os.ReadFile(path)
	if err == nil {
		if key, err = parseKey(raw); err == nil {
			return key, done, nil
		}
	} else if !errors.Is(err, os.ErrNotExist) {
		return nil, nil, err
	}
	if !fresh {
		return nil, nil, fmt.Errorf("%w (%v)", errDataKey, err)
	}
	key = randomBytes(32)
	return key, done, saveKey(path, key)
}

// parseKey reads the content of a key file.
func parseKey(raw []byte) ([]byte, error) {
	how, rest, _ := strings.Cut(strings.TrimSpace(string(raw)), " ")
	key, err := hex.DecodeString(rest)
	switch {
	case err != nil || how == "plain":
	case how == keyGuard:
		key, err = unguard(key)
	default:
		err = errors.New("the key belongs to another kind of system")
	}
	if err == nil && len(key) != 32 {
		err = errors.New("the key has the wrong length")
	}
	return key, err
}

// keyHelp tells the owner what to do when the data does not open.
func keyHelp(dir string) string {
	return "Write the recovery code of this server in a file named " + recoveryFile + " and put it in this folder, then start the program again:\n" + dir
}

func saveKey(path string, key []byte) error {
	how, kept := keyGuard, []byte(nil)
	var err error
	if how != "plain" {
		if kept, err = guard(key); err != nil {
			return err
		}
	} else {
		kept = key
	}
	return writeWhole(path, []byte(how+" "+hex.EncodeToString(kept)+"\n"))
}
