package main

import (
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"time"

	bolt "go.etcd.io/bbolt"
)

// The data of the messages program has a random key of its own. The key of the account is inside the data.
//
// Up to 0.10.0 the two were the same, in user.db with data.key. Such data is copied into user2.db with data2.key,
// but only once this version has proved itself: until then an update can be taken back, and the earlier program
// knows only the old file. The same copy is made when the account key leaves this computer, because a deleted value
// stays in the free parts of a file.
//
// A copy is made as user2.db.next and data2.key.next. The rename of the data is the moment from which it counts:
//
//	next files, but not yet in place     the old data counts, and the next files are thrown away
//	old data named .wipe, no user2.db    the copy was complete: it takes its place
//	user2.db in place, data2.key.next    the next key belongs to it: it takes its place

const (
	userFileOld = "user.db"
	userFile    = "user2.db"
	userKeyFile = "data2.key"
	nextExt     = ".next"
	wipeExt     = ".wipe"
	provedAfter = 15 * time.Minute // an update can be taken back for 10
)

func isUser(dir string) bool {
	at := func(name string) bool { return isFile(filepath.Join(dir, name)) }
	return at(userFile) || at(userFile+wipeExt) || at(userFileOld)
}

func readKey(path string) ([]byte, error) {
	raw, err := os.ReadFile(path)
	if err != nil {
		return nil, err
	}
	return parseKey(raw)
}

func openBolt(path string) (*bolt.DB, error) {
	return bolt.Open(path, 0o600, &bolt.Options{Timeout: 2 * time.Second})
}

// opens tells whether this key belongs to this data.
func opens(path string, key []byte) (ok bool, err error) {
	raw, err := openBolt(path)
	if err != nil {
		return false, err
	}
	defer raw.Close()
	db := &DB{raw, newVault(key)}
	err = db.View(func(tx *Tx) error {
		ok = tx.Tx.Bucket(bMeta) != nil && tx.Bucket(bMeta).Get([]byte("user")) != nil
		return nil
	})
	return ok, err
}

func gone(path string) error {
	if err := os.Remove(path); !errors.Is(err, os.ErrNotExist) {
		return err
	}
	return nil
}

// settle finishes or throws away a copy that a power cut interrupted.
func settle(dir string) error {
	data, key := filepath.Join(dir, userFile), filepath.Join(dir, userKeyFile)
	if isFile(data+wipeExt) && !isFile(data) {
		if err := os.Rename(data+nextExt, data); err != nil {
			return err
		}
	}
	if !isFile(data) {
		return errors.Join(gone(data+nextExt), gone(key+nextExt))
	}
	if isFile(key + nextExt) {
		k, err := readKey(key + nextExt)
		ok := false
		if err == nil {
			if ok, err = opens(data, k); err != nil {
				return err
			}
		}
		if ok {
			err = os.Rename(key+nextExt, key)
		} else {
			err = gone(key + nextExt)
		}
		if err != nil {
			return err
		}
	}
	err := gone(data + nextExt)
	// The new data is safe here, so what came before it can go.
	err = errors.Join(err, wipe(data+wipeExt))
	if old := filepath.Join(dir, userFileOld); isFile(old) {
		if !copied(old, filepath.Join(dir, keyFile)) { // an earlier program made a new account here: it is not ours to delete
			return err
		}
		err = errors.Join(err, wipe(old))
	}
	return errors.Join(err, wipe(filepath.Join(dir, keyFile)))
}

// copied tells whether old data is what user2.db was made from: only this version leaves its mark in it.
func copied(path, keyAt string) (ok bool) {
	key, err := readKey(keyAt)
	if err != nil {
		return false
	}
	raw, err := openBolt(path)
	if err != nil {
		return false
	}
	defer raw.Close()
	err = (&DB{raw, newVault(key)}).View(func(tx *Tx) error {
		ok = tx.Tx.Bucket(bMeta) != nil && tx.Bucket(bMeta).Get([]byte("first")) != nil
		return nil
	})
	return ok && err == nil
}

