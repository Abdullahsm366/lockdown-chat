package main

import (
	"bytes"
	"cmp"
	"encoding/json"
	"encoding/json/jsontext"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"regexp"
	"runtime"
	"runtime/debug"
	"slices"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"
	"unicode"
	"unicode/utf8"

	"github.com/coder/websocket"
)

// Errors and crashes of this program, and the reports made from them.
//
// An entry holds only what the program itself chose: a code from the source, the class and number of an error, and
// functions of the program with their file and line. The text of an error never gets in, because it can hold names,
// addresses and places. For the same reason a report is never made from the technical log.

const (
	maxReport    = 12288
	maxProblems  = 50
	problemDays  = 30
	reportEvents = 20
	eventFrames  = 30
	ownFrames    = 15
	keptStarts   = 5
	keptSize     = 1 << 20
)

// Event is one kind of error, and how often it happened.
type Event struct {
	Day   string   `json:"day"` // in UTC, without the time
	Kind  string   `json:"kind"`
	Code  string   `json:"code"`
	Type  string   `json:"type"`
	Num   int64    `json:"num"`
	N     int      `json:"n"`
	Stack []string `json:"stack"`
}

type Report struct {
	V      int     `json:"v"`
	ID     string  `json:"id"`
	App    string  `json:"app"`
	Ver    string  `json:"ver"`
	Build  string  `json:"build,omitempty"`
	OS     string  `json:"os"`
	Model  string  `json:"model,omitempty"`
	Arch   string  `json:"arch,omitempty"`
	Note   string  `json:"note,omitempty"`
	Events []Event `json:"events"`
}

var (
	errReport = errors.New("bad_report")

	reportID    = regexp.MustCompile(`^[0-9a-f]{32}$`)
	reportVer   = regexp.MustCompile(`^[0-9]{1,4}(\.[0-9]{1,4}){1,3}$`)
	reportBuild = regexp.MustCompile(`^[0-9A-Za-z.]{1,20}$`)
	eventDay    = regexp.MustCompile(`^20[0-9]{2}-(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01])$`)
	eventCode   = regexp.MustCompile(`^[a-z][a-z0-9]*(\.[a-z0-9]+){0,3}$`)
	eventType   = regexp.MustCompile(`^[A-Za-z0-9_.$*/-]{0,100}$`)
	eventFrame  = regexp.MustCompile(`^[A-Za-z0-9_.$<>()*:/+,\[\] -]{1,160}$`)

	reportApps  = []string{"android", "ios", "windows", "server"}
	reportArchs = []string{"arm64", "arm", "x64", "x86"}
	eventKinds  = []string{"crash", "error", "hang", "killed"}
)

const minNum, maxNum = -1 << 31, 1<<32 - 1

// tells finds an IPv4 address, a MAC address and a long number in hex. The program never puts one there by itself:
// this is a second net under that rule.
func tells(s string) bool {
	return anAddress.MatchString(s) || aMAC.MatchString(s) || longHex.MatchString(shrunk.ReplaceAllString(s, " "))
}

var (
	anAddress = regexp.MustCompile(`(^|[^0-9])[0-9]{1,3}(\.[0-9]{1,3}){3}($|[^0-9])`)
	aMAC      = regexp.MustCompile(`(^|[^0-9A-Fa-f])[0-9A-Fa-f]{2}([:-][0-9A-Fa-f]{2}){5}($|[^0-9A-Fa-f])`)
	longHex   = regexp.MustCompile(`[0-9A-Fa-f]{32}`)
	shrunk    = regexp.MustCompile(`r8-map-id-[0-9A-Fa-f]+`) // the file name in a build that R8 made smaller
)

func plain(s string, max int) bool {
	return s != "" && utf8.RuneCountInString(s) <= max && !strings.ContainsFunc(s, odd)
}

// oddNote matches what a note must not hold: characters that hide text or turn its direction.
func oddNote(r rune) bool {
	return r != '\n' && r != '\u200c' && r != '\u200d' && unicode.In(r, unicode.Cc, unicode.Cf)
}

