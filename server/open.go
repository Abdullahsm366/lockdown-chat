package main

import (
	"crypto/ed25519"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"os"
	"path/filepath"
	"time"

	bolt "go.etcd.io/bbolt"
)

// Until 0.6.0 the data was in server.db and not encrypted. The first start of a later version copies it into
// server2.db. The old file stays until this version has run well for a while, so that the earlier program can
// come back and find its data. Then the file is wiped, and a folder takes its name: an old program that is
// started by mistake then stops with an error instead of beginning again as an empty server.
const (
	oldFile   = "server.db"
	dataFile  = "server2.db"
	asideFile = "server2.before.db"
	wipeFile  = "server.db.wipe" // an old file on its way out
	oldCert   = "tls.pem"
)

var allBuckets = [][]byte{bMeta, bLog, bVec, bHoles, bInbox, bMsg, bRoom, bMembers, bMemSeq, bBlobs, bBlobIdx, bBlocked, bEvents, bCalls, bDevices, bReqs, bReqHide, bDevs, bDevSeq, bDevOf, bMerge, bReports}

func isFile(path string) bool { fi, err := os.Stat(path); return err == nil && fi.Mode().IsRegular() }

func openStore(dir string, keep time.Duration) (_ *Store, err error) {
	s := &Store{dir: dir, blobDir: filepath.Join(dir, "blobs"), keep: keep, maxLog: 4 << 30}
	if err := os.MkdirAll(s.blobDir, 0o700); err != nil {
		return nil, err
	}
	defer func() {
		if err != nil {
			s.Close()
		}
		if errors.Is(err, errDataKey) {
			err = fmt.Errorf("%w.\n%s", err, keyHelp(dir))
		}
	}()
	path, before := filepath.Join(dir, dataFile), filepath.Join(dir, oldFile)
	wait := &bolt.Options{Timeout: time.Second}
	at := uint64(0)
	if isFile(before) { // held open, so that an old program that is running, or is started, is noticed
		if s.old, err = bolt.Open(before, 0o600, wait); err != nil {
			return nil, err
		}
		if at, err = lastWrite(s.old); err != nil {
			return nil, err
		}
	}
	key, done, err := dataKey(dir, !isFile(path))
	if err != nil {
		return nil, err
	}
	v := newVault(key)
	if s.old != nil {
		if err = s.takeOver(path, v, at); err != nil {
			return nil, err
		}
	}
	raw, err := bolt.Open(path, 0o600, wait)
	if err != nil {
		return nil, err
	}
	s.db, s.pageSize = &DB{raw, v}, raw.Info().PageSize
	err = s.db.Update(func(tx *Tx) error {
		fresh := tx.Tx.Bucket(bMeta) == nil
		for _, b := range allBuckets {
			if _, err := tx.CreateBucketIfNotExists(b); err != nil {
				return err
			}
		}
		meta := tx.Bucket(bMeta)
		if raw := meta.Get([]byte("settings")); raw != nil {
			if err := json.Unmarshal(raw, &s.set); err != nil {
				return err
			}
			if s.old == nil { // an old file that turns up later does not belong to this data
				if err := meta.Delete([]byte("from")); err != nil {
					return err
				}
			}
			if err := leap(tx); err != nil {
				return err
			}
			if err := repairVec(tx, s.set.Seed); err != nil {
				return err
			}
			return s.readDevs(tx)
		}
		if !fresh { // never start over as a new server on top of data that is there
			return errDataKey
		}
		if err := meta.Put([]byte("vec"), []byte("2")); err != nil {
			return err
		}
		if err := meta.Put([]byte("devs"), []byte("1")); err != nil {
			return err
		}
		s.set = Settings{Seed: randomBytes(32), JoinCode: newCode(12), Join: "open", NetKey: newCode(16)}
		s.set.Name = "Lockdown " + s.set.JoinCode[:4]
		if err := leap(tx); err != nil {
			return err
		}
		return put(meta, []byte("settings"), s.set)
	})
	if err != nil {
		return nil, err
	}
	if err = done(); err != nil {
		return nil, err
	}
	s.key = ed25519.NewKeyFromSeed(s.set.Seed)
	s.id = hex.EncodeToString(s.key.Public().(ed25519.PublicKey))
	return s, nil
}

func (s *Store) Close() {
	if s.db != nil {
		s.db.Close()
	}
	s.oldMu.Lock()
	defer s.oldMu.Unlock()
	if s.old != nil {
		s.old.Close()
		s.old = nil
	}
}

// lastWrite is the number of the last change, which tells whether an old program has written since.
func lastWrite(db *bolt.DB) (n uint64, err error) {
	err = db.View(func(tx *bolt.Tx) error { n = uint64(tx.ID()); return nil })
	return
}

