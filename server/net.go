package main

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/hex"
	"encoding/pem"
	"fmt"
	"math/big"
	"net"
	"sort"
	"strings"
	"time"
)

type Addr struct {
	IP    string `json:"ip"`
	Iface string `json:"iface"`
	Kind  string `json:"kind"` // wired | wifi | hotspot, or empty for others
	score int
	// Virtual marks the networks of virtual machines and tunnels, which phones cannot reach.
	Virtual bool `json:"-"`
}

// localAddrs lists this computer's IPv4 addresses, the most likely Wi-Fi or router address first.
func localAddrs() []Addr {
	out := []Addr{}
	routed := ""
	// Connecting a UDP socket sends nothing; it only asks the OS which address it would use.
	if c, err := net.Dial("udp4", "192.0.2.1:9"); err == nil {
		routed = c.LocalAddr().(*net.UDPAddr).IP.String()
		c.Close()
	}
	ifs, _ := net.Interfaces()
	for _, i := range ifs {
		if i.Flags&net.FlagUp == 0 || i.Flags&net.FlagLoopback != 0 {
			continue
		}
		addrs, _ := i.Addrs()
		for _, a := range addrs {
			n, ok := a.(*net.IPNet)
			if !ok || n.IP.To4() == nil {
				continue
			}
			s := 0
			if n.IP.String() == routed {
				s += 2
			}
			kind := ifaceKind(i.Name)
			if isHotspotIP(n.IP.String()) {
				kind = "hotspot"
			}
			virtual := virtualCard(i.Name, kind, n.IP.String() == routed)
			if virtual {
				kind = ""
				s -= 4
			}
			if kind != "" {
				s++
			}
			if n.IP.IsLinkLocalUnicast() {
				s -= 8
			}
			out = append(out, Addr{IP: n.IP.String(), Iface: i.Name, Kind: kind, score: s, Virtual: virtual})
		}
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].score > out[j].score })
	return out
}

const kindVirtual = "virtual" // from ifaceKind, where the system knows more than the name says

// virtualCard tells whether a card leads only to virtual machines or a tunnel. Hyper-V can put the real
// network of a computer behind a virtual card, and then that card has the way out.
func virtualCard(name, kind string, routed bool) bool {
	if routed && strings.HasPrefix(strings.ToLower(name), "vethernet") {
		return false
	}
	return kind == kindVirtual || isVirtual(name)
}

// realCards lists the cards on which this server announces itself.
func realCards() (out []net.Interface) {
	virtual := map[string]bool{}
	for _, a := range localAddrs() {
		virtual[a.Iface] = a.Virtual
	}
	ifs, _ := net.Interfaces()
	for _, i := range ifs {
		if v, known := virtual[i.Name]; known && !v && i.Flags&net.FlagMulticast != 0 {
			out = append(out, i)
		}
	}
	return
}

// NetCard is a network card of this computer, connected or not.
type NetCard struct {
	Name string   `json:"name"`
	Kind string   `json:"kind"`
	IPs  []string `json:"ips"`
}

// netCards lists the cable and Wi-Fi cards. The server answers on all of them at once.
func netCards() []NetCard {
	out, at := []NetCard{}, localAddrs()
	ifs, _ := net.Interfaces()
	for _, i := range ifs {
		c := NetCard{Name: i.Name, Kind: ifaceKind(i.Name), IPs: []string{}}
		for _, a := range at {
			if a.Iface == i.Name {
				c.IPs = append(c.IPs, a.IP)
				if a.Kind == "hotspot" {
					c.Kind = a.Kind
				}
			}
		}
		if c.Kind == "" || c.Kind == kindVirtual || isVirtual(i.Name) || c.Kind == "hotspot" && len(c.IPs) == 0 {
			continue
		}
		out = append(out, c)
	}
	return out
}

func listen(port int) (net.Listener, int, error) {
	var err error
	for p := port; p < port+10; p++ {
		var l net.Listener
		if l, err = net.Listen("tcp", fmt.Sprintf(":%d", p)); err == nil {
			return l, l.Addr().(*net.TCPAddr).Port, nil
		}
	}
	return nil, 0, err
}

// loadCert returns the server's long-lived self-signed certificate. Apps trust it by the
// fingerprint in the QR code, not by a certificate authority.
func loadCert(st *Store) (tls.Certificate, string, error) {
	var raw []byte
	err := st.db.Update(func(tx *Tx) (err error) {
		meta := tx.Bucket(bMeta)
		if raw = meta.Get([]byte("tls")); raw == nil {
			if raw, err = createCert(); err == nil {
				err = meta.Put([]byte("tls"), raw)
			}
		}
		return err
	})
	if err != nil {
		return tls.Certificate{}, "", err
	}
	c, err := tls.X509KeyPair(raw, raw)
	if err != nil {
		return tls.Certificate{}, "", err
	}
	fp := sha256.Sum256(c.Certificate[0])
	return c, hex.EncodeToString(fp[:]), nil
}

func createCert() ([]byte, error) {
	k, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		return nil, err
	}
	serial, err := rand.Int(rand.Reader, new(big.Int).Lsh(big.NewInt(1), 120))
	if err != nil {
		return nil, err
	}
	// The start date is far back so that a phone with a wrong clock does not refuse it.
	t := &x509.Certificate{SerialNumber: serial, Subject: pkix.Name{CommonName: "Lockdown Chat local server"}, DNSNames: []string{"lockdownchat.local"},
		NotBefore: time.Date(2020, 1, 1, 0, 0, 0, 0, time.UTC), NotAfter: time.Date(2060, 1, 1, 0, 0, 0, 0, time.UTC),
		KeyUsage: x509.KeyUsageDigitalSignature, ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}}
	der, err := x509.CreateCertificate(rand.Reader, t, t, &k.PublicKey, k)
	if err != nil {
		return nil, err
	}
	kb, err := x509.MarshalPKCS8PrivateKey(k)
	if err != nil {
		return nil, err
	}
	out := pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der})
	return append(out, pem.EncodeToMemory(&pem.Block{Type: "PRIVATE KEY", Bytes: kb})...), nil
}
