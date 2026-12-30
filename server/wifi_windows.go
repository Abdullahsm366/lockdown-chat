package main

import (
	"bufio"
	"context"
	"encoding/json"
	"encoding/xml"
	"errors"
	"fmt"
	"io"
	"log"
	"os"
	"os/exec"
	"slices"
	"strings"
	"sync"
	"syscall"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
)

func wifiCan() wifiAbility { return wifiAbility{Scan: true, Join: true, Host: true} }

// ---- the server's side ----

func wifiScan(ctx context.Context) (l wifiList, err error) {
	err = callHelper(ctx, "wifi.scan", nil, &l)
	return l, knownErr(err)
}

func wifiConnect(ctx context.Context, j wifiJoin) error {
	return knownErr(callHelper(ctx, "wifi.join", j, nil))
}

func knownErr(err error) error {
	if err != nil {
		for _, k := range []error{errLocation, errNoWifi, errBadPassword, errNotJoined, errUnsupported, errDenied} {
			if err.Error() == k.Error() {
				return k
			}
		}
	}
	return err
}

func hostWifi(ctx context.Context, ssid, pass string, up func()) error {
	exe, err := os.Executable()
	if err != nil {
		return err
	}
	cmd := exec.Command(exe, "-helper", "wifi.host")
	cmd.Stderr = log.Writer()
	in, err := cmd.StdinPipe()
	if err != nil {
		return err
	}
	out, err := cmd.StdoutPipe()
	if err != nil {
		return err
	}
	if err := cmd.Start(); err != nil {
		return err
	}
	// Closing its input asks the helper to stop the network; the kill is for a helper that hangs.
	stop := context.AfterFunc(ctx, func() { in.Close(); time.AfterFunc(5*time.Second, func() { cmd.Process.Kill() }) })
	defer stop()
	json.NewEncoder(in).Encode(wifiJoin{SSID: ssid, Pass: pass})
	last := errors.New("the helper ended")
	sc := bufio.NewScanner(out)
	for sc.Scan() {
		if l := sc.Text(); l == "up" {
			up()
		} else {
			last = errors.New(l)
		}
	}
	in.Close()
	cmd.Wait()
	return knownErr(last)
}

func isHotspotIP(ip string) bool { return strings.HasPrefix(ip, "192.168.137.") }

// openSettings opens a page of Windows Settings. The names are fixed here, never taken from a request.
func openSettings(page string) {
	switch page {
	case "location":
		openBrowser("ms-settings:privacy-location")
	case "hotspot":
		openBrowser("ms-settings:network-mobilehotspot")
	case "bluetooth":
		openBrowser("ms-settings:bluetooth")
	}
}

var (
	kindMu sync.Mutex
	kindAt time.Time
	kinds  map[string]string
)

// ifaceKind tells cable from Wi-Fi. The names of cards depend on the language of Windows, so the type decides.
func ifaceKind(name string) string {
	kindMu.Lock()
	defer kindMu.Unlock()
	if time.Since(kindAt) > 3*time.Second {
		kinds, kindAt = readKinds(), time.Now()
	}
	return kinds[name]
}

func readKinds() map[string]string {
	out := map[string]string{}
	size := uint32(32 << 10)
	for range 4 {
		buf := make([]byte, size)
		a := (*windows.IpAdapterAddresses)(unsafe.Pointer(&buf[0]))
		err := windows.GetAdaptersAddresses(windows.AF_UNSPEC, windows.GAA_FLAG_SKIP_ANYCAST|windows.GAA_FLAG_SKIP_MULTICAST, 0, a, &size)
		if err == windows.ERROR_BUFFER_OVERFLOW {
			continue
		}
		if err != nil {
			return out
		}
		for ; a != nil; a = a.Next {
			desc := windows.UTF16PtrToString(a.Description)
			switch {
			case strings.Contains(desc, "Wi-Fi Direct"):
				out[windows.UTF16PtrToString(a.FriendlyName)] = "hotspot"
			case a.IfType == windows.IF_TYPE_IEEE80211:
				out[windows.UTF16PtrToString(a.FriendlyName)] = "wifi"
			case a.IfType == windows.IF_TYPE_ETHERNET_CSMACD && !strings.Contains(desc, "Bluetooth") && !isVirtual(desc):
				out[windows.UTF16PtrToString(a.FriendlyName)] = "wired"
			}
		}
		return out
	}
	return out
}

