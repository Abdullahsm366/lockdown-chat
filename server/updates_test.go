package main

import (
	"archive/tar"
	"archive/zip"
	"bytes"
	"compress/gzip"
	"context"
	"crypto/ed25519"
	"crypto/sha256"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"io"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"testing"
	"time"

	"lockdownchat/server/releases"
)

var ownerPub, ownerKey, _ = ed25519.GenerateKey(nil)

func describe(name string, data []byte) releases.File {
	h := sha256.Sum256(data)
	return releases.File{Name: name, Size: int64(len(data)), SHA256: hex.EncodeToString(h[:])}
}

func appRelease(t testing.TB, code int64, data []byte, key ed25519.PrivateKey) releases.Signed {
	t.Helper()
	s, err := releases.Sign(releases.Release{Product: releases.Android, Edition: edition, Version: "1.0.0", Code: code, Files: []releases.File{describe("app.apk", data)}}, key)
	if err != nil {
		t.Fatal(err)
	}
	return s
}

// give puts a whole release on a server, as the owner does.
func give(t testing.TB, u *Updates, s releases.Signed, files map[string][]byte) error {
	t.Helper()
	dir := t.TempDir()
	r, err := releases.Open(s, []ed25519.PublicKey{ownerPub})
	if err != nil {
		json.Unmarshal(s.Release, &r)
	}
	for name, data := range files {
		os.WriteFile(filepath.Join(dir, name), data, 0o600)
	}
	f, _ := os.Create(filepath.Join(dir, "u.zip"))
	if err := releases.WriteBundle(f, []releases.Item{{Signed: s, Release: r}}, func(f releases.File) string { return filepath.Join(dir, f.Name) }); err != nil {
		t.Fatal(err)
	}
	f.Close()
	_, err = u.Import(f.Name())
	return err
}

func updateNode(t testing.TB, dir, key string, peers ...string) *tnode {
	n := startNode(t, dir, "", key, peers...)
	n.mesh.up.keys = []ed25519.PublicKey{ownerPub}
	if err := n.mesh.up.Load(); err != nil {
		t.Fatal(err)
	}
	return n
}

func appCode(u *Updates) int64 {
	u.mu.Lock()
	defer u.mu.Unlock()
	return u.held[releases.Android].Release.Code
}

func TestUpdateTravelsThroughServers(t *testing.T) {
	key := newCode(16)
	a := updateNode(t, t.TempDir(), key)
	defer a.cancel()
	b := updateNode(t, t.TempDir(), key, a.addr)
	defer b.cancel()
	c := updateNode(t, t.TempDir(), key, b.addr) // not linked to a
	defer c.cancel()
	one, two := randomBytes(3<<20), randomBytes(3<<20)
	// c is given half of the file, as after a cut link.
	hash := describe("app.apk", one).SHA256
	os.WriteFile(c.mesh.up.path(hash)+partMesh, one[:1<<20], 0o600)
	if err := give(t, a.mesh.up, appRelease(t, 5, one, ownerKey), map[string][]byte{"app.apk": one}); err != nil {
		t.Fatal(err)
	}
	eventually(t, "the first version reaches c", func() bool { return appCode(c.mesh.up) == 5 })
	resp, err := http.Get("http://" + c.http + "/app.apk")
	if err != nil {
		t.Fatal(err)
	}
	got, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	if !bytes.Equal(got, one) {
		t.Fatal("c gives phones a different file")
	}
	if err := give(t, b.mesh.up, appRelease(t, 6, two, ownerKey), map[string][]byte{"app.apk": two}); err != nil {
		t.Fatal(err)
	}
	eventually(t, "the second version reaches a and c", func() bool { return appCode(a.mesh.up) == 6 && appCode(c.mesh.up) == 6 })
	if _, err := os.Stat(c.mesh.up.path(hash)); err == nil {
		t.Error("the earlier file was not deleted")
	}
	if err := give(t, a.mesh.up, appRelease(t, 5, one, ownerKey), map[string][]byte{"app.apk": one}); err != errOld {
		t.Error("going back to an older version gave", err)
	}
}

