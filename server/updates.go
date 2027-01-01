package main

import (
	"cmp"
	"context"
	"crypto/ed25519"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"log"
	"maps"
	"math"
	"net/http"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"lockdownchat/server/releases"
)

// edition separates builds that must not replace each other. Set another one with -ldflags "-X main.edition=...".
var edition = "public"

const (
	partMesh   = ".mesh" // a file on its way from a neighbour
	partPhone  = ".up-"  // a file on its way from a phone; what follows tells the senders apart
	quietAfter = 10 * time.Minute

	pace     = 30 * time.Second // an upload has to bring paceSize in this time, and neighbours are compared over it
	paceSize = 64 << 10
	maxParts = 32 // uploads that are under way or unfinished
	maxFrom  = 4  // uploads at a time from one address
	sender   = "LDC-Sender"
)

var (
	errOld     = errors.New("old_update")
	errEdition = errors.New("other_edition")
	errSlow    = errors.New("another server is faster")
)

// Updates keeps the newest signed release of the phone app and of the two programs for computers, and passes them on.
// It never installs anything by itself. What arrives is trusted for its signature, not for who sent it.
type Updates struct {
	dir     string
	keys    []ed25519.PublicKey
	edition string
	self    string // the product that this program is; it never installs another one
	mesh    *Mesh
	wake    map[string]chan struct{} // by product

	mu     sync.Mutex
	held   map[string]releases.Item      // product -> newest whole release
	target map[string]*target            // product -> newer one, still arriving
	drop   map[string]context.CancelFunc // product -> stops its download
	puts   map[string]*sending           // by the name of the unfinished file
	owner  map[string]string             // unfinished upload -> the address it comes from
	said   map[string]time.Time          // when each kind of line was last written to the log
}

type sending struct {
	addr string
	stop func()
	done chan struct{}
}

type target struct {
	releases.Item
	from  map[string]int64 // neighbours that hold it -> bytes in the last measured time, or untried
	news  time.Time        // last time that it made progress
	src   map[string]bool  // who the unfinished file came from
	alone bool             // take a file from one neighbour only, to learn who sends a wrong one
}

const untried = math.MaxInt64

var products = []string{releases.Android, releases.Server, releases.Messages}

func newUpdates(dir string, mesh *Mesh) *Updates {
	u := &Updates{dir: dir, keys: releases.Keys(), edition: edition, self: product, mesh: mesh, wake: map[string]chan struct{}{},
		held: map[string]releases.Item{}, target: map[string]*target{}, drop: map[string]context.CancelFunc{}, puts: map[string]*sending{}, owner: map[string]string{}, said: map[string]time.Time{}}
	for _, p := range products {
		u.wake[p] = make(chan struct{}, 1)
	}
	return u
}

// say writes a line that others can cause, at most once a minute for each kind.
func (u *Updates) say(format string, args ...any) {
	u.mu.Lock()
	quiet := time.Since(u.said[format]) < time.Minute
	if !quiet {
		u.said[format] = time.Now()
	}
	u.mu.Unlock()
	if !quiet {
		log.Printf(format, args...)
	}
}

func (u *Updates) path(hash string) string { return filepath.Join(u.dir, hash) }

// Load reads what an earlier run stored, and checks every file again.
func (u *Updates) Load() error {
	if err := os.MkdirAll(u.dir, 0o700); err != nil {
		return err
	}
	for _, product := range products {
		raw, err := os.ReadFile(u.path(product + ".json"))
		if err != nil {
			continue
		}
		var s releases.Signed
		if json.Unmarshal(raw, &s) != nil {
			continue
		}
		r, err := releases.Open(s, u.keys)
		if err != nil || r.Product != product || r.Edition != u.edition {
			log.Printf("updates: the stored %s release is not valid", product)
			continue
		}
		for _, f := range r.Files {
			if f.Check(u.path(f.SHA256)) != nil {
				os.Remove(u.path(f.SHA256))
				err = errNoBlob
			}
		}
		u.mu.Lock()
		if err == nil {
			u.held[product] = releases.Item{Signed: s, Release: r}
		} else {
			u.target[product] = &target{Item: releases.Item{Signed: s, Release: r}, from: map[string]int64{}}
		}
		u.mu.Unlock()
	}
	return nil
}

