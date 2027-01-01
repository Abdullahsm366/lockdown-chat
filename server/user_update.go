package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net/http"
	"os"
	"path/filepath"
	"runtime"
	"time"

	"lockdownchat/server/releases"
)

// Updates of a computer that is only for messages. The server that it is connected to offers the signed release that
// it holds, as it does to phones. What arrives is trusted for its signature, not for the server. Nothing is fetched
// or installed until the person asks. Up to version 0.11 one program did both jobs. Where it still does, only the
// server replaces it, and the messages move to the new one after the server's trial is over.

var (
	afterTrial  = trialTime + 15*time.Second
	updateEvery = 30 * time.Minute
)

type userUpdates struct {
	up    *Updates
	offer *releases.Item
	busy  bool
	seen  string    // the program on the disk, when it was last looked at
	since time.Time // since when it is that one
}

// ask gets the signed description of the newest release that the server has.
func (n *userUpdates) ask(ctx context.Context, hc *http.Client, base string) (*releases.Item, error) {
	r, err := http.NewRequestWithContext(ctx, "GET", base+"/v1/release/"+n.up.self, nil)
	if err != nil {
		return nil, err
	}
	res, err := hc.Do(r)
	if err != nil {
		return nil, err
	}
	defer res.Body.Close()
	if res.StatusCode == http.StatusNotFound {
		return nil, nil
	}
	var s releases.Signed
	if res.StatusCode != http.StatusOK || json.NewDecoder(io.LimitReader(res.Body, 2*releases.MaxSigned)).Decode(&s) != nil {
		return nil, releases.ErrFormat
	}
	rel, err := releases.Open(s, n.up.keys)
	if err != nil {
		return nil, err
	}
	if rel.Product != n.up.self {
		return nil, releases.ErrFormat
	}
	if rel.Edition != n.up.edition {
		return nil, errEdition
	}
	if _, ok := rel.For(runtime.GOOS, runtime.GOARCH); !ok || rel.Code <= releases.CodeOf(version) {
		return nil, nil
	}
	return &releases.Item{Signed: s, Release: rel}, nil
}

// get brings the one file of the release that this computer needs, and checks it before it gets its name.
func (n *userUpdates) get(ctx context.Context, hc *http.Client, base string, it releases.Item) error {
	f, ok := it.Release.For(runtime.GOOS, runtime.GOARCH)
	if !ok {
		return errNoProgram
	}
	if err := os.MkdirAll(n.up.dir, 0o700); err != nil {
		return err
	}
	if f.Check(n.up.path(f.SHA256)) != nil {
		r, err := http.NewRequestWithContext(ctx, "GET", base+"/v1/release/file/"+f.SHA256, nil)
		if err != nil {
			return err
		}
		res, err := hc.Do(r)
		if err != nil {
			return err
		}
		defer res.Body.Close()
		if res.StatusCode != http.StatusOK {
			return fmt.Errorf("the server answered %d", res.StatusCode)
		}
		part := n.up.path(f.SHA256) + ".in"
		out, err := os.OpenFile(part, os.O_CREATE|os.O_TRUNC|os.O_WRONLY, 0o600)
		if err != nil {
			return err
		}
		_, err = io.Copy(out, io.LimitReader(res.Body, f.Size+1))
		if cerr := out.Close(); err == nil {
			err = cerr
		}
		if err != nil {
			os.Remove(part)
			return err
		}
		if err := n.up.keep(f, part); err != nil {
			return err
		}
	}
	n.up.mu.Lock()
	n.up.held = map[string]releases.Item{n.up.self: it}
	n.up.clean()
	n.up.mu.Unlock()
	return nil
}

func (u *User) serverNow() (*http.Client, string) {
	u.mu.Lock()
	defer u.mu.Unlock()
	if u.srv == nil || !u.srv.ready {
		return nil, ""
	}
	return pinned(u.srv.fp), "https://" + u.srv.addr
}

// RunUpdates looks for a newer version on the server, and notices when the program on the disk is another one.
func (a *UserApp) RunUpdates(ctx context.Context, u *User) {
	var last time.Time
	from := ""
	for t := time.NewTicker(5 * time.Second); ; {
		select {
		case <-ctx.Done():
			t.Stop()
			return
		case <-t.C:
		}
		if a.look(time.Now()) {
			return
		}
		hc, base := u.serverNow()
		if hc == nil || a.both() || base == from && time.Since(last) < updateEvery {
			continue
		}
		from, last = base, time.Now()
		run, cancel := context.WithTimeout(ctx, 20*time.Second)
		it, err := a.news.ask(run, hc, base)
		cancel()
		if err != nil {
			log.Print("updates: ", err)
			continue
		}
		a.mu.Lock()
		if it != nil && (a.news.offer == nil || it.Release.Code > a.news.offer.Release.Code) {
			a.news.offer = it
		}
		a.mu.Unlock()
		a.changed("state")
	}
}

func (a *UserApp) both() bool { a.mu.Lock(); defer a.mu.Unlock(); return a.role == "both" }

// look moves to a new program by itself when no page is open. It gives true when this one is closing.
func (a *UserApp) look(at time.Time) bool {
	mark := fileMark(a.exe)
	a.mu.Lock()
	if mark != a.news.seen {
		a.news.seen, a.news.since = mark, at
	}
	move := a.newer(at) && len(a.subs) == 0 && a.role == "both"
	a.mu.Unlock()
	if move {
		log.Print("updates: moving to the version that the server installed")
		userNext = func() error { return a.spawn(userArgs("-no-browser")...) }
		go a.stop()
	}
	return move
}

// newer waits until the trial of a new program is over, because the earlier one may come back. a.mu is held.
func (a *UserApp) newer(at time.Time) bool {
	return a.version != "" && a.news.seen != "" && a.news.seen != a.version && at.Sub(a.news.since) > afterTrial
}

// view is what the page shows. a.mu is held.
func (n *userUpdates) view() obj {
	out := obj{"busy": n.busy}
	if n.offer != nil {
		out["version"], out["notes"] = n.offer.Release.Version, n.offer.Release.Notes
	}
	if raw, err := os.ReadFile(n.up.path(resultFile)); err == nil {
		out["failed"] = string(raw)
	}
	return out
}

func init() {
	userSlow["update"] = func(a *UserApp, u *User, _ *userIn, _ *http.Request) (any, error) {
		a.mu.Lock()
		it, busy := a.news.offer, a.news.busy
		if it == nil || busy || a.role == "both" {
			a.mu.Unlock()
			return nil, errOld
		}
		a.news.busy = true
		a.mu.Unlock()
		defer func() {
			a.mu.Lock()
			a.news.busy = false
			a.mu.Unlock()
		}()
		hc, base := u.serverNow()
		if hc == nil {
			return nil, errors.New("no_server_now")
		}
		ctx, cancel := context.WithTimeout(a.ctx, 10*time.Minute) // it goes on when the page is closed
		defer cancel()
		if newest, err := a.news.ask(ctx, hc, base); err == nil && newest != nil { // the server keeps the files of its newest one only
			it = newest
		}
		err := a.news.get(ctx, hc, base, *it)
		var s *swap
		if err == nil {
			s, err = a.news.up.Prepare(ctx, a.exe)
		}
		if err != nil {
			log.Print("updates: ", err)
			problem("error", "update.install", err)
			return nil, errors.New(updateErr(err))
		}
		next = s
		userNext = func() error { return a.spawn(userArgs()...) } // opens the page of whichever version runs then
		go a.stop()
		return nil, nil
	}
}

func userUpdatesDir(dir string) string { return filepath.Join(dir, "updates") }
