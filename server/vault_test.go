package main

import (
	"bytes"
	"encoding/hex"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	bolt "go.etcd.io/bbolt"
)

func TestVault(t *testing.T) {
	v := newVault(randomBytes(32))
	id := hex.EncodeToString(randomBytes(32))
	msg := id + "|" + hex.EncodeToString(randomBytes(32)) + "|" + hex.EncodeToString(randomBytes(16))
	for _, k := range []string{id, msg, "settings", strings.Repeat("z", 64), strings.ToUpper(id)} {
		h := v.hide([]byte(k))
		if string(v.show(h)) != k {
			t.Fatal("round trip ", k)
		}
	}
	if !bytes.HasPrefix(v.hide([]byte(msg)), v.hide([]byte(msg[:130]))) || bytes.Contains(v.hide([]byte(msg)), []byte(id[:16])) {
		t.Fatal("prefix")
	}
	if v.open([]byte("a"), v.seal([]byte("b"), []byte("x"))) != nil {
		t.Fatal("a value that was moved opens")
	}
	key := randomBytes(32)
	code := recoveryCode(key)
	if !bytes.Equal(parseRecovery("code: "+strings.ToLower(code)+"\r\n"), key) && !bytes.Equal(parseRecovery(strings.ToLower(code)+"\r\n"), key) {
		t.Fatal(code)
	}
	if parseRecovery(strings.Replace(code, code[:1], string(recoveryLetters[(strings.Index(recoveryLetters, code[:1])+1)%32]), 1)) != nil {
		t.Fatal("a typing error passes")
	}
}

func plainStore(t *testing.T, dir, name string) *bolt.DB {
	db, err := bolt.Open(filepath.Join(dir, oldFile), 0o600, &bolt.Options{Timeout: time.Second})
	if err != nil {
		t.Fatal(err)
	}
	db.Update(func(tx *bolt.Tx) error {
		m, _ := tx.CreateBucketIfNotExists(bMeta)
		m.Put([]byte("vec"), []byte("2"))
		return m.Put([]byte("settings"), []byte(`{"seed":"`+b64(bytes.Repeat([]byte{7}, 32))+`","name":"`+name+`","netKey":"ABCD"}`))
	})
	return db
}

func TestTakeOver(t *testing.T) {
	dir := t.TempDir()
	plainStore(t, dir, "Mosque street").Close()
	os.WriteFile(filepath.Join(dir, dataFile+".new"), []byte("left by a power cut"), 0o600)
	open := func() *Store {
		t.Helper()
		s, err := openStore(dir, time.Hour)
		if err != nil {
			t.Fatal(err)
		}
		return s
	}
	s := open()
	id := s.id
	if s.set.Name != "Mosque street" {
		t.Fatal(s.set)
	}
	if _, err := bolt.Open(filepath.Join(dir, oldFile), 0o600, &bolt.Options{Timeout: 50 * time.Millisecond}); err == nil {
		t.Fatal("the earlier version can run at the same time")
	}
	s.UpdateSettings(func(x *Settings) { x.Name = "new name" })
	s.Close()
	if s = open(); s.set.Name != "new name" {
		t.Fatal("taken over twice")
	}
	s.Close()
	plainStore(t, dir, "earlier again").Close() // the earlier version came back and wrote
	if s = open(); s.set.Name != "earlier again" || s.id != id || !isFile(filepath.Join(dir, asideFile)) {
		t.Fatal(s.set.Name)
	}
	if err := s.Settle(); err != nil {
		t.Fatal(err)
	}
	s.Close()
	if isFile(filepath.Join(dir, oldFile)) || isFile(filepath.Join(dir, wipeFile)) {
		t.Fatal("not wiped")
	}
	raw, _ := os.ReadFile(filepath.Join(dir, dataFile))
	if bytes.Contains(raw, []byte("earlier again")) || bytes.Contains(raw, []byte("ABCD")) {
		t.Fatal("readable")
	}
	s = open()
	if s.id != id {
		t.Fatal("identity")
	}
	key := s.db.v.key
	s.Settle()
	s.Close()
	// Without the key nothing starts over, and the recovery code brings everything back.
	os.WriteFile(filepath.Join(dir, keyFile), []byte("plain "+hex.EncodeToString(randomBytes(32))), 0o600)
	if _, err := openStore(dir, time.Hour); !errors.Is(err, errDataKey) {
		t.Fatal("a wrong key: ", err)
	}
	os.WriteFile(filepath.Join(dir, recoveryFile), []byte(recoveryCode(randomBytes(32))), 0o600) // of another server
	if _, err := openStore(dir, time.Hour); !errors.Is(err, errDataKey) {
		t.Fatal("a wrong code: ", err)
	}
	os.Remove(filepath.Join(dir, recoveryFile))
	os.Remove(filepath.Join(dir, keyFile))
	if _, err := openStore(dir, time.Hour); !errors.Is(err, errDataKey) || isFile(filepath.Join(dir, keyFile)) {
		t.Fatal("no key: ", err)
	}
	os.WriteFile(filepath.Join(dir, recoveryFile), []byte(recoveryCode(key)), 0o600)
	if s = open(); s.id != id || isFile(filepath.Join(dir, recoveryFile)) {
		t.Fatal("recovery")
	}
	s.Close()
	if s = open(); s.id != id {
		t.Fatal("after recovery")
	}
	s.Close()
}
