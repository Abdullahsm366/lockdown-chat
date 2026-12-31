//go:build !windows

package main

import (
	"fmt"
	"net"
)

func listenAlone(port int) (net.Listener, error) { return net.Listen("tcp", fmt.Sprintf(":%d", port)) }
