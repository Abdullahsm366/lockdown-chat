package main

import (
	"context"
	"errors"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"time"
)

// Linux systems with a desktop, and Raspberry Pi OS, manage networks with NetworkManager.
func wifiCan() wifiAbility {
	_, err := exec.LookPath("nmcli")
	return wifiAbility{Scan: err == nil, Join: err == nil, Host: err == nil}
}

const hotspotProfile = "LockdownChat-hotspot"

func nmcli(ctx context.Context, args ...string) (string, error) {
	ctx, cancel := context.WithTimeout(ctx, 60*time.Second)
	defer cancel()
	cmd := exec.CommandContext(ctx, "nmcli", args...)
	cmd.Env = append(os.Environ(), "LC_ALL=C")
	out, err := cmd.Output()
	if err != nil {
		var x *exec.ExitError
		if errors.As(err, &x) {
			return "", fmt.Errorf("nmcli %d: %s", x.ExitCode(), strings.TrimSpace(string(x.Stderr)))
		}
		return "", err
	}
	return string(out), nil
}

// terse splits a line of nmcli -t output, where ":" and "\" inside a value are escaped.
func terse(line string) []string {
	out, cur, esc := []string{}, strings.Builder{}, false
	for _, r := range line {
		switch {
		case esc:
			cur.WriteRune(r)
			esc = false
		case r == '\\':
			esc = true
		case r == ':':
			out = append(out, cur.String())
			cur.Reset()
		default:
			cur.WriteRune(r)
		}
	}
	return append(out, cur.String())
}

func nmRows(s string, n int) (rows [][]string) {
	for _, l := range strings.Split(s, "\n") {
		if f := terse(l); len(f) == n {
			rows = append(rows, f)
		}
	}
	return
}

func wifiScan(ctx context.Context) (wifiList, error) {
	l := wifiList{Devs: []wifiDev{}}
	s, err := nmcli(ctx, "-t", "-f", "DEVICE,TYPE,STATE", "device")
	if err != nil {
		return l, err
	}
	for _, f := range nmRows(s, 3) {
		if f[1] == "wifi" {
			l.Devs = append(l.Devs, wifiDev{ID: f[0], Name: f[0], On: strings.HasPrefix(f[2], "connected")})
		}
	}
	if len(l.Devs) == 0 {
		return l, errNoWifi
	}
	if nmOff(ctx) {
		return l, errWifiOff
	}
	known := map[string]bool{}
	if s, err = nmcli(ctx, "-t", "-f", "NAME,TYPE", "connection"); err == nil {
		for _, f := range nmRows(s, 2) {
			known[f[0]] = f[1] == "802-11-wireless"
		}
	}
	if s, err = nmcli(ctx, "-t", "-f", "DEVICE,IN-USE,SIGNAL,SECURITY,SSID", "device", "wifi", "list", "--rescan", "yes"); err != nil {
		if s, err = nmcli(ctx, "-t", "-f", "DEVICE,IN-USE,SIGNAL,SECURITY,SSID", "device", "wifi", "list"); err != nil { // a scan ran a moment ago
			return l, err
		}
	}
	for _, f := range nmRows(s, 5) {
		n := wifiNet{Dev: f[0], On: f[1] == "*", SSID: f[4], Known: known[f[4]]}
		n.Signal, _ = strconv.Atoi(f[2])
		switch {
		case f[3] == "" || f[3] == "--":
			n.Sec = "open"
		case strings.Contains(f[3], "802.1X"), strings.Contains(f[3], "WEP"):
			n.Sec = "other"
		case strings.Contains(f[3], "OWE"):
			n.Sec = "owe"
		default:
			n.Sec = "psk"
		}
		l.Nets = append(l.Nets, n)
	}
	l.Nets = tidy(l.Nets)
	return l, nil
}

func nmOff(ctx context.Context) bool {
	s, err := nmcli(ctx, "radio", "wifi")
	return err == nil && strings.TrimSpace(s) == "disabled"
}

func wifiConnect(ctx context.Context, j wifiJoin) error {
	args := []string{"-w", "30", "device", "wifi", "connect", j.SSID}
	if j.Known && j.Pass == "" {
		args = []string{"-w", "30", "connection", "up", "id", j.SSID}
	} else {
		if j.Pass != "" {
			args = append(args, "password", j.Pass)
		}
		if j.Hidden {
			args = append(args, "hidden", "yes")
		}
	}
	if j.Dev != "" {
		args = append(args, "ifname", j.Dev)
	}
	_, err := nmcli(ctx, args...)
	if err == nil {
		return nil
	}
	if nmOff(ctx) {
		return errWifiOff
	}
	m := strings.ToLower(err.Error())
	switch {
	case strings.Contains(m, "secrets were required"), strings.Contains(m, "wireless-security"):
		return errBadPassword
	case strings.Contains(m, "not authorized"), strings.Contains(m, "insufficient privileges"):
		return errDenied
	}
	return fmt.Errorf("%w: %v", errNotJoined, err)
}

func hostWifi(ctx context.Context, ssid, pass string, up func()) error {
	clean := func() { nmcli(context.Background(), "connection", "delete", "id", hotspotProfile) }
	clean() // left by a run that did not end normally
	s, err := nmcli(ctx, "-t", "-f", "DEVICE,TYPE,STATE", "device")
	if err != nil {
		return err
	}
	dev := ""
	for _, f := range nmRows(s, 3) {
		if f[1] == "wifi" && f[2] != "unavailable" && (dev == "" || !strings.HasPrefix(f[2], "connected")) { // prefer a card that is free
			dev = f[0]
		}
	}
	if dev == "" {
		return errUnsupported
	}
	defer clean()
	if _, err := nmcli(ctx, "-w", "30", "device", "wifi", "hotspot", "ifname", dev, "con-name", hotspotProfile, "ssid", ssid, "password", pass); err != nil {
		return err
	}
	up()
	for {
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-time.After(5 * time.Second):
		}
		if s, err := nmcli(ctx, "-t", "-f", "NAME", "connection", "show", "--active"); err == nil && !strings.Contains(s, hotspotProfile) {
			return errors.New("the hotspot was turned off outside this program")
		}
	}
}

func ifaceKind(name string) string {
	dir := filepath.Join("/sys/class/net", name)
	if _, err := os.Stat(filepath.Join(dir, "wireless")); err == nil {
		return "wifi"
	}
	if raw, err := os.ReadFile(filepath.Join(dir, "type")); err != nil || strings.TrimSpace(string(raw)) != "1" {
		return ""
	}
	if strings.HasPrefix(name, "bnep") {
		return ""
	}
	if _, err := os.Stat(filepath.Join(dir, "device")); err == nil { // a real card, not a bridge or a tunnel
		return "wired"
	}
	return ""
}

func isHotspotIP(ip string) bool { return strings.HasPrefix(ip, "10.42.") }

func openSettings(string) {}

func osHelper(string, io.Reader, io.Writer) error { return errUnsupported }
