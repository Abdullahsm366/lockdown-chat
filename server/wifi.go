package main

import (
	"context"
	"errors"
	"log"
	"slices"
	"strings"
	"sync"
	"time"
	"unicode/utf8"
)

// Wi-Fi control is for the owner at this computer only: every action comes from the control page.

type wifiDev struct {
	ID   string `json:"id"`
	Name string `json:"name"`
	On   bool   `json:"on"` // connected
}

type wifiNet struct {
	Dev    string `json:"dev"`
	SSID   string `json:"ssid"`
	Signal int    `json:"signal"` // percent, as the system reports it
	Sec    string `json:"sec"`    // open | psk | sae | owe | other
	Known  bool   `json:"known"`  // the system has its password
	On     bool   `json:"on"`
}

type wifiList struct {
	Devs []wifiDev `json:"devs"`
	Nets []wifiNet `json:"nets"`
}

type wifiJoin struct {
	Dev    string `json:"dev"`
	SSID   string `json:"ssid"`
	Pass   string `json:"pass"`
	Sec    string `json:"sec"`
	Known  bool   `json:"known"`
	Hidden bool   `json:"hidden"` // typed by hand, not found in a scan
}

// What each system allows: "scan" lists networks, "join" connects, "host" broadcasts one.
type wifiAbility struct {
	Scan bool `json:"scan"`
	Join bool `json:"join"`
	Host bool `json:"host"`
}

var (
	errLocation    = errors.New("location")
	errNoWifi      = errors.New("no_wifi")
	errWifiOff     = errors.New("wifi_off")
	errBadPassword = errors.New("bad_password")
	errNotJoined   = errors.New("not_connected")
	errUnsupported = errors.New("unsupported")
	errDenied      = errors.New("denied")
)

// tidy keeps the strongest entry of each network, and puts the connected one first.
func tidy(nets []wifiNet) []wifiNet {
	out := []wifiNet{}
	at := map[string]int{}
	for _, n := range nets {
		if n.SSID == "" {
			continue
		}
		k := n.Dev + "\x00" + n.SSID
		i, ok := at[k]
		if !ok {
			at[k] = len(out)
			out = append(out, n)
			continue
		}
		o := &out[i]
		if n.Signal > o.Signal {
			o.Signal = n.Signal
		}
		if o.Sec == "" {
			o.Sec = n.Sec
		}
		o.On, o.Known = o.On || n.On, o.Known || n.Known
	}
	for i := 1; i < len(out); i++ {
		for j := i; j > 0 && (out[j].On && !out[j-1].On || out[j].On == out[j-1].On && out[j].Signal > out[j-1].Signal); j-- {
			out[j], out[j-1] = out[j-1], out[j]
		}
	}
	return out
}

func (j wifiJoin) check() string {
	if j.SSID == "" || len(j.SSID) > 32 || !utf8.ValidString(j.SSID) || strings.ContainsAny(j.SSID, "\x00\r\n") || strings.HasPrefix(j.SSID, "-") {
		return "bad_ssid"
	}
	if j.Sec == "other" && !j.Known {
		return "enterprise"
	}
	if j.Pass != "" && !goodPass(j.Pass) || j.Pass == "" && !j.Known && (j.Sec == "psk" || j.Sec == "sae") {
		return "bad_password"
	}
	return ""
}

func goodPass(p string) bool {
	for _, r := range p {
		if r < 32 || r > 126 {
			return false
		}
	}
	return len(p) >= 8 && len(p) <= 63
}

// Hotspot is a Wi-Fi network that this computer broadcasts. It works without internet.
type Hotspot struct {
	mu    sync.Mutex
	state string // off | starting | on | failed
	ssid  string
	pass  string
	err   string
	stop  func()
}

func (h *Hotspot) View() obj {
	h.mu.Lock()
	defer h.mu.Unlock()
	s := h.state
	if s == "" {
		s = "off"
	}
	return obj{"state": s, "ssid": h.ssid, "pass": h.pass, "err": h.err}
}

func (h *Hotspot) Creds() (ssid, pass string, on bool) {
	h.mu.Lock()
	defer h.mu.Unlock()
	return h.ssid, h.pass, h.state == "on"
}

func (h *Hotspot) Start(ssid, pass string) {
	h.Stop()
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan struct{})
	h.mu.Lock()
	h.state, h.ssid, h.pass, h.err = "starting", ssid, pass, ""
	h.stop = func() { cancel(); <-done }
	h.mu.Unlock()
	go func() {
		defer close(done)
		defer cancel()
		err := hostWifi(ctx, ssid, pass, func() { h.mu.Lock(); h.state = "on"; h.mu.Unlock() })
		h.mu.Lock()
		defer h.mu.Unlock()
		h.state = "off"
		if ctx.Err() == nil {
			log.Print("hotspot: ", err)
			problem("error", "wifi.hotspot", err)
			h.state, h.err = "failed", "failed"
			if err != nil && (errors.Is(err, errUnsupported) || err.Error() == "unsupported") {
				h.err = "unsupported"
			}
		}
	}()
}

func (h *Hotspot) Stop() {
	h.mu.Lock()
	stop := h.stop
	h.stop = nil
	h.mu.Unlock()
	if stop != nil {
		stop()
	}
	h.mu.Lock()
	h.state, h.err = "off", ""
	h.mu.Unlock()
}

// waitFor polls until ok returns true or the time is over.
func waitFor(ctx context.Context, limit time.Duration, ok func() bool) bool {
	end := time.Now().Add(limit)
	for time.Now().Before(end) && ctx.Err() == nil {
		if ok() {
			return true
		}
		time.Sleep(300 * time.Millisecond)
	}
	return false
}

// wifiErrs are the reasons that the control page has words for. The helper program sends them as text.
var wifiErrs = []error{errLocation, errNoWifi, errWifiOff, errBadPassword, errNotJoined, errUnsupported, errDenied}

func knownErr(err error) error {
	if err != nil {
		for _, k := range wifiErrs {
			if errors.Is(err, k) || err.Error() == k.Error() {
				return k
			}
		}
	}
	return err
}

func wifiErr(err error) string {
	if k := knownErr(err); slices.Contains(wifiErrs, k) {
		return k.Error()
	}
	return "wifi_failed"
}
