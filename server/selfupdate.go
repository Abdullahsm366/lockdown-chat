package main

import (
	"context"
	"errors"
	"fmt"
	"log"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"time"

	"lockdownchat/server/releases"
)

const (
	resultFile = "failed"  // the version that did not start, for the control page
	aliveFile  = "started" // written once the server is up
	startsFile = "starts"  // how often a new version was started before it ran well
	trialTime  = 90 * time.Second
	wellAfter  = 10 * time.Minute
	maxStarts  = 4 // the trial and the first real start are two of them
)

var (
	errNoProgram = errors.New("no_program") // the update has nothing for this kind of computer
	errBroken    = errors.New("does_not_run")
)

// swap is a new program that is ready to take the place of this one.
type swap struct {
	exe, fresh, version string
	dir                 string // of the updates
}

// Prepare unpacks the new program next to the present one and runs it once, before anything is replaced.
func (u *Updates) Prepare(ctx context.Context, exe string) (*swap, error) {
	u.mu.Lock()
	h, ok := u.held[u.self]
	u.mu.Unlock()
	if !ok || h.Release.Code <= releases.CodeOf(version) {
		return nil, errOld
	}
	f, ok := h.Release.For(runtime.GOOS, runtime.GOARCH)
	if !ok {
		return nil, errNoProgram
	}
	if err := f.Check(u.path(f.SHA256)); err != nil {
		return nil, err
	}
	fresh := exe + ".new"
	if runtime.GOOS == "windows" {
		fresh = strings.TrimSuffix(exe, ".exe") + ".new.exe" // Windows runs a program by its extension
	}
	os.Remove(fresh)
	out, err := os.OpenFile(fresh, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0o755)
	if err != nil {
		if errors.Is(err, os.ErrPermission) {
			return nil, errDenied
		}
		return nil, err
	}
	err = releases.Program(u.path(f.SHA256), f.Name, out)
	if cerr := out.Close(); err == nil {
		err = cerr
	}
	if err == nil {
		ctx, cancel := context.WithTimeout(ctx, 30*time.Second)
		defer cancel()
		var said []byte
		if said, err = exec.CommandContext(ctx, fresh, "-version").Output(); err != nil || strings.TrimSpace(string(said)) != about(u.self, h.Release.Version) {
			log.Printf("updates: the new program answered %q: %v", said, err)
			err = errBroken
		}
	}
	if err != nil {
		os.Remove(fresh)
		return nil, err
	}
	return &swap{exe: exe, fresh: fresh, version: h.Release.Version, dir: u.dir}, nil
}

// Started tells an earlier version, which may be waiting, that this one is up. The earlier one is deleted
// only after this one has run well for a while.
func (u *Updates) Started(exe string) {
	if err := os.WriteFile(u.path(aliveFile), []byte(version), 0o600); err != nil {
		log.Print("updates: ", err)
		problem("error", "update.install", err)
	}
	time.AfterFunc(wellAfter, func() {
		for _, f := range []string{exe + ".old", exe + ".bad", u.path(startsFile)} {
			os.Remove(f)
		}
	})
}

// undo puts the earlier program back.
type undo struct{ exe, dir string }

// tooManyStarts counts the starts of a new version. When it keeps ending early, it gives the way back.
func tooManyStarts(dir, exe string) *undo {
	if fi, err := os.Stat(exe + ".old"); err != nil || !fi.Mode().IsRegular() {
		return nil
	}
	file, n, of := filepath.Join(dir, startsFile), 0, ""
	if raw, err := os.ReadFile(file); err == nil {
		fmt.Sscan(string(raw), &of, &n)
	}
	if of != version {
		n = 0
	}
	if n >= maxStarts {
		return &undo{exe, dir}
	}
	os.MkdirAll(dir, 0o700)
	if err := os.WriteFile(file, fmt.Appendln(nil, version, n+1), 0o600); err != nil {
		log.Print("updates: ", err)
		problem("error", "update.install", err)
	}
	return nil
}

func (b *undo) Do() error {
	os.Remove(filepath.Join(b.dir, startsFile))
	os.Remove(b.exe + ".bad")
	if err := os.Rename(b.exe, b.exe+".bad"); err != nil { // Windows does not delete a program that runs
		return err
	}
	if err := os.Rename(b.exe+".old", b.exe); err != nil {
		return errors.Join(err, os.Rename(b.exe+".bad", b.exe))
	}
	os.WriteFile(filepath.Join(b.dir, resultFile), []byte(version), 0o600)
	return again(b.exe)
}

// Do replaces the program after the server has closed. If the new one does not start, the old one comes back.
// Messages are not touched: what a new version writes in its first minutes must leave the data of the old one as it was (see open.go).
func (s *swap) Do() error {
	old := s.exe + ".old"
	os.Remove(old)
	os.Remove(filepath.Join(s.dir, resultFile))
	os.Remove(filepath.Join(s.dir, aliveFile))
	os.Remove(filepath.Join(s.dir, startsFile))
	if err := os.Rename(s.exe, old); err != nil {
		os.Remove(s.fresh)
		return s.failed(err)
	}
	if err := os.Rename(s.fresh, s.exe); err != nil {
		return s.failed(errors.Join(err, os.Rename(old, s.exe)))
	}
	cmd := exec.Command(s.exe, startArgs()...)
	cmd.Stdout, cmd.Stderr = os.Stdout, os.Stderr
	err := cmd.Start()
	if err == nil {
		err = s.trial(cmd)
	}
	if err == nil {
		return handOver(cmd, s.exe)
	}
	if back := errors.Join(os.Remove(s.exe), os.Rename(old, s.exe)); back != nil {
		err = errors.Join(err, back)
	}
	return s.failed(err)
}

func (s *swap) trial(cmd *exec.Cmd) error {
	ended := make(chan error, 1)
	go func() { ended <- cmd.Wait() }()
	limit := time.After(trialTime)
	for {
		select {
		case err := <-ended:
			return fmt.Errorf("version %s stopped at once: %v", s.version, err)
		case <-limit:
			cmd.Process.Kill()
			<-ended
			return fmt.Errorf("version %s did not start in time", s.version)
		case <-time.After(200 * time.Millisecond):
		}
		if raw, _ := os.ReadFile(filepath.Join(s.dir, aliveFile)); string(raw) == s.version {
			return nil
		}
	}
}

// failed leaves a note for the control page and starts the old program again.
func (s *swap) failed(err error) error {
	os.WriteFile(filepath.Join(s.dir, resultFile), []byte(s.version), 0o600)
	fmt.Fprintln(os.Stderr, "update:", err)
	return again(s.exe)
}