// reseal copies the data under a new key. change alters the copy on the way, before it counts.
func reseal(dir, from string, key []byte, change func(*Tx) error) error {
	data, keyAt := filepath.Join(dir, userFile), filepath.Join(dir, userKeyFile)
	if err := errors.Join(gone(data+nextExt), gone(keyAt+nextExt)); err != nil {
		return err
	}
	raw, err := openBolt(filepath.Join(dir, from))
	if err != nil {
		return err
	}
	defer raw.Close()
	next := randomBytes(32)
	if err := saveKey(keyAt+nextExt, next); err != nil {
		return err
	}
	out, err := bolt.Open(data+nextExt, 0o600, &bolt.Options{Timeout: 2 * time.Second, NoSync: true})
	if err != nil {
		return err
	}
	err = copyUser(&DB{raw, newVault(key)}, &DB{out, newVault(next)})
	if err == nil {
		err = (&DB{out, newVault(next)}).Update(change)
	}
	if err = errors.Join(err, out.Sync(), out.Close(), raw.Close()); err != nil {
		return err
	}
	if ok, err := opens(data+nextExt, next); err != nil || !ok {
		return fmt.Errorf("the copy does not open: %w", errors.Join(errDataKey, err))
	}
	if from == userFile {
		if err := os.Rename(data, data+wipeExt); err != nil {
			return err
		}
	}
	if err := os.Rename(data+nextExt, data); err != nil {
		return err
	}
	return settle(dir)
}

// copyUser copies every bucket. The buckets of this program have no others inside.
func copyUser(from, to *DB) error {
	return from.View(func(r *Tx) error {
		for _, name := range userAll {
			if r.Tx.Bucket(name) == nil {
				continue
			}
			src := r.Bucket(name)
			c := src.Cursor()
			for k, v := c.First(); ; {
				err := to.Update(func(w *Tx) error { // in parts, so that a long history does not fill the memory
					dst, err := w.CreateBucketIfNotExists(name)
					if err != nil {
						return err
					}
					for n := 0; k != nil && n < 2000; n++ {
						if v == nil {
							return errDataKey
						}
						if err := dst.Put(k, v); err != nil {
							return err
						}
						k, v = c.Next()
					}
					return dst.SetSequence(src.Sequence())
				})
				if err != nil {
					return err
				}
				if k == nil {
					break
				}
			}
		}
		return nil
	})
}

// userData names the data that counts, with its key. seed is the key of the account when the data does not hold it yet.
func userData(dir string) (path string, key, seed []byte, done func() error, err error) {
	if err := settle(dir); err != nil {
		return "", nil, nil, nil, err
	}
	done = func() error { return nil }
	path = filepath.Join(dir, userFile)
	if isFile(path) {
		if key, err = readKey(filepath.Join(dir, userKeyFile)); err != nil {
			err = fmt.Errorf("%w (%v)", errDataKey, err)
		}
		return path, key, nil, done, err
	}
	if key, done, err = dataKey(dir, false); err != nil {
		return "", nil, nil, nil, err
	}
	old := filepath.Join(dir, userFileOld)
	proved, err := sinceFirst(old, key)
	if err != nil {
		return "", nil, nil, nil, err
	}
	if proved < provedAfter {
		return old, key, key, done, nil
	}
	if err := errors.Join(done(), reseal(dir, userFileOld, key, func(tx *Tx) error { return putSeed(tx, key) })); err != nil {
		return "", nil, nil, nil, err
	}
	return userData(dir)
}

// sinceFirst is how long ago a program that knows the new file first opened the old one.
func sinceFirst(path string, key []byte) (d time.Duration, err error) {
	raw, err := openBolt(path)
	if err != nil {
		return 0, err
	}
	defer raw.Close()
	err = (&DB{raw, newVault(key)}).Update(func(tx *Tx) error {
		if tx.Tx.Bucket(bMeta) == nil {
			return errDataKey
		}
		b, at := tx.Bucket(bMeta), int64(0)
		if b.Get([]byte("user")) == nil {
			return errDataKey
		}
		if json := b.Get([]byte("first")); json != nil {
			fmt.Sscan(string(json), &at)
		}
		if at <= 0 || at > now() {
			at = now()
			if err := put(b, []byte("first"), at); err != nil {
				return err
			}
		}
		d = time.Duration(now()-at) * time.Millisecond
		return nil
	})
	return d, err
}

func putSeed(tx *Tx, seed []byte) error { return put(tx.Bucket(bMeta), []byte("seed"), seed) }

// eraseUser deletes the account of this computer, first the key and then what it opens.
func eraseUser(dir string) error {
	var err error
	for _, name := range []string{userKeyFile, userFile} {
		for _, ext := range []string{nextExt, wipeExt, ""} {
			err = errors.Join(err, wipe(filepath.Join(dir, name+ext)))
		}
	}
	for _, name := range []string{keyFile, userFileOld} {
		err = errors.Join(err, wipe(filepath.Join(dir, name)))
	}
	return err
}