func TestForgedUpdatesAreRefused(t *testing.T) {
	n := updateNode(t, t.TempDir(), newCode(16))
	defer n.cancel()
	u := n.mesh.up
	good, bad := []byte("the real app"), []byte("a trojan app")
	_, other, _ := ed25519.GenerateKey(nil)
	s := appRelease(t, 5, good, ownerKey)
	if err := give(t, u, appRelease(t, 9, bad, other), map[string][]byte{"app.apk": bad}); err != releases.ErrSignature {
		t.Error("another key gave", err)
	}
	if err := give(t, u, s, map[string][]byte{"app.apk": bad}); err != releases.ErrSignature { // same length
		t.Error("a swapped file gave", err)
	}
	changed := releases.Signed{Release: bytes.Replace(s.Release, []byte(`"code":5`), []byte(`"code":9`), 1), Sig: s.Sig}
	if err := give(t, u, changed, map[string][]byte{"app.apk": good}); err != releases.ErrSignature {
		t.Error("a raised number gave", err)
	}
	plain := releases.Signed{Release: s.Release, Sig: ed25519.Sign(ownerKey, s.Release)} // signed for something else
	if err := give(t, u, plain, map[string][]byte{"app.apk": good}); err != releases.ErrSignature {
		t.Error("a signature without its context gave", err)
	}
	r, _ := releases.Open(s, u.keys)
	r.Edition = "other"
	foreign, _ := releases.Sign(r, ownerKey)
	if err := give(t, u, foreign, map[string][]byte{"app.apk": good}); err != errEdition {
		t.Error("another edition gave", err)
	}
	for _, name := range []string{"../app.apk", "a/b", `a\b`, "", "C:x"} {
		r, _ := releases.Open(s, u.keys)
		r.Files[0].Name = name
		if _, err := releases.Sign(r, ownerKey); err == nil {
			t.Errorf("the file name %q was accepted", name)
		}
	}
	if appCode(u) != 0 || n.apkFile() != "" {
		t.Error("something refused is offered to phones")
	}
	// A server that lies about a file: another one still gets the real one from someone else.
	if err := give(t, u, s, map[string][]byte{"app.apk": good}); err != nil {
		t.Fatal(err)
	}
	liar := updateNode(t, t.TempDir(), n.st.Settings().NetKey)
	defer liar.cancel()
	if err := give(t, liar.mesh.up, s, map[string][]byte{"app.apk": good}); err != nil {
		t.Fatal(err)
	}
	os.WriteFile(liar.mesh.up.path(r.Files[0].SHA256), bad, 0o600)
	x := updateNode(t, t.TempDir(), n.st.Settings().NetKey, liar.addr)
	defer x.cancel()
	eventually(t, "the wrong file came", func() bool {
		x.mesh.up.mu.Lock()
		defer x.mesh.up.mu.Unlock()
		tg := x.mesh.up.target[releases.Android]
		return tg != nil && len(tg.from) == 0
	})
	if x.apkFile() != "" {
		t.Fatal("a wrong file is offered to phones")
	}
	x.st.UpdateSettings(func(s *Settings) { s.Peers = append(s.Peers, n.addr) })
	x.mesh.Redial()
	eventually(t, "the real file came", func() bool { return appCode(x.mesh.up) == 5 })
	// Damage on the disk is found at the next start.
	os.WriteFile(x.mesh.up.path(r.Files[0].SHA256), bad, 0o600)
	again := newUpdates(x.mesh.up.dir, x.mesh)
	again.keys = x.mesh.up.keys
	if again.Load(); appCode(again) != 0 {
		t.Error("a damaged file is offered after a restart")
	}
}

