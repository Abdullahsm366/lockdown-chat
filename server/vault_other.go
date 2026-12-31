//go:build !windows

package main

import "errors"

// Here the key is a file that only this user account can read. It does not protect against someone who takes the whole folder.
const keyGuard = "plain"

func guard(key []byte) ([]byte, error)    { return nil, errors.ErrUnsupported }
func unguard(kept []byte) ([]byte, error) { return nil, errors.ErrUnsupported }
