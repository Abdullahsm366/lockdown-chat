package main

import (
	"bytes"
	"context"
	"crypto/ed25519"
	"crypto/sha256"
	"encoding/base64"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"log"
	"math/rand/v2"
	"net"
	"net/netip"
	"strconv"
	"strings"
	"sync"
	"time"
)

// The signal: this server's name and address, signed with its identity. It goes out over mDNS, as a
// UDP broadcast, and as the answer to a phone that asks. See docs/BEACON.md.
const (
	beaconPort  = 47655
	beaconEvery = 10 * time.Second
	beaconAsk   = "LDCQ1"
	// A question must be at least as long as its answer, so that nobody can use the server to flood others.
	beaconAskMin = 900
	beaconIPs    = 8
)

type beacon struct {
	App  string   `json:"app"`
	V    int      `json:"v"`
	ID   string   `json:"id"`
	Name string   `json:"name"` // empty when the owner hides it
	IPs  []string `json:"ips"`
	TLS  int      `json:"tls"`
	HTTP int      `json:"http"`
	FP   string   `json:"fp"`
	Join string   `json:"join"`
	Host string   `json:"host"` // the name for browsers, may be empty
	N    string   `json:"n"`    // the question's nonce in hex, empty in a broadcast
	Sig  string   `json:"sig"`
}

// payload is what the signature covers. The name is last because it is the only free text.
func (b *beacon) payload() []byte {
	return []byte("LDC1-beacon\n" + strings.Join([]string{b.ID, b.FP, strconv.Itoa(b.TLS), strconv.Itoa(b.HTTP), b.Join, strings.Join(b.IPs, ","), b.Host, b.N, b.Name}, "\n"))
}

func (b *beacon) valid() bool {
	pub, err := hex.DecodeString(b.ID)
	return err == nil && len(pub) == ed25519.PublicKeySize && ed25519.Verify(pub, b.payload(), decodeKey(b.Sig, 64))
}

// checkNumber lets two people compare a server's identity by eye: the control page shows it, and so does the phone.
func checkNumber(id, fp string) string {
	h := sha256.Sum256([]byte("LDC1-server\n" + id + "\n" + fp))
	var out []string
	for i := range 4 {
		out = append(out, fmt.Sprintf("%05d", binary.BigEndian.Uint32(h[i*4:])%100000))
	}
	return strings.Join(out, " ")
}

// Beacon answers phones that ask who is here, and repeats the signal for those that only listen.
type Beacon struct {
	app  *App
	port int
	mu   sync.Mutex
	host string // set by LocalName
	last string // the error of the last broadcast, so that the log is not filled with it
}

func (a *App) announcing() bool { return a.announce && !a.st.Settings().Quiet }

func (b *Beacon) setHost(h string) (changed bool) {
	b.mu.Lock()
	defer b.mu.Unlock()
	changed = b.host != h
	b.host = h
	return
}

func (b *Beacon) Host() string { b.mu.Lock(); defer b.mu.Unlock(); return b.host }

// make signs the signal with the addresses this computer has now.
func (b *Beacon) make(nonce string) *beacon {
	s := b.app.st.Settings()
	m := &beacon{App: "lockdownchat", V: 1, ID: b.app.st.id, IPs: beaconAddrs(), TLS: b.app.tlsPort, HTTP: b.app.httpPort, FP: b.app.certFP, Join: s.Join, Host: b.Host(), N: nonce}
	if b.app.port80 {
		m.HTTP = 80
	}
	if !s.HideName {
		m.Name = s.Name
	}
	m.Sig = base64.StdEncoding.EncodeToString(ed25519.Sign(b.app.st.key, m.payload()))
	return m
}

// beaconAddrs lists the addresses phones may reach, without those of virtual machines.
func beaconAddrs() []string {
	out := []string{}
	for _, x := range localAddrs() {
		if !x.Virtual && x.score >= 0 && len(out) < beaconIPs {
			out = append(out, x.IP)
		}
	}
	return out
}

func (b *Beacon) Run(ctx context.Context) {
	go b.shout(ctx)
	for first := true; ; first = false {
		c, err := net.ListenUDP("udp4", &net.UDPAddr{Port: b.port})
		if err == nil {
			b.answer(ctx, c)
			return
		}
		if first { // another program has the port; broadcasts and mDNS go on without it
			log.Print("phones that ask get no answer for now: ", err)
		}
		select {
		case <-ctx.Done():
			return
		case <-time.After(15 * time.Second):
		}
	}
}

// answer replies to phones until the server stops.
func (b *Beacon) answer(ctx context.Context, c *net.UDPConn) {
	stop := context.AfterFunc(ctx, func() { c.Close() })
	defer stop()
	defer c.Close()
	all, each := newBucket(300, 150), map[netip.Addr]*bucket{}
	buf := make([]byte, 2048)
	for {
		n, from, err := c.ReadFromUDPAddrPort(buf)
		if ctx.Err() != nil {
			return
		}
		if err != nil {
			// Windows reports here that an earlier answer found nobody listening.
			time.Sleep(10 * time.Millisecond)
			continue
		}
		ip := from.Addr().Unmap()
		if n < beaconAskMin || !bytes.HasPrefix(buf[:n], []byte(beaconAsk)) || !(ip.IsPrivate() || ip.IsLinkLocalUnicast() || ip.IsLoopback()) || !b.app.announcing() {
			continue
		}
		if len(each) > 2000 {
			clear(each)
		}
		k := each[ip]
		if k == nil {
			nb := newBucket(10, 2)
			k = &nb
			each[ip] = k
		}
		if !k.take() || !all.take() {
			continue
		}
		raw, _ := json.Marshal(b.make(hex.EncodeToString(buf[len(beaconAsk) : len(beaconAsk)+16])))
		if len(raw) > n {
			continue
		}
		// Many servers can hear one question. A short random wait keeps their answers apart.
		time.AfterFunc(rand.N(120*time.Millisecond), func() { c.WriteToUDPAddrPort(raw, from) })
	}
}