// A phone brings an update from one house to another that is not linked to it.
func TestPhoneCarriesUpdate(t *testing.T) {
	n := updateNode(t, t.TempDir(), newCode(16))
	defer n.cancel()
	data := randomBytes(300 << 10)
	s := appRelease(t, 7, data, ownerKey)
	hash := describe("app.apk", data).SHA256
	call := func(method, path string, body []byte) (int, string) {
		req, _ := http.NewRequest(method, "http://"+n.http+path, bytes.NewReader(body))
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		defer resp.Body.Close()
		out, _ := io.ReadAll(resp.Body)
		return resp.StatusCode, string(out)
	}
	if c, _ := call("PUT", "/v1/release/file/"+hash, data); c != 404 {
		t.Error("a file nobody announced gave", c)
	}
	raw, _ := json.Marshal(s)
	if c, out := call("POST", "/v1/release", raw); c != 200 || !strings.Contains(out, hash) {
		t.Fatal(c, out)
	}
	if c, _ := call("PUT", "/v1/release/file/"+hash, data[:100<<10]); c != 400 { // the link broke
		t.Error("half a file gave", c)
	}
	if _, out := call("POST", "/v1/release", raw); !strings.Contains(out, `"have":102400`) {
		t.Error("cannot continue: ", out)
	}
	if c, _ := call("PUT", "/v1/release/file/"+hash+"?from=200000", data); c != 416 {
		t.Error("a gap gave", c)
	}
	wrong := bytes.Clone(data)
	wrong[250<<10] ^= 1
	if c, _ := call("PUT", "/v1/release/file/"+hash+"?from=102400", wrong[100<<10:]); c != 400 || n.apkFile() != "" {
		t.Error("a changed file gave", c)
	}
	if c, _ := call("PUT", "/v1/release/file/"+hash, append(bytes.Clone(data), 1)); c != 400 {
		t.Error("a long file gave", c)
	}
	if c, _ := call("PUT", "/v1/release/file/"+hash, data); c != 204 {
		t.Error("the file gave", c)
	}
	if c, out := call("GET", "/v1/release/android", nil); c != 200 || !strings.Contains(out, "sig") {
		t.Error(c, out)
	}
	if c, out := call("GET", "/v1/release/file/"+hash, nil); c != 200 || out != string(data) {
		t.Error("download gave", c)
	}
	if c, _ := call("POST", "/v1/release", raw); c != 409 {
		t.Error("the same again gave", c)
	}
	if c, _ := call("GET", "/v1/release/file/..%2f..%2fserver.db", nil); c != 404 {
		t.Error("a path gave", c)
	}
	if c, _ := call("POST", "/admin/update", raw); c != 403 {
		t.Error("the control page without its mark gave", c)
	}
}