// takeOver copies the old data into a new encrypted file, unless that is done already.
func (s *Store) takeOver(path string, v *vault, at uint64) error {
	mark, aside := fmt.Sprint(at), ""
	if isFile(path) {
		db, err := bolt.Open(path, 0o600, &bolt.Options{Timeout: time.Second})
		if err != nil {
			return err
		}
		from, known := "", false
		(&DB{db, v}).View(func(tx *Tx) error {
			if b := tx.Bucket(bMeta); b != nil {
				raw := b.Get([]byte("from"))
				from, known = string(raw), b.Get([]byte("settings")) != nil
			}
			return nil
		})
		db.Close()
		if !known {
			return errDataKey
		}
		if from == mark || from == "" { // "": the old file is not where this data came from
			return nil
		}
		log.Print("the earlier version ran in between; its data is taken over again, and the other is kept as ", asideFile)
		aside = filepath.Join(s.dir, asideFile)
	}
	tmp := path + ".new"
	os.Remove(tmp)
	db, err := bolt.Open(tmp, 0o600, &bolt.Options{Timeout: time.Second, NoSync: true, NoFreelistSync: true})
	if err != nil {
		return err
	}
	err = copyAll(s.old, &DB{db, v})
	if err == nil {
		err = (&DB{db, v}).Update(func(tx *Tx) error {
			meta := tx.Bucket(bMeta)
			if raw, err := os.ReadFile(filepath.Join(s.dir, oldCert)); err == nil {
				if err := meta.Put([]byte("tls"), raw); err != nil {
					return err
				}
			}
			return meta.Put([]byte("from"), []byte(mark))
		})
	}
	err = errors.Join(err, db.Sync(), db.Close())
	if err == nil && aside != "" {
		err = os.Rename(path, aside)
	}
	if err == nil {
		err = os.Rename(tmp, path)
	}
	if err != nil {
		os.Remove(tmp)
		return fmt.Errorf("the stored data could not be encrypted, and is unchanged: %w", err)
	}
	return nil
}

// copyAll writes in portions, so that a large log does not have to fit in memory.
func copyAll(from *bolt.DB, to *DB) error {
	type line struct {
		path [][]byte
		k, v []byte // k nil: the bucket itself, with seq
		seq  uint64
	}
	var batch []line
	size := 0
	flush := func() error {
		err := to.Update(func(tx *Tx) error {
			for _, l := range batch {
				b, err := tx.CreateBucketIfNotExists(l.path[0])
				for _, p := range l.path[1:] {
					if err == nil {
						b, err = b.CreateBucketIfNotExists(p)
					}
				}
				if err != nil {
					return err
				}
				if l.k == nil {
					err = b.b.SetSequence(l.seq)
				} else {
					err = b.Put(l.k, l.v)
				}
				if err != nil {
					return err
				}
			}
			return nil
		})
		batch, size = nil, 0
		return err
	}
	var walk func(path [][]byte, b *bolt.Bucket) error
	walk = func(path [][]byte, b *bolt.Bucket) error {
		batch = append(batch, line{path: path, seq: b.Sequence()})
		return b.ForEach(func(k, v []byte) error {
			if v == nil {
				return walk(append(append([][]byte(nil), path...), k), b.Bucket(k))
			}
			batch = append(batch, line{path: path, k: k, v: v})
			if size += len(k) + len(v) + 200; size > 16<<20 {
				return flush()
			}
			return nil
		})
	}
	err := from.View(func(tx *bolt.Tx) error {
		if err := tx.ForEach(func(name []byte, b *bolt.Bucket) error { return walk([][]byte{name}, b) }); err != nil {
			return err
		}
		return flush()
	})
	return err
}

// Settle ends the time in which the earlier version could come back.
func (s *Store) Settle() error {
	s.oldMu.Lock()
	defer s.oldMu.Unlock()
	before := filepath.Join(s.dir, oldFile)
	if s.old != nil {
		foreign := false
		s.db.View(func(tx *Tx) error { foreign = tx.Bucket(bMeta).Get([]byte("from")) == nil; return nil })
		s.old.Close()
		s.old = nil
		if foreign { // not ours to delete
			return nil
		}
		if err := os.Rename(before, filepath.Join(s.dir, wipeFile)); err != nil {
			return err
		}
		if err := s.db.Update(func(tx *Tx) error { return tx.Bucket(bMeta).Delete([]byte("from")) }); err != nil {
			return err
		}
	}
	if err := errors.Join(wipe(filepath.Join(s.dir, wipeFile)), wipe(filepath.Join(s.dir, oldCert))); err != nil {
		return err
	}
	if _, err := os.Stat(before); errors.Is(err, os.ErrNotExist) {
		if err := os.Mkdir(before, 0o700); err != nil {
			return err
		}
		return os.WriteFile(filepath.Join(before, "README.txt"), []byte("The data of this server is encrypted since version 0.7.0 and is in "+dataFile+".\nEarlier versions cannot read it. This folder stops them from starting as an empty server.\n"), 0o600)
	}
	return nil
}

// wipe writes over a file before deleting it. On an SSD, parts of the old content can still survive.
func wipe(path string) error {
	f, err := os.OpenFile(path, os.O_WRONLY, 0)
	if errors.Is(err, os.ErrNotExist) {
		return nil
	}
	if err != nil {
		return err
	}
	fi, err := f.Stat()
	zero := make([]byte, 1<<20)
	for at := int64(0); err == nil && at < fi.Size(); at += int64(len(zero)) {
		_, err = f.WriteAt(zero[:min(int64(len(zero)), fi.Size()-at)], at)
	}
	return errors.Join(err, f.Sync(), f.Close(), os.Remove(path))
}
