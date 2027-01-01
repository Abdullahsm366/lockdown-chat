package main

import (
	"context"
	"net/netip"
	"os/exec"
	"time"
)

func systemMAC(ip netip.Addr) string {
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	out, _ := exec.CommandContext(ctx, "/usr/sbin/arp", "-n", ip.String()).Output()
	return parseARP(string(out))
}
