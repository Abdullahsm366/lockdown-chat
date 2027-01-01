package main

import (
	"bufio"
	"context"
	"crypto/ed25519"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"os"
	"os/exec"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/libp2p/zeroconf/v2"
)

// link is one direct conversation with a phone or another computer (BLE-LINK.md), over Bluetooth or the local network.
type link struct {
	u       *User
	via     string // bt | lan
	key     string // of the radio's list
	hosting bool   // the other side called, so it shows its card first
	nonce   []byte
	greeted bool
	theirs  []byte
	peer    string // set once the other side proved who it is; written under User.mu
	name    string
	since   time.Time

	mu     sync.Mutex
	queue  []outFrame
	size   int
	cards  map[string]bool
	fresh  int // cards of unknown people
	wake   chan struct{}
	cancel context.CancelCauseFunc
	in     bucket
}

type outFrame struct {
	b    []byte
	done func()
}

const (
	linkQueue   = 16 << 20
	linkNew     = 300
	grantFor    = 55 * 60 * 1000
	linkCarried = 1000
)

func (l *link) stop(err error) { l.cancel(err) }

func (l *link) push(b []byte, done func()) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.size += len(b); l.size > linkQueue {
		l.cancel(errors.New("the other side does not read"))
		return
	}
	l.queue = append(l.queue, outFrame{b, done})
	signal1(l.wake)
}

func (l *link) next() (f outFrame, ok bool) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if len(l.queue) == 0 {
		return
	}
	f, l.queue = l.queue[0], l.queue[1:]
	l.size -= len(f.b)
	return f, true
}

// Talk runs until the link ends. send returns when the other side has the frame.
func (u *User) Talk(ctx context.Context, via, key string, hosting bool, in <-chan []byte, send func([]byte) error) error {
	ctx, cancel := context.WithCancelCause(ctx)
	defer cancel(nil)
	l := &link{u: u, via: via, key: key, hosting: hosting, nonce: randomBytes(32), cards: map[string]bool{}, wake: make(chan struct{}, 1), cancel: cancel, since: time.Now(), in: newBucket(linkIn, linkIn/60)}
	u.mu.Lock()
	if !u.on(via) || u.set.Hidden {
		u.mu.Unlock()
		return errLinkRefused
	}
	u.links[l] = true
	u.mu.Unlock()
	defer func() {
		u.mu.Lock()
		delete(u.links, l)
		if l.peer != "" {
			delete(u.grants, l.peer)
			if u.srv != nil {
				u.srv.proxy()
			}
			u.changed("near")
		}
		u.mu.Unlock()
	}()
	l.push(append([]byte{linkHello}, l.nonce...), nil)
	go func() {
		late := time.AfterFunc(30*time.Second, func() {
			u.mu.Lock()
			defer u.mu.Unlock()
			if l.peer == "" {
				cancel(errors.New("no login"))
			}
		})
		defer late.Stop()
		for {
			select {
			case <-ctx.Done():
				return
			case f, ok := <-in:
				if !ok {
					cancel(errors.New("link closed"))
					return
				}
				if err := l.take(f); err != nil {
					cancel(err)
					return
				}
			}
		}
	}()
	grants := time.NewTicker(30 * time.Minute)
	defer grants.Stop()
	for {
		f, ok := l.next()
		if !ok {
			select {
			case <-ctx.Done():
				return context.Cause(ctx)
			case <-l.wake:
			case <-grants.C:
				u.mu.Lock()
				l.grant()
				u.mu.Unlock()
			}
			continue
		}
		if ctx.Err() != nil {
			return context.Cause(ctx)
		}
		if err := send(f.b); err != nil {
			return err
		}
		if f.done != nil {
			f.done()
		}
	}
}

func (l *link) introduce() {
	l.cards[l.u.card.Sig] = true
	l.push(jsonFrame(linkAuth, obj{"card": l.u.card, "sig": text64(ed25519.Sign(l.u.sign, linkChallenge(l.theirs)))}), nil)
}

// grant lets the other side fetch my mail from a server that I do not reach.
func (l *link) grant() {
	if l.peer == "" {
		return
	}
	until := now() + grantFor
	l.push(jsonFrame(linkGrant, obj{"until": until, "sig": text64(ed25519.Sign(l.u.sign, proxyPayload(l.peer, until)))}), nil)
}

