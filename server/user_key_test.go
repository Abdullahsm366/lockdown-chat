package main

import (
	"bytes"
	"crypto/ed25519"
	"errors"
	"os"
	"path/filepath"
	"testing"
	"time"

	bolt "go.etcd.io/bbolt"
)

// earlierUser makes the folder of a program up to 0.10.0, where one key served for the data and the account.
func earlierUser(t *testing.T) (dir string, seed []byte, id string) {
	t.Helper()
	dir = t.TempDir()
	u := startUser(t, dir, "Anna")
	u.says("room", "from before")
	u.cancel()
	id, seed = u.id, u.sign.Seed()
	key, err := readKey(filepath.Join(dir, userKeyFile))
	if err != nil {
		t.Fatal(err)
	}
	from, _ := openBolt(filepath.Join(dir, userFile))
	to, err := bolt.Open(filepath.Join(dir, userFileOld), 0o600, nil)
	if err != nil {
		t.Fatal(err)
	}
	old := &DB{to, newVault(seed)}
	if err := errors.Join(copyUser(&DB{from, newVault(key)}, old), old.Update(func(tx *Tx) error { return tx.Bucket(bMeta).Delete([]byte("seed")) }), saveKey(filepath.Join(dir, keyFile), seed)); err != nil {
		t.Fatal(err)
	}
	from.Close()
	to.Close()
	os.Remove(filepath.Join(dir, userFile))
	os.Remove(filepath.Join(dir, userKeyFile))
	return dir, seed, id
}

func names(t *testing.T, dir string) (out []string) {
	list, err := os.ReadDir(dir)
	if err != nil {
		t.Fatal(err)
	}
	for _, f := range list {
		out = append(out, f.Name())
	}
	return out
}

