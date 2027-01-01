package main

import (
	"bufio"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"sync"
	"syscall"
	"time"
	"unsafe"

	"github.com/go-ole/go-ole"
	"github.com/saltosystems/winrt-go"
	"github.com/saltosystems/winrt-go/windows/foundation"
)

// The few Windows Runtime classes that no Go package covers. The interface ids and method order
// come from Microsoft's own metadata, as published in the "windows" Rust crate 0.62.2.
const (
	clsPublisher  = "Windows.Devices.WiFiDirect.WiFiDirectAdvertisementPublisher"
	clsListener   = "Windows.Devices.WiFiDirect.WiFiDirectConnectionListener"
	clsRequested  = "Windows.Devices.WiFiDirect.WiFiDirectConnectionRequestedEventArgs"
	clsDevice     = "Windows.Devices.WiFiDirect.WiFiDirectDevice"
	clsCredential = "Windows.Security.Credentials.PasswordCredential"
	clsAdapter    = "Windows.Devices.WiFi.WiFiAdapter"

	iidPublisher     = "{b35a2d1a-9b1f-45d9-925a-694d66df68ef}"
	iidListener      = "{699c1b0d-8d13-4ee9-b9ec-9c72f8251f7d}"
	iidRequested     = "{f99d20be-d38d-484f-8215-e7b65abf244c}"
	iidDeviceStatics = "{e86cb57c-3aac-4851-a792-482aaf931b04}"
	iidCredential    = "{6ab18989-c720-41a7-a6c1-feadb36329a0}"
	iidAdapter       = "{da25fddd-d24c-43e3-aabd-c4659f730f99}"
	iidAsyncInfo     = "{00000036-0000-0000-c000-000000000046}"
)

type comObj unsafe.Pointer

// vcall calls method n of a COM object. The first six belong to IUnknown and IInspectable.
func vcall(o comObj, n int, args ...uintptr) error {
	table := *(*unsafe.Pointer)(o)
	fn := *(*uintptr)(unsafe.Add(table, uintptr(n)*unsafe.Sizeof(uintptr(0))))
	hr, _, _ := syscall.SyscallN(fn, append([]uintptr{uintptr(o)}, args...)...)
	if int32(hr) < 0 {
		return fmt.Errorf("windows error %#x (method %d)", uint32(hr), n)
	}
	return nil
}

func getObj(o comObj, n int) (out comObj, err error) {
	if err = vcall(o, n, uintptr(unsafe.Pointer(&out))); err == nil && out == nil {
		err = errors.New("nothing returned")
	}
	return
}

func query(o comObj, iid string) (out comObj, err error) {
	err = vcall(o, 0, uintptr(unsafe.Pointer(ole.NewGUID(iid))), uintptr(unsafe.Pointer(&out)))
	return
}

func release(o comObj) {
	if o != nil {
		vcall(o, 2)
	}
}

func activate(class, iid string) (comObj, error) {
	i, err := ole.RoActivateInstance(class)
	if err != nil {
		return nil, fmt.Errorf("%s: %w", class, err)
	}
	defer release(comObj(unsafe.Pointer(i)))
	return query(comObj(unsafe.Pointer(i)), iid)
}

func statics(class, iid string) (comObj, error) {
	i, err := ole.RoGetActivationFactory(class, ole.NewGUID(iid))
	if err != nil {
		return nil, fmt.Errorf("%s: %w", class, err)
	}
	return comObj(unsafe.Pointer(i)), nil
}

func setText(o comObj, n int, s string) error {
	h, err := ole.NewHString(s)
	if err != nil {
		return err
	}
	defer ole.DeleteHString(h)
	return vcall(o, n, uintptr(h))
}

// waitAsync waits for a Windows operation to finish.
func waitAsync(op comObj, limit time.Duration) error {
	info, err := query(op, iidAsyncInfo)
	if err != nil {
		return err
	}
	defer release(info)
	for end := time.Now().Add(limit); time.Now().Before(end); time.Sleep(100 * time.Millisecond) {
		var status int32
		if err := vcall(info, 7, uintptr(unsafe.Pointer(&status))); err != nil {
			return err
		}
		switch status {
		case 0:
		case 1:
			return nil
		default:
			var code uint32
			vcall(info, 8, uintptr(unsafe.Pointer(&code)))
			return fmt.Errorf("operation failed %#x", code)
		}
	}
	return errors.New("no answer")
}

func startWinRT() error {
	err := ole.RoInitialize(1)
	var oe *ole.OleError
	if errors.As(err, &oe) && oe.Code() == 1 { // already started
		return nil
	}
	return err
}

