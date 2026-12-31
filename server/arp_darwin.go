package main

import (
	"context"
	"net"
	"net/netip"
	"os/exec"
	"strings"
	"time"
)

func systemMAC(ip netip.Addr) string {
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	out, _ := exec.CommandContext(ctx, "/usr/sbin/arp", "-n", ip.String()).Output()
	return parseARP(string(out))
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