// Offer considers a release that someone has. from is the neighbour, or empty for a phone or the owner.
func (u *Updates) Offer(s releases.Signed, from string) (releases.Release, error) {
	r, err := releases.Open(s, u.keys)
	if err != nil {
		return r, err
	}
	if r.Edition != u.edition {
		return r, errEdition
	}
	u.mu.Lock()
	defer u.mu.Unlock()
	if h, ok := u.held[r.Product]; ok && r.Code <= h.Release.Code {
		return r, errOld
	}
	tg := u.target[r.Product]
	if tg != nil && r.Code < tg.Release.Code && time.Since(tg.news) < quietAfter {
		return r, errOld
	}
	// A newer one takes over. An older one only when the newer never arrives.
	if tg == nil || r.Code != tg.Release.Code {
		tg = &target{Item: releases.Item{Signed: s, Release: r}, from: map[string]int64{}, news: time.Now()}
		u.target[r.Product] = tg
		u.cancel(r.Product)
	} else if string(tg.Signed.Release) != string(s.Release) {
		return r, errOld
	}
	if from != "" {
		if _, ok := tg.from[from]; !ok {
			tg.from[from] = untried
		}
		signal1(u.wake[r.Product])
	}
	return r, nil
}

func (u *Updates) cancel(product string) {
	if stop := u.drop[product]; stop != nil {
		stop()
	}
}

func exists(path string, size int64) bool {
	fi, err := os.Stat(path)
	return err == nil && fi.Mode().IsRegular() && fi.Size() == size
}

func sizeOf(path string) int64 {
	if fi, err := os.Stat(path); err == nil {
		return fi.Size()
	}
	return 0
}

// finish makes an arriving release the current one, once all its files are here.
func (u *Updates) finish(product string) error {
	u.mu.Lock()
	tg := u.target[product]
	if tg == nil || slices.ContainsFunc(tg.Release.Files, func(f releases.File) bool { return !exists(u.path(f.SHA256), f.Size) }) {
		u.mu.Unlock()
		return nil
	}
	raw, err := json.Marshal(tg.Signed)
	name := u.path(product + ".json")
	if err == nil {
		err = os.WriteFile(name+".tmp", raw, 0o600)
	}
	if err == nil {
		err = os.Rename(name+".tmp", name)
	}
	if err != nil {
		u.mu.Unlock()
		return err
	}
	u.held[product] = tg.Item
	delete(u.target, product)
	u.cancel(product) // it may have come another way meanwhile
	u.clean()
	u.mu.Unlock()
	log.Printf("updates: %s %s is here", product, tg.Release.Version)
	u.announce()
	return nil
}

// clean deletes the files of earlier releases. A file that is being read stays until the next time on Windows.
func (u *Updates) clean() {
	use := map[string]bool{}
	for _, h := range u.held {
		for _, f := range h.Release.Files {
			use[f.SHA256] = true
		}
	}
	for _, t := range u.target {
		for _, f := range t.Release.Files {
			use[f.SHA256] = true
		}
	}
	list, _ := os.ReadDir(u.dir)
	for _, e := range list {
		hash, _, _ := strings.Cut(e.Name(), ".")
		if releases.IsHash(hash) && !use[hash] {
			os.Remove(u.path(e.Name()))
		}
	}
}

// ---- Between servers ----

func (u *Updates) message() (peerMsg, bool) {
	u.mu.Lock()
	defer u.mu.Unlock()
	msg := peerMsg{T: "rel"}
	for _, p := range slices.Sorted(maps.Keys(u.held)) {
		msg.Rel = append(msg.Rel, u.held[p].Signed)
	}
	return msg, len(msg.Rel) > 0
}

func (u *Updates) announce() {
	msg, ok := u.message()
	if !ok {
		return
	}
	u.mesh.mu.Lock()
	defer u.mesh.mu.Unlock()
	for _, p := range u.mesh.peers {
		p.push(msg)
	}
}

func (u *Updates) greet(p *peer) {
	if msg, ok := u.message(); ok {
		p.push(msg)
	}
}

func (u *Updates) heard(p *peer, msg peerMsg) {
	for _, s := range msg.Rel[:min(len(msg.Rel), 4)] {
		if _, err := u.Offer(s, p.id); err != nil && err != errOld {
			u.say("updates: refused one from server %s: %v", p.id[:8], err)
		}
	}
}

