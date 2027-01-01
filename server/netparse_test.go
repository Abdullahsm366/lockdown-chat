package main

import "testing"

// Output shape of `networksetup -listallhardwareports`, shortened.
const networksetupPorts = `Hardware Port: Wi-Fi
Device: en0
Ethernet Address: a4:5e:60:00:00:01

Hardware Port: Ethernet
Device: en1
Ethernet Address: a4:5e:60:00:00:02

Hardware Port: USB 10/100/1000 LAN
Device: en5
Ethernet Address: a4:5e:60:00:00:05

Hardware Port: Thunderbolt Bridge
Device: bridge0
Ethernet Address: a4:5e:60:00:00:06
`

func TestParsePorts(t *testing.T) {
	want := map[string]string{"en0": "wifi", "en1": "wired", "en5": "wired"}
	got := parsePorts(networksetupPorts)
	if len(got) != len(want) {
		t.Fatalf("parsePorts found %d ports, want %d: %v", len(got), len(want), got)
	}
	for device, kind := range want {
		if got[device] != kind {
			t.Errorf("parsePorts[%q] = %q, want %q", device, got[device], kind)
		}
	}
	// a port that is neither Wi-Fi nor a cable stays out, so no caller mistakes it for one
	if _, ok := got["bridge0"]; ok {
		t.Errorf("parsePorts classified bridge0: %v", got)
	}
}

func TestParsePortsEmpty(t *testing.T) {
	if got := parsePorts(""); len(got) != 0 {
		t.Fatalf("parsePorts(\"\") = %v, want no port", got)
	}
}

func TestParseARP(t *testing.T) {
	for _, c := range []struct{ name, in, want string }{
		{"leading zeros are missing", "? (192.168.1.5) at a4:5e:60:1:2:3 on en0 ifscope [ethernet]", "a4:5e:60:01:02:03"},
		{"complete address", "? (192.168.1.6) at a4:5e:60:01:02:04 on en0 ifscope [ethernet]", "a4:5e:60:01:02:04"},
		{"entry in progress", "? (192.168.1.9) at (incomplete) on en0 ifscope [ethernet]", ""},
		{"no entry", "arp: 192.168.1.9: not found\n", ""},
		{"empty output", "", ""},
	} {
		if got := parseARP(c.in); got != c.want {
			t.Errorf("%s: parseARP(%q) = %q, want %q", c.name, c.in, got, c.want)
		}
	}
}