// ---- the helper's side ----

func osHelper(name string, in io.Reader, out io.Writer) error {
	switch name {
	case "wifi.scan":
		l, err := wlanScan()
		return helperReply(out, l, err)
	case "wifi.join":
		var j wifiJoin
		if err := json.NewDecoder(in).Decode(&j); err != nil {
			return err
		}
		return helperReply(out, nil, wlanJoin(j))
	case "wifi.host":
		return hostHelper(in, out)
	}
	return errUnsupported
}

var (
	wlanapi            = windows.NewLazySystemDLL("wlanapi.dll")
	procWlanOpen       = wlanapi.NewProc("WlanOpenHandle")
	procWlanClose      = wlanapi.NewProc("WlanCloseHandle")
	procWlanFree       = wlanapi.NewProc("WlanFreeMemory")
	procWlanInterfaces = wlanapi.NewProc("WlanEnumInterfaces")
	procWlanScan       = wlanapi.NewProc("WlanScan")
	procWlanNetworks   = wlanapi.NewProc("WlanGetAvailableNetworkList")
	procWlanSetProfile = wlanapi.NewProc("WlanSetProfile")
	procWlanDelProfile = wlanapi.NewProc("WlanDeleteProfile")
	procWlanConnect    = wlanapi.NewProc("WlanConnect")
	procWlanQuery      = wlanapi.NewProc("WlanQueryInterface")
)

// These follow the structures in wlanapi.h.
type wlanInterface struct {
	GUID  windows.GUID
	Desc  [256]uint16
	State uint32
}

type wlanNetwork struct {
	Profile     [256]uint16
	SSIDLen     uint32
	SSID        [32]byte
	BssType     uint32
	Bssids      uint32
	Connectable uint32
	WhyNot      uint32
	PhyCount    uint32
	Phys        [8]uint32
	MorePhys    uint32
	Signal      uint32
	Secured     uint32
	Auth        uint32
	Cipher      uint32
	Flags       uint32
	Reserved    uint32
}

type wlanConnectParams struct {
	Mode    uint32
	Profile *uint16
	SSID    unsafe.Pointer
	Bssids  unsafe.Pointer
	BssType uint32
	Flags   uint32
}

const (
	_ = -uint(unsafe.Sizeof(wlanInterface{}) ^ 532) // a wrong layout does not compile
	_ = -uint(unsafe.Sizeof(wlanNetwork{}) ^ 628)
)

func wlanCall(p *windows.LazyProc, args ...uintptr) error {
	if err := p.Find(); err != nil {
		return errNoWifi // Windows Server without the wireless feature
	}
	r, _, _ := p.Call(args...)
	switch r {
	case 0:
		return nil
	case uintptr(windows.ERROR_SERVICE_NOT_ACTIVE):
		return errNoWifi
	}
	return syscall.Errno(r)
}

func wlanOpen() (h uintptr, err error) {
	var version uint32
	err = wlanCall(procWlanOpen, 2, 0, uintptr(unsafe.Pointer(&version)), uintptr(unsafe.Pointer(&h)))
	return
}

// wlanItems copies a list that starts with a count and an index, and frees the original.
func wlanItems[T any](list unsafe.Pointer) []T {
	if list == nil {
		return nil
	}
	n := *(*uint32)(list)
	out := append([]T(nil), unsafe.Slice((*T)(unsafe.Add(list, 8)), n)...)
	procWlanFree.Call(uintptr(list))
	return out
}

func wlanInterfaces(h uintptr) ([]wlanInterface, error) {
	var list unsafe.Pointer
	if err := wlanCall(procWlanInterfaces, h, 0, uintptr(unsafe.Pointer(&list))); err != nil {
		return nil, err
	}
	out := wlanItems[wlanInterface](list)
	if len(out) == 0 {
		return nil, errNoWifi
	}
	return out, nil
}