// Run brings missing files from the neighbours. The products do not wait for each other.
func (u *Updates) Run(ctx context.Context) {
	var all sync.WaitGroup
	for _, product := range products {
		all.Go(func() {
			t := time.NewTicker(30 * time.Second)
			defer t.Stop()
			for {
				for u.step(ctx, product) {
				}
				select {
				case <-ctx.Done():
					return
				case <-t.C:
				case <-u.wake[product]:
				}
			}
		})
	}
	all.Wait()
}

// step brings one file. It gives false when nothing more can be done now.
func (u *Updates) step(ctx context.Context, product string) bool {
	if ctx.Err() != nil {
		return false
	}
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	u.mu.Lock()
	tg := u.target[product]
	if tg == nil || len(tg.from) == 0 {
		u.mu.Unlock()
		return false
	}
	i := slices.IndexFunc(tg.Release.Files, func(f releases.File) bool { return !exists(u.path(f.SHA256), f.Size) })
	ids := slices.Collect(maps.Keys(tg.from))
	slices.SortStableFunc(ids, func(a, b string) int { return cmp.Compare(tg.from[b], tg.from[a]) }) // the fastest first
	u.drop[product] = cancel
	u.mu.Unlock()
	if i < 0 {
		if err := u.finish(product); err != nil {
			u.say("updates: %v", err)
		}
		return false
	}
	file := tg.Release.Files[i]
	for _, id := range ids {
		u.mesh.mu.Lock()
		p := u.mesh.peers[id]
		u.mesh.mu.Unlock()
		err := errNoBlob
		if p != nil {
			err = u.fetch(ctx, p, file, tg)
		}
		if ctx.Err() != nil {
			return true // something newer took its place, it came another way, or the program is closing
		}
		if err == nil {
			if err = u.finish(product); err != nil {
				u.say("updates: %v", err)
				return false
			}
			return true
		}
		if err == errSlow {
			return true
		}
		u.mu.Lock()
		if err == releases.ErrSignature && len(tg.src) > 1 {
			tg.alone = true // who of them sent the wrong part is not known
			u.mu.Unlock()
			return true
		} else if err == releases.ErrSignature || p == nil {
			delete(tg.from, id) // it says so again when it is linked again
		} else {
			tg.from[id] = 0 // the others first
		}
		u.mu.Unlock()
		u.say("updates: %s did not arrive from server %s: %v", file.Name, id[:8], err)
	}
	return false
}

func (u *Updates) fetch(ctx context.Context, p *peer, f releases.File, tg *target) error {
	part := u.path(f.SHA256) + partMesh
	out, err := os.OpenFile(part, os.O_CREATE|os.O_WRONLY, 0o600)
	if err != nil {
		return err
	}
	defer out.Close()
	n, err := out.Seek(0, io.SeekEnd)
	u.mu.Lock()
	others := len(tg.src) != 1 || !tg.src[p.id]
	if err == nil && (n >= f.Size || n > 0 && tg.alone && others) {
		n = 0
		if err = out.Truncate(0); err == nil {
			_, err = out.Seek(0, io.SeekStart)
		}
	}
	if n == 0 {
		tg.src = map[string]bool{}
	} else if len(tg.src) == 0 {
		tg.src = map[string]bool{"": true} // left by an earlier run
	}
	tg.src[p.id] = true
	u.mu.Unlock()
	if err != nil {
		return err
	}
	t := u.mesh.request(p, f.SHA256, n, nil)
	defer t.Close()
	got, silent, turn := int64(0), false, time.Now().Add(pace)
	for {
		msg, err := t.Next(ctx, time.Until(turn))
		if !time.Now().Before(turn) {
			if u.slower(tg, p.id, got) {
				return errSlow // what was read last comes again from the next one
			}
			if got == 0 && silent {
				return errNoBlob
			}
			got, silent, turn = 0, got == 0, time.Now().Add(pace)
			if err == errNoBlob { // most likely just the end of the time
				continue
			}
		}
		if err != nil {
			return err
		}
		got += int64(len(msg.Data))
		if n += int64(len(msg.Data)); n > f.Size {
			out.Close()
			os.Remove(part)
			return releases.ErrSignature
		}
		if _, err := out.Write(msg.Data); err != nil {
			return err
		}
		if !msg.End {
			continue
		}
		if err := out.Close(); err != nil {
			return err
		}
		return u.keep(f, part)
	}
}