func odd(r rune) bool { return unicode.In(r, unicode.Cc, unicode.Cf, unicode.Zl, unicode.Zp) }

func (e *Event) ok() bool {
	return eventDay.MatchString(e.Day) && slices.Contains(eventKinds, e.Kind) && len(e.Code) <= 40 && eventCode.MatchString(e.Code) &&
		eventType.MatchString(e.Type) && e.Num >= minNum && e.Num <= maxNum && e.N >= 1 && e.N <= 99999 && e.Stack != nil &&
		len(e.Stack) <= eventFrames && !slices.ContainsFunc(e.Stack, func(s string) bool { return !eventFrame.MatchString(s) || tells(s) }) && !tells(e.Type)
}

// exactly gives the fields of an object that has all of the needed ones, and none that is unknown, null or spelled in
// another way. Go's own decoder forgives these.
func exactly(raw []byte, needed, others string) (map[string]json.RawMessage, bool) {
	var m map[string]json.RawMessage
	if json.Unmarshal(raw, &m) != nil || m == nil {
		return nil, false
	}
	must, may := strings.Fields(needed), strings.Fields(others)
	for k, v := range m {
		if !slices.Contains(must, k) && !slices.Contains(may, k) || string(v) == "null" {
			return nil, false
		}
	}
	return m, !slices.ContainsFunc(must, func(k string) bool { return m[k] == nil })
}

// parseReport accepts only what the specification allows. What it returns is made new from the known fields.
func parseReport(raw []byte) (*Report, error) {
	if len(raw) > maxReport || !jsontext.Value(raw).IsValid() { // also refuses repeated keys and broken characters
		return nil, errReport
	}
	top, ok := exactly(raw, "v id app ver os events", "build model arch note")
	var list []json.RawMessage
	if !ok || json.Unmarshal(top["events"], &list) != nil || len(list) < 1 || len(list) > reportEvents {
		return nil, errReport
	}
	for _, e := range list {
		if _, ok := exactly(e, "day kind code type num n stack", ""); !ok {
			return nil, errReport
		}
	}
	var r Report
	if json.Unmarshal(raw, &r) != nil {
		return nil, errReport
	}
	has := func(k string) bool { return top[k] != nil }
	if r.V != 1 || !reportID.MatchString(r.ID) || !slices.Contains(reportApps, r.App) || !reportVer.MatchString(r.Ver) || !plain(r.OS, 40) ||
		has("build") && !reportBuild.MatchString(r.Build) || has("model") && !plain(r.Model, 60) || has("arch") && !slices.Contains(reportArchs, r.Arch) ||
		utf8.RuneCountInString(r.Note) > 500 || strings.ContainsFunc(r.Note, oddNote) || slices.ContainsFunc(r.Events, func(e Event) bool { return !e.ok() }) {
		return nil, errReport
	}
	if len(r.encode()) > maxReport {
		return nil, errReport
	}
	return &r, nil
}

// encode gives the form that is stored, shown and sent.
func (r *Report) encode() []byte {
	var b bytes.Buffer
	e := json.NewEncoder(&b)
	e.SetEscapeHTML(false)
	if e.Encode(r) != nil {
		return nil
	}
	return bytes.TrimSpace(b.Bytes())
}

// ---- the journal ----

type journal struct {
	mu     sync.Mutex
	file   string
	list   []entry // the newest first
	unseen bool    // a crash that the person was not told about
	os     string  // the system of now
	dirty  chan struct{}
	saving sync.Mutex
}

// entry is an error with the version and the system of its time, so that an old error is not blamed on a new version.
type entry struct {
	Event
	Ver string `json:"ver"`
	OS  string `json:"os"`
}

func (e entry) ok() bool { return e.Event.ok() && reportVer.MatchString(e.Ver) && plain(e.OS, 40) }

func (e entry) same(x entry) bool { return e.Ver == x.Ver && e.OS == x.OS && e.Event.same(x.Event) }

