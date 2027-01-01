package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"strings"
	"sync"
	"syscall"
	"time"

	bolt "go.etcd.io/bbolt"
	berr "go.etcd.io/bbolt/errors"

	"lockdownchat/server/releases"
)

// The server of a house and the messages of the person at this computer are two programs. Up to version 0.11 they were
// one, and a small file said what the computer was for. That file is still read, so that nobody loses messages on the way:
// the server program goes on with them, as a process of its own, until Lockdown Chat has been started once.

const apart = "apart" // Lockdown Chat has the messages now. Version 0.11 takes this for an unanswered question.

// userNext starts the program again after everything is closed.
var userNext func() error

func readRole(dir string) string {
	raw, err := os.ReadFile(filepath.Join(dir, "role"))
	if s := strings.TrimSpace(string(raw)); err == nil && (s == "user" || s == "server" || s == "both" || s == apart) {
		return s
	}
	return ""
}

func writeRole(dir, role string) error {
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	return writeWhole(filepath.Join(dir, "role"), []byte(role))
}

func userDir(base string) string { return filepath.Join(base, "LockdownChat") }

// chooseMode says whether the server program was started for the messages of version 0.11, and whether they have to run
// next to the server. A computer that was only for messages does not become a server by itself.
func chooseMode(mode, dir string, serverFlags, noBrowser bool) (user, also bool) {
	role := readRole(dir)
	switch {
	case mode == "user":
		return true, false
	case mode == "server" || serverFlags || noBrowser:
		return false, false
	case !isUser(dir):
		return false, false
	}
	return role == "user", role == "both"
}

// oldMessages tells whether this computer still has its messages in the server program. The server's page says so.
var oldMessages = func() bool { return false }

// spawnSelf starts this program once more, on its own.
func spawnSelf(args ...string) error {
	exe, err := os.Executable()
	if err != nil {
		return err
	}
	return spawnFrom(exe, args...)
}

func spawnFrom(exe string, args ...string) error {
	cmd := detached(exe, args...)
	if err := cmd.Start(); err != nil {
		return err
	}
	return cmd.Process.Release()
}

type gate struct {
	Port    int    `json:"port"`
	Secret  string `json:"secret"`
	Product string `json:"product"` // empty up to version 0.11
	Version string `json:"version"`
}

func readGate(dir string) (g gate, err error) {
	raw, err := os.ReadFile(filepath.Join(dir, "gate"))
	if err != nil || json.Unmarshal(raw, &g) != nil || g.Port == 0 {
		return g, errors.New("the program is running, but its page is unknown")
	}
	return g, nil
}

// outranks tells whether this program takes the place of the one that is running: Lockdown Chat that of the server
// program, and a newer version that of an older one.
func (g gate) outranks() bool {
	return product == releases.Messages && (g.Product != product || releases.CodeOf(g.Version) < releases.CodeOf(version))
}

func (g gate) ask(path string, head map[string]string, body string, out any) error {
	r, err := http.NewRequest("POST", fmt.Sprintf("http://127.0.0.1:%d%s", g.Port, path), strings.NewReader(body))
	if err != nil {
		return err
	}
	for k, v := range head {
		r.Header.Set(k, v)
	}
	res, err := (&http.Client{Timeout: 3 * time.Second, Transport: &http.Transport{Proxy: nil}}).Do(r)
	if err != nil {
		return err
	}
	defer res.Body.Close()
	raw, _ := io.ReadAll(io.LimitReader(res.Body, 4096))
	if res.StatusCode != http.StatusOK {
		return errors.New(strings.TrimSpace(string(raw)))
	}
	return json.Unmarshal(raw, out)
}

var errOldLocked = errors.New("Your messages are open in the earlier program, and it is locked. Unlock it on its page, close the program under “My account”, and start Lockdown Chat again.")

