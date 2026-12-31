package main

import (
	"context"
	"errors"
	"net"
	"os/exec"
	"strings"
	"syscall"

	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/registry"
)

const userRunName = "LockdownChat"

func detached(exe string, args ...string) *exec.Cmd {
	cmd := exec.Command(exe, args...)
	cmd.SysProcAttr = &syscall.SysProcAttr{CreationFlags: windows.CREATE_NEW_PROCESS_GROUP | windows.DETACHED_PROCESS}
	return cmd
}

// setUserStart is a line of its own in the same list that the server uses.
func setUserStart(on bool, exe string) error {
	k, _, err := registry.CreateKey(registry.CURRENT_USER, runKey, registry.SET_VALUE)
	if err != nil {
		return err
	}
	defer k.Close()
	if on {
		return k.SetStringValue(userRunName, strings.Join(append([]string{syscall.EscapeArg(exe)}, userArgs("-no-browser")...), " "))
	}
	if err := k.DeleteValue(userRunName); err != nil && !errors.Is(err, registry.ErrNotExist) {
		return err
	}
	return nil
}

func userStarts() bool {
	k, err := registry.OpenKey(registry.CURRENT_USER, runKey, registry.QUERY_VALUE)
	if err != nil {
		return false
	}
	defer k.Close()
	_, _, err = k.GetStringValue(userRunName)
	return err == nil
}

// listenLocal takes a port on both addresses of this computer, and only for this program.
func listenLocal(port int) ([]net.Listener, int, error) {
	alone := net.ListenConfig{Control: func(_, _ string, c syscall.RawConn) error {
		var err error
		if cerr := c.Control(func(fd uintptr) {
			err = windows.SetsockoptInt(windows.Handle(fd), windows.SOL_SOCKET, exclusiveAddr, 1)
		}); cerr != nil {
			return cerr
		}
		return err
	}}
	return bothLocal(port, func(addr string) (net.Listener, error) {
		return alone.Listen(context.Background(), "tcp", addr)
	}, func(p int) bool { return answers(p) })
}

var messageBeep = syscall.NewLazyDLL("user32.dll").NewProc("MessageBeep")

// systemSound plays the sound that the person chose for notices. It does not wait for its end.
func systemSound() { messageBeep.Call(0x40) }
