package main

import (
	"bufio"
	"context"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"sort"
	"sync"
	"time"
)

// radio is the Bluetooth of this computer. The computer only calls: phones with the app always
// announce themselves, and a single caller can hold several phones apart, which the Windows
// Bluetooth library cannot do when it is the one being called.
type radio interface {
	Scan(ctx context.Context, found func(sighting)) error
	Connect(addr string, recv func([]byte)) (wire, error)
}

type sighting struct {
	Key  string // the phone's random token for this run, or its address
	Addr string
	RSSI int

	Name  string
	Other bool // a device without the app
}

type wire interface {
	Chunk() int // largest write
	Write([]byte) error
	Alive() bool
	Close()
}

const (
	maxLinks    = 4
	seenFor     = 20 * time.Second
	connectTime = 40 * time.Second
)

type radioLink struct {
	key string
	out chan []byte
	end chan struct{}
	one sync.Once
}

func (l *radioLink) close() { l.one.Do(func() { close(l.end) }) }

type seenPhone struct {
	sighting
	at time.Time
}

type radioLoop struct {
	r     radio
	p     *pipe
	mu    sync.Mutex
	seen  map[string]seenPhone
	links map[uint32]*radioLink
	busy  map[string]bool // connecting or connected
	rest  map[string]time.Time
	next  uint32
	state string
	all   bool // tell the names and the strength of everything near, for a person's radar
	other map[string]seenPhone
}

// serveRadio is the whole Bluetooth process. It ends when the server closes the pipe.
func serveRadio(in io.Reader, out io.Writer, r radio, all bool) error {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	l := &radioLoop{r: r, p: &pipe{w: out}, seen: map[string]seenPhone{}, links: map[uint32]*radioLink{}, busy: map[string]bool{}, rest: map[string]time.Time{}, state: "starting", all: all, other: map[string]seenPhone{}}
	go l.scan(ctx)
	go l.plan(ctx)
	cast := make(chan []byte, 1)
	defer close(cast)
	go castLoop(r, cast, castTurn)
	br := bufio.NewReader(in)
	for {
		kind, n, data, err := readPipe(br)
		if err != nil {
			return err
		}
		if kind == pipeCast {
			select {
			case cast <- data:
			default: // the server repeats it
			}
			continue
		}
		l.mu.Lock()
		k := l.links[n]
		if k != nil && kind == pipeClose && len(data) == 4 {
			l.rest[k.key] = time.Now().Add(time.Duration(binary.BigEndian.Uint32(data)) * time.Second)
		}
		l.mu.Unlock()
		if k == nil {
			continue
		}
		switch kind {
		case pipeFrame:
			select {
			case k.out <- data:
			case <-k.end:
			}
		case pipeClose:
			k.close()
		}
	}
}

func (l *radioLoop) scan(ctx context.Context) {
	wait, last := 5*time.Second, ""
	for ctx.Err() == nil {
		start := time.Now()
		up := time.AfterFunc(3*time.Second, func() { l.setState("working") })
		err := l.r.Scan(ctx, func(s sighting) {
			l.mu.Lock()
			defer l.mu.Unlock()
			if s.Other {
				if len(l.other) < 200 || l.other[s.Key].Key != "" {
					if s.Name == "" {
						s.Name = l.other[s.Key].Name
					}
					l.other[s.Key] = seenPhone{s, time.Now()}
				}
				return
			}
			if len(l.seen) < 500 || l.seen[s.Key].Key != "" {
				l.seen[s.Key] = seenPhone{s, time.Now()}
			}
		})
		up.Stop()
		if ctx.Err() == nil {
			if time.Since(start) > time.Minute {
				wait, last = 5*time.Second, ""
			}
			if text := fmt.Sprint(err); text != last { // Bluetooth that is off says the same at every try
				last = text
				log.Print("scan stopped: ", text)
			}
			l.setState("no_radio")
		}
		select {
		case <-ctx.Done():
		case <-time.After(wait):
			wait = min(wait*2, time.Minute)
		}
	}
}

func (l *radioLoop) setState(s string) { l.mu.Lock(); l.state = s; l.mu.Unlock() }

func (l *radioLoop) plan(ctx context.Context) {
	t := time.NewTicker(2 * time.Second)
	defer t.Stop()
	for {
		l.step()
		select {
		case <-ctx.Done():
			return
		case <-t.C:
		}
	}
}