// say gives a text in the language of the system, when this build has it.
func say(text string) string {
	var lang struct{ Text map[string]string }
	for code := systemLang(); code != ""; code = code[:max(strings.LastIndex(code, "-"), 0)] { // fr-CA, then fr
		if raw, err := webFS.ReadFile("web/lang/" + code + ".json"); err == nil && json.Unmarshal(raw, &lang) == nil && lang.Text[text] != "" {
			return lang.Text[text]
		}
	}
	return text
}

// leave asks the running program to close. Versions up to 0.11 know only the way that their page uses.
func (g gate) leave() error {
	var ok struct{}
	if g.Product != "" {
		return g.ask("/u/leave", map[string]string{headerGate: g.Secret}, "", &ok)
	}
	var t struct{ URL string }
	if err := g.ask("/u/ticket", map[string]string{headerGate: g.Secret}, "", &t); err != nil {
		return err
	}
	_, key, _ := strings.Cut(t.URL, "#k=")
	var s struct{ Key string }
	if err := g.ask("/u/open", map[string]string{headerUser: "new", headerGate: key}, "", &s); err != nil {
		return err
	}
	err := g.ask("/u/api/quit", map[string]string{headerUser: s.Key}, "{}", &ok)
	if err != nil && err.Error() == errLocked.Error() {
		return errOldLocked
	}
	return err
}

// askRunning asks the running program for an address that opens its page.
func askRunning(dir string) (string, error) {
	g, err := readGate(dir)
	if err != nil {
		return "", err
	}
	var out struct{ URL string }
	if g.ask("/u/ticket", map[string]string{headerGate: g.Secret}, "", &out) != nil || !strings.HasPrefix(out.URL, fmt.Sprintf("http://localhost:%d/#k=", g.Port)) {
		return "", errors.New("the program did not answer")
	}
	return out.URL, nil
}

