//go:build !windows && !linux

package main

import "errors"

// On a Mac, Bluetooth needs Apple's own build tools and a signed app, so this build leaves it out.
const radioSupported = false

func openRadio() (radio, error) { return nil, errors.New("unsupported") }
