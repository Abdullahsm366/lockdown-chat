package main

import (
	"encoding/base64"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"testing"
	"time"

	bolt "go.etcd.io/bbolt"
)

// TestEarlierVersion needs the program of version 0.6.0: LDC_EARLIER=path go test -run TestEarlierVersion .
func TestEarlierVersion(t *testing.T) {
	exe := os.Getenv("LDC_EARLIER")
	if exe == "" {
		t.Skip("LDC_EARLIER is not set")
	}
	dir := t.TempDir()
	run := func() *exec.Cmd {
		c := exec.Command(exe, "-data", dir, "-port", "18341", "-tls-port", "18342", "-port80=false", "-discovery=false", "-no-browser")
		if err := c.Start(); err != nil {
			t.Fatal(err)
		}
		return c
	}
	up := func() bool {
		r, err := http.Get("http://127.0.0.1:18341/v1/info")
		if err == nil {
			r.Body.Close()
		}
		return err == nil
	}
	a, b := newPhone(t, "Khalid"), newPhone(t, "Sara")
	c := run()
	eventually(t, "the earlier version starts", up)
	old := &tnode{http: "127.0.0.1:18341"}
	b.login(old, nil)
	b.ws.CloseNow()
	id := a.login(old, nil)["id"]
	_, raw := a.make(envPrivate, b, "kept")
	a.send(raw)
	a.wait("stored", is("stored", ""))
	c.Process.Signal(os.Interrupt)
	c.Wait()

	check := func(s *Store) {
		t.Helper()
		list, _ := s.Pending(b.id(), 0, 10)
		if len(s.Members(0)) != 2 || len(list) != 1 || id != a.id() {
			t.Fatal("lost: ", s.Members(0), list)
		}
		got, _ := base64.StdEncoding.DecodeString(list[0].Env)
		if text, err := open(got, b.box); err != nil || string(text) != "kept" {
			t.Fatal(string(text), err)
		}
	}
	s, err := openStore(dir, 7*24*time.Hour)
	if err != nil {
		t.Fatal(err)
	}
	server := s.id
	check(s)
	cert, fp, _ := loadCert(s)
	_ = cert
	s.Close()
	// The earlier version can come back within the first minutes, and its new data is taken over again.
	c = run()
	eventually(t, "the earlier version comes back", up)
	newPhone(t, "Third").login(old, nil)
	c.Process.Signal(os.Interrupt)
	c.Wait()
	if s, err = openStore(dir, 7*24*time.Hour); err != nil {
		t.Fatal(err)
	}
	if _, fp2, _ := loadCert(s); s.id != server || fp2 != fp || len(s.Members(0)) != 3 {
		t.Fatal("after coming back")
	}
	if err := s.Settle(); err != nil {
		t.Fatal(err)
	}
	s.Close()
	c = run()
	if err := c.Wait(); err == nil {
		t.Fatal("the earlier version starts as an empty server")
	}
	if s, err = openStore(dir, 7*24*time.Hour); err != nil || s.id != server {
		t.Fatal(err)
	}
	s.Close()
}

// TestTakeOverTime measures the upgrade of a large server: LDC_LARGE=1000 (MB).
func TestTakeOverTime(t *testing.T) {
	if os.Getenv("LDC_LARGE") == "" {
		t.Skip("LDC_LARGE is not set")
	}
	dir := t.TempDir()
	db := plainStore(t, dir, "large")
	db.NoSync = true
	body := randomBytes(8 << 10)
	for i := range 64 {
		db.Update(func(tx *bolt.Tx) error {
			top, _ := tx.CreateBucketIfNotExists(bLog)
			b, _ := top.CreateBucketIfNotExists([]byte(b64(randomBytes(32))[:20]))
			for n := range 2000 {
				b.Put(key64(uint64(n+1)), body)
			}
			_ = i
			return nil
		})
	}
	db.Close()
	fi, _ := os.Stat(filepath.Join(dir, oldFile))
	at := time.Now()
	s, err := openStore(dir, time.Hour)
	if err != nil {
		t.Fatal(err)
	}
	t.Logf("%d MB in %v", fi.Size()>>20, time.Since(at))
	s.Close()
}