func (l *radioLoop) step() {
	l.mu.Lock()
	defer l.mu.Unlock()
	n := time.Now()
	var ready []seenPhone
	for k, s := range l.seen {
		if n.Sub(s.at) > seenFor {
			delete(l.seen, k)
		} else if !l.busy[k] && n.After(l.rest[k]) {
			ready = append(ready, s)
		}
	}
	for k, t := range l.rest {
		if n.After(t) {
			delete(l.rest, k)
		}
	}
	sort.Slice(ready, func(i, j int) bool { return ready[i].RSSI > ready[j].RSSI })
	for len(ready) > 0 && len(l.busy) < maxLinks {
		l.busy[ready[0].Key] = true
		go l.connect(ready[0].sighting)
		ready = ready[1:]
	}
	near := len(l.seen)
	for k := range l.busy { // a connected phone may stop announcing itself
		if _, ok := l.seen[k]; !ok {
			near++
		}
	}
	news := radioNews{State: l.state, Near: near, Waiting: len(ready)}
	if l.all {
		news.List = l.list()
	}
	raw, _ := json.Marshal(news)
	l.p.send(pipeState, 0, raw)
}

// list gives what is near, the strongest first. The caller holds mu.
func (l *radioLoop) list() (out []nearSeen) {
	for k, s := range l.other {
		if time.Since(s.at) > 3*seenFor {
			delete(l.other, k)
			continue
		}
		out = append(out, nearSeen{Key: k, Name: plainLine(cutUTF8(s.Name, 80)), RSSI: s.RSSI})
	}
	for k, s := range l.seen {
		out = append(out, nearSeen{Key: k, RSSI: s.RSSI, App: true})
	}
	sort.Slice(out, func(i, j int) bool { return out[i].RSSI > out[j].RSSI })
	return out[:min(len(out), 100)]
}

func (l *radioLoop) connect(s sighting) {
	defer func() {
		l.mu.Lock()
		delete(l.busy, s.Key)
		if t := time.Now().Add(10 * time.Second); l.rest[s.Key].Before(t) {
			l.rest[s.Key] = t
		}
		l.mu.Unlock()
	}()
	l.mu.Lock()
	l.next++
	n := l.next
	l.mu.Unlock()
	k := &radioLink{key: s.Key, out: make(chan []byte), end: make(chan struct{})}

	// Chunks can arrive before Connect returns, and frames must not overtake the "open" message.
	chunks := make(chan []byte, 1024)
	recv := func(b []byte) {
		select {
		case chunks <- append([]byte(nil), b...):
		default:
			k.close()
		}
	}
	type result struct {
		w   wire
		err error
	}
	done := make(chan result, 1)
	go func() { w, err := l.r.Connect(s.Addr, recv); done <- result{w, err} }()
	var w wire
	select {
	case r := <-done:
		if r.err != nil {
			log.Print("connect: ", r.err)
			return
		}
		w = r.w
	case <-time.After(connectTime): // the system never answered; close the link if it comes late
		go func() {
			if r := <-done; r.err == nil {
				r.w.Close()
			}
		}()
		log.Print("connect: ", errors.New("no answer"))
		return
	}
	defer w.Close()
	l.mu.Lock()
	l.links[n] = k
	l.mu.Unlock()
	defer func() {
		l.mu.Lock()
		delete(l.links, n)
		l.mu.Unlock()
		l.p.send(pipeClose, n, nil)
	}()
	defer k.close()
	l.p.send(pipeOpen, n, []byte(s.Key))

	go func() {
		var j joiner
		alive := time.NewTicker(3 * time.Second)
		defer alive.Stop()
		for {
			select {
			case <-k.end:
				return
			case c := <-chunks:
				if f := j.add(c); f != nil {
					l.p.send(pipeFrame, n, f)
				}
			case <-alive.C:
				if !w.Alive() {
					k.close()
				}
			}
		}
	}()
	for {
		select {
		case <-k.end:
			return
		case f := <-k.out:
			for _, c := range splitFrame(f, w.Chunk()) {
				if err := w.Write(c); err != nil {
					log.Print("write: ", err)
					problem("error", "bluetooth.write", err)
					return
				}
				select {
				case <-k.end:
					return
				default:
				}
			}
			l.p.send(pipeSent, n, nil)
		}
	}
}
