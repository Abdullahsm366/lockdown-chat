package main

import (
	"bufio"
	"context"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"errors"
	"io"
	"log"
	"os"
	"os/exec"
	"sort"
	"sync"
	"time"
)

// Bridge joins phones reached over Bluetooth to the server. The Bluetooth code of the operating
// system runs in a child process, so a fault in it cannot take the server down.
type Bridge struct {
	hub  *Hub
	mu   sync.Mutex
	me   Card
	box  string
	set  chan struct{}
	stat radioState
	cast func() [][]byte // what to advertise, or nil

	talks   map[*phoneTalk]bool
	cursors map[string]uint64 // per phone, how many people's cards it was sent since the server started
}

type radioState struct {
	On      bool   `json:"on"`
	State   string `json:"state"` // off | starting | working | no_radio | failed | unsupported
	Near    int    `json:"near"`  // phones with the app in range
	Waiting int    `json:"-"`
	Links   []obj  `json:"links"`
}

func newBridge(h *Hub) (*Bridge, error) {
	k, err := boxKEM.DeriveKeyPair(h.st.key.Seed())
	if err != nil {
		return nil, err
	}
	return &Bridge{hub: h, box: base64.StdEncoding.EncodeToString(k.PublicKey().Bytes()), set: make(chan struct{}, 1), talks: map[*phoneTalk]bool{}, cursors: map[string]uint64{}, stat: radioState{State: "off"}}, nil
}

func (b *Bridge) add(t *phoneTalk)    { b.mu.Lock(); b.talks[t] = true; b.mu.Unlock() }
func (b *Bridge) remove(t *phoneTalk) { b.mu.Lock(); delete(b.talks, t); b.mu.Unlock() }

func (b *Bridge) cursor(id string) uint64 { b.mu.Lock(); defer b.mu.Unlock(); return b.cursors[id] }
func (b *Bridge) setCursor(id string, seq uint64) {
	b.mu.Lock()
	defer b.mu.Unlock()
	b.cursors[id] = max(b.cursors[id], seq)
}

// Notify wakes the phones that a write may concern.
func (b *Bridge) Notify(fx Effects) {
	b.mu.Lock()
	defer b.mu.Unlock()
	for t := range b.talks {
		if fx.Room || len(fx.Urgent) > 0 || fx.Members || fx.Inbox[t.who()] {
			signal1(t.wake)
		}
	}
}

func (b *Bridge) State() radioState {
	b.mu.Lock()
	defer b.mu.Unlock()
	s := b.stat
	s.On = b.hub.st.Settings().Bluetooth
	s.Links = []obj{}
	for t := range b.talks {
		id := t.who()
		name := id[:8]
		if m, ok := b.hub.st.Member(id); ok {
			name = m.Name
		}
		s.Links = append(s.Links, obj{"id": id, "name": name})
	}
	sort.Slice(s.Links, func(i, j int) bool { return s.Links[i]["name"].(string) < s.Links[j]["name"].(string) })
	return s
}

func (b *Bridge) setState(f func(*radioState)) { b.mu.Lock(); f(&b.stat); b.mu.Unlock() }

// Switch turns Bluetooth on or off, and remembers the choice.
func (b *Bridge) Switch(on bool) error {
	if on && !radioSupported {
		return errors.New("unsupported")
	}
	err := b.hub.st.UpdateSettings(func(s *Settings) { s.Bluetooth = on })
	signal1(b.set)
	return err
}

// Run keeps the Bluetooth process alive while the owner wants it.
func (b *Bridge) Run(ctx context.Context) {
	if !radioSupported {
		b.setState(func(s *radioState) { s.State = "unsupported" })
		return
	}
	crashes := 0
	for ctx.Err() == nil {
		if !b.hub.st.Settings().Bluetooth {
			b.setState(func(s *radioState) { *s = radioState{State: "off"} })
			crashes = 0
			select {
			case <-ctx.Done():
			case <-b.set:
			}
			continue
		}
		b.setState(func(s *radioState) { *s = radioState{State: "starting"} })
		start := time.Now()
		run, stop := context.WithCancel(ctx)
		over := make(chan error, 1)
		go func() { over <- b.child(run) }()
		select {
		case err := <-over:
			log.Print("bluetooth: ", err)
			problem("error", "bluetooth.open", err)
			if time.Since(start) > 10*time.Minute {
				crashes = 0
			}
			crashes++
			b.setState(func(s *radioState) { *s = radioState{State: "failed"} })
		case <-b.set:
			stop()
			<-over
			stop()
			continue
		case <-ctx.Done():
			stop()
			<-over
		}
		stop()
		select {
		case <-ctx.Done():
		case <-b.set:
			crashes = 0
		case <-time.After(min(time.Duration(crashes*crashes)*10*time.Second, 10*time.Minute)):
		}
	}
}

func (b *Bridge) child(ctx context.Context) error {
	exe, err := os.Executable()
	if err != nil {
		return err
	}
	cmd := exec.CommandContext(ctx, exe, "-helper", "radio")
	cmd.Stderr = log.Writer()
	in, err := cmd.StdinPipe()
	if err != nil {
		return err
	}
	out, err := cmd.StdoutPipe()
	if err != nil {
		return err
	}
	if err := cmd.Start(); err != nil {
		return err
	}
	err = b.attach(ctx, out, in)
	in.Close()
	cmd.Process.Kill()
	if werr := cmd.Wait(); err == io.EOF && werr != nil {
		err = werr
	}
	return err
}