type journalFile struct {
	Events []entry `json:"events"`
	Unseen bool    `json:"unseen,omitempty"`
	Ver    string  `json:"ver"` // of the last run, which a crash belongs to
	OS     string  `json:"os"`
}

var (
	problemMu sync.RWMutex
	problems  *journal // nil in a helper process and in most tests: then nothing is kept
)

func theJournal() *journal {
	problemMu.RLock()
	defer problemMu.RUnlock()
	return problems
}

// openProblems reads the journal in the folder of the program, takes in the crash that ended the last run, and catches
// the next one. A journal that cannot be read is thrown away.
func openProblems(dir string) error {
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	j := &journal{file: filepath.Join(dir, "problems.json"), os: thisSystem(), dirty: make(chan struct{}, 1)}
	// The raw text of a crash can hold anything that was in the memory, so it goes before all else, read or not.
	crash := filepath.Join(dir, "crash.txt")
	var text []byte
	day := today()
	if st, err := os.Stat(crash); err == nil && st.Size() > 0 {
		text, day = firstPart(crash, 256<<10), st.ModTime().UTC().Format(time.DateOnly)
	}
	if os.Remove(crash) != nil {
		os.Truncate(crash, 0)
	}
	var was journalFile
	if raw, err := os.ReadFile(j.file); err == nil && len(raw) < 1<<20 && json.Unmarshal(raw, &was) == nil {
		oldest := time.Now().AddDate(0, 0, -problemDays).UTC().Format(time.DateOnly)
		for _, e := range was.Events {
			if e.ok() && e.Day >= oldest && len(j.list) < maxProblems {
				j.list = append(j.list, e)
			}
		}
		j.unseen = was.Unseen
	}
	if c, ok := crashEvent(text); ok {
		c.Day = day
		if e := (entry{c, cmp.Or(was.Ver, version), cmp.Or(was.OS, j.os)}); e.ok() {
			j.add(e)
		}
	}
	j.save()
	f, err := os.OpenFile(crash, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, 0o600)
	if err == nil {
		err = debug.SetCrashOutput(f, debug.CrashOptions{})
		f.Close()
	}
	problemMu.Lock()
	problems = j
	problemMu.Unlock()
	go j.keep()
	return err
}

// same tells whether two entries are about the same error.
func (e Event) same(x Event) bool {
	return x.Kind == e.Kind && x.Code == e.Code && x.Type == e.Type && x.Num == e.Num && slices.Equal(x.Stack[:min(3, len(x.Stack))], e.Stack[:min(3, len(e.Stack))])
}

func firstPart(path string, max int64) []byte {
	f, err := os.Open(path)
	if err != nil {
		return nil
	}
	defer f.Close()
	raw, _ := io.ReadAll(io.LimitReader(f, max))
	return raw
}

func (j *journal) add(e entry) {
	j.mu.Lock()
	defer j.mu.Unlock()
	if i := slices.IndexFunc(j.list, e.same); i >= 0 {
		e.N = min(j.list[i].N+e.N, 99999)
		j.list = slices.Delete(j.list, i, i+1)
	}
	j.list = slices.Insert(j.list, 0, e)
	for len(j.list) > maxProblems { // the oldest goes, but a crash only when there is nothing else
		i := len(j.list) - 1
		for i > 0 && j.list[i].Kind == "crash" {
			i--
		}
		if j.list[i].Kind == "crash" || i == 0 {
			i = len(j.list) - 1
		}
		j.list = slices.Delete(j.list, i, i+1)
	}
	j.unseen = j.unseen || e.Kind == "crash"
}

func (j *journal) changed() {
	select {
	case j.dirty <- struct{}{}:
	default:
	}
}

// keep writes at most every few seconds, so that an error in a loop does not wear out the disk.
func (j *journal) keep() {
	hour := time.NewTicker(time.Hour)
	defer hour.Stop()
	for {
		select {
		case <-j.dirty:
			j.save()
			time.Sleep(3 * time.Second)
		case t := <-hour.C:
			j.tidy(t)
			tidyLogs(t)
		}
	}
}