func sameUser(t *testing.T, dir, id string) {
	t.Helper()
	u, err := openUser(dir, nil, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer u.Close()
	if u.id != id || u.set.Name != "Anna" || len(u.msgs) != 1 || u.msgs[0].Text != "from before" {
		t.Fatal("not the same account: ", u.id, u.set.Name, len(u.msgs))
	}
}

// prove makes the old data look as if this version had opened it long ago.
func prove(t *testing.T, dir string, seed []byte) {
	t.Helper()
	raw, err := openBolt(filepath.Join(dir, userFileOld))
	if err != nil {
		t.Fatal(err)
	}
	defer raw.Close()
	if err := (&DB{raw, newVault(seed)}).Update(func(tx *Tx) error {
		return put(tx.Bucket(bMeta), []byte("first"), now()-time.Hour.Milliseconds())
	}); err != nil {
		t.Fatal(err)
	}
}

func TestUserKeyIsSeparated(t *testing.T) {
	dir, seed, id := earlierUser(t)
	for range 2 { // an update that is taken back finds its data
		sameUser(t, dir, id)
		if !isFile(filepath.Join(dir, userFileOld)) || isFile(filepath.Join(dir, userFile)) {
			t.Fatal("moved before the trial was over: ", names(t, dir))
		}
	}
	prove(t, dir, seed)
	for range 2 {
		sameUser(t, dir, id)
		if got := names(t, dir); len(got) != 2 || got[0] != userKeyFile || got[1] != userFile {
			t.Fatal(got)
		}
	}
	if ok, _ := opens(filepath.Join(dir, userFile), seed); ok {
		t.Fatal("the key of the account still opens the data")
	}
}

func copyDir(t *testing.T, from string) string {
	t.Helper()
	to := t.TempDir()
	for _, n := range names(t, from) {
		b, err := os.ReadFile(filepath.Join(from, n))
		if err == nil {
			err = os.WriteFile(filepath.Join(to, n), b, 0o600)
		}
		if err != nil {
			t.Fatal(err)
		}
	}
	return to
}

// TestUserKeyPowerCut stops the copy at each step, by building the files that each step leaves behind.
func TestUserKeyPowerCut(t *testing.T) {
	first, seed, id := earlierUser(t)
	prove(t, first, seed)
	done := copyDir(t, first)
	sameUser(t, done, id)
	second := copyDir(t, done)
	newSeed := randomBytes(32)
	key, _ := readKey(filepath.Join(second, userKeyFile))
	if err := reseal(second, userFile, key, func(tx *Tx) error { return putSeed(tx, newSeed) }); err != nil {
		t.Fatal(err)
	}
	newID := idOf(ed25519.NewKeyFromSeed(newSeed))
	sameUser(t, second, newID)

	at := func(dir, name string) string { return filepath.Join(dir, name) }
	put := func(dir, name, from, as string) {
		b, err := os.ReadFile(at(from, as))
		if err == nil {
			err = os.WriteFile(at(dir, name), b, 0o600)
		}
		if err != nil {
			t.Fatal(err)
		}
	}
	for _, c := range []struct {
		name  string
		from  string // the folder before
		to    string // the folder after
		id    string
		steps func(dir, to string)
	}{
		{"first: only the key", first, done, id, func(d, to string) { put(d, userKeyFile+nextExt, to, userKeyFile) }},
		{"first: half a copy", first, done, id, func(d, to string) {
			put(d, userKeyFile+nextExt, to, userKeyFile)
			os.WriteFile(at(d, userFile+nextExt), []byte("half"), 0o600)
		}},
		{"first: data in place", first, done, id, func(d, to string) {
			put(d, userKeyFile+nextExt, to, userKeyFile)
			put(d, userFile, to, userFile)
		}},
		{"first: key in place", first, done, id, func(d, to string) {
			put(d, userKeyFile, to, userKeyFile)
			put(d, userFile, to, userFile)
		}},
		{"again: copy ready", done, second, id, func(d, to string) {
			put(d, userKeyFile+nextExt, to, userKeyFile)
			put(d, userFile+nextExt, to, userFile)
		}},
		{"again: old data named", done, second, newID, func(d, to string) {
			put(d, userKeyFile+nextExt, to, userKeyFile)
			put(d, userFile+nextExt, to, userFile)
			os.Rename(at(d, userFile), at(d, userFile+wipeExt))
		}},
		{"again: data in place", done, second, newID, func(d, to string) {
			put(d, userKeyFile+nextExt, to, userKeyFile)
			os.Rename(at(d, userFile), at(d, userFile+wipeExt))
			put(d, userFile, to, userFile)
		}},
		{"again: key in place", done, second, newID, func(d, to string) {
			put(d, userKeyFile, to, userKeyFile)
			os.Rename(at(d, userFile), at(d, userFile+wipeExt))
			put(d, userFile, to, userFile)
		}},
	} {
		t.Run(c.name, func(t *testing.T) {
			d := copyDir(t, c.from)
			c.steps(d, c.to)
			if !isUser(d) {
				t.Fatal("the program would ask for a new account")
			}
			sameUser(t, d, c.id)
			if got := names(t, d); len(got) != 2 {
				t.Fatal("left behind: ", got)
			}
		})
	}
}

// An earlier program does not know user2.db. What somebody begins with it must survive the way back.
func TestUserKeyLeavesOthers(t *testing.T) {
	dir, seed, id := earlierUser(t)
	prove(t, dir, seed)
	sameUser(t, dir, id)
	other, _, _ := earlierUser(t)
	for _, n := range names(t, other) {
		b, _ := os.ReadFile(filepath.Join(other, n))
		os.WriteFile(filepath.Join(dir, n), b, 0o600)
	}
	sameUser(t, dir, id)
	if len(names(t, dir)) != 4 {
		t.Fatal("deleted: ", names(t, dir))
	}
}

func TestUserKeyLost(t *testing.T) {
	dir, seed, _ := earlierUser(t)
	prove(t, dir, seed)
	os.Remove(filepath.Join(dir, keyFile))
	if _, err := openUser(dir, nil, nil); !errors.Is(err, errDataKey) || !isFile(filepath.Join(dir, userFileOld)) {
		t.Fatal("old data without a key: ", err)
	}
	saveKey(filepath.Join(dir, keyFile), randomBytes(32))
	if _, err := openUser(dir, nil, nil); !errors.Is(err, errDataKey) || !isFile(filepath.Join(dir, userFileOld)) {
		t.Fatal("old data with a wrong key: ", err)
	}
	dir = t.TempDir()
	u := startUser(t, dir, "Ben")
	u.cancel()
	before, _ := os.ReadFile(filepath.Join(dir, userFile))
	os.Remove(filepath.Join(dir, userKeyFile))
	_, err := openUser(dir, nil, nil)
	if after, _ := os.ReadFile(filepath.Join(dir, userFile)); !errors.Is(err, errDataKey) || !bytes.Equal(before, after) {
		t.Fatal("new data without a key: ", err)
	}
}
