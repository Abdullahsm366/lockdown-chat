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
)

// One program, two jobs: the server of a house, and messages for the person at this computer. Each runs as a process
// of its own. A small file says what this computer is for.

// userNext starts the program again after everything is closed.
var userNext func() error

func readRole(dir string) string {
	raw, err := os.ReadFile(filepath.Join(dir, "role"))
	if s := strings.TrimSpace(string(raw)); err == nil && (s == "user" || s == "server" || s == "both") {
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

// chooseMode says whether this start is for messages. Whoever has a server already, or starts one with its own
// options, gets the server as before.
func chooseMode(mode, dir, serverData string, serverFlags, noBrowser bool) (user, alsoServer bool) {
	role := readRole(dir)
	switch {
	case mode == "user":
		return true, false
	case mode == "server" || serverFlags || noBrowser:
		return false, false
	case role == "user":
		return true, false
	case role == "both":
		return true, true
	case role == "server":
		return false, false
	}
	return !isFile(filepath.Join(serverData, "server2.db")) && !isFile(filepath.Join(serverData, "server.db")), false
}

// openMessages is what the button in the server's page does. It is nil where there is no such button.
var openMessages func() error

// alsoMessages makes this computer both, and starts the messages next to the server. A program that is running already
// shows its page instead, and learns there that the server is beside it.
func alsoMessages(dir string) error {
	if err := writeRole(dir, "both"); err != nil {
		return err
	}
	return spawnSelf("-mode", "user")
}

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
	Port   int    `json:"port"`
	Secret string `json:"secret"`
}

// askRunning asks the running program for an address that opens its page.
func askRunning(dir string) (string, error) {
	raw, err := os.ReadFile(filepath.Join(dir, "gate"))
	var g gate
	if err != nil || json.Unmarshal(raw, &g) != nil {
		return "", errors.New("the program is running, but its page is unknown")
	}
	r, err := http.NewRequest("POST", fmt.Sprintf("http://127.0.0.1:%d/u/ticket", g.Port), nil)
	if err != nil {
		return "", err
	}
	r.Header.Set(headerGate, g.Secret)
	res, err := (&http.Client{Timeout: 3 * time.Second, Transport: &http.Transport{Proxy: nil}}).Do(r)
	if err != nil {
		return "", err
	}
	defer res.Body.Close()
	var out struct{ URL string }
	if json.NewDecoder(io.LimitReader(res.Body, 4096)).Decode(&out) != nil || !strings.HasPrefix(out.URL, fmt.Sprintf("http://localhost:%d/#k=", g.Port)) {
		return "", errors.New("the program did not answer")
	}
	return out.URL, nil
}

func runUser(dir string, port int, noBrowser bool) error {
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	// The system frees this lock when the program ends, however it ends.
	one, err := bolt.Open(filepath.Join(dir, "running"), 0o600, &bolt.Options{Timeout: time.Second})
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
	if f, err := os.OpenFile(filepath.Join(dir, "user.log"), os.O_CREATE|os.O_WRONLY|os.O_TRUNC, 0o600); err == nil {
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
	a.version = fileMark(a.exe)
	a.spawn = func(args ...string) error { return spawnFrom(a.exe, args...) } // the path of now: an update moves this file away
	os.Args = []string{os.Args[0], "-mode", "user", "-user-port", itoa(port)} // an update starts the program again with these
	if a.role == "user" {                                                     // next to a server, the server looks after this
		if back := tooManyStarts(a.news.up.dir, a.exe); back != nil {
			log.Print("updates: this version keeps stopping, going back to the one before")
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
	raw, _ := json.Marshal(gate{p, a.secret})
	if err := writeWhole(filepath.Join(dir, "gate"), raw); err != nil {
		return err
	}
	if isUser(dir) {
		u, err := openUser(dir, nil)
		if err != nil {
			return fmt.Errorf("your messages could not be opened: %w\n%s", err, dir)
		}
		a.begin(u)
	}
	defer a.end()
	srv := &http.Server{Handler: a.routes(), ReadHeaderTimeout: 10 * time.Second, IdleTimeout: 2 * time.Minute}
	defer srv.Close()
	errc := make(chan error, 2)
	for _, l := range ls {
		go func() { errc <- srv.Serve(l) }()
	}
	if a.role == "user" {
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