// tidy forgets what is older than 30 days, also while the program runs for months.
func (j *journal) tidy(t time.Time) {
	oldest := t.AddDate(0, 0, -problemDays).UTC().Format(time.DateOnly)
	j.mu.Lock()
	n := len(j.list)
	j.list = slices.DeleteFunc(j.list, func(e entry) bool { return e.Day < oldest })
	n -= len(j.list)
	j.mu.Unlock()
	if n > 0 {
		j.save()
	}
}

func (j *journal) save() {
	j.saving.Lock()
	defer j.saving.Unlock()
	j.mu.Lock()
	raw, err := json.Marshal(journalFile{j.list, j.unseen, version, j.os})
	j.mu.Unlock()
	if err != nil {
		return
	}
	if os.WriteFile(j.file+".new", raw, 0o600) == nil { // no word about a failure: it must not cause another entry
		os.Rename(j.file+".new", j.file)
	}
}

// problem notes a real fault. The code is written in the source and never made from data. Of the error only its class
// and number are kept.
func problem(kind, code string, err error) {
	j := theJournal()
	if j == nil {
		return
	}
	var pc [64]uintptr
	frames := runtime.CallersFrames(pc[:runtime.Callers(2, pc[:])])
	e := Event{Day: today(), Kind: kind, Code: code, N: 1, Stack: []string{}}
	e.Type, e.Num = errorClass(err)
	for {
		f, more := frames.Next()
		if s, ok := stackFrame(f.Function, f.File, f.Line); ok && len(e.Stack) < ownFrames {
			e.Stack = append(e.Stack, s)
		}
		if !more {
			break
		}
	}
	if e.ok() {
		j.add(entry{e, version, j.os})
		j.changed()
	}
}

// pageClasses are the names of errors that a page may give. Any other could be text that a script chose.
var pageClasses = []string{"Error", "TypeError", "RangeError", "ReferenceError", "SyntaxError", "URIError", "EvalError", "AggregateError", "DOMException", "AbortError", "NotAllowedError",
	"NotFoundError", "NotReadableError", "NotSupportedError", "InvalidStateError", "NetworkError", "OperationError", "QuotaExceededError", "SecurityError", "TimeoutError", "DataError", "OverconstrainedError"}

var pageFile = regexp.MustCompile(`^[a-z0-9-]{1,40}\.(js|html)$`)

// pageProblem notes an error in a page of this program.
func pageProblem(code, class, file string, line int) {
	j := theJournal()
	if !slices.Contains(pageClasses, class) {
		class = ""
	}
	if j == nil || !pageFile.MatchString(file) || line < 0 || line > 1e6 {
		return
	}
	if e := (Event{Day: today(), Kind: "error", Code: code, Type: class, N: 1, Stack: []string{file + ":" + strconv.Itoa(line)}}); e.ok() {
		j.add(entry{e, version, j.os})
		j.changed()
	}
}

func today() string { return time.Now().UTC().Format(time.DateOnly) }

func problemEvents() []Event {
	j := theJournal()
	if j == nil {
		return []Event{}
	}
	j.mu.Lock()
	defer j.mu.Unlock()
	list := []Event{}
	for _, e := range j.list {
		list = append(list, e.Event)
	}
	return list
}

// forgetProblems erases the journal, on the disk too.
func forgetProblems() {
	if j := theJournal(); j != nil {
		j.mu.Lock()
		j.list, j.unseen = nil, false
		j.mu.Unlock()
		j.save()
		os.Truncate(filepath.Join(filepath.Dir(j.file), "crash.txt"), 0)
	}
}

// flushProblems writes the journal at once, before the program ends.
func flushProblems() {
	if j := theJournal(); j != nil {
		j.save()
	}
}

// forgetReported takes the errors of a report that was approved out of the journal, so that no later report repeats them.
func forgetReported(r *Report) {
	j := theJournal()
	if j == nil {
		return
	}
	j.mu.Lock()
	for _, e := range r.Events {
		if i := slices.IndexFunc(j.list, (entry{e, r.Ver, r.OS}).same); i >= 0 {
			if j.list[i].N -= e.N; j.list[i].N < 1 {
				j.list = slices.Delete(j.list, i, i+1)
			}
		}
	}
	j.mu.Unlock()
	j.save()
}

