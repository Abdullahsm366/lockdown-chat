package main

import (
	"encoding/json"
	"net/http"
	"os"
	"os/exec"
	"testing"
	"time"
)

// TestDevicesThroughOldServer puts a server that does not know lists between two that do: LDC_PREVIOUS=path.
func TestDevicesThroughOldServer(t *testing.T) {
	exe := os.Getenv("LDC_PREVIOUS")
	if exe == "" {
		t.Skip("LDC_PREVIOUS is not set")
	}
	dir := t.TempDir()
	run := func(exe string) *exec.Cmd {
		c := exec.Command(exe, "-data", dir, "-port", "18361", "-tls-port", "18362", "-port80=false", "-discovery=false", "-no-browser")
		if err := c.Start(); err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { c.Process.Kill() })
		return c
	}
	c := run(exe)
	var state struct {
		NetKey  string `json:"netKey"`
		Members []struct {
			ID string `json:"id"`
		} `json:"members"`
	}
	ask := func() bool {
		r, err := http.Get("http://127.0.0.1:18361/admin/api/state")
		if err != nil {
			return false
		}
		defer r.Body.Close()
		return json.NewDecoder(r.Body).Decode(&state) == nil && state.NetKey != ""
	}
	eventually(t, "the old server runs", ask)
	a := startNode(t, t.TempDir(), "", state.NetKey, "127.0.0.1:18362")
	defer a.cancel()
	b := startNode(t, t.TempDir(), "", state.NetKey, "127.0.0.1:18362")
	defer b.cancel()
	middle := &tnode{http: "127.0.0.1:18361"}

	x, pc, far, old := &owner1{phone: newPhone(t, "Khalid")}, newPhone(t, "PC"), newPhone(t, "Far"), newPhone(t, "Old")
	expect(t, old.login(middle, nil), "ready", "")
	expect(t, far.dev(b, nil), "ready", "")
	expect(t, x.dev(a, nil), "ready", "")
	x.devs = []*phone{pc}
	x.put(x.entry(0), "")
	expect(t, pc.dev(a, nil), "ready", "")
	far.wait("list", devsOf(x.id(), 1))
	_, raw := far.make(envPrivate, pc, "through the old one")
	far.send(raw)
	pc.text("through the old one")
	_, raw = old.make(envPrivate, x.phone, "from an old app")
	old.send(raw)
	x.text("from an old app")
	if ask(); len(state.Members) != 3 {
		t.Fatal(state.Members)
	}
	x.devs = nil
	x.put(x.entry(0), "")
	far.wait("removal", devsOf(x.id(), 0))

	// Once the old one is updated, it knows what it had only passed on.
	x.devs = []*phone{newPhone(t, "Pad")}
	x.put(x.entry(0), "")
	far.wait("list", devsOf(x.id(), 1))
	next := os.Getenv("LDC_NOW")
	if next == "" {
		t.Skip("LDC_NOW is not set")
	}
	a.cancel()
	b.cancel()
	time.Sleep(300 * time.Millisecond)
	c.Process.Signal(os.Interrupt)
	c.Wait()
	run(next)
	eventually(t, "the new version runs", ask)
	expect(t, old.dev(middle, nil), "ready", "")
	old.wait("list after the update", devsOf(x.id(), 1))
}