// TestSelfUpdate builds real programs, replaces a running one, and checks that a broken one is undone.
func TestSelfUpdate(t *testing.T) {
	if testing.Short() || runtime.GOOS == "windows" {
		t.Skip("builds programs")
	}
	pub := hex.EncodeToString(ownerPub)
	src := t.TempDir()
	if out, err := exec.Command("cp", "-r", ".", src).CombinedOutput(); err != nil {
		t.Fatal(string(out))
	}
	keys, _ := os.ReadFile("releases/keys.go")
	i := bytes.Index(keys, []byte("trusted = []string{"))
	j := i + bytes.IndexByte(keys[i:], '}')
	os.WriteFile(filepath.Join(src, "releases/keys.go"), []byte(string(keys[:i])+`trusted = []string{"`+pub+`"`+string(keys[j:])), 0o600)
	mainGo, _ := os.ReadFile("main.go")
	build := func(v, extra string) []byte {
		text := strings.Replace(string(mainGo), `"`+version+`"`, `"`+v+`"`, 1)
		text = strings.Replace(text, "	portFile := ", extra+"	portFile := ", 1)
		os.WriteFile(filepath.Join(src, "main.go"), []byte(text), 0o600)
		exe := filepath.Join(src, "out-"+v)
		cmd := exec.Command("go", "build", "-o", exe, ".")
		cmd.Dir = src
		if out, err := cmd.CombinedOutput(); err != nil {
			t.Fatal(string(out))
		}
		raw, _ := os.ReadFile(exe)
		return raw
	}
	pack := func(v string, program []byte) (releases.Signed, map[string][]byte) {
		var b bytes.Buffer
		g := gzip.NewWriter(&b)
		w := tar.NewWriter(g)
		w.WriteHeader(&tar.Header{Name: "p", Mode: 0o755, Size: int64(len(program))})
		w.Write(program)
		w.Close()
		g.Close()
		f := describe("p.tar.gz", b.Bytes())
		f.System, f.Arch = runtime.GOOS, runtime.GOARCH
		s, err := releases.Sign(releases.Release{Product: releases.Server, Edition: edition, Version: v, Code: releases.CodeOf(v), Files: []releases.File{f}}, ownerKey)
		if err != nil {
			t.Fatal(err)
		}
		return s, map[string][]byte{"p.tar.gz": b.Bytes()}
	}
	dir := t.TempDir()
	exe, data := filepath.Join(dir, "server"), filepath.Join(dir, "data")
	os.WriteFile(exe, build("9.0.0", ""), 0o755)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	cmd := exec.CommandContext(ctx, exe, "-data", data, "-port", "17480", "-tls-port", "17443", "-port80=false", "-discovery=false", "-no-browser")
	if err := cmd.Start(); err != nil {
		t.Fatal(err)
	}
	defer cmd.Wait()
	defer cancel()
	const base = "http://127.0.0.1:17480/admin"
	state := func() map[string]any {
		resp, err := http.Get(base + "/api/state")
		if err != nil {
			return map[string]any{}
		}
		defer resp.Body.Close()
		m := map[string]any{}
		json.NewDecoder(resp.Body).Decode(&m)
		return m
	}
	wait := func(what string, f func(map[string]any) bool) map[string]any {
		t.Helper()
		for end := time.Now().Add(30 * time.Second); time.Now().Before(end); time.Sleep(100 * time.Millisecond) {
			if s := state(); f(s) {
				return s
			}
		}
		t.Fatal("timed out: ", what, state())
		return nil
	}
	post := func(path string, body io.Reader) (int, string) {
		req, _ := http.NewRequest("POST", base+path, body)
		req.Header.Set("X-LDC-Admin", "1")
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		defer resp.Body.Close()
		out, _ := io.ReadAll(resp.Body)
		return resp.StatusCode, strings.TrimSpace(string(out))
	}
	upload := func(v string, program []byte) {
		t.Helper()
		s, files := pack(v, program)
		tmp := t.TempDir()
		r, _ := releases.Open(s, []ed25519.PublicKey{ownerPub})
		for n, b := range files {
			os.WriteFile(filepath.Join(tmp, n), b, 0o600)
		}
		var z bytes.Buffer
		releases.WriteBundle(&z, []releases.Item{{Signed: s, Release: r}}, func(f releases.File) string { return filepath.Join(tmp, f.Name) })
		if c, out := post("/update", &z); c != 200 {
			t.Fatal(c, out)
		}
	}
	first := wait("the server starts", func(s map[string]any) bool { return s["version"] == "9.0.0" })
	if c, out := post("/api/update", strings.NewReader("{}")); c != 400 || out != "old_update" {
		t.Error("nothing new gave", c, out)
	}
	upload("9.1.0", build("9.1.0", ""))
	if c, out := post("/api/update", strings.NewReader("{}")); c != 200 {
		t.Fatal(c, out)
	}
	s := wait("the new version runs", func(s map[string]any) bool { return s["version"] == "9.1.0" })
	if s["id"] != first["id"] {
		t.Error("the server lost its identity")
	}
	time.Sleep(2 * time.Second) // past the trial run
	wait("it goes on running", func(s map[string]any) bool { return s["version"] == "9.1.0" })
	if cmd.Process.Signal(nil) != nil && cmd.ProcessState != nil {
		t.Error("the process that a terminal or service manager sees has ended")
	}

	upload("9.2.0", []byte("#!/bin/sh\nexit 1\n"))
	if c, out := post("/api/update", strings.NewReader("{}")); c != 400 || out != "does_not_run" {
		t.Error("a program that does not run gave", c, out)
	}
	// This one answers -version, then fails when it starts for real.
	upload("9.3.0", build("9.3.0", "	if true { return fmt.Errorf(\"broken\") }\n"))
	if c, out := post("/api/update", strings.NewReader("{}")); c != 200 {
		t.Fatal(c, out)
	}
	wait("the earlier version comes back", func(s map[string]any) bool {
		u, _ := s["updates"].(map[string]any)
		return s["version"] == "9.1.0" && u["failed"] == "9.3.0"
	})
}