func runUser(dir string, port int, noBrowser bool) error {
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	// The system frees this lock when the program ends, however it ends.
	patience := time.Second
	if noBrowser { // nobody sees that it did not start, and the one before may only be closing
		patience = 8 * time.Second
	}
	one, err := bolt.Open(filepath.Join(dir, "running"), 0o600, &bolt.Options{Timeout: patience})
	if errors.Is(err, berr.ErrTimeout) {
		if g, gerr := readGate(dir); gerr == nil && g.outranks() {
			if err = g.leave(); err == nil {
				one, err = bolt.Open(filepath.Join(dir, "running"), 0o600, &bolt.Options{Timeout: 20 * time.Second})
			}
			if errors.Is(err, errOldLocked) {
				if u, uerr := askRunning(dir); uerr == nil && !noBrowser {
					openBrowser(u)
				}
				return errors.New(say(err.Error()))
			}
			if err != nil { // two programs must never have the messages open
				return fmt.Errorf("the earlier program did not close: %w", err)
			}
		}
	}
	if errors.Is(err, berr.ErrTimeout) {
		if noBrowser {
			return nil
		}
		var u string
		for range 10 { // it may only just have started
			if u, err = askRunning(dir); err == nil {
				openBrowser(u)
				fmt.Println("Already running:", u)
				return nil
			}
			time.Sleep(500 * time.Millisecond)
		}
		return err
	}
	if err != nil {
		return err
	}
	defer one.Close()
	if err := openProblems(dir); err != nil {
		log.Print("problems: ", err)
	}
	defer flushProblems()
	if f, err := keptLog(dir, userLog); err == nil {
		defer f.Close()
		log.SetOutput(io.MultiWriter(f, os.Stderr))
		if !hasConsole {
			log.SetOutput(f)
		}
	}
	ctx, cancel := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer cancel()
	a := newUserApp(ctx, dir)
	if a.exe, err = os.Executable(); err == nil {
		a.exe, err = filepath.EvalSymlinks(a.exe)
	}
	if err != nil {
		return err
	}
	a.browse = openBrowser // for a call, also when the program started without a page
	a.version = fileMark(a.exe)
	a.spawn = func(args ...string) error { return spawnFrom(a.exe, args...) }     // the path of now: an update moves this file away
	os.Args = append([]string{os.Args[0]}, userArgs("-user-port", itoa(port))...) // an update starts the program again with these
	if a.role != "both" {                                                         // next to a server, the server looks after this
		if back := tooManyStarts(a.news.up.dir, a.exe); back != nil {
			log.Print("updates: this version keeps stopping, going back to the one before")
			problem("error", "update.back", nil)
			next = back
			return nil
		}
	}
	var once sync.Once
	a.stop = func() { once.Do(func() { time.Sleep(300 * time.Millisecond); cancel() }) }
	ls, p, err := listenLocal(port)
	if err != nil {
		return err
	}
	a.port = p
	raw, _ := json.Marshal(gate{p, a.secret, product, version})
	if err := writeWhole(filepath.Join(dir, "gate"), raw); err != nil {
		return err
	}
	if isUser(dir) {
		u, err := openUser(dir, nil, nil)
		if err != nil {
			return fmt.Errorf("your messages could not be opened: %w\n%s", err, dir)
		}
		a.begin(u)
		if u.own.Out {
			a.erase(u, true)
		}
	}
	defer a.end()
	if product == releases.Messages { // only now, when the account has opened here
		if err := a.takeOver(); err != nil {
			return err
		}
		shortcut(dir, "Lockdown Chat")
	}
	srv := &http.Server{Handler: a.routes(), ReadHeaderTimeout: 10 * time.Second, IdleTimeout: 2 * time.Minute}
	defer srv.Close()
	errc := make(chan error, 2)
	for _, l := range ls {
		go func() { errc <- srv.Serve(l) }()
	}
	if a.role != "both" {
		if err := os.MkdirAll(a.news.up.dir, 0o700); err != nil {
			return err
		}
		a.news.up.Started(a.exe)
	}
	if u := a.Ticket(); !noBrowser {
		fmt.Println("Messages (this computer only):", u)
		openBrowser(u)
	}
	select {
	case <-ctx.Done():
		return nil
	case err := <-errc:
		return err
	}
}

const userLog = "user.log"

// userArgs are the options with which this program starts its messages again.
func userArgs(more ...string) []string {
	if product == releases.Messages {
		return more
	}
	return append([]string{"-mode", "user"}, more...)
}

// takeOver makes this the program of the messages on this computer.
func (a *UserApp) takeOver() error {
	if readRole(a.dir) != apart {
		if err := writeRole(a.dir, apart); err != nil {
			return err
		}
	}
	if userStarts() { // the line may still name the earlier program, or an earlier place of this one
		if err := setUserStart(true, a.exe); err != nil {
			log.Print("start with the computer: ", err)
			problem("error", "start.line", err)
		}
	}
	return nil
}

// bothLocal listens on 127.0.0.1 and on ::1, because "localhost" can mean either. A port that another program has on
// one of them is left alone, or that program could answer in this one's place.
func bothLocal(port int, listen func(string) (net.Listener, error), taken func(int) bool) ([]net.Listener, int, error) {
	six := false
	if l, err := listen("[::1]:0"); err == nil {
		l.Close()
		six = true
	}
	err := errors.New("no free port")
	for p := port; p < port+20; p++ {
		if p != 0 && taken(p) {
			continue
		}
		var a, b net.Listener
		if a, err = listen(fmt.Sprintf("127.0.0.1:%d", p)); err != nil {
			continue
		}
		p := a.Addr().(*net.TCPAddr).Port
		if !six {
			return []net.Listener{a}, p, nil
		}
		if b, err = listen(fmt.Sprintf("[::1]:%d", p)); err == nil {
			return []net.Listener{a, b}, p, nil
		}
		a.Close()
	}
	return nil, 0, err
}