// hasCrash tells whether the program crashed and the person was not told yet.
func hasCrash() bool {
	j := theJournal()
	if j == nil {
		return false
	}
	j.mu.Lock()
	defer j.mu.Unlock()
	return j.unseen
}

func seenCrash() {
	if j := theJournal(); j != nil {
		j.mu.Lock()
		j.unseen = false
		j.mu.Unlock()
		j.save()
	}
}

// errorClass gives the class of the innermost error and its number, and never its text.
func errorClass(err error) (class string, num int64) {
	if err == nil {
		return "", 0
	}
	var errno syscall.Errno
	var hresult interface{ Code() uintptr }
	var exit interface{ ExitCode() int }
	switch {
	case errors.As(err, &errno):
		num = int64(errno)
		if num > 1<<31-1 { // Windows writes an HRESULT here at times
			num = int64(int32(num))
		}
	case errors.As(err, &hresult):
		num = int64(int32(hresult.Code()))
	case errors.As(err, &exit):
		num = int64(exit.ExitCode())
	default:
		num = max(0, int64(websocket.CloseStatus(err)))
	}
	for range 20 {
		in := errors.Unwrap(err)
		if many, ok := err.(interface{ Unwrap() []error }); ok && len(many.Unwrap()) > 0 {
			in = many.Unwrap()[0]
		}
		if in == nil {
			break
		}
		err = in
	}
	class = fmt.Sprintf("%T", err)
	class, _, _ = strings.Cut(class, "[") // of a generic type
	if !eventType.MatchString(class) {
		class = ""
	}
	return
}

