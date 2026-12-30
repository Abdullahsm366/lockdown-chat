//go:build !windows

package main

import (
	"os"
	"os/exec"
	"syscall"
	"time"
)

// handOver closes the trial run and lets the new program take this one's place, so that a terminal or a
// service manager goes on seeing the same process.
func handOver(cmd *exec.Cmd, exe string) error {
	cmd.Process.Signal(syscall.SIGTERM)
	for range 100 { // the other goroutine collects it
		if cmd.Process.Signal(syscall.Signal(0)) != nil {
			break
		}
		time.Sleep(100 * time.Millisecond)
	}
	return again(exe)
}

func again(exe string) error {
	return syscall.Exec(exe, append([]string{exe}, startArgs()...), os.Environ())
}
