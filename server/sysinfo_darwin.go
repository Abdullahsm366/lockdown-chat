package main

import "golang.org/x/sys/unix"

func systemName() string {
	v, _ := unix.Sysctl("kern.osproductversion")
	return "macOS " + v
}

func systemModel() string {
	m, _ := unix.Sysctl("hw.model")
	return makerModel("Apple", m)
}