// slower notes how much a neighbour brought, and tells whether another one is worth a try. So a slow or
// unwilling neighbour cannot hold an update back while someone else has it.
func (u *Updates) slower(tg *target, id string, got int64) bool {
	u.mu.Lock()
	defer u.mu.Unlock()
	if _, ok := tg.from[id]; ok {
		tg.from[id] = got
	}
	if got > 0 {
		tg.news = time.Now()
	}
	for other, rate := range tg.from {
		if other != id && rate/2 > got {
			return true
		}
	}
	return false
}

func (u *Updates) progress(product string) {
	u.mu.Lock()
	if tg := u.target[product]; tg != nil {
		tg.news = time.Now()
	}
	u.mu.Unlock()
}

// keep checks a file that arrived, and only then gives it its name. A wrong one is deleted, so the next try starts clean.
func (u *Updates) keep(f releases.File, part string) error {
	if err := f.Check(part); err != nil {
		os.Remove(part)
		return err
	}
	return os.Rename(part, u.path(f.SHA256))
}

// serve sends a file to a neighbour, from the byte that it asks for.
func (u *Updates) serve(msg peerMsg, send func(peerMsg) bool) {
	_, path := u.file(msg.ID)
	in, err := os.Open(path)
	if err == nil {
		defer in.Close()
		_, err = in.Seek(msg.N, io.SeekStart)
	}
	if err != nil {
		send(peerMsg{Err: "not_found"})
		return
	}
	for {
		buf := make([]byte, chunkSize)
		n, err := in.Read(buf)
		if n > 0 && !send(peerMsg{Data: buf[:n]}) {
			return
		}
		if err == io.EOF {
			send(peerMsg{End: true})
			return
		}
		if err != nil {
			send(peerMsg{Err: "not_found"})
			return
		}
	}
}

// file finds a file of a whole release by its hash.
func (u *Updates) file(hash string) (releases.File, string) {
	u.mu.Lock()
	defer u.mu.Unlock()
	for _, h := range u.held {
		for _, f := range h.Release.Files {
			if f.SHA256 == hash {
				return f, u.path(hash)
			}
		}
	}
	return releases.File{}, ""
}

// APK gives the signed phone app and its version code, or "".
func (u *Updates) APK() (string, int64) {
	u.mu.Lock()
	defer u.mu.Unlock()
	if h, ok := u.held[releases.Android]; ok {
		return u.path(h.Release.Files[0].SHA256), h.Release.Code
	}
	return "", 0
}

// ---- The owner's update file ----

// Import takes an update file. It gives the releases that are new here.
func (u *Updates) Import(path string) (out []releases.Release, err error) {
	b, err := releases.OpenBundle(path, u.keys)
	if err != nil {
		return nil, err
	}
	defer b.Close()
	why := errOld
	for _, it := range b.Items {
		r, err := u.Offer(it.Signed, "")
		if err != nil {
			why = err
			continue
		}
		for _, f := range r.Files {
			if exists(u.path(f.SHA256), f.Size) {
				continue
			}
			tmp := u.path(f.SHA256) + ".in"
			if err := b.Extract(f, tmp); err != nil {
				return out, err
			}
			if err := os.Rename(tmp, u.path(f.SHA256)); err != nil {
				return out, err
			}
		}
		if err := u.finish(r.Product); err != nil {
			return out, err
		}
		out = append(out, r)
	}
	if len(out) == 0 {
		return nil, why
	}
	return out, nil
}

// ImportBeside takes update files that were put next to the program.
func (u *Updates) ImportBeside(dir string) {
	list, _ := filepath.Glob(filepath.Join(dir, "lockdown*update*.zip"))
	for _, f := range list {
		if _, err := u.Import(f); err != nil && err != errOld {
			log.Printf("updates: %s: %v", filepath.Base(f), err)
		}
	}
}

// ---- Phones ----

func (u *Updates) routes(mux *http.ServeMux) {
	mux.HandleFunc("GET /v1/release/{product}", func(w http.ResponseWriter, r *http.Request) {
		u.mu.Lock()
		h, ok := u.held[r.PathValue("product")]
		u.mu.Unlock()
		if !ok {
			http.NotFound(w, r)
			return
		}
		reply(w, h.Signed)
	})
	mux.HandleFunc("GET /v1/release/file/{hash}", func(w http.ResponseWriter, r *http.Request) {
		f, path := u.file(r.PathValue("hash"))
		if path == "" {
			http.NotFound(w, r)
			return
		}
		w.Header().Set("Content-Type", "application/octet-stream")
		w.Header().Set("Content-Disposition", `attachment; filename="`+f.Name+`"`)
		http.ServeFile(w, r, path)
	})
	mux.HandleFunc("POST /v1/release", u.takeOffer)
	mux.HandleFunc("PUT /v1/release/file/{hash}", u.takeFile)
}

