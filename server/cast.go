package main

import (
	"encoding/json"
	"log"
	"slices"
	"time"
)

// caster sends one short Bluetooth advertisement after another. Nothing can connect to it.
type caster interface {
	Next() error
	Stop()
}

// castable is a radio that can also advertise.
type castable interface {
	Cast(frames [][]byte) (caster, error)
}

const (
	pipeCast = 'B' // to the Bluetooth process: the frames to advertise, as a JSON list of base64
	castTurn = 2 * time.Second
)

// castLoop runs in the Bluetooth process.
func castLoop(r radio, in <-chan []byte, turn time.Duration) {
	k, ok := r.(castable)
	var c caster
	var frames [][]byte
	stop := func() {
		if c != nil {
			c.Stop()
			c = nil
		}
	}
	defer stop()
	t := time.NewTicker(turn)
	defer t.Stop()
	wait, fails := time.Time{}, 0
	for {
		select {
		case raw, open := <-in:
			if !open {
				return
			}
			var next [][]byte
			if json.Unmarshal(raw, &next) != nil || slices.EqualFunc(next, frames, slices.Equal) {
				continue
			}
			stop()
			frames, wait, fails = next, time.Time{}, 0
		case <-t.C:
		}
		if !ok || len(frames) == 0 || time.Now().Before(wait) {
			continue
		}
		var err error
		if c == nil {
			c, err = k.Cast(frames)
		}
		if err == nil {
			err = c.Next()
		}
		if err != nil {
			stop()
			if fails++; fails == 1 {
				log.Print("bluetooth signal: ", err) // many computers have no radio that can advertise
			}
			wait = time.Now().Add(min(time.Duration(fails)*30*time.Second, 10*time.Minute))
		} else {
			fails = 0
		}
	}
}