// shout broadcasts on every network of this computer, less often where many servers do the same.
func (b *Beacon) shout(ctx context.Context) {
	for {
		if b.app.announcing() {
			b.once()
		}
		_, _, known := b.app.mesh.Area()
		select {
		case <-ctx.Done():
			return
		case <-time.After(beaconEvery + time.Duration(min(known, 50))*time.Second):
		}
	}
}

func (b *Beacon) once() {
	raw, _ := json.Marshal(b.make(""))
	problem := ""
	for _, n := range broadcastNets() {
		// Sent from the address of that network, otherwise the system picks one network for all.
		c, err := net.ListenUDP("udp4", &net.UDPAddr{IP: n.IP})
		if err == nil {
			_, err = c.WriteToUDP(raw, &net.UDPAddr{IP: lastIP(n), Port: b.port})
			c.Close()
		}
		if err != nil {
			problem = err.Error()
		}
	}
	b.mu.Lock()
	defer b.mu.Unlock()
	if problem != "" && problem != b.last {
		log.Print("signal: ", problem)
	}
	b.last = problem
}

func broadcastNets() (out []*net.IPNet) {
	for _, i := range realCards() {
		if i.Flags&net.FlagBroadcast == 0 {
			continue
		}
		addrs, _ := i.Addrs()
		for _, a := range addrs {
			if n, ok := a.(*net.IPNet); ok && n.IP.To4() != nil && !n.IP.IsLinkLocalUnicast() {
				if ones, _ := n.Mask.Size(); ones < 31 {
					out = append(out, &net.IPNet{IP: n.IP.To4(), Mask: n.Mask[len(n.Mask)-4:]})
				}
			}
		}
	}
	return
}

// lastIP is the address that reaches everyone on a network.
func lastIP(n *net.IPNet) net.IP {
	out := make(net.IP, 4)
	for i := range out {
		out[i] = n.IP[i] | ^n.Mask[i]
	}
	return out
}

// ---- Bluetooth ----

// A Bluetooth advertisement has room for about 24 bytes and none for a signature. The name and address
// go out in turns, as a hint for phones that are not on the network yet. See docs/BEACON.md.
const (
	bleCompany   = 0xFFFF // "no company": the project has no number of its own
	bleNamePart  = 14
	bleNameParts = 3
)

func bleFrames(m *beacon) (out [][]byte) {
	id, _ := hex.DecodeString(m.ID[:8])
	head := func(kind byte) []byte { return append([]byte{'L', 'D', kind}, id...) }
	mode := map[string]byte{"open": 0, "code": 1, "closed": 2}[m.Join]
	for _, s := range m.IPs[:min(len(m.IPs), 2)] {
		ip, err := netip.ParseAddr(s)
		if err != nil || !ip.Is4() {
			continue
		}
		a := ip.As4()
		f := append(head('A'), a[:]...)
		f = binary.BigEndian.AppendUint16(f, uint16(m.TLS))
		out = append(out, append(f, mode))
	}
	name := cutUTF8(m.Name, bleNamePart*bleNameParts)
	parts := (len(name) + bleNamePart - 1) / bleNamePart
	for i := range parts {
		out = append(out, append(append(head('N'), byte(i<<4|parts)), name[i*bleNamePart:min(len(name), (i+1)*bleNamePart)]...))
	}
	return
}

// cutUTF8 shortens text to n bytes without splitting a letter.
func cutUTF8(s string, n int) string {
	if len(s) <= n {
		return s
	}
	for n > 0 && s[n]&0xC0 == 0x80 {
		n--
	}
	return s[:n]
}

// hotspotName suggests a Wi-Fi name that says which server it belongs to. A Wi-Fi name has 32 bytes.
func hotspotName(s Settings) string {
	if s.HideName {
		return "Lockdown Chat"
	}
	name := s.Name
	if !strings.HasPrefix(strings.ToLower(name), "lockdown") {
		name = "Lockdown " + name
	}
	return strings.TrimSpace(cutUTF8(name, 32))
}

// castFrames is what the Bluetooth of this computer advertises now.
func (a *App) castFrames() [][]byte {
	if !a.announcing() {
		return [][]byte{}
	}
	return bleFrames(a.beacon.make(""))
}

// signalChanged publishes a new name, address or choice at once.
func (a *App) signalChanged(restart bool) {
	if restart {
		a.mdns.Again()
	} else {
		a.mdns.Update()
	}
	if a.local != nil && restart {
		a.local.Again()
	}
	if a.beacon != nil && a.announcing() {
		go a.beacon.once()
	}
}

func (a *App) signalView() obj {
	v := obj{"on": a.announcing(), "possible": a.announce, "check": checkNumber(a.st.id, a.certFP), "wifi": hotspotName(a.st.Settings()), "url": ""}
	if a.beacon != nil && a.announcing() {
		if h := a.beacon.Host(); h != "" {
			v["url"] = a.base(h)
		}
	}
	return v
}
