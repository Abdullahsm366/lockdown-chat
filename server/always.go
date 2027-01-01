package main

import (
	"context"
	"log"
	"os"
	"sync"
)

// Always keeps the server available: it starts with the computer and holds off idle sleep.
// It is off until the owner turns it on, and nothing is left behind once it is off.
type Always struct {
	mu   sync.Mutex
	stop context.CancelFunc
}

// startArgs are the options of this run, so that the automatic start uses the same data folder and ports.
func startArgs() []string {
	args := []string{"-no-browser"}
	for _, a := range os.Args[1:] {
		if a != "-no-browser" && a != "--no-browser" {
			args = append(args, a)
		}
	}
	return args
}

// Switch installs or removes the automatic start, then follows with Awake.
func (k *Always) Switch(on bool) error {
	exe, err := os.Executable()
	if err != nil {
		return err
	}
	if err := setAutostart(on, exe, startArgs()); err != nil {
		return err
	}
	k.Awake(on)
	return nil
}

// Awake holds off idle sleep while the program runs. Closing a laptop's lid can still put it to sleep.
func (k *Always) Awake(on bool) {
	k.mu.Lock()
	defer k.mu.Unlock()
	if k.stop != nil {
		k.stop()
		k.stop = nil
	}
	if !on {
		return
	}
	ctx, cancel := context.WithCancel(context.Background())
	k.stop = cancel
	go func() {
		if err := holdAwake(ctx); err != nil && ctx.Err() == nil {
			log.Print("the computer may go to sleep: ", err)
			problem("error", "system.awake", err)
		}
	}()
}