// stackFrame gives "package.function file.go:12", without folders. What the runtime does is of no interest.
func stackFrame(function, file string, line int) (string, bool) {
	function = function[strings.LastIndex(function, "/")+1:]
	file = file[strings.LastIndexAny(file, `/\`)+1:]
	s := function + " " + file + ":" + strconv.Itoa(line)
	return s, function != "" && function != "panic" && !strings.HasPrefix(function, "runtime.") && eventFrame.MatchString(s)
}

var (
	crashPlace = regexp.MustCompile(`^\t(.+):(\d+)(?: \+0x.*)?$`)
	crashSig   = regexp.MustCompile(`^\[signal (SIG[A-Z]+|0x[0-9a-f]+)\b`)
	crashEnd   = map[string]string{ // what Go itself writes, and what it is called in a report
		"panic: runtime error: index out of range":                                "runtime.index",
		"panic: runtime error: slice bounds out of range":                         "runtime.slice",
		"panic: runtime error: invalid memory address or nil pointer dereference": "runtime.nil",
		"panic: runtime error: integer divide by zero":                            "runtime.divide",
		"panic: interface conversion":                                             "runtime.TypeAssertionError",
		"panic: assignment to entry in nil map":                                   "runtime.nilmap",
		"panic: close of closed channel":                                          "runtime.closed",
		"panic: send on closed channel":                                           "runtime.closed",
		"fatal error: concurrent map":                                             "runtime.concurrentmap",
		"fatal error: all goroutines are asleep":                                  "runtime.deadlock",
		"fatal error: stack overflow":                                             "runtime.stackoverflow",
		"runtime: goroutine stack exceeds":                                        "runtime.stackoverflow",
		"runtime: out of memory":                                                  "runtime.outofmemory",
		"fatal error: runtime: out of memory":                                     "runtime.outofmemory",
		"fatal error: sync: unlock of unlocked":                                   "runtime.unlock",
		"fatal error: unexpected signal":                                          "runtime.signal",
	}
)

// crashEvent reads what Go wrote when the program crashed. It takes the kind of the crash from the list above, and the
// functions of the goroutine that crashed. The text of the panic and the arguments are left out.
func crashEvent(raw []byte) (e Event, ok bool) {
	e = Event{Day: today(), Kind: "crash", Code: "program", N: 1, Stack: []string{}}
	function, inside, fatal := "", false, true
	for line := range strings.Lines(string(raw)) {
		line = strings.TrimRight(line, "\r\n")
		if !inside {
			if line == "runtime.newstack()" && e.Type == "" {
				e.Type = "runtime.stackoverflow"
			}
			fatal = fatal && !strings.HasPrefix(line, "panic:")
			for text, name := range crashEnd {
				if e.Type == "" && strings.HasPrefix(line, text) {
					e.Type = name
				}
			}
			if m := crashSig.FindStringSubmatch(line); m != nil && (e.Type == "" || e.Type == "runtime.signal") {
				e.Type = m[1]
			}
			if inside = strings.HasPrefix(line, "goroutine ") && strings.HasSuffix(line, ":"); inside {
				ok = true
			}
			continue
		}
		if line == "" {
			break
		}
		if m := crashPlace.FindStringSubmatch(line); m != nil && function != "" {
			n, _ := strconv.Atoi(m[2])
			if s, good := stackFrame(function, m[1], n); good && len(e.Stack) < eventFrames {
				e.Stack = append(e.Stack, s)
			}
			function = ""
			continue
		}
		function = ""
		if i := strings.LastIndex(line, "("); i > 0 && line[0] != '\t' && !strings.HasPrefix(line, "created by ") {
			function = line[:i]
		}
	}
	if e.Type == "" {
		e.Type = "panic"
		if fatal {
			e.Type = "runtime.fatal"
		}
	}
	return e, ok
}

// ---- making a report ----

func thisSystem() string { return cmp.Or(sayPlain(systemName(), 40), runtime.GOOS) }

// newReport makes a report from the journal, of the errors that have the version and the system of the newest one. The
// note is what the person typed, and nothing else.
func newReport(app, note string) *Report {
	r := &Report{V: 1, ID: randomHex(16), App: app, Ver: version, Model: sayPlain(systemModel(), 60), Note: cleanNote(note),
		Arch: map[string]string{"amd64": "x64", "386": "x86", "arm64": "arm64", "arm": "arm"}[runtime.GOARCH]}
	if j := theJournal(); j != nil {
		j.mu.Lock()
		for i, e := range j.list {
			if i == 0 {
				r.Ver, r.OS = e.Ver, e.OS
			}
			if e.Ver == r.Ver && e.OS == r.OS && len(r.Events) < reportEvents {
				r.Events = append(r.Events, e.Event)
			}
		}
		j.mu.Unlock()
	}
	r.OS = cmp.Or(r.OS, thisSystem())
	if len(r.Events) == 0 { // the person writes about something that the program did not notice
		r.Events = []Event{{Day: today(), Kind: "error", Code: "person.report", N: 1, Stack: []string{}}}
	}
	if len(r.encode()) > maxReport {
		for i := range r.Events {
			e := &r.Events[i]
			e.Stack = e.Stack[:min(len(e.Stack), 15)]
		}
	}
	for len(r.Events) > 1 && len(r.encode()) > maxReport {
		r.Events = r.Events[:len(r.Events)-1]
	}
	return r
}

func cutText(s string, max int) string {
	if r := []rune(s); len(r) > max {
		return string(r[:max])
	}
	return s
}

// cleanNote takes out what a note must not hold.
func cleanNote(s string) string {
	s = strings.Map(func(r rune) rune {
		if oddNote(r) {
			return -1
		}
		return r
	}, strings.ToValidUTF8(strings.ReplaceAll(s, "\r\n", "\n"), ""))
	return cutText(strings.TrimSpace(s), 500)
}

func sayPlain(s string, max int) string {
	s = strings.Map(func(r rune) rune {
		if odd(r) {
			return -1
		}
		return r
	}, strings.ToValidUTF8(s, ""))
	return strings.TrimSpace(cutText(strings.Join(strings.Fields(s), " "), max))
}

// makerModel joins the names of the maker and the model of a computer. Many boards hold a placeholder instead.
func makerModel(maker, model string) string {
	good := func(s string) string {
		s = strings.TrimSpace(s)
		for _, x := range []string{"o.e.m", "system manufacturer", "system product name", "default string", "not applicable", "none", "unknown"} {
			if strings.Contains(strings.ToLower(s), x) {
				return ""
			}
		}
		return s
	}
	maker, model = good(maker), good(model)
	if strings.HasPrefix(model, maker) {
		return model
	}
	return strings.TrimSpace(maker + " " + model)
}

// ---- the technical log ----

// keptLog opens the technical log of this start and keeps those of the four before as name.1 to name.4. It holds
// addresses, stays on this computer, and is never a part of a report.
func keptLog(dir, name string) (io.WriteCloser, error) {
	path := filepath.Join(dir, name)
	for i := keptStarts - 1; i > 0; i-- {
		from := path
		if i > 1 {
			from += "." + strconv.Itoa(i-1)
		}
		if _, err := os.Stat(from); err == nil {
			os.Remove(path + "." + strconv.Itoa(i))
			os.Rename(from, path+"."+strconv.Itoa(i))
		}
	}
	forgetOldLogs(dir, name, time.Now())
	f, err := os.OpenFile(path, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, 0o600)
	if err != nil {
		return nil, err
	}
	c := &capped{f: f}
	logMu.Lock()
	openLogs[path] = c
	logMu.Unlock()
	return c, nil
}

var (
	logMu    sync.Mutex
	openLogs = map[string]*capped{}
)

// forgetOldLogs deletes the logs of earlier starts that nothing was written to for 30 days.
func forgetOldLogs(dir, name string, t time.Time) {
	for i := 1; i < keptStarts; i++ {
		p := filepath.Join(dir, name+"."+strconv.Itoa(i))
		if st, err := os.Stat(p); err == nil && t.Sub(st.ModTime()) > problemDays*24*time.Hour {
			os.Remove(p)
		}
	}
}

// tidyLogs looks after every log that is open here, and those of the starts before.
func tidyLogs(t time.Time) {
	logMu.Lock()
	defer logMu.Unlock()
	for path, c := range openLogs {
		forgetOldLogs(filepath.Dir(path), filepath.Base(path), t)
		c.mu.Lock()
		if c.n > 0 && t.Sub(c.day) > problemDays*24*time.Hour {
			c.empty()
		}
		c.mu.Unlock()
	}
}

// eraseLogs empties the log of this start and deletes the earlier ones.
func eraseLogs(dir, name string) {
	path := filepath.Join(dir, name)
	for i := 1; i < keptStarts; i++ {
		os.Remove(path + "." + strconv.Itoa(i))
	}
	logMu.Lock()
	c := openLogs[path]
	logMu.Unlock()
	if c == nil {
		os.Remove(path)
		return
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	c.empty()
}

// capped keeps the beginning of a log and its newest lines, when it grows too large.
type capped struct {
	mu  sync.Mutex
	f   *os.File
	n   int64
	day time.Time // when what is in it began
}

func (c *capped) Write(b []byte) (int, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.n == 0 {
		c.day = time.Now()
	}
	if c.n+int64(len(b)) > keptSize {
		if len(b) > keptSize/4 {
			return len(b), nil
		}
		if err := c.f.Truncate(keptSize / 2); err != nil {
			return 0, err
		}
		if _, err := c.f.Seek(keptSize/2, io.SeekStart); err != nil {
			return 0, err
		}
		gap := "\n... lines were left out here ...\n"
		c.n = keptSize/2 + int64(len(gap))
		if _, err := c.f.WriteString(gap); err != nil {
			return 0, err
		}
	}
	n, err := c.f.Write(b)
	c.n += int64(n)
	return n, err
}

func (c *capped) empty() {
	if c.f.Truncate(0) == nil {
		c.f.Seek(0, io.SeekStart)
		c.n = 0
	}
}

func (c *capped) Close() error { return c.f.Close() }
