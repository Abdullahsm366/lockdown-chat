package main

import (
	"context"
	"log"
	"net"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/libp2p/zeroconf/v2"
)

const serviceType = "_lockdownchat._tcp"

// Discovery announces this server on the local network, and finds servers of the same neighbourhood.
type Discovery struct {
	app *App
	// again starts a new search at once, after the network key changes
	again chan struct{}
	mu    sync.Mutex
	srv   *zeroconf.Server
}

func (d *Discovery) txt() []string {
	s, b := d.app.st.Settings(), d.app.beacon
	if b == nil {
		b = &Beacon{app: d.app}
	}
	m := b.make("")
	out := []string{"v=1", "id=" + m.ID, "http=" + strconv.Itoa(m.HTTP), "fp=" + m.FP, "net=" + netTag(s.NetKey), "caps=" + caps,
		"ip=" + strings.Join(m.IPs, ","), "join=" + m.Join, "host=" + m.Host, "sig=" + m.Sig}
	if m.Name != "" {
		out = append(out, "name="+m.Name)
	}
	return out
}

func (d *Discovery) Start(ctx context.Context) error {
	d.mu.Lock()
	d.again = make(chan struct{}, 1)
	d.mu.Unlock()
	srv, err := d.register()
	d.mu.Lock()
	d.srv = srv
	d.mu.Unlock()
	go func() {
		for ctx.Err() == nil {
			d.browse(ctx)
			select {
			case <-ctx.Done():
			case <-d.again:
			case <-time.After(20 * time.Second):
			}
		}
	}()
	return err
}

func (d *Discovery) browse(ctx context.Context) {
	ctx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	ch := make(chan *zeroconf.ServiceEntry, 16)
	go func() {
		if err := zeroconf.Browse(ctx, serviceType, "local.", ch, zeroconf.SelectIPTraffic(zeroconf.IPv4)); err != nil && ctx.Err() == nil {
			log.Print("browse: ", err)
			cancel()
		}
	}()
	for {
		select {
		case <-ctx.Done():
			return
		case e, ok := <-ch:
			if !ok {
				return
			}
			f := map[string]string{}
			for _, t := range e.Text {
				k, v, _ := strings.Cut(t, "=")
				f[k] = v
			}
			if f["net"] != netTag(d.app.st.Settings().NetKey) {
				continue
			}
			var addrs []string
			for _, ip := range e.AddrIPv4 {
				addrs = append(addrs, net.JoinHostPort(ip.String(), strconv.Itoa(e.Port)))
			}
			d.app.mesh.Found(f["id"], addrs)
		}
	}
}

// cardIPs gives the addresses to announce. The link-local ones of IPv6 only where there is nothing better.
func cardIPs(cards []net.Interface) (out []string) {
	for _, c := range cards {
		addrs, _ := c.Addrs()
		var v6, local []string
		for _, x := range addrs {
			n, ok := x.(*net.IPNet)
			switch {
			case !ok || n.IP.IsLoopback():
			case n.IP.To4() != nil:
				out = append(out, n.IP.String())
			case n.IP.IsGlobalUnicast():
				v6 = append(v6, n.IP.String())
			case n.IP.IsLinkLocalUnicast():
				local = append(local, n.IP.String())
			}
		}
		if len(v6) == 0 {
			v6 = local
		}
		out = append(out, v6...)
	}
	return out
}

// register announces the server, unless its owner wants it quiet. It still finds others then.
func (d *Discovery) register() (*zeroconf.Server, error) {
	if d.app.st.Settings().Quiet {
		return nil, nil
	}
	// Not Register: it announces the name of the computer, which is often the name of its owner.
	cards := realCards()
	return zeroconf.RegisterProxy("LockdownChat-"+d.app.st.id[:8], serviceType, "local.", d.app.tlsPort, "ldc-"+d.app.st.id[:8], cardIPs(cards), d.txt(), cards)
}

// Again announces the server on the networks this computer has now.
func (d *Discovery) Again() {
	d.mu.Lock()
	defer d.mu.Unlock()
	if d.again == nil {
		return // turned off
	}
	if d.srv != nil {
		d.srv.Shutdown()
		d.srv = nil
	}
	srv, err := d.register()
	if err != nil {
		log.Print("discovery: ", err)
		problem("error", "discovery.answer", err)
		return
	}
	d.srv = srv
	signal1(d.again)
}

// noteAddress remembers the address phones are invited to. A browser keeps a person's keys for one
// address only, so after a change the people who use the page would look new.
func (a *App) noteAddress() {
	list := localAddrs()
	i := slices.IndexFunc(list, func(x Addr) bool { return x.score > 0 && x.Kind != "hotspot" })
	set := a.st.Settings()
	if i < 0 || list[i].IP == set.InviteIP || slices.ContainsFunc(list, func(x Addr) bool { return x.IP == set.InviteIP }) {
		return
	}
	if err := a.st.UpdateSettings(func(s *Settings) { s.OldIP, s.InviteIP = s.InviteIP, list[i].IP }); err != nil {
		log.Print("address: ", err)
	}
}

// watchNetwork notices a cable, a Wi-Fi network or a hotspot that came or went while the server runs.
func (a *App) watchNetwork(ctx context.Context) {
	list := func() string {
		s := ""
		for _, x := range localAddrs() {
			s += x.Iface + "=" + x.IP + " "
		}
		return s
	}
	last, tried := list(), a.mdns.On()
	a.noteAddress()
	t := time.NewTicker(5 * time.Second)
	defer t.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-t.C:
		}
		if cur := list(); cur != last || !tried && cur != "" {
			last, tried = cur, true
			a.noteAddress()
			a.signalChanged(true)
			a.mesh.Redial()
		}
	}
}

// Update publishes changed settings.
func (d *Discovery) Update() {
	d.mu.Lock()
	defer d.mu.Unlock()
	if d.srv != nil {
		d.srv.SetText(d.txt())
		signal1(d.again)
	}
}

func (d *Discovery) On() bool {
	d.mu.Lock()
	defer d.mu.Unlock()
	return d.srv != nil || d.again != nil && d.app.st.Settings().Quiet
}

func (d *Discovery) Stop() {
	d.mu.Lock()
	defer d.mu.Unlock()
	if d.srv != nil {
		d.srv.Shutdown()
	}
}
