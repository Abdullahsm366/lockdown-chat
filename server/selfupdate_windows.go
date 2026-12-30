package main

import "os/exec"

// handOver leaves the new program running. This one ends.
func handOver(*exec.Cmd, string) error { return nil }

func again(exe string) error { return exec.Command(exe, startArgs()...).Start() }