func (l *link) take(f []byte) error {
	if len(f) == 0 {
		return nil
	}
	if !l.in.takeN(float64(len(f))) {
		return errors.New("too much data")
	}
	u, p := l.u, f[1:]
	u.mu.Lock()
	defer u.mu.Unlock()
	if l.peer == "" {
		switch f[0] {
		case linkHello:
			if len(p) != 32 || l.greeted {
				return errLinkRefused
			}
			l.greeted, l.theirs = true, append([]byte(nil), p...)
			if !l.hosting {
				l.introduce()
			}
		case linkAuth:
			return l.login(p)
		}
		return nil
	}
	switch f[0] {
	case linkHello, linkAuth:
		return errLinkRefused
	case linkHave:
		want := []byte{linkWant}
		for _, k := range tagsIn(p) {
			if u.seen[k] == 0 {
				want = append(want, k[:]...)
			}
		}
		if len(want) > 1 {
			l.push(want, nil)
		}
	case linkWant:
		for _, k := range tagsIn(p) {
			if c := u.cargo[k]; c != nil {
				l.offer(c)
			}
		}
	case linkCards:
		var list []Card
		if json.Unmarshal(p, &list) == nil {
			for i := range list[:min(len(list), 50)] {
				if pub := decodeKey(list[i].SignKey, 32); pub != nil && u.people[hex.EncodeToString(pub)] == nil {
					if l.fresh++; l.fresh > linkNew {
						continue
					}
				}
				u.learn(&list[i], "")
			}
		}
	case linkGrant:
		var g grant
		pub, _ := hex.DecodeString(l.peer)
		if json.Unmarshal(p, &g) == nil && g.Until > now() && g.Until <= now()+maxProxyTime && ed25519.Verify(pub, proxyPayload(u.id, g.Until), decodeKey(g.Sig, 64)) && u.people[l.peer] != nil && u.people[l.peer].Card != nil {
			g.Card = *u.people[l.peer].Card
			u.grants[l.peer] = g
			if u.srv != nil {
				u.srv.proxy()
			}
		}
	case linkAcks:
		var list []linkAck
		if json.Unmarshal(p, &list) == nil {
			for _, a := range list[:min(len(list), 50)] {
				u.proved(a, l)
			}
		}
	case linkEnv:
		if len(p) > 1 {
			u.receive(append([]byte(nil), p[1:]...), p[0], l.via, l)
		}
	}
	return nil
}

func (l *link) login(p []byte) error {
	u := l.u
	var a struct {
		Card   Card   `json:"card"`
		Sig    string `json:"sig"`
		Server bool   `json:"server"`
	}
	if json.Unmarshal(p, &a) != nil {
		return errLinkRefused
	}
	pub := a.Card.check()
	if pub == nil || a.Server || !ed25519.Verify(pub, linkChallenge(l.nonce), decodeKey(a.Sig, 64)) || l.hosting && !l.greeted {
		return errLinkRefused
	}
	id := hex.EncodeToString(pub)
	if id == u.id || u.bar(id) == "blocked" {
		return errLinkRefused
	}
	for x := range u.links {
		if x != l && x.peer == id && x.via == l.via {
			if time.Since(x.since) < 20*time.Second {
				return errLinkRefused
			}
			x.stop(errors.New("a newer link took its place"))
		}
	}
	if l.hosting {
		l.introduce()
	}
	l.cards[a.Card.Sig] = true
	if !u.learn(&a.Card, id) {
		return errLinkRefused
	}
	l.peer, l.name = id, a.Card.Name
	l.grant()
	var acks []linkAck
	for k, x := range u.proofs {
		if now()-x.At < 2*dayMS && len(acks) < 200 {
			acks = append(acks, linkAck{k, x.Sig})
		}
	}
	for part := range slices.Chunk(acks, 50) {
		l.push(jsonFrame(linkAcks, part), nil)
	}
	have := []byte{linkHave}
	for _, c := range u.load4link() {
		k := envTag(c.env)
		have = append(have, k[:]...)
	}
	if len(have) > 1 {
		l.push(have, nil)
	}
	u.changed("near")
	return nil
}

// load4link lists what this computer carries: calls for help first, then what is mine, then the newest.
func (u *User) load4link() (out []*cargo) {
	weight := map[*cargo]int{}
	for _, c := range u.cargo {
		if c.Hops == 0 || c.Exp < now() {
			continue
		}
		if n, _, _, ok := parseNeed(c.env); ok && n.urgent() && !n.ended() {
			weight[c] = 2
		} else if c.Own {
			weight[c] = 1
		}
		out = append(out, c)
	}
	slices.SortFunc(out, func(a, b *cargo) int {
		if d := weight[b] - weight[a]; d != 0 {
			return d
		}
		return int(b.At - a.At)
	})
	return out[:min(len(out), linkCarried)]
}

