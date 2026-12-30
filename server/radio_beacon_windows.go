package main

import (
	"time"

	"tinygo.org/x/bluetooth"
)

// Windows lets a program advertise only "manufacturer data". Each frame has its own publisher, made
// once and then started and stopped in turns.
type winCaster struct {
	ads []*bluetooth.Advertisement
	on  int
}

func (r *bleRadio) Cast(frames [][]byte) (caster, error) {
	c := &winCaster{on: -1}
	for _, f := range frames {
		a := &bluetooth.Advertisement{}
		if err := a.Configure(bluetooth.AdvertisementOptions{ManufacturerData: []bluetooth.ManufacturerDataElement{{CompanyID: bleCompany, Data: f}}}); err != nil {
			return nil, err
		}
		c.ads = append(c.ads, a)
	}
	return c, nil
}

func (c *winCaster) Next() error {
	if len(c.ads) == 1 && c.on == 0 {
		return nil
	}
	c.Stop()
	time.Sleep(50 * time.Millisecond) // stopping is not immediate
	c.on = (c.on + 1) % len(c.ads)
	return c.ads[c.on].Start()
}

func (c *winCaster) Stop() {
	if c.on >= 0 {
		c.ads[c.on].Stop()
	}
}
