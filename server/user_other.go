//go:build !windows

package main

import (
	"net"
	"os/exec"
)

func detached(exe string, args ...string) *exec.Cmd { return exec.Command(exe, args...) }

// Only the Windows program starts by itself so far.
func setUserStart(bool, string) error { return nil }
func userStarts() bool                { return false }

func listenLocal(port int) ([]net.Listener, int, error) {
	return bothLocal(port, func(addr string) (net.Listener, error) { return net.Listen("tcp", addr) }, func(int) bool { return false })
}

func systemSound() {}