// offer sends an envelope, after the card of the one who wrote it.
func (l *link) offer(c *cargo) {
	if c.Hops == 0 {
		return
	}
	u, from := l.u, hex.EncodeToString(c.env.From[:])
	var card *Card
	if from == u.id {
		card = &u.card
	} else if p := u.people[from]; p != nil {
		card = p.Card
	}
	if card != nil && !l.cards[card.Sig] {
		l.cards[card.Sig] = true
		l.push(jsonFrame(linkCards, []Card{*card}), nil)
	}
	id := hex.EncodeToString(c.env.ID[:])
	l.push(append([]byte{linkEnv, c.Hops}, c.Raw...), func() {
		if !c.Own {
			return
		}
		u.mu.Lock()
		defer u.mu.Unlock()
		if m := u.mineBy(id); m != nil && (m.St == "wait" || m.St == "fail") {
			m.St, m.Why, m.Via = "near", "", l.via
			u.saveMsg(m)
			u.changed("chat")
		}
		if q := u.needs[u.needByID(id)]; q != nil && q.St == "wait" {
			q.St = "near"
			u.saveNeed(q)
			u.changed("needs")
		}
	})
}

func (u *User) needByID(id string) string {
	for k, q := range u.needs {
		if q.From == u.id && q.ID == id {
			return k
		}
	}
	return ""
}

// dropLinks ends the direct links of one way, or of all.
func (u *User) dropLinks(via string) {
	for l := range u.links {
		if via == "" || l.via == via {
			l.stop(errors.New("turned off"))
		}
	}
}

// ---- the local network, without a server (LINKS.md, section 1) ----

const (
	lanAsk     = 47653
	lanPort    = 47654
	lanService = "_lockdownpeer._tcp"
	lanLinks   = 24
	lanCalls   = 16
	lanEach    = 6 // connections with one address, such as several people on one computer
	recFrame   = 0
	recTaken   = 1
	recLife    = 2
)

type lan struct {
	u     *User
	token [8]byte
	port  int

	mu   sync.Mutex
	live map[[8]byte]*stream
	busy map[string]time.Time // addresses that were called lately
	open int
	from map[string]int // open connections by address
	call int            // calls that wait or have not been answered yet
}

type stream struct {
	c       net.Conn
	called  bool
	smaller bool // the call was made by the smaller token
	heard   time.Time
}

func (u *User) RunLan(ctx context.Context) {
	for ctx.Err() == nil {
		u.mu.Lock()
		on := u.on("lan") && !u.set.Hidden
		u.mu.Unlock()
		if on {
			run, cancel := context.WithCancel(ctx)
			go func() {
				for t := time.NewTicker(time.Second); ; {
					select {
					case <-run.Done():
						t.Stop()
						return
					case <-t.C:
					}
					u.mu.Lock()
					if !u.on("lan") || u.set.Hidden {
						cancel()
					}
					u.mu.Unlock()
				}
			}()
			n := &lan{u: u, live: map[[8]byte]*stream{}, busy: map[string]time.Time{}}
			copy(n.token[:], randomBytes(8))
			if err := n.run(run); err != nil && run.Err() == nil {
				log.Print("direct links: ", err)
				problem("error", "lan.run", err)
			}
			cancel()
			u.mu.Lock()
			u.dropLinks("lan")
			u.mu.Unlock()
		}
		select {
		case <-ctx.Done():
		case <-time.After(time.Second):
		}
	}
}

func (n *lan) run(ctx context.Context) error {
	l, err := net.Listen("tcp4", fmt.Sprint(":", lanPort))
	if err != nil {
		if l, err = net.Listen("tcp4", ":0"); err != nil {
			return err
		}
	}
	defer l.Close()
	n.port = l.Addr().(*net.TCPAddr).Port
	defer context.AfterFunc(ctx, func() { l.Close() })()
	go func() {
		for {
			c, err := l.Accept()
			if err != nil {
				return
			}
			go n.serve(ctx, c, false, func() {})
		}
	}()
	go n.names(ctx)
	udp, err := reuseUDP(ctx, lanAsk)
	if err != nil {
		log.Print("direct links are found by name only: ", err)
		problem("error", "lan.search", err)
	} else {
		defer udp.Close()
		defer context.AfterFunc(ctx, func() { udp.Close() })()
		go n.listen(ctx, udp)
	}
	msg := binary.BigEndian.AppendUint16(append([]byte("LDB1"), n.token[:]...), uint16(n.port))
	for t := time.NewTicker(5 * time.Second); ; {
		for _, b := range broadcastNets() {
			if c, err := net.ListenUDP("udp4", &net.UDPAddr{IP: b.IP}); err == nil {
				c.WriteToUDP(msg, &net.UDPAddr{IP: lastIP(b), Port: lanAsk})
				c.Close()
			}
		}
		select {
		case <-ctx.Done():
			t.Stop()
			return nil
		case <-t.C:
		}
	}
}

