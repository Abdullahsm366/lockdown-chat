package main

import (
	"context"
	"io"
	"os/exec"
	"strings"
	"sync"
	"time"
)

// macOS hides network names from programs without a location permission, which only a signed app
// can ask for, and has no public way to broadcast a network. Joining by name works.
func wifiCan() wifiAbility { return wifiAbility{Join: true} }

var macPorts = sync.OnceValue(func() map[string]string {
	out, _ := exec.Command("networksetup", "-listallhardwareports").Output()
	return parsePorts(string(out))
})

// parsePorts maps en0 to "wifi" or "wired" from networksetup's list.
func parsePorts(s string) map[string]string {
	kinds, port := map[string]string{}, ""
	for _, l := range strings.Split(s, "\n") {
		if v, ok := strings.CutPrefix(l, "Hardware Port: "); ok {
			port = strings.TrimSpace(v)
		} else if v, ok := strings.CutPrefix(l, "Device: "); ok {
			switch {
			case strings.Contains(port, "Wi-Fi"), strings.Contains(port, "AirPort"):
				kinds[strings.TrimSpace(v)] = "wifi"
			case strings.Contains(port, "Ethernet"), strings.Contains(port, "LAN"):
				kinds[strings.TrimSpace(v)] = "wired"
			}
		}
	}
	return kinds
}

func ifaceKind(name string) string { return macPorts()[name] }

func wifiDevice() string {
	for d, k := range macPorts() {
		if k == "wifi" {
			return d
		}
	}
	return ""
}

func wifiScan(context.Context) (wifiList, error) { return wifiList{}, errUnsupported }

func wifiConnect(ctx context.Context, j wifiJoin) error {
	dev := wifiDevice()
	if dev == "" {
		return errNoWifi
	}
	ctx, cancel := context.WithTimeout(ctx, 45*time.Second)
	defer cancel()
	args := []string{"-setairportnetwork", dev, j.SSID}
	if j.Pass != "" {
		args = append(args, j.Pass)
	}
	out, err := exec.CommandContext(ctx, "networksetup", args...).CombinedOutput()
	if err != nil {
		return err
	}
	if len(strings.TrimSpace(string(out))) > 0 { // it reports a failure in words, with a normal exit
		return errNotJoined
	}
	return nil
}

func hostWifi(context.Context, string, string, func()) error { return errUnsupported }

func isHotspotIP(string) bool { return false }

func openSettings(string) {}

func osHelper(string, io.Reader, io.Writer) error { return errUnsupported }
