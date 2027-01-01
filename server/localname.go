package main

import (
	"context"
	"log"
	"net"
	"slices"
	"strings"
	"time"

	"github.com/miekg/dns"
	"golang.org/x/net/ipv4"
)

// LocalName gives browsers an address that stays the same when the router hands out another number:
// http://lockdown-xxxxxx.local, with the start of its id. A browser keeps a person's keys per address, so
// every server has a name of its own, also in another neighbourhood. The system's own mDNS keeps working beside it.
type LocalName struct {
	app   *App
	again chan struct{}
}

const (
	nameTTL  = 120
	mdnsPort = 5353
	flushBit = 1 << 15 // in an answer: replace older records. In a question: reply to me alone
)

var mdnsGroup = &net.UDPAddr{IP: net.IPv4(224, 0, 0, 251), Port: mdnsPort}

func ownName(id string) string { return "lockdown-" + id[:6] + ".local." }

type namePacket struct {
	msg  *dns.Msg
	from *net.UDPAddr
}

type nameRun struct {
	c   *ipv4.PacketConn
	own string
}

func (l *LocalName) Again() { signal1(l.again) }

func (l *LocalName) Run(ctx context.Context) error {
	uc, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(224, 0, 0, 0), Port: mdnsPort})
	if err != nil {
		return err
	}
	defer uc.Close()
	r := &nameRun{c: ipv4.NewPacketConn(uc), own: ownName(l.app.st.id)}
	r.c.SetMulticastTTL(255)
	in := make(chan namePacket, 32)
	go func() {
		buf := make([]byte, 9000)
		for {
			n, from, err := uc.ReadFromUDP(buf)
			if ctx.Err() != nil {
				return
			}
			if err != nil {
				time.Sleep(50 * time.Millisecond)
				continue
			}
			m := new(dns.Msg)
			if m.Unpack(buf[:n]) == nil {
				select {
				case in <- namePacket{m, from}:
				default:
				}
			}
		}
	}()
	publish := func(host string) {
		if l.app.beacon.setHost(strings.TrimSuffix(host, ".")) {
			l.app.mdns.Update()
		}
	}
	for ctx.Err() == nil {
		if !l.app.announcing() {
			publish("")
			select {
			case <-ctx.Done():
			case <-l.again:
			case <-in:
			}
			continue
		}
		r.join()
		publish(r.own)
		r.serve(ctx, in, l)
	}
	return nil
}

func (r *nameRun) join() {
	ifs, _ := net.Interfaces()
	for _, i := range ifs {
		if i.Flags&net.FlagUp != 0 && i.Flags&net.FlagMulticast != 0 {
			r.c.JoinGroup(&i, mdnsGroup) // fails if joined before
		}
	}
}

// serve answers until the settings or the network change.
func (r *nameRun) serve(ctx context.Context, in <-chan namePacket, l *LocalName) {
	r.announce(nameTTL)
	repeat := time.After(time.Second)
	for {
		select {
		case <-ctx.Done():
			r.announce(0)
			return
		case <-l.again:
			if !l.app.announcing() {
				r.announce(0)
			}
			return
		case <-repeat:
			r.announce(nameTTL)
		case p := <-in:
			if !p.msg.Response {
				r.answer(p)
			}
		}
	}
}

func aRecord(name string, ip net.IP, class uint16, ttl uint32) dns.RR {
	return &dns.A{Hdr: dns.RR_Header{Name: name, Rrtype: dns.TypeA, Class: class, Ttl: ttl}, A: ip}
}

func (r *nameRun) announce(ttl uint32) {
	for _, n := range localNets() {
		m := new(dns.Msg)
		m.Response, m.Authoritative = true, true
		m.Answer = append(m.Answer, aRecord(r.own, n.IP, dns.ClassINET|flushBit, ttl))
		r.multicast(m, n)
	}
}

func (r *nameRun) answer(p namePacket) {
	if len(p.msg.Ns) > 0 {
		return // someone's own probe
	}
	nets := localNets()
	i := slices.IndexFunc(nets, func(n localNet) bool { return n.Contains(p.from.IP) })
	if i < 0 {
		return
	}
	n, plain := nets[i], p.from.Port != mdnsPort // a simple resolver that does not speak full mDNS
	m := new(dns.Msg)
	m.Response, m.Authoritative = true, true
	class, ttl, alone := uint16(dns.ClassINET|flushBit), uint32(nameTTL), plain
	if plain {
		m.Id, m.Question, class, ttl = p.msg.Id, p.msg.Question, dns.ClassINET, 10
	}
	for _, q := range p.msg.Question {
		if !strings.EqualFold(r.own, q.Name) {
			continue
		}
		name := r.own
		alone = alone || q.Qclass&flushBit != 0
		if q.Qtype == dns.TypeA || q.Qtype == dns.TypeANY {
			m.Answer = append(m.Answer, aRecord(name, n.IP, class, ttl))
		} else {
			// Says "only an IPv4 address exists", so that phones do not wait for an IPv6 one.
			m.Answer = append(m.Answer, &dns.NSEC{Hdr: dns.RR_Header{Name: name, Rrtype: dns.TypeNSEC, Class: class, Ttl: ttl}, NextDomain: name, TypeBitMap: []uint16{dns.TypeA}})
			m.Extra = append(m.Extra, aRecord(name, n.IP, class, ttl))
		}
	}
	if len(m.Answer) == 0 {
		return
	}
	if !alone {
		r.multicast(m, n)
		return
	}
	if raw, err := m.Pack(); err == nil {
		r.c.WriteTo(raw, nil, p.from)
	}
}

func (r *nameRun) multicast(m *dns.Msg, n localNet) {
	raw, err := m.Pack()
	if err == nil {
		err = r.c.SetMulticastInterface(&n.iface)
	}
	if err == nil {
		_, err = r.c.WriteTo(raw, nil, mdnsGroup)
	}
	if err != nil && m.Response {
		log.Print("local name: ", err)
		problem("error", "discovery.name", err)
	}
}

type localNet struct {
	net.IPNet
	iface net.Interface
}

func localNets() (out []localNet) {
	for _, i := range realCards() {
		addrs, _ := i.Addrs()
		for _, a := range addrs {
			if n, ok := a.(*net.IPNet); ok && n.IP.To4() != nil {
				out = append(out, localNet{net.IPNet{IP: n.IP.To4(), Mask: n.Mask}, i})
			}
		}
	}
	return
}