func reuseUDP(ctx context.Context, port int) (*net.UDPConn, error) {
	c, err := net.ListenPacket("udp4", fmt.Sprint(":", port))
	if err != nil {
		return nil, err
	}
	return c.(*net.UDPConn), nil
}

func (n *lan) listen(ctx context.Context, c *net.UDPConn) {
	buf := make([]byte, 64)
	for ctx.Err() == nil {
		k, from, err := c.ReadFromUDP(buf)
		if err != nil {
			time.Sleep(10 * time.Millisecond)
			continue
		}
		if k == 14 && string(buf[:4]) == "LDB1" {
			n.met(ctx, [8]byte(buf[4:12]), net.JoinHostPort(from.IP.String(), strconv.Itoa(int(binary.BigEndian.Uint16(buf[12:])))))
		}
	}
}

func realIPv4() (out []string) {
	for _, a := range localAddrs() {
		if ip := net.ParseIP(a.IP); !a.Virtual && ip != nil && ip.To4() != nil {
			out = append(out, a.IP)
		}
	}
	slices.Sort(out)
	return slices.Compact(out)
}

// names finds those that cannot broadcast, such as an iPhone.
func (n *lan) names(ctx context.Context) {
	var srv *zeroconf.Server
	var told []string
	defer func() {
		if srv != nil {
			srv.Shutdown()
		}
	}()
	name := "ld-" + hex.EncodeToString(n.token[:])
	for ctx.Err() == nil {
		if ips := realIPv4(); !slices.Equal(ips, told) {
			if srv != nil {
				srv.Shutdown()
				srv = nil
			}
			if told = ips; len(ips) > 0 { // under the random name: Register would tell everyone what this computer is called
				srv, _ = zeroconf.RegisterProxy(name, lanService, "local.", n.port, name, ips, []string{"v=1"}, realCards())
			}
		}
		bctx, cancel := context.WithTimeout(ctx, 20*time.Second)
		ch := make(chan *zeroconf.ServiceEntry, 16)
		go zeroconf.Browse(bctx, lanService, "local.", ch, zeroconf.SelectIPTraffic(zeroconf.IPv4))
		for e := range ch {
			t, err := hex.DecodeString(strings.TrimPrefix(e.Instance, "ld-"))
			if err == nil && len(t) == 8 && len(e.AddrIPv4) > 0 {
				n.met(ctx, [8]byte(t), net.JoinHostPort(e.AddrIPv4[0].String(), strconv.Itoa(e.Port)))
			}
		}
		<-bctx.Done()
		cancel()
	}
}

// met calls a device that announced itself. The smaller token calls first; the other one waits for that.
func (n *lan) met(ctx context.Context, token [8]byte, addr string) {
	n.mu.Lock()
	defer n.mu.Unlock()
	host, _, _ := net.SplitHostPort(addr)
	if token == n.token || n.live[token] != nil || time.Now().Before(n.busy[addr]) || len(n.live) >= lanLinks || n.call >= lanCalls || !lanNear(net.ParseIP(host)) {
		return
	}
	if len(n.busy) > 500 {
		clear(n.busy)
	}
	wait := time.Duration(0)
	if string(token[:]) < string(n.token[:]) {
		wait = 12 * time.Second
	}
	n.busy[addr] = time.Now().Add(wait + 20*time.Second)
	n.call++
	var once sync.Once
	answered := func() { once.Do(func() { n.mu.Lock(); n.call--; n.mu.Unlock() }) }
	time.AfterFunc(wait, func() {
		defer answered()
		n.mu.Lock()
		have := n.live[token] != nil
		n.mu.Unlock()
		if have || ctx.Err() != nil {
			return
		}
		if c, err := (&net.Dialer{Timeout: 6 * time.Second}).DialContext(ctx, "tcp4", addr); err == nil {
			n.serve(ctx, c, true, answered)
		}
	})
}