// A neighbour that holds an update but hardly sends it does not keep others from giving it.
func TestSlowNeighbourIsPassedOver(t *testing.T) {
	if testing.Short() {
		t.Skip("waits for the measured time")
	}
	key, data := newCode(16), randomBytes(1<<20)
	s := appRelease(t, 5, data, ownerKey)
	n := updateNode(t, t.TempDir(), key)
	defer n.cancel()
	good := updateNode(t, t.TempDir(), key, n.addr)
	defer good.cancel()
	eventually(t, "the link", func() bool { n.mesh.mu.Lock(); defer n.mesh.mu.Unlock(); return n.mesh.peers[good.st.id] != nil })
	r, _ := releases.Open(s, []ed25519.PublicKey{ownerPub})
	// This one says that it has the file, and then does not answer.
	slow := &peer{id: strings.Repeat("ab", 32), out: make(chan peerMsg, 9), ctx: context.Background(), cancel: func() {}, files: map[string]*transfer{}}
	n.mesh.mu.Lock()
	n.mesh.peers[slow.id] = slow
	n.mesh.mu.Unlock()
	if _, err := n.mesh.up.Offer(s, slow.id); err != nil {
		t.Fatal(err)
	}
	eventually(t, "it is asked", func() bool { return len(slow.out) > 0 })
	if err := give(t, good.mesh.up, s, map[string][]byte{"app.apk": data}); err != nil {
		t.Fatal(err)
	}
	for end := time.Now().Add(pace + 10*time.Second); appCode(n.mesh.up) != r.Code; time.Sleep(100 * time.Millisecond) {
		if time.Now().After(end) {
			t.Fatal("still waiting for the slow one")
		}
	}
}

// A file with a wrong part from one neighbour is not held against another one.
func TestWrongPartIsFoundOut(t *testing.T) {
	key, data := newCode(16), randomBytes(1<<20)
	n := updateNode(t, t.TempDir(), key)
	defer n.cancel()
	s := appRelease(t, 5, data, ownerKey)
	os.WriteFile(n.mesh.up.path(describe("app.apk", data).SHA256)+partMesh, randomBytes(300<<10), 0o600)
	good := updateNode(t, t.TempDir(), key, n.addr)
	defer good.cancel()
	give(t, good.mesh.up, s, map[string][]byte{"app.apk": data})
	n.mesh.up.wake[releases.Android] <- struct{}{}
	for end := time.Now().Add(45 * time.Second); appCode(n.mesh.up) != 5; time.Sleep(100 * time.Millisecond) {
		if time.Now().After(end) {
			t.Fatal("the good neighbour was given up")
		}
	}
}

