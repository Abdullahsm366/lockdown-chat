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

func systemLang() string {
	id, _, _ := syscall.NewLazyDLL("kernel32.dll").NewProc("GetUserDefaultUILanguage").Call()
	name := make([]uint16, 85) // LOCALE_NAME_MAX_LENGTH
	syscall.NewLazyDLL("kernel32.dll").NewProc("LCIDToLocaleName").Call(id, uintptr(unsafe.Pointer(&name[0])), uintptr(len(name)), 0)
	return syscall.UTF16ToString(name)
}

func showError(msg string) {
	t, _ := syscall.UTF16PtrFromString(msg)
	c, _ := syscall.UTF16PtrFromString("Lockdown Chat")
	const flags = 0x10 // error icon
	syscall.NewLazyDLL("user32.dll").NewProc("MessageBoxW").Call(0, uintptr(unsafe.Pointer(t)), uintptr(unsafe.Pointer(c)), flags)
}