// lanNear is an address of a home network, or of one that this computer is on. Announcements can name any address.
func lanNear(ip net.IP) bool {
	return ip != nil && !ip.IsLoopback() && (ip.IsPrivate() || ip.IsLinkLocalUnicast() || slices.ContainsFunc(broadcastNets(), func(n *net.IPNet) bool { return n.Contains(ip) }))
}

func (n *lan) serve(ctx context.Context, c net.Conn, called bool, answered func()) {
	defer c.Close()
	ip, _ := c.RemoteAddr().(*net.TCPAddr)
	if ip == nil || !ip.IP.IsLoopback() && !lanNear(ip.IP) {
		return
	}
	who := ip.IP.String()
	n.mu.Lock()
	full := n.open >= 2*lanLinks || n.from[who] >= lanEach
	if !full {
		if n.from == nil {
			n.from = map[string]int{}
		}
		n.open++
		n.from[who]++
	}
	n.mu.Unlock()
	if full {
		return
	}
	defer func() {
		n.mu.Lock()
		n.open--
		if n.from[who]--; n.from[who] == 0 {
			delete(n.from, who)
		}
		n.mu.Unlock()
	}()
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	defer context.AfterFunc(ctx, func() { c.Close() })()

	c.SetDeadline(time.Now().Add(10 * time.Second))
	if _, err := c.Write(append([]byte("LDS1"), n.token[:]...)); err != nil {
		return
	}
	br := bufio.NewReader(c)
	var hello [12]byte
	if _, err := io.ReadFull(br, hello[:]); err != nil || string(hello[:4]) != "LDS1" {
		return
	}
	c.SetDeadline(time.Time{})
	answered()
	token := [8]byte(hello[4:])
	s := &stream{c: c, called: called, smaller: (string(n.token[:]) < string(token[:])) == called, heard: time.Now()}
	n.mu.Lock()
	old := n.live[token]
	if token == n.token || old != nil && (old.smaller && !s.smaller || old.smaller == s.smaller && time.Since(old.heard) < 20*time.Second) || old == nil && len(n.live) >= lanLinks {
		n.mu.Unlock()
		return
	}
	n.live[token] = s
	n.mu.Unlock()
	if old != nil {
		old.c.Close()
	}
	defer func() {
		n.mu.Lock()
		if n.live[token] == s {
			delete(n.live, token)
		}
		n.mu.Unlock()
	}()

	var wmu sync.Mutex
	write := func(kind byte, b []byte) error {
		wmu.Lock()
		defer wmu.Unlock()
		c.SetWriteDeadline(time.Now().Add(50 * time.Second))
		_, err := c.Write(append(binary.BigEndian.AppendUint32([]byte{kind}, uint32(len(b))), b...))
		return err
	}
	in, took := make(chan []byte), make(chan struct{}, 1)
	go func() {
		defer close(in)
		taken, confirmed := uint32(0), uint32(0)
		for {
			c.SetReadDeadline(time.Now().Add(50 * time.Second))
			var h [5]byte
			if _, err := io.ReadFull(br, h[:]); err != nil {
				return
			}
			size := binary.BigEndian.Uint32(h[1:])
			if size > maxPeerFrame {
				return
			}
			b := make([]byte, size)
			if _, err := io.ReadFull(br, b); err != nil {
				return
			}
			n.mu.Lock()
			s.heard = time.Now()
			n.mu.Unlock()
			switch h[0] {
			case recFrame:
				select {
				case in <- b:
				case <-ctx.Done():
					return
				}
				taken++
				if write(recTaken, binary.BigEndian.AppendUint32(nil, taken)) != nil {
					return
				}
			case recTaken:
				if size == 4 && binary.BigEndian.Uint32(b) != confirmed {
					confirmed = binary.BigEndian.Uint32(b)
					signal1(took)
				}
			}
		}
	}()
	go func() {
		for t := time.NewTicker(15 * time.Second); ; {
			select {
			case <-ctx.Done():
				t.Stop()
				return
			case <-t.C:
				if write(recLife, nil) != nil {
					cancel()
				}
			}
		}
	}()
	n.u.Talk(ctx, "lan", "", !called, in, func(f []byte) error {
		if err := write(recFrame, f); err != nil {
			return err
		}
		select {
		case <-took:
			return nil
		case <-ctx.Done():
			return ctx.Err()
		}
	})
}

