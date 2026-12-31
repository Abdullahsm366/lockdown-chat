//go:build windows || linux

package main

import (
	"context"
	"encoding/hex"
	"errors"
	"sync"

	"tinygo.org/x/bluetooth"
)

const radioSupported = true

func mustUUID(s string) bluetooth.UUID {
	u, err := bluetooth.ParseUUID(s)
	if err != nil {
		panic(err)
	}
	return u
}

var (
	bleService = mustUUID("8f1e6c40-5b0a-4d3e-9a57-1dc1c4a70001")
	bleToPhone = mustUUID("8f1e6c40-5b0a-4d3e-9a57-1dc1c4a70002")
	bleToUs    = mustUUID("8f1e6c40-5b0a-4d3e-9a57-1dc1c4a70003")
)

type bleRadio struct {
	a  *bluetooth.Adapter
	mu sync.Mutex
	at map[string]bluetooth.Address

	all bool
}

func (r *bleRadio) hearAll() { r.all = true }

func openRadio() (radio, error) {
	r := &bleRadio{a: bluetooth.DefaultAdapter, at: map[string]bluetooth.Address{}}
	return r, r.a.Enable()
}

func (r *bleRadio) Scan(ctx context.Context, found func(sighting)) error {
	stop := context.AfterFunc(ctx, func() { r.a.StopScan() })
	defer stop()
	return r.a.Scan(func(_ *bluetooth.Adapter, s bluetooth.ScanResult) {
		if !s.HasServiceUUID(bleService) {
			if r.all {
				found(sighting{Key: s.Address.String(), RSSI: int(s.RSSI), Name: s.LocalName(), Other: true})
			}
			return
		}
		addr := s.Address.String()
		key := addr
		for _, d := range s.ServiceData() {
			if d.UUID == bleService && len(d.Data) == 8 {
				key = hex.EncodeToString(d.Data)
			}
		}
		r.mu.Lock()
		if len(r.at) > 2000 {
			clear(r.at)
		}
		r.at[addr] = s.Address
		r.mu.Unlock()
		found(sighting{Key: key, Addr: addr, RSSI: int(s.RSSI)})
	})
}

type bleWire struct {
	d  bluetooth.Device
	tx bluetooth.DeviceCharacteristic
	rx bluetooth.DeviceCharacteristic // kept, because it owns the event handler
}

func (r *bleRadio) Connect(addr string, recv func([]byte)) (wire, error) {
	r.mu.Lock()
	at, ok := r.at[addr]
	r.mu.Unlock()
	if !ok {
		return nil, errors.New("unknown address")
	}
	d, err := r.a.Connect(at, bluetooth.ConnectionParams{})
	if err != nil {
		return nil, err
	}
	w := &bleWire{d: d}
	fail := func(err error) (wire, error) { d.Disconnect(); return nil, err }
	svc, err := d.DiscoverServices([]bluetooth.UUID{bleService})
	if err != nil {
		return fail(err)
	}
	if len(svc) != 1 {
		return fail(errors.New("app service not found"))
	}
	ch, err := svc[0].DiscoverCharacteristics([]bluetooth.UUID{bleToPhone, bleToUs})
	if err != nil {
		return fail(err)
	}
	if len(ch) != 2 {
		return fail(errors.New("app characteristics not found"))
	}
	w.tx, w.rx = ch[0], ch[1]
	if w.tx.UUID() != bleToPhone {
		w.tx, w.rx = ch[1], ch[0]
	}
	if err := w.rx.EnableNotifications(recv); err != nil { // the phone starts talking after this
		return fail(err)
	}
	return w, nil
}

func (w *bleWire) Chunk() int {
	m, err := w.tx.GetMTU()
	if err != nil || m < 23 {
		return minChunk
	}
	return int(m) - 3
}

func (w *bleWire) Write(p []byte) error { _, err := w.tx.Write(p); return err }
func (w *bleWire) Alive() bool          { ok, err := w.d.Connected(); return err == nil && ok }
func (w *bleWire) Close()               { w.d.Disconnect() }
