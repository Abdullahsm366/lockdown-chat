package main

import (
	"net"
	"strings"
)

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

// parseARP reads "? (192.168.1.5) at a4:5e:60:1:2:3 on en0 ifscope [ethernet]", where leading zeros are missing.
func parseARP(s string) string {
	_, rest, ok := strings.Cut(s, " at ")
	if !ok {
		return ""
	}
	parts := strings.Split(strings.Fields(rest + " x")[0], ":")
	for i, p := range parts {
		if len(p) == 1 {
			parts[i] = "0" + p
		}
	}
	m, err := net.ParseMAC(strings.Join(parts, ":"))
	if err != nil || len(m) != 6 {
		return ""
	}
	return m.String()
}