// Messages between the server and the Bluetooth process: length(4) type(1) link(4) data.
const (
	pipeState = 'S' // to server: radioNews
	pipeOpen  = 'O' // to server: a phone is connected
	pipeFrame = 'F' // both ways: one whole frame
	pipeSent  = 'A' // to server: the phone has the last frame
	pipeClose = 'C' // both ways; to the process, the data is how many seconds to leave the phone alone
)

type radioNews struct {
	State   string `json:"state"`
	Near    int    `json:"near"`
	Waiting int    `json:"waiting"`

	List []nearSeen `json:"list,omitempty"` // for a person's radar
}

type pipe struct {
	mu sync.Mutex
	w  io.Writer
}

func (p *pipe) send(kind byte, link uint32, data []byte) error {
	b := binary.BigEndian.AppendUint32(make([]byte, 0, 9+len(data)), uint32(5+len(data)))
	b = binary.BigEndian.AppendUint32(append(b, kind), link)
	p.mu.Lock()
	defer p.mu.Unlock()
	_, err := p.w.Write(append(b, data...))
	return err
}

func readPipe(r io.Reader) (kind byte, link uint32, data []byte, err error) {
	var h [9]byte
	if _, err = io.ReadFull(r, h[:]); err != nil {
		return
	}
	n := binary.BigEndian.Uint32(h[:])
	if n < 5 || n > maxPeerFrame+64 {
		return 0, 0, nil, errors.New("bad pipe message")
	}
	data = make([]byte, n-5)
	_, err = io.ReadFull(r, data)
	return h[4], binary.BigEndian.Uint32(h[5:]), data, err
}

type pipeLink struct {
	in     chan []byte
	sent   chan struct{}
	cancel context.CancelFunc
	since  time.Time
	talk   *phoneTalk // guarded by attach's mutex
}

// attach serves every phone the Bluetooth process reports, until the process ends.
func (b *Bridge) attach(ctx context.Context, r io.Reader, w io.Writer) error {
	ctx, cancel := context.WithCancel(ctx)
	var wg sync.WaitGroup
	defer wg.Wait()
	defer cancel()
	p := &pipe{w: w}
	var mu sync.Mutex
	links := map[uint32]*pipeLink{}
	if b.cast != nil {
		wg.Go(func() { // the Bluetooth process ignores a list it already has
			for t := time.NewTicker(5 * time.Second); ; {
				raw, _ := json.Marshal(b.cast())
				if p.send(pipeCast, 0, raw) != nil {
					return
				}
				select {
				case <-ctx.Done():
					t.Stop()
					return
				case <-t.C:
				}
			}
		})
	}
	br := bufio.NewReaderSize(r, 64<<10)
	for {
		kind, n, data, err := readPipe(br)
		if err != nil {
			return err
		}
		mu.Lock()
		l := links[n]
		mu.Unlock()
		switch kind {
		case pipeState:
			var s radioNews
			if json.Unmarshal(data, &s) != nil {
				continue
			}
			b.setState(func(st *radioState) { st.State, st.Near, st.Waiting = s.State, s.Near, s.Waiting })
			if s.Waiting > 0 { // others are waiting for a place: end the longest link that has nothing to do
				mu.Lock()
				var old *pipeLink
				for _, x := range links {
					if x.talk != nil && time.Since(x.since) > time.Minute && now()-x.talk.busy.Load() > 20_000 && (old == nil || x.since.Before(old.since)) {
						old = x
					}
				}
				if old != nil {
					old.cancel()
				}
				mu.Unlock()
			}
		case pipeOpen:
			lctx, lcancel := context.WithCancel(ctx)
			l := &pipeLink{in: make(chan []byte, 256), sent: make(chan struct{}, 1), cancel: lcancel, since: time.Now()}
			mu.Lock()
			links[n] = l
			mu.Unlock()
			wg.Add(1)
			go func() {
				defer wg.Done()
				defer lcancel()
				err := b.Talk(lctx, l.in, func(f []byte) error {
					if err := p.send(pipeFrame, n, f); err != nil {
						return err
					}
					select {
					case <-l.sent:
						return nil
					case <-lctx.Done():
						return lctx.Err()
					}
				}, func(t *phoneTalk) { mu.Lock(); l.talk = t; mu.Unlock() })
				rest := uint32(10)
				switch {
				case errors.Is(err, errLinkOnline):
					rest = 120
				case errors.Is(err, errLinkRefused):
					rest = 600
				case errors.Is(err, context.Canceled):
					rest = 60
				}
				p.send(pipeClose, n, binary.BigEndian.AppendUint32(nil, rest))
				mu.Lock()
				delete(links, n)
				mu.Unlock()
			}()
		case pipeFrame:
			if l != nil {
				select {
				case l.in <- data:
				default: // the phone sends faster than the disk can store
					l.cancel()
				}
			}
		case pipeSent:
			if l != nil {
				signal1(l.sent)
			}
		case pipeClose:
			if l != nil {
				l.cancel()
			}
		}
	}
}
