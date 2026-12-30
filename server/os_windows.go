package main

import (
	"os/exec"
	"syscall"
	"unsafe"
)

// The Windows build has no console window; the control page is the interface.
const hasConsole = false

func openBrowser(url string) {
	exec.Command("rundll32", "url.dll,FileProtocolHandler", url).Start()
}

func showError(msg string) {
	t, _ := syscall.UTF16PtrFromString(msg)
	c, _ := syscall.UTF16PtrFromString("Lockdown Chat")
	const flags = 0x10 | 0x100000 | 0x80000 // error icon, right-to-left
	syscall.NewLazyDLL("user32.dll").NewProc("MessageBoxW").Call(0, uintptr(unsafe.Pointer(t)), uintptr(unsafe.Pointer(c)), flags)
}