func wlanNetworks(h uintptr, g *windows.GUID) ([]wlanNetwork, error) {
	var list unsafe.Pointer
	err := wlanCall(procWlanNetworks, h, uintptr(unsafe.Pointer(g)), 0, 0, uintptr(unsafe.Pointer(&list)))
	if err != nil {
		return nil, err
	}
	return wlanItems[wlanNetwork](list), nil
}

// wlanOff tells whether the owner turned this card's Wi-Fi off, in Windows or by a switch on the computer.
// When Windows does not say, it counts as on.
func wlanOff(h uintptr, g *windows.GUID) bool {
	const radioState, off = 4, 2 // wlan_intf_opcode_radio_state, dot11_radio_state_off
	type phy struct{ Index, Software, Hardware uint32 }
	var size uint32
	var data unsafe.Pointer
	if wlanCall(procWlanQuery, h, uintptr(unsafe.Pointer(g)), radioState, 0, uintptr(unsafe.Pointer(&size)), uintptr(unsafe.Pointer(&data)), 0) != nil || data == nil {
		return false
	}
	defer procWlanFree.Call(uintptr(data))
	if size < 4 {
		return false
	}
	n := min(*(*uint32)(data), (size-4)/uint32(unsafe.Sizeof(phy{})), 64)
	list := unsafe.Slice((*phy)(unsafe.Add(data, 4)), n)
	return n > 0 && !slices.ContainsFunc(list, func(p phy) bool { return p.Software != off && p.Hardware != off })
}

func wlanScan() (wifiList, error) {
	l := wifiList{Devs: []wifiDev{}, Nets: []wifiNet{}}
	h, err := wlanOpen()
	if err != nil {
		return l, err
	}
	defer procWlanClose.Call(h, 0)
	ifs, err := wlanInterfaces(h)
	if err != nil {
		return l, err
	}
	if !slices.ContainsFunc(ifs, func(i wlanInterface) bool { return !wlanOff(h, &i.GUID) }) {
		return l, errWifiOff
	}
	denied := func(err error) bool { return errors.Is(err, windows.ERROR_ACCESS_DENIED) }
	scan := func(g *windows.GUID) error { return wlanCall(procWlanScan, h, uintptr(unsafe.Pointer(g)), 0, 0, 0) }
	if denied(scan(&ifs[0].GUID)) {
		// Newer Windows treats nearby networks as a location, and asks the owner once.
		if err := askWifiAccess(); err != nil {
			log.Print("wifi access: ", err)
		}
	}
	// Windows asks drivers to finish a scan within 4 seconds, but the first one after a quiet time
	// can come back empty or with the connected network alone. Then look again.
	for round := 0; round < 3; round++ {
		for i := range ifs {
			scan(&ifs[i].GUID)
		}
		time.Sleep(4 * time.Second)
		others := false
		for i := range ifs {
			nets, _ := wlanNetworks(h, &ifs[i].GUID)
			others = others || slices.ContainsFunc(nets, func(n wlanNetwork) bool { return n.SSIDLen > 0 && n.Flags&1 == 0 })
		}
		if others {
			break
		}
	}
	for i := range ifs {
		id := ifs[i].GUID.String()
		l.Devs = append(l.Devs, wifiDev{ID: id, Name: windows.UTF16ToString(ifs[i].Desc[:]), On: ifs[i].State == 1})
		nets, err := wlanNetworks(h, &ifs[i].GUID)
		if denied(err) {
			return l, errLocation
		}
		if err != nil {
			continue // this card is off
		}
		for _, n := range nets {
			w := wifiNet{Dev: id, SSID: string(n.SSID[:min(n.SSIDLen, 32)]), Signal: int(n.Signal), On: n.Flags&1 != 0, Known: n.Flags&2 != 0}
			switch {
			case n.Secured == 0 || n.Auth == 1:
				w.Sec = "open"
			case n.Auth == 7:
				w.Sec = "psk"
			case n.Auth == 9:
				w.Sec = "sae"
			case n.Auth == 10:
				w.Sec = "owe"
			default:
				w.Sec = "other"
			}
			l.Nets = append(l.Nets, w)
		}
	}
	l.Nets = tidy(l.Nets)
	return l, nil
}

