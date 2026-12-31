package main

import (
	"net/netip"
	"os"
	"strings"
)

func systemMAC(ip netip.Addr) string {
	raw, _ := os.ReadFile("/proc/net/arp")
	for _, l := range strings.Split(string(raw), "\n") {
		if f := strings.Fields(l); len(f) >= 6 && f[0] == ip.String() && f[2] != "0x0" {
			return strings.ToLower(f[3])
		}
	}
	return ""
}
