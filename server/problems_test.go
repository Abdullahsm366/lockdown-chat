package main

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"io/fs"
	"os"
	"os/exec"
	"path/filepath"
	"runtime/debug"
	"strings"
	"syscall"
	"testing"
	"time"
)

type fixture struct {
	Name   string          `json:"name"`
	Reason string          `json:"reason"`
	Report json.RawMessage `json:"report"`
	Raw    *string         `json:"raw"`
}

func fixtures(t *testing.T, name string) (list []fixture) {
	raw, err := os.ReadFile("testdata/reports/" + name)
	if err != nil || json.Unmarshal(raw, &list) != nil || len(list) == 0 {
		t.Fatal(name, err)
	}
	return
}

func TestReportFixtures(t *testing.T) {
	for _, f := range fixtures(t, "valid.json") {
		var b bytes.Buffer
		json.Compact(&b, f.Report)
		r, err := parseReport(b.Bytes())
		if err != nil {
			t.Error("refused: ", f.Name)
			continue
		}
		if again, err := parseReport(r.encode()); err != nil || again.ID != r.ID {
			t.Error("not the same after storing: ", f.Name)
		}
	}
	for _, f := range fixtures(t, "invalid.json") {
		if f.Raw != nil {
			f.Report = []byte(*f.Raw)
		}
		if _, err := parseReport(f.Report); err == nil {
			t.Error("accepted: ", f.Reason)
		}
	}
	good, _ := json.Marshal(newReport("server", "x"))
	for _, x := range [][2]string{{`"note"`, `"Note"`}, {`"note":"x"`, `"note":null`}, {`"n":1`, `"n":1,"N":2`}, {`"v":1`, `"v":true`}} {
		if _, err := parseReport(bytes.Replace(good, []byte(x[0]), []byte(x[1]), 1)); err == nil {
			t.Error("accepted: ", x)
		}
	}
}

func openJournal(t *testing.T, dir string) {
	if err := openProblems(dir); err != nil {
		t.Fatal(err)
	}
	j := theJournal()
	t.Cleanup(func() {
		debug.SetCrashOutput(nil, debug.CrashOptions{})
		problemMu.Lock()
		problems = nil
		problemMu.Unlock()
		j.saving.Lock() // a late write would bring the folder back
		j.file = filepath.Join(dir, "gone", "x")
		j.saving.Unlock()
	})
}

func TestJournal(t *testing.T) {
	dir := t.TempDir()
	os.WriteFile(filepath.Join(dir, "problems.json"), []byte("{broken"), 0o600)
	openJournal(t, dir)
	secret := &fs.PathError{Op: "open", Path: "/home/SECRETNAME/file 192.168.7.7", Err: syscall.EACCES}
	for range 3 {
		problem("error", "store.sweep", fmt.Errorf("SECRETTEXT: %w", secret))
	}
	problem("error", "SECRET code", secret) // not a code
	pageProblem("page", "TypeError", "admin.js", 12)
	pageProblem("page", "TypeError", "http://SECRETHOST/admin.js", 12)
	theJournal().save()
	l := problemEvents()
	if len(l) != 2 || l[1].N != 3 || l[1].Type != "syscall.Errno" || l[1].Num != int64(syscall.EACCES) || !strings.HasPrefix(l[1].Stack[0], "server.TestJournal problems_test.go:") {
		t.Fatalf("%+v", l)
	}
	raw, _ := os.ReadFile(filepath.Join(dir, "problems.json"))
	if bytes.Contains(raw, []byte("SECRET")) || bytes.Contains(newReport("server", "").encode(), []byte("SECRET")) || bytes.Contains(raw, []byte("home")) {
		t.Fatalf("%s", raw)
	}
	problem("crash", "first", nil)
	for i := range 80 {
		problem("error", fmt.Sprintf("a.b%d", i), errors.New("x"))
	}
	if l := problemEvents(); len(l) != maxProblems || l[maxProblems-1].Kind != "crash" {
		t.Fatal(len(l), l[len(l)-1])
	}
	j := theJournal()
	j.mu.Lock()
	j.list[0].Day = time.Now().AddDate(0, 0, -40).Format(time.DateOnly)
	j.mu.Unlock()
	j.save()
	openJournal(t, dir)
	if len(problemEvents()) != maxProblems-1 {
		t.Fatal("an old entry stayed, or all are gone: ", len(problemEvents()))
	}
	r := newReport("server", "")
	problem("error", "a.b79", errors.New("x"))
	forgetReported(r)
	if l := problemEvents(); len(l) != maxProblems-1-reportEvents+1 && len(l) != maxProblems-reportEvents {
		t.Fatal("reported errors stay: ", len(l))
	}
	problem("error", "newer", nil)
	theJournal().list[0].Ver = "9.9.9"
	if r := newReport("server", ""); r.Ver != "9.9.9" || len(r.Events) != 1 {
		t.Fatalf("mixed versions: %+v", r)
	}
	was := len(problemEvents())
	theJournal().tidy(time.Now().AddDate(0, 0, 29))
	if len(problemEvents()) != was {
		t.Fatal("forgotten too early")
	}
	theJournal().tidy(time.Now().AddDate(0, 0, 31))
	if len(problemEvents()) != 0 {
		t.Fatal("old errors stay while the program runs")
	}
	problem("error", "again", nil)
	forgetProblems()
	openJournal(t, dir)
	if len(problemEvents()) != 0 || hasCrash() {
		t.Fatal("not erased")
	}
}

