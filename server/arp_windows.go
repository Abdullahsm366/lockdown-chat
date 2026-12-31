package main

import (
	"net"
	"net/netip"
	"syscall"
	"unsafe"
)

var sendARP = syscall.NewLazyDLL("iphlpapi.dll").NewProc("SendARP")

func systemMAC(ip netip.Addr) string {
	buf, n := make([]byte, 8), uint32(8)
	if sendARP.Find() != nil {
		return ""
	}
	if r, _, _ := sendARP.Call(uintptr(num32(ip)), 0, uintptr(unsafe.Pointer(&buf[0])), uintptr(unsafe.Pointer(&n))); r != 0 || n != 6 {
		return ""
	}
	return net.HardwareAddr(buf[:6]).String()
}
