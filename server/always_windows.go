package main

import (
	"context"
	"errors"
	"runtime"
	"strings"
	"syscall"

	"golang.org/x/sys/windows/registry"
)

const (
	runKey  = `Software\Microsoft\Windows\CurrentVersion\Run`
	runName = "LockdownChatServer"
)

// setAutostart uses the current user's own Run list, which needs no administrator. It takes effect at sign-in.
func setAutostart(on bool, exe string, args []string) error {
	k, _, err := registry.CreateKey(registry.CURRENT_USER, runKey, registry.SET_VALUE)
	if err != nil {
		return err
	}
	defer k.Close()
	if !on {
		if err := k.DeleteValue(runName); err != nil && !errors.Is(err, registry.ErrNotExist) {
			return err
		}
		return nil
	}
	line := []string{syscall.EscapeArg(exe)}
	for _, a := range args {
		line = append(line, syscall.EscapeArg(a))
	}
	return k.SetStringValue(runName, strings.Join(line, " "))
}

func holdAwake(ctx context.Context) error {
	// The request belongs to the thread that made it, so the thread is kept until the end.
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	const continuous, systemRequired = 0x80000000, 1
	set := syscall.NewLazyDLL("kernel32.dll").NewProc("SetThreadExecutionState")
	if r, _, err := set.Call(continuous | systemRequired); r == 0 {
		return err
	}
	<-ctx.Done()
	set.Call(continuous)
	return nil
}
