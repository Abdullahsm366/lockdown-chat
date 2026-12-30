package main

import (
	"errors"

	"github.com/godbus/dbus/v5"
	"github.com/godbus/dbus/v5/prop"
)

// The Bluetooth library would also make the computer discoverable to every device, so this talks to BlueZ itself.
type bluezCaster struct {
	bus    *dbus.Conn
	hci    dbus.BusObject
	frames [][]byte
	at     int
	on     bool
}

const castPath = dbus.ObjectPath("/chat/lockdown/signal")

func (r *bleRadio) Cast(frames [][]byte) (caster, error) {
	bus, err := dbus.ConnectSystemBus()
	if err != nil {
		return nil, err
	}
	return &bluezCaster{bus: bus, hci: bus.Object("org.bluez", "/org/bluez/hci0"), frames: frames, at: -1}, nil
}

func (c *bluezCaster) Next() error {
	if len(c.frames) == 0 {
		return errors.New("nothing to send")
	}
	if len(c.frames) == 1 && c.on {
		return nil
	}
	c.drop()
	c.at = (c.at + 1) % len(c.frames)
	_, err := prop.Export(c.bus, castPath, prop.Map{"org.bluez.LEAdvertisement1": {
		"Type":             {Value: "broadcast"},
		"ManufacturerData": {Value: map[uint16]any{bleCompany: c.frames[c.at]}},
	}})
	if err == nil {
		err = c.hci.Call("org.bluez.LEAdvertisingManager1.RegisterAdvertisement", 0, castPath, map[string]any{}).Err
	}
	c.on = err == nil
	return err
}

func (c *bluezCaster) drop() {
	if c.on {
		c.hci.Call("org.bluez.LEAdvertisingManager1.UnregisterAdvertisement", 0, castPath)
		c.on = false
	}
}

func (c *bluezCaster) Stop() { c.drop(); c.bus.Close() }
