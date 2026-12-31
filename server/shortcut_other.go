//go:build !windows

package main

// Only Windows gets a shortcut so far.
func shortcut(dir, name string) {}
