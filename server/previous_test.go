package main

import (
	"encoding/base64"
	"net/http"
	"os"
	"os/exec"
	"strings"
	"testing"
	"time"
)

// TestPreviousVersion goes from 0.7.0 to this version and back: LDC_PREVIOUS=path LDC_NOW=path go test -run TestPreviousVersion .
func TestPreviousVersion(t *testing.T) {
	exe, next := os.Getenv("LDC_PREVIOUS"), os.Getenv("LDC_NOW")
	if exe == "" || next == "" {
		t.Skip("LDC_PREVIOUS and LDC_NOW are not set")
	}
	dir := t.TempDir()
	n := &tnode{http: "127.0.0.1:18351"}
	run := func(exe string) func() {
		c := exec.Command(exe, "-data", dir, "-port", "18351", "-tls-port", "18352", "-port80=false", "-discovery=false", "-no-browser")
		if err := c.Start(); err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { c.Process.Kill() })
		eventually(t, exe+" starts", func() bool {
			r, err := http.Get("http://127.0.0.1:18351/v1/info")
			if err == nil {
				r.Body.Close()
			}
			return err == nil
		})
		time.Sleep(200 * time.Millisecond)
		return func() { c.Process.Signal(os.Interrupt); c.Wait() }
	}
	a, b := newPhone(t, "Khalid"), newPhone(t, "Sara")
	seen := 0.0
	reads := func(want ...string) {
		t.Helper()
		if r := b.login(n, func(hello, auth map[string]any) {
			auth["roomAfter"] = seen
			if hello["req"] != nil {
				auth["req"] = 1
			}
		}); r["t"] != "ready" {
			t.Fatal(r)
		}
		for len(want) > 0 {
			m := b.wait("room "+want[0], is("room", ""))
			raw, _ := base64.StdEncoding.DecodeString(m["env"].(string))
			env, err := parseEnvelope(raw)
			if err != nil {
				t.Fatal(err)
			}
			if !strings.Contains(string(env.Body), want[0]) {
				t.Fatalf("got %s instead of %s, seq %v seen %v", env.Body, want[0], m["seq"], seen)
			}
			if s := m["seq"].(float64); s <= seen {
				t.Fatal("the numbers go back: ", s, seen)
			} else {
				seen = s
			}
			want = want[1:]
		}
		b.ws.CloseNow()
	}
	says := func(texts ...string) {
		t.Helper()
		a.login(n, nil)
		for _, x := range texts {
			_, raw := a.make(envRoom, nil, x)
			if code := a.stored(raw); code != "" {
				t.Fatal(code)
			}
		}
		a.ws.CloseNow()
	}
	stop := run(exe)
	says("one", needBody("rescue", "open", r1, 1))
	reads("one", r1)
	stop()
	stop = run(next)
	says("two", needBody("rescue", "helped", r1, 2), needBody("medical", "open", "0f2c51aa07be4d13", 1))
	reads("two", r1, "0f2c51aa07be4d13")
	stop()
	stop = run(exe)
	says("three")
	reads("three")
	stop()
	stop = run(next)
	says(needBody("rescue", "done", r1, 3))
	reads(`"v":3`)
	seen = 0
	reads("one")
	stop()
}