// takeOffer lets a phone bring an update from another house. The answer says which files are missing.
func (u *Updates) takeOffer(w http.ResponseWriter, r *http.Request) {
	var s releases.Signed
	if json.NewDecoder(http.MaxBytesReader(w, r.Body, 2*releases.MaxSigned)).Decode(&s) != nil {
		http.Error(w, releases.ErrFormat.Error(), http.StatusBadRequest)
		return
	}
	rel, err := u.Offer(s, "")
	if err != nil {
		code := http.StatusBadRequest
		if err == errOld {
			code = http.StatusConflict
		}
		http.Error(w, err.Error(), code)
		return
	}
	need := []obj{}
	for _, f := range rel.Files {
		if !exists(u.path(f.SHA256), f.Size) {
			need = append(need, obj{"sha256": f.SHA256, "have": sizeOf(u.part(f.SHA256, r))})
		}
	}
	reply(w, obj{"need": need})
}

func (u *Updates) wanted(hash string) (releases.File, string, bool) {
	u.mu.Lock()
	defer u.mu.Unlock()
	for product, t := range u.target {
		for _, f := range t.Release.Files {
			if f.SHA256 == hash {
				return f, product, true
			}
		}
	}
	return releases.File{}, "", false
}

// part names the unfinished file of one sender, so that nobody can spoil or stop what another one brings. An app
// sends a random word of its own; without one, the address counts.
func (u *Updates) part(hash string, r *http.Request) string {
	who := sha256.Sum256([]byte(cmp.Or(r.Header.Get(sender), addrKey(r))))
	return u.path(hash) + partPhone + hex.EncodeToString(who[:8])
}

// begin stops an earlier upload by the same sender: a phone that lost its link comes back before the old request has noticed.
func (u *Updates) begin(part, addr string, stop func()) (end func(), ok bool) {
	mine := &sending{addr, stop, make(chan struct{})}
	for {
		u.mu.Lock()
		old := u.puts[part]
		if old == nil {
			break
		}
		old.stop()
		u.mu.Unlock()
		<-old.done
	}
	defer u.mu.Unlock()
	same := 0
	for _, p := range u.puts {
		if p.addr == addr {
			same++
		}
	}
	if same >= maxFrom || len(u.puts) >= maxParts || !u.room(part) {
		return nil, false
	}
	u.puts[part] = mine
	u.owner[part] = addr
	return func() {
		u.mu.Lock()
		delete(u.puts, part)
		u.mu.Unlock()
		close(mine.done)
	}, true
}

// room deletes an unfinished upload when there are too many: the shortest one of the address that has the most,
// so that one visitor cannot push out what the others brought.
func (u *Updates) room(part string) bool {
	list, _ := filepath.Glob(filepath.Join(u.dir, "*"+partPhone+"*"))
	maps.DeleteFunc(u.owner, func(f, _ string) bool { return !slices.Contains(list, f) })
	if len(list) < maxParts || slices.Contains(list, part) {
		return true
	}
	many := map[string]int{}
	for _, f := range list {
		many[u.owner[f]]++
	}
	drop, most, short := "", 0, int64(0)
	for _, f := range list {
		fi, err := os.Stat(f)
		if err != nil || u.puts[f] != nil {
			continue
		}
		if n := many[u.owner[f]]; n > most || n == most && fi.Size() < short {
			drop, most, short = f, n, fi.Size()
		}
	}
	return drop != "" && os.Remove(drop) == nil
}

