package main

import (
	"context"
	"fmt"
	"net"
	"syscall"
	"time"

	"golang.org/x/sys/windows"
)

const exclusiveAddr = ^windows.SO_REUSEADDR // SO_EXCLUSIVEADDRUSE

// listenAlone takes a port only for this program. Windows otherwise lets another program take the same port on one
// address, such as the one of the control page, and answer in this one's place.
func listenAlone(port int) (net.Listener, error) {
	addr := fmt.Sprintf(":%d", port)
	if port != 0 && answers(port) {
		return nil, windows.WSAEADDRINUSE
	}
	alone := net.ListenConfig{Control: func(_, _ string, c syscall.RawConn) error {
		var err error
		if cerr := c.Control(func(fd uintptr) {
			err = windows.SetsockoptInt(windows.Handle(fd), windows.SOL_SOCKET, exclusiveAddr, 1)
		}); cerr != nil {
			return cerr
		}
		return err
	}}
	// After a restart, connections of the time before can hold the port for a while. It is worth waiting for:
	// phones know this server by its port. A port that another program holds for all addresses is given up at once.
	for end := time.Now().Add(20 * time.Second); ; time.Sleep(time.Second) {
		l, err := alone.Listen(context.Background(), "tcp", addr)
		if err == nil {
			return l, nil
		}
		plain, perr := net.Listen("tcp", addr)
		if perr != nil {
			return nil, err
		}
		if time.Now().After(end) {
			plain.Close()
			return nil, err
		}
		plain.Close()
	}
}

// answers tells whether a program already takes connections there from this computer.
func answers(port int) bool {
	for _, ip := range []string{"127.0.0.1", "::1"} {
		if c, err := net.DialTimeout("tcp", net.JoinHostPort(ip, fmt.Sprint(port)), 300*time.Millisecond); err == nil {
			c.Close()
			return true
		}
	}
	return false
}
