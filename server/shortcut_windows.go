package main

import (
	"errors"
	"log"
	"os"
	"path/filepath"
	"runtime"
	"syscall"
	"unsafe"

	"github.com/go-ole/go-ole"
	"golang.org/x/sys/windows"
)

// Each program puts one shortcut in the Start menu and one on the desktop, the first time that it runs. A shortcut that
// the person deleted does not come back. When the program was moved, the shortcuts that are left follow it.
func shortcut(dir, name string) {
	exe, err := os.Executable()
	if err != nil {
		return
	}
	mark := filepath.Join(dir, "shortcut")
	was, err := os.ReadFile(mark)
	if err == nil && string(was) == exe {
		return
	}
	first := errors.Is(err, os.ErrNotExist)
	for _, id := range []*windows.KNOWNFOLDERID{windows.FOLDERID_Programs, windows.FOLDERID_Desktop} {
		folder, err := windows.KnownFolderPath(id, 0)
		if err != nil {
			log.Print("shortcut: ", err)
			problem("error", "system.shortcut", err)
			continue
		}
		file := filepath.Join(folder, name+".lnk")
		if !first && !isFile(file) {
			continue
		}
		if err := writeLink(file, exe); err != nil {
			log.Print("shortcut: ", err)
			problem("error", "system.shortcut", err)
		}
	}
	if err := os.MkdirAll(dir, 0o700); err == nil {
		os.WriteFile(mark, []byte(exe), 0o600)
	}
}

var (
	clsShellLink   = ole.NewGUID("{00021401-0000-0000-C000-000000000046}")
	iidShellLink   = ole.NewGUID("{000214F9-0000-0000-C000-000000000046}")
	iidPersistFile = ole.NewGUID("{0000010B-0000-0000-C000-000000000046}")
)

// The places of the methods in the tables of IShellLinkW and IPersistFile.
const (
	linkSetWorkingDirectory = 9
	linkSetPath             = 20
	fileSave                = 6
)

func writeLink(file, exe string) error {
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	if err := ole.CoInitializeEx(0, ole.COINIT_APARTMENTTHREADED); err == nil || err.(*ole.OleError).Code() == 1 {
		defer ole.CoUninitialize()
	}
	link, err := ole.CreateInstance(clsShellLink, iidShellLink)
	if err != nil {
		return err
	}
	defer link.Release()
	call := func(o *ole.IUnknown, method int, args ...uintptr) error {
		table := (*[32]uintptr)(unsafe.Pointer(o.RawVTable))
		if r, _, _ := syscall.SyscallN(table[method], append([]uintptr{uintptr(unsafe.Pointer(o))}, args...)...); int32(r) < 0 {
			return ole.NewError(r)
		}
		return nil
	}
	text := func(s string) *uint16 { p, _ := windows.UTF16PtrFromString(s); return p }
	path, folder, to := text(exe), text(filepath.Dir(exe)), text(file)
	if err := errors.Join(call(link, linkSetPath, uintptr(unsafe.Pointer(path))), call(link, linkSetWorkingDirectory, uintptr(unsafe.Pointer(folder)))); err != nil {
		return err
	}
	d, err := link.QueryInterface(iidPersistFile)
	if err != nil {
		return err
	}
	defer d.Release()
	err = call(&d.IUnknown, fileSave, uintptr(unsafe.Pointer(to)), 1)
	runtime.KeepAlive(path)
	runtime.KeepAlive(folder)
	runtime.KeepAlive(to)
	return err
}