// askWifiAccess shows the Windows question about seeing nearby networks, once per program.
func askWifiAccess() error {
	if err := startWinRT(); err != nil {
		return err
	}
	f, err := statics(clsAdapter, iidAdapter)
	if err != nil {
		return err
	}
	defer release(f)
	op, err := getObj(f, 9)
	if err != nil {
		return err
	}
	defer release(op)
	if err := waitAsync(op, time.Minute); err != nil {
		return err
	}
	var answer int32
	if err := vcall(op, 8, uintptr(unsafe.Pointer(&answer))); err != nil {
		return err
	}
	if answer != 1 {
		return fmt.Errorf("answer %d", answer)
	}
	return nil
}

func hostHelper(in io.Reader, out io.Writer) error {
	r := bufio.NewReader(in)
	var j wifiJoin
	line, err := r.ReadBytes('\n')
	if err == nil {
		err = json.Unmarshal(line, &j)
	}
	if err != nil {
		return err
	}
	stop := make(chan struct{})
	go func() { io.Copy(io.Discard, r); close(stop) }()
	if err := hostNetwork(j.SSID, j.Pass, stop, func() { fmt.Fprintln(out, "up") }); err != nil {
		fmt.Fprintln(out, err)
	}
	return nil
}

// hostNetwork broadcasts a normal Wi-Fi network through Wi-Fi Direct's "legacy" mode, which any
// phone can join. The usual mobile hotspot needs an internet connection to share, and this does not.
func hostNetwork(ssid, pass string, stop <-chan struct{}, up func()) error {
	if err := startWinRT(); err != nil {
		return err
	}
	pub, err := activate(clsPublisher, iidPublisher)
	if err != nil {
		return err
	}
	defer release(pub)
	adv, err := getObj(pub, 6)
	if err != nil {
		return err
	}
	defer release(adv)
	if err := vcall(adv, 11, 1); err != nil { // this computer owns the network
		return err
	}
	legacy, err := getObj(adv, 12)
	if err != nil {
		return err
	}
	defer release(legacy)
	cred, err := activate(clsCredential, iidCredential)
	if err != nil {
		return err
	}
	defer release(cred)
	for _, step := range []func() error{
		func() error { return vcall(legacy, 7, 1) },
		func() error { return setText(legacy, 9, ssid) },
		func() error { return setText(cred, 11, pass) },
		func() error { return vcall(legacy, 11, uintptr(cred)) },
	} {
		if err := step(); err != nil {
			return err
		}
	}

	// Windows keeps a phone on the network only while we hold its device object.
	listener, err := activate(clsListener, iidListener)
	if err != nil {
		return err
	}
	defer release(listener)
	devices, err := statics(clsDevice, iidDeviceStatics)
	if err != nil {
		return err
	}
	defer release(devices)
	var mu sync.Mutex
	var held []comObj
	guid := winrt.ParameterizedInstanceGUID(foundation.GUIDTypedEventHandler,
		"rc("+clsListener+";"+iidListener+")", "rc("+clsRequested+";"+iidRequested+")")
	handler := foundation.NewTypedEventHandler(ole.NewGUID(guid), func(_ *foundation.TypedEventHandler, _, args unsafe.Pointer) {
		op, err := acceptPhone(devices, comObj(args))
		if err != nil {
			log.Print("phone: ", err)
			problem("error", "bluetooth.winrt", err)
			return
		}
		go func() {
			defer release(op)
			if err := waitAsync(op, time.Minute); err != nil {
				log.Print("phone: ", err)
				problem("error", "bluetooth.winrt", err)
				return
			}
			if d, err := getObj(op, 8); err == nil {
				mu.Lock()
				held = append(held, d)
				mu.Unlock()
			}
		}()
	})
	defer handler.Release()
	var token int64
	if err := vcall(listener, 6, uintptr(unsafe.Pointer(handler)), uintptr(unsafe.Pointer(&token))); err != nil {
		return err
	}
	if err := vcall(pub, 10); err != nil {
		return err
	}
	defer vcall(pub, 11)
	shown := false
	for start := time.Now(); ; {
		var status int32
		if err := vcall(pub, 7, uintptr(unsafe.Pointer(&status))); err != nil {
			return err
		}
		switch {
		case status == 1 && !shown:
			shown = true
			up()
		case status == 3 && !shown:
			return errUnsupported // the card cannot do it, or Wi-Fi is off
		case status >= 2:
			return errors.New("windows stopped the network")
		case !shown && time.Since(start) > 20*time.Second:
			return errors.New("the network did not start")
		}
		select {
		case <-stop:
			return nil
		case <-time.After(500 * time.Millisecond):
		}
	}
}

func acceptPhone(devices, args comObj) (comObj, error) {
	req, err := getObj(args, 6)
	if err != nil {
		return nil, err
	}
	defer release(req)
	info, err := getObj(req, 6)
	if err != nil {
		return nil, err
	}
	defer release(info)
	var id ole.HString
	if err := vcall(info, 6, uintptr(unsafe.Pointer(&id))); err != nil {
		return nil, err
	}
	defer ole.DeleteHString(id)
	var op comObj
	err = vcall(devices, 7, uintptr(id), uintptr(unsafe.Pointer(&op)))
	return op, err
}