func (u *Updates) takeFile(w http.ResponseWriter, r *http.Request) {
	hash := r.PathValue("hash")
	if _, _, ok := u.wanted(hash); !ok {
		http.NotFound(w, r)
		return
	}
	rc := http.NewResponseController(w)
	part := u.part(hash, r)
	var stopped atomic.Bool
	end, ok := u.begin(part, addrKey(r), func() { stopped.Store(true); rc.SetReadDeadline(time.Now()) })
	if !ok {
		http.Error(w, "busy", http.StatusTooManyRequests)
		return
	}
	defer end()
	f, product, ok := u.wanted(hash) // read again: the earlier upload may have finished it
	if !ok {
		http.NotFound(w, r)
		return
	}
	from, err := strconv.ParseInt("0"+r.URL.Query().Get("from"), 10, 64)
	if err != nil || from > sizeOf(part) || from > f.Size {
		http.Error(w, "nothing stored up to that byte", http.StatusRequestedRangeNotSatisfiable)
		return
	}
	fail := func(err error) {
		u.say("updates: %v", err)
		http.Error(w, "storage", http.StatusInternalServerError)
	}
	out, err := os.OpenFile(part, os.O_CREATE|os.O_WRONLY, 0o600)
	if err != nil {
		fail(err)
		return
	}
	defer out.Close()
	if err = out.Truncate(from); err == nil {
		_, err = out.Seek(from, io.SeekStart)
	}
	if err != nil {
		fail(err)
		return
	}
	n, body := int64(0), http.MaxBytesReader(w, r.Body, f.Size-from)
	for err == nil {
		rc.SetReadDeadline(time.Now().Add(pace))
		if stopped.Load() {
			break
		}
		var k int64
		k, err = io.CopyN(out, body, paceSize)
		n += k
		if err == nil {
			u.progress(product)
		}
	}
	rc.SetReadDeadline(time.Time{})
	if err == io.EOF {
		err = nil
	}
	if err != nil || from+n != f.Size {
		http.Error(w, "size mismatch or interrupted", http.StatusBadRequest)
		return
	}
	if err = out.Close(); err == nil {
		err = u.keep(f, part)
	}
	if err == releases.ErrSignature {
		http.Error(w, err.Error(), http.StatusBadRequest)
		return
	}
	if err == nil {
		err = u.finish(product)
	}
	if err != nil {
		fail(err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// fromPhones tells how much of a file the furthest upload has.
func (u *Updates) fromPhones(hash string) (n int64) {
	list, _ := filepath.Glob(u.path(hash) + partPhone + "*")
	for _, f := range list {
		n = max(n, sizeOf(f))
	}
	return n
}

// ---- The control page ----

func (u *Updates) View() obj {
	u.mu.Lock()
	defer u.mu.Unlock()
	out := obj{}
	for p, h := range u.held {
		out[p] = obj{"version": h.Release.Version, "at": h.Release.At, "notes": h.Release.Notes, "newer": p == u.self && h.Release.Code > releases.CodeOf(version)}
	}
	coming := []obj{}
	for p, t := range u.target {
		have, size := int64(0), int64(0)
		for _, f := range t.Release.Files {
			size += f.Size
			if exists(u.path(f.SHA256), f.Size) {
				have += f.Size
			} else {
				have += max(sizeOf(u.path(f.SHA256)+partMesh), u.fromPhones(f.SHA256))
			}
		}
		coming = append(coming, obj{"product": p, "version": t.Release.Version, "have": have, "size": size})
	}
	out["coming"] = coming
	if raw, err := os.ReadFile(u.path(resultFile)); err == nil {
		out["failed"] = string(raw)
	}
	return out
}

func updateErr(err error) string {
	for _, k := range []error{releases.ErrFormat, releases.ErrSignature, errOld, errEdition, errNoProgram, errDenied, errBroken} {
		if errors.Is(err, k) {
			return k.Error()
		}
	}
	return "update_failed"
}

// takeBundle receives the owner's update file from the control page.
func (u *Updates) takeBundle(w http.ResponseWriter, r *http.Request) {
	tmp, err := os.CreateTemp(u.dir, "bundle-*")
	if err == nil {
		defer os.Remove(tmp.Name())
		_, err = io.Copy(tmp, http.MaxBytesReader(w, r.Body, 1<<30))
		if cerr := tmp.Close(); err == nil {
			err = cerr
		}
	}
	var list []releases.Release
	if err == nil {
		list, err = u.Import(tmp.Name())
	}
	if err != nil {
		log.Print("updates: ", err)
		problem("error", "update.store", err)
		http.Error(w, updateErr(err), http.StatusBadRequest)
		return
	}
	names := []obj{}
	for _, x := range list {
		names = append(names, obj{"product": x.Product, "version": x.Version})
	}
	reply(w, obj{"ok": true, "new": names})
}