func wlanProfile(j wifiJoin) string {
	esc := func(s string) string {
		var b strings.Builder
		xml.EscapeText(&b, []byte(s))
		return b.String()
	}
	auth, cipher, key := "open", "none", ""
	switch {
	case j.Sec == "owe":
		auth, cipher = "OWE", "AES"
	case j.Sec == "sae":
		auth, cipher = "WPA3SAE", "AES"
	case j.Pass != "":
		auth, cipher = "WPA2PSK", "AES"
	}
	if j.Pass != "" {
		key = "<sharedKey><keyType>passPhrase</keyType><protected>false</protected><keyMaterial>" + esc(j.Pass) + "</keyMaterial></sharedKey>"
	}
	return `<?xml version="1.0"?><WLANProfile xmlns="http://www.microsoft.com/networking/WLAN/profile/v1"><name>` + esc(j.SSID) +
		`</name><SSIDConfig><SSID><hex>` + fmt.Sprintf("%X", j.SSID) + `</hex><name>` + esc(j.SSID) + `</name></SSID><nonBroadcast>` + fmt.Sprint(j.Hidden) +
		`</nonBroadcast></SSIDConfig><connectionType>ESS</connectionType><connectionMode>auto</connectionMode><MSM><security><authEncryption><authentication>` + auth +
		`</authentication><encryption>` + cipher + `</encryption><useOneX>false</useOneX></authEncryption>` + key + `</security></MSM></WLANProfile>`
}

func wlanJoin(j wifiJoin) error {
	h, err := wlanOpen()
	if err != nil {
		return err
	}
	defer procWlanClose.Call(h, 0)
	ifs, err := wlanInterfaces(h)
	if err != nil {
		return err
	}
	at := 0
	for i := range ifs {
		if ifs[i].GUID.String() == j.Dev {
			at = i
		}
	}
	if wlanOff(h, &ifs[at].GUID) {
		return errWifiOff
	}
	g := uintptr(unsafe.Pointer(&ifs[at].GUID))
	name, err := windows.UTF16PtrFromString(j.SSID)
	if err != nil {
		return err
	}
	saved := false
	if !j.Known || j.Pass != "" {
		x, err := windows.UTF16PtrFromString(wlanProfile(j))
		if err != nil {
			return err
		}
		var reason uint32
		set := func(flags uintptr) error {
			return wlanCall(procWlanSetProfile, h, g, flags, uintptr(unsafe.Pointer(x)), 0, 1, 0, uintptr(unsafe.Pointer(&reason)))
		}
		if err = set(0); errors.Is(err, windows.ERROR_ACCESS_DENIED) {
			err = set(2) // for this Windows user only
		}
		if errors.Is(err, windows.ERROR_ACCESS_DENIED) {
			return errDenied
		}
		if err != nil {
			log.Printf("profile: %v, reason %#x", err, reason)
			return errBadPassword
		}
		saved = !j.Known
	}
	p := wlanConnectParams{Profile: name, BssType: 1}
	if err := wlanCall(procWlanConnect, h, g, uintptr(unsafe.Pointer(&p)), 0); err != nil {
		return err
	}
	// The card stays "connected" to the old network for a moment, so wait for a change first.
	left, tried, failed, start := false, false, 0, time.Now()
	ok := waitFor(context.Background(), 25*time.Second, func() bool {
		now, err := wlanInterfaces(h)
		if err != nil || at >= len(now) {
			return false
		}
		switch now[at].State {
		case 1:
			failed = 0
			return left || time.Since(start) > 4*time.Second
		case 5, 6, 7:
			left, tried = true, true
		case 4:
			left = true
			if tried {
				failed++
			}
		}
		return failed > 10 // it tried, and has been idle for 3 seconds since
	})
	if ok && failed <= 10 {
		return nil
	}
	if saved { // do not leave a wrong password behind
		wlanCall(procWlanDelProfile, h, g, uintptr(unsafe.Pointer(name)), 0)
	}
	return errNotJoined
}
