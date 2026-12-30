package main

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

// TestLinuxWifi runs the Wi-Fi code against a stand-in for nmcli that records its calls.
func TestLinuxWifi(t *testing.T) {
	dir := t.TempDir()
	script := `#!/bin/sh
echo "$*" >> "` + dir + `/calls"
case "$*" in
"radio wifi") if [ -f "` + dir + `/radio-off" ]; then echo disabled; else echo enabled; fi;;
*"DEVICE,TYPE,STATE device") printf 'wlan0:wifi:connected\neth0:ethernet:connected\nwlan1:wifi:disconnected\n';;
*"NAME,TYPE connection") printf 'Home\\:1:802-11-wireless\neth:802-3-ethernet\n';;
*"wifi list"*) printf 'wlan0:*:70:WPA2:Home\\:1\nwlan0: :40:WPA2:Home\\:1\nwlan0: :90::Open net\nwlan0: :50:WPA2 802.1X:Office\nwlan0: :20:WPA2:\n';;
*"connect Bad"*) echo "Error: Connection activation failed: (7) Secrets were required, but not provided." >&2; exit 4;;
*"--active"*) if [ -f "` + dir + `/off" ]; then echo eth; else echo LockdownChat-hotspot; fi;;
esac
`
	if err := os.WriteFile(filepath.Join(dir, "nmcli"), []byte(script), 0o755); err != nil {
		t.Fatal(err)
	}
	t.Setenv("PATH", dir+":"+os.Getenv("PATH"))
	ctx := context.Background()
	l, err := wifiScan(ctx)
	if err != nil || len(l.Devs) != 2 || len(l.Nets) != 3 {
		t.Fatal(l, err)
	}
	if n := l.Nets[0]; n.SSID != "Home:1" || !n.On || !n.Known || n.Signal != 70 || n.Sec != "psk" {
		t.Fatal("connected network: ", n)
	}
	if l.Nets[1].Sec != "open" || l.Nets[2].Sec != "other" {
		t.Fatal(l.Nets)
	}
	off := filepath.Join(dir, "radio-off")
	os.WriteFile(off, nil, 0o600)
	if _, err := wifiScan(ctx); !errors.Is(err, errWifiOff) {
		t.Fatal("Wi-Fi off: ", err)
	}
	os.Remove(off)
	if err := wifiConnect(ctx, wifiJoin{Dev: "wlan0", SSID: "Bad", Pass: "12345678", Sec: "psk"}); !errors.Is(err, errBadPassword) {
		t.Fatal(err)
	}
	if err := wifiConnect(ctx, wifiJoin{Dev: "wlan0", SSID: "New $(id)", Pass: "a b;c`d`12", Sec: "psk"}); err != nil {
		t.Fatal(err)
	}
	h := &Hotspot{}
	h.Start("Area", "12345678")
	if !waitFor(ctx, 5*time.Second, func() bool { _, _, on := h.Creds(); return on }) {
		t.Fatal("hotspot did not start", h.View())
	}
	h.Stop()
	if s := h.View()["state"]; s != "off" {
		t.Fatal(s)
	}
	raw, _ := os.ReadFile(filepath.Join(dir, "calls"))
	for _, want := range []string{"connect New $(id) password a b;c`d`12 ifname wlan0", "hotspot ifname wlan1 con-name LockdownChat-hotspot ssid Area password 12345678"} {
		if !strings.Contains(string(raw), want) {
			t.Errorf("missing call %q in\n%s", want, raw)
		}
	}
	if !strings.HasSuffix(strings.TrimSpace(string(raw)), "connection delete id LockdownChat-hotspot") {
		t.Error("the hotspot profile stayed behind")
	}
	for _, j := range []wifiJoin{{}, {SSID: "-x"}, {SSID: "a", Pass: "short"}, {SSID: "a", Sec: "psk"}, {SSID: "a", Sec: "other"}, {SSID: strings.Repeat("a", 33)}} {
		if j.check() == "" {
			t.Error("accepted ", j)
		}
	}
}
