package main

import (
	"unsafe"

	"golang.org/x/sys/windows"
)

// Windows keeps the key for this user account: another account, or the disk in another computer, cannot open it.
const keyGuard = "dpapi"

func blob(b []byte) *windows.DataBlob {
	return &windows.DataBlob{Size: uint32(len(b)), Data: &b[0]}
}

func taken(o *windows.DataBlob) []byte {
	out := append([]byte(nil), unsafe.Slice(o.Data, o.Size)...)
	windows.LocalFree(windows.Handle(unsafe.Pointer(o.Data)))
	return out
}

func guard(key []byte) ([]byte, error) {
	var out windows.DataBlob
	if err := windows.CryptProtectData(blob(key), nil, nil, 0, nil, windows.CRYPTPROTECT_UI_FORBIDDEN, &out); err != nil {
		return nil, err
	}
	return taken(&out), nil
}

func unguard(kept []byte) ([]byte, error) {
	if len(kept) == 0 {
		return nil, errDataKey
	}
	var out windows.DataBlob
	if err := windows.CryptUnprotectData(blob(kept), nil, nil, 0, nil, windows.CRYPTPROTECT_UI_FORBIDDEN, &out); err != nil {
		return nil, err
	}
	return taken(&out), nil
}
