package main

import (
	"bytes"
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

type userPage struct {
	t         testing.TB
	a         *UserApp
	h         http.Handler
	host      string
	from      string
	user, key string
}

func newUserPage(t testing.TB) *userPage {
	ctx, cancel := context.WithCancel(context.Background())
	a := newUserApp(ctx, t.TempDir())
	a.port, a.stop, a.spawn = 7490, func() {}, func(...string) error { return nil }
	t.Cleanup(func() { cancel(); a.end() })
	return &userPage{t: t, a: a, h: a.routes(), host: "localhost:7490", from: "127.0.0.1:5"}
}

func (p *userPage) do(method, path string, body any, head ...string) (int, string) {
	raw, _ := json.Marshal(body)
	r := httptest.NewRequest(method, path, bytes.NewReader(raw))
	r.Host, r.RemoteAddr = p.host, p.from
	r.Header.Set(headerUser, p.user)
	r.Header.Set("X-LDC-Key", p.key)
	for i := 0; i < len(head); i += 2 {
		r.Header.Set(head[i], head[i+1])
	}
	w := httptest.NewRecorder()
	p.h.ServeHTTP(w, r)
	out, _ := io.ReadAll(w.Body)
	return w.Code, strings.TrimSpace(string(out))
}

func (p *userPage) api(action string, in obj, code int) map[string]any {
	p.t.Helper()
	got, text := p.do("POST", "/u/api/"+action, in)
	if got != code {
		p.t.Fatalf("%s: %d %s, not %d", action, got, text, code)
	}
	var out map[string]any
	json.Unmarshal([]byte(text), &out)
	return out
}

func (p *userPage) login() {
	p.t.Helper()
	_, k, _ := strings.Cut(p.a.Ticket(), "#k=")
	code, text := p.do("POST", "/u/open", nil, headerUser, "new", headerGate, k)
	var out struct{ Key string }
	if json.Unmarshal([]byte(text), &out); code != 200 || out.Key == "" {
		p.t.Fatal("no session: ", text)
	}
	p.user = out.Key
	if code, _ := p.do("POST", "/u/open", nil, headerUser, "new", headerGate, k); code != 403 {
		p.t.Fatal("a ticket worked twice")
	}
}

func TestUserPageIsOnlyForItsOwnBrowser(t *testing.T) {
	p := newUserPage(t)
	p.api("state", obj{}, 403)
	p.login()
	if s := p.api("state", obj{}, 200); s["account"] != false {
		t.Fatal(s)
	}
	for _, x := range [][2]string{{"evil.example:7490", "127.0.0.1:5"}, {"localhost:7490", "192.168.1.9:5"}} {
		q := *p
		q.host, q.from = x[0], x[1]
		for _, path := range []string{"/", "/user.js", "/lang.js", "/u/lock", "/u/events"} {
			if code, _ := q.do("GET", path, nil); code != 404 {
				t.Fatal(x, path, code)
			}
		}
		q.api("state", obj{}, 404)
	}
	if code, _ := p.do("POST", "/u/ticket", nil, headerGate, "wrong"); code != 404 {
		t.Fatal("a ticket without the secret")
	}
	if code, text := p.do("POST", "/u/ticket", nil, headerGate, p.a.secret); code != 200 || !strings.Contains(text, "#k=") {
		t.Fatal(text)
	}
	p.api("people", obj{}, 400) // no account yet
	p.api("make", obj{"name": "  "}, 400)
	p.api("make", obj{"name": "Anna"}, 200)
	p.api("make", obj{"name": "Eve"}, 404) // never a second one over the first
	p.api("restore", obj{"code": "x"}, 404)
	s := p.api("state", obj{}, 200)
	if s["me"].(map[string]any)["name"] != "Anna" {
		t.Fatal(s)
	}

	// The lock covers everything, and a new session does not open it.
	lock := func(action string, in obj, want int) string {
		t.Helper()
		code, text := p.do("POST", "/u/lock/"+action, in)
		if code != want {
			t.Fatal(action, code, text)
		}
		return text
	}
	lock("pin", obj{"pin": "482915"}, 400) // the recovery code has to be seen first
	code := p.api("code", obj{}, 200)["code"].(string)
	p.api("code.seen", obj{}, 200)
	var out struct{ Key string }
	json.Unmarshal([]byte(lock("pin", obj{"pin": "482915"}, 200)), &out)
	p.api("state", obj{}, 401)
	p.login()
	p.api("people", obj{}, 401)
	p.api("code", obj{}, 401)
	p.api("quit", obj{}, 401)
	if c, _ := p.do("POST", "/u/file?chat=room&name=x", nil); c != 401 {
		t.Fatal("a file past the lock")
	}
	p.key = out.Key
	p.api("people", obj{}, 200)
	p.key = ""
	lock("rescue", obj{"code": strings.ToLower(code)}, 200)
	p.api("people", obj{}, 200)
	p.api("say", obj{"chat": "room", "text": "hello"}, 200)
	if l := p.api("chat", obj{"id": "room"}, 200)["list"].([]any); len(l) != 1 {
		t.Fatal(l)
	}
	p.api("say", obj{"chat": strings.Repeat("ab", 32), "text": "hello"}, 400) // nobody known
	p.api("radar", obj{}, 200)
	p.api("look", obj{}, 200)
	p.api("need", obj{"c": "water", "place": "House 3", "n": 2}, 200)
	p.api("hidden", obj{"on": true}, 400) // the request shows the name
	p.api("nothing", obj{}, 404)
}

func TestUserPageTakesAccountOfBrowser(t *testing.T) {
	p := newUserPage(t)
	p.login()
	friend, foe := strings.Repeat("ab", 32), strings.Repeat("cd", 32)
	seed := strings.Repeat("07", 32)
	raw, _ := json.Marshal(obj{"sign": seed, "name": "%D8%B3%D8%A7%D8%B1%D8%A9", "ts": 5, "keys": []obj{{"seed": strings.Repeat("08", 32), "since": now(), "until": 0}}, "accepted": []string{friend}, "barred": obj{foe: "blocked"}})
	p.api("restore", obj{"code": "LDC-ACCOUNT-" + text64([]byte("nonsense"))}, 400)
	p.api("restore", obj{"code": "LDC-ACCOUNT-" + text64(raw)}, 200)
	u, _ := p.a.open()
	u.mu.Lock()
	defer u.mu.Unlock()
	if u.set.Name != "\u0633\u0627\u0631\u0629" || !u.isOK(friend) || u.bar(foe) != "blocked" || len(u.set.Keys) != 1 || u.card.TS <= 5 && u.card.TS != 5 {
		t.Fatal(u.set.Name, u.people)
	}
}

func TestChooseMode(t *testing.T) {
	for _, x := range []struct {
		role, mode            string
		account, flags, quiet bool
		user, also            bool
	}{
		{"", "", false, false, false, false, false},
		{"", "", true, false, false, false, false},
		{"user", "", true, false, false, true, false}, // it does not become a server by itself
		{"user", "", false, false, false, false, false},
		{"user", "", true, false, true, false, false}, // the automatic start of a server
		{"user", "", true, true, false, false, false},
		{"user", "server", true, false, false, false, false},
		{"both", "", true, false, false, false, true},
		{"both", "", false, false, false, false, false},
		{"both", "", true, false, true, false, false},
		{"both", "user", true, false, true, true, false},
		{"server", "", true, false, false, false, false},
		{apart, "", true, false, false, false, false},
	} {
		dir := t.TempDir()
		if x.role != "" {
			writeRole(dir, x.role)
		}
		if x.account {
			os.WriteFile(filepath.Join(dir, userFile), nil, 0o600)
		}
		if user, also := chooseMode(x.mode, dir, x.flags, x.quiet); user != x.user || also != x.also {
			t.Errorf("%+v: %v %v", x, user, also)
		}
	}
}