func TestLargeReport(t *testing.T) {
	openJournal(t, t.TempDir())
	for i := range 40 {
		e := Event{Day: today(), Kind: "crash", Code: fmt.Sprintf("a%d", i), Type: "x", N: 1}
		for range 30 {
			e.Stack = append(e.Stack, strings.Repeat("g", 100))
		}
		theJournal().add(entry{e, version, "X 1"})
	}
	r := newReport("server", strings.Repeat("\u0639\U0001F600", 600))
	if _, err := parseReport(r.encode()); err != nil || r.Events[0].Code != "a39" || len(r.Events[0].Stack) != 15 {
		t.Fatal(err, len(r.encode()), len(r.Events), len(r.Events[0].Stack))
	}
}

func explode(kind string) {
	secret := "SECRETTEXT\ngoroutine 1 [running]:\nmain.SECRET(...)\n\t/home/SECRET/x.go:1"
	switch kind {
	case "panic":
		panic(secret)
	case "error":
		panic(&fs.PathError{Op: "open", Path: "/home/SECRETNAME", Err: errors.New(secret)})
	case "nil":
		var h *Hub
		h.mu.Lock()
	case "map":
		var m map[string]int
		m[secret] = 1
	case "index":
		_ = []byte(kind)[len(secret)]
	case "overflow":
		explode(kind)
	case "maps":
		m := map[int]int{}
		go func() {
			for {
				m[1]++
			}
		}()
		for {
			m[1]++
		}
	case "other": // in another goroutine, inside a function literal
		go func() { panic(secret) }()
		select {}
	}
}

// The program really crashes, in a process of its own, and the next start tells about it.
func TestCrash(t *testing.T) {
	if kind := os.Getenv("LDC_CRASH"); kind != "" {
		openProblems(os.Getenv("LDC_CRASH_DIR"))
		explode(kind)
		return
	}
	for kind, class := range map[string]string{"panic": "panic", "error": "panic", "nil": "SIGSEGV", "map": "runtime.nilmap", "index": "runtime.index", "overflow": "runtime.stackoverflow", "other": "panic", "maps": "runtime.fatal"} {
		dir := t.TempDir()
		c := exec.Command(os.Args[0], "-test.run=^TestCrash$")
		c.Env = append(os.Environ(), "LDC_CRASH="+kind, "LDC_CRASH_DIR="+dir)
		if c.Run() == nil {
			t.Fatal(kind, " did not crash")
		}
		openJournal(t, dir)
		l := problemEvents()
		if len(l) != 1 || l[0].Kind != "crash" || l[0].Type != class && class != "SIGSEGV" || len(l[0].Stack) == 0 || !strings.Contains(strings.Join(l[0].Stack, " "), "explode") || !hasCrash() {
			t.Fatalf("%s: %+v", kind, l)
		}
		t.Log(kind, l[0].Type, l[0].Stack)
		raw := newReport("server", "").encode()
		if _, err := parseReport(raw); err != nil || bytes.Contains(raw, []byte("SECRET")) || bytes.Contains(raw, []byte("home")) {
			t.Fatalf("%s: %s", kind, raw)
		}
		if raw, _ := os.ReadFile(filepath.Join(dir, "crash.txt")); len(raw) != 0 {
			t.Fatal("the raw text of the crash stayed")
		}
		seenCrash()
		openJournal(t, dir)
		if hasCrash() || len(problemEvents()) != 1 {
			t.Fatal("told twice, or forgotten")
		}
	}
}

func TestKeptLog(t *testing.T) {
	dir := t.TempDir()
	for i := range 8 {
		l, err := keptLog(dir, "server.log")
		if err != nil {
			t.Fatal(err)
		}
		fmt.Fprintf(l, "start %d\n", i)
		if i == 7 {
			for k := range 60000 {
				fmt.Fprintf(l, "line %d of many that fill the log\n", k)
			}
		}
		l.Close()
	}
	files, _ := os.ReadDir(dir)
	raw, _ := os.ReadFile(filepath.Join(dir, "server.log"))
	old, _ := os.ReadFile(filepath.Join(dir, "server.log.4"))
	if len(files) != keptStarts || len(raw) > keptSize || !bytes.HasPrefix(raw, []byte("start 7\n")) || !bytes.HasSuffix(raw, []byte("line 59999 of many that fill the log\n")) || string(old) != "start 3\n" {
		t.Fatal(len(files), len(raw), string(old))
	}
}

func TestLogsErased(t *testing.T) {
	dir := t.TempDir()
	for range 3 {
		l, _ := keptLog(dir, "user.log")
		l.Write([]byte("something\n"))
		l.Close()
	}
	old := time.Now().AddDate(0, 0, -31)
	os.Chtimes(filepath.Join(dir, "user.log.2"), old, old)
	forgetOldLogs(dir, "user.log", time.Now())
	if files, _ := os.ReadDir(dir); len(files) != 2 {
		t.Fatal("an old log stays")
	}
	l, _ := keptLog(dir, "user.log")
	defer l.Close()
	l.Write([]byte("before\n"))
	keep := time.Now().Add(29 * 24 * time.Hour)
	if tidyLogs(keep); func() bool { raw, _ := os.ReadFile(filepath.Join(dir, "user.log")); return len(raw) == 0 }() {
		t.Fatal("emptied too early")
	}
	tidyLogs(keep.Add(48 * time.Hour))
	if raw, _ := os.ReadFile(filepath.Join(dir, "user.log")); len(raw) != 0 {
		t.Fatal("an old line stays while the program runs")
	}
	l.Write([]byte("again\n"))
	eraseLogs(dir, "user.log")
	l.Write([]byte("after\n"))
	raw, _ := os.ReadFile(filepath.Join(dir, "user.log"))
	if files, _ := os.ReadDir(dir); len(files) != 1 || string(raw) != "after\n" {
		t.Fatalf("%d %q", len(files), raw)
	}
}