// ---- Bluetooth ----

// nearSeen is one device that the radio of this computer hears.
type nearSeen struct {
	Key  string `json:"key"`
	Name string `json:"name,omitempty"`
	RSSI int    `json:"rssi"`
	App  bool   `json:"app,omitempty"`
}

type radioView struct {
	State string // off | starting | working | no_radio | failed | unsupported
	List  []nearSeen
}

func (u *User) setRadio(state string, list []nearSeen) {
	u.mu.Lock()
	defer u.mu.Unlock()
	if u.radio.State != state {
		u.changed("state")
	}
	u.radio = radioView{state, list}
}

// RunRadio keeps the Bluetooth process alive while it is wanted.
func (u *User) RunRadio(ctx context.Context) {
	if !radioSupported {
		u.setRadio("unsupported", nil)
		return
	}
	for crashes := 0; ctx.Err() == nil; {
		if !u.wantRadio() {
			u.setRadio("off", nil)
			crashes = 0
		} else {
			u.setRadio("starting", nil)
			run, cancel := context.WithCancel(ctx)
			start := time.Now()
			go func() {
				for run.Err() == nil {
					if !u.wantRadio() {
						cancel()
					}
					time.Sleep(500 * time.Millisecond)
				}
			}()
			err := u.radioChild(run)
			off := run.Err() != nil
			cancel()
			if !off {
				log.Print("bluetooth: ", err)
				problem("error", "bluetooth.run", err)
				if crashes++; time.Since(start) > 10*time.Minute {
					crashes = 1
				}
				u.setRadio("failed", nil)
				for end := time.Now().Add(min(time.Duration(crashes*crashes)*10*time.Second, 10*time.Minute)); time.Now().Before(end) && ctx.Err() == nil && u.wantRadio(); {
					time.Sleep(500 * time.Millisecond)
				}
				continue
			}
		}
		select {
		case <-ctx.Done():
		case <-time.After(500 * time.Millisecond):
		}
	}
}

// wantRadio is false while a server on this computer has the Bluetooth: there is only one.
func (u *User) wantRadio() bool {
	u.mu.Lock()
	defer u.mu.Unlock()
	return u.on("bt") && !u.set.Hidden && !u.beside
}

func (u *User) radioChild(ctx context.Context) error {
	exe, err := os.Executable()
	if err != nil {
		return err
	}
	cmd := exec.CommandContext(ctx, exe, "-helper", "radio.all")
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
	err = u.radioServe(ctx, out, in)
	in.Close()
	cmd.Process.Kill()
	if werr := cmd.Wait(); err == io.EOF && werr != nil {
		err = werr
	}
	return err
}

func (u *User) radioServe(ctx context.Context, r io.Reader, w io.Writer) error {
	ctx, cancel := context.WithCancel(ctx)
	var wg sync.WaitGroup
	defer wg.Wait()
	defer cancel()
	type phone struct {
		in     chan []byte
		sent   chan struct{}
		cancel context.CancelFunc
	}
	p := &pipe{w: w}
	var mu sync.Mutex
	phones := map[uint32]*phone{}
	br := bufio.NewReaderSize(r, 64<<10)
	for {
		kind, n, data, err := readPipe(br)
		if err != nil {
			return err
		}
		mu.Lock()
		l := phones[n]
		mu.Unlock()
		switch kind {
		case pipeState:
			var s radioNews
			if json.Unmarshal(data, &s) == nil {
				u.setRadio(s.State, s.List)
			}
		case pipeOpen:
			lctx, lcancel := context.WithCancel(ctx)
			l := &phone{in: make(chan []byte, 256), sent: make(chan struct{}, 1), cancel: lcancel}
			mu.Lock()
			phones[n] = l
			mu.Unlock()
			key := string(data)
			wg.Go(func() {
				defer lcancel()
				err := u.Talk(lctx, "bt", key, false, l.in, func(f []byte) error {
					if err := p.send(pipeFrame, n, f); err != nil {
						return err
					}
					select {
					case <-l.sent:
						return nil
					case <-lctx.Done():
						return lctx.Err()
					}
				})
				rest := uint32(10)
				if errors.Is(err, errLinkRefused) {
					rest = 600
				}
				p.send(pipeClose, n, binary.BigEndian.AppendUint32(nil, rest))
				mu.Lock()
				delete(phones, n)
				mu.Unlock()
			})
		case pipeFrame:
			if l != nil {
				select {
				case l.in <- data:
				default:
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