// Two phones bring the same file. Neither spoils nor stops the other.
func TestSendersAreApart(t *testing.T) {
	n := updateNode(t, t.TempDir(), newCode(16))
	defer n.cancel()
	data := randomBytes(300 << 10)
	s := appRelease(t, 7, data, ownerKey)
	raw, _ := json.Marshal(s)
	call := func(who, method, path string, body []byte) (int, string) {
		req, _ := http.NewRequest(method, "http://"+n.http+path, bytes.NewReader(body))
		req.Header.Set(sender, who)
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		defer resp.Body.Close()
		out, _ := io.ReadAll(resp.Body)
		return resp.StatusCode, string(out)
	}
	file := "/v1/release/file/" + describe("app.apk", data).SHA256
	call("a", "POST", "/v1/release", raw)
	call("a", "PUT", file, data[:100<<10])
	call("b", "PUT", file, make([]byte, 200<<10))
	if _, out := call("b", "POST", "/v1/release", raw); !strings.Contains(out, `"have":204800`) {
		t.Error(out)
	}
	if _, out := call("a", "POST", "/v1/release", raw); !strings.Contains(out, `"have":102400`) {
		t.Error(out)
	}
	for i := range 2 * maxParts { // many names do not fill the disk
		call("x"+itoaTest(i), "PUT", file, []byte("x"))
	}
	if l, _ := filepath.Glob(n.mesh.up.dir + "/*" + partPhone + "*"); len(l) > maxParts {
		t.Error(len(l), "unfinished files")
	}
	if c, out := call("a", "PUT", file, data); c != 204 {
		t.Error(c, out)
	}
}

func itoaTest(i int) string { return string(rune('a'+i/26)) + string(rune('a'+i%26)) }

func TestOwnersAppStaysUnlessOlder(t *testing.T) {
	n := updateNode(t, t.TempDir(), newCode(16))
	defer n.cancel()
	data := randomBytes(1000)
	give(t, n.mesh.up, appRelease(t, 7, data, ownerKey), map[string][]byte{"app.apk": data})
	for code, own := range map[int64]bool{0: true, 6: false, 7: true, 8: true} {
		var b bytes.Buffer
		z := zip.NewWriter(&b)
		w, _ := z.Create("AndroidManifest.xml")
		w.Write(manifest(code))
		z.Close()
		os.WriteFile(n.apk, b.Bytes(), 0o600)
		if got := n.apkFile() == n.apk; got != own {
			t.Error("the owner's app with the number", code, "is offered:", got)
		}
	}
	for i := range manifest(5) { // cut or odd ones do no harm
		manifestCode(manifest(5)[:i])
		b := manifest(5)
		b[i] = 0xff
		manifestCode(b)
	}
}

// manifest makes the least of Android's binary XML that has a version code. 0 leaves it out.
func manifest(code int64) []byte {
	le := binary.LittleEndian
	res := le.AppendUint32(le.AppendUint32([]byte{0x80, 1, 8, 0}, 16), 0x01010000)
	res = le.AppendUint32(res, 0x0101021b)
	el := le.AppendUint32([]byte{2, 1, 16, 0}, 56)
	el = append(el, make([]byte, 16)...) // line, comment, namespace, name
	el = append(el, 20, 0, 20, 0, 1, 0, 0, 0, 0, 0, 0, 0)
	el = append(el, 0, 0, 0, 0)
	name := uint32(1)
	if code == 0 {
		name = 0
	}
	el = le.AppendUint32(el, name)
	el = append(el, 0xff, 0xff, 0xff, 0xff, 8, 0, 0, 0x10)
	el = le.AppendUint32(el, uint32(code))
	b := append([]byte{3, 0, 8, 0, 0, 0, 0, 0}, res...)
	return append(b, el...)
}

func TestVersionThatKeepsStoppingIsUndone(t *testing.T) {
	d := t.TempDir()
	exe := filepath.Join(d, "server")
	os.WriteFile(exe, []byte("new"), 0o755)
	if tooManyStarts(d, exe) != nil {
		t.Fatal("nothing to go back to")
	}
	if _, err := os.Stat(filepath.Join(d, startsFile)); err == nil {
		t.Error("starts are counted without an update")
	}
	os.WriteFile(exe+".old", []byte("earlier"), 0o755)
	for i := range maxStarts {
		if tooManyStarts(d, exe) != nil {
			t.Fatal("gave up at start", i+1)
		}
	}
	if tooManyStarts(d, exe) == nil {
		t.Fatal("it goes on for ever")
	}
	os.WriteFile(filepath.Join(d, startsFile), []byte("0.0.1 9\n"), 0o600)
	if tooManyStarts(d, exe) != nil {
		t.Error("the starts of another version count")
	}
}
