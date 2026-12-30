package main

import (
	"encoding/binary"
	"math"
	"math/rand/v2"
	"regexp"
	"strings"
)

// ---- LoRa: a radio that runs the Meshtastic firmware, over USB or the network ----

const (
	meshApp   = 256 // PRIVATE_APP
	meshAsk   = 5 * 60_000
	meshLimit = 233
)

// The states of a radio, as the control page shows them.
const (
	radioConnecting = "connecting"
	radioNoRegion   = "no_region" // its owner has not chosen a country, so it does not transmit
	radioWorking    = "working"
)

type loraPreset struct{ bw, sf, cr int } // kHz, spreading factor, coding rate denominator

var loraPresets = map[int]loraPreset{0: {250, 11, 5}, 1: {125, 12, 8}, 3: {250, 10, 5}, 4: {250, 9, 5}, 5: {250, 8, 5}, 6: {250, 7, 5}, 7: {125, 11, 8}, 8: {500, 7, 5}, 9: {500, 11, 8}}

// meshtastic speaks the client side of the radio's protocol: protobuf messages ToRadio and FromRadio.
type meshtastic struct {
	t        timeline
	write    func([]byte)
	onPacket func([]byte)
	state    func(string)

	config  uint64
	ready   bool
	region  uint64
	node    uint64
	hops    uint64
	preset  int
	custom  loraPreset
	waiting func(bool)
	turn    int
	free    uint64
	in      []byte
}

func newMeshtastic(t timeline, write func([]byte), onPacket func([]byte), state func(string)) *meshtastic {
	return &meshtastic{t: t, write: write, onPacket: onPacket, state: state, hops: 3, free: 16}
}

func (m *meshtastic) Start() {
	wake := make([]byte, 32) // wakes a radio that sleeps
	for i := range wake {
		wake[i] = 0xC3
	}
	m.write(wake)
	m.ask()
	m.alive()
}

func (m *meshtastic) ask() {
	m.ready = false
	m.config = rand.Uint64N(0x7ffffffe) + 1
	m.toRadio(pbInt(nil, 3, m.config))
	config := m.config
	m.t.Later(15_000, func() { // it may have been starting up
		if !m.ready && m.config == config {
			m.ask()
		}
	})
}

// alive: the radio drops a silent client after 15 minutes.
func (m *meshtastic) alive() {
	m.t.Later(meshAsk, func() { m.toRadio(pbBytes(nil, 7, nil)); m.alive() })
}

func (m *meshtastic) toRadio(b []byte) {
	m.write(append([]byte{0x94, 0xC3, byte(len(b) >> 8), byte(len(b))}, b...))
}

func (m *meshtastic) MTU() int { return meshLimit }

// AirMs follows the formula in the LoRa chip's data sheet, with Meshtastic's 16-symbol preamble and 16-byte header.
func (m *meshtastic) AirMs(n int) int64 {
	c := m.custom
	if c.bw == 0 {
		c = loraPresets[m.preset]
	}
	if c.bw == 0 {
		c = loraPresets[0]
	}
	symbol := float64(int(1)<<c.sf) / float64(c.bw)
	low := 0
	if symbol > 16 {
		low = 1
	}
	payload := 8 + max(math.Ceil(float64(8*(n+24)-4*c.sf+28+16)/float64(4*(c.sf-2*low)))*float64(c.cr), 0)
	return int64((16 + 4.25 + payload) * symbol)
}

func (m *meshtastic) Send(p []byte, done func(bool)) {
	if !m.ready || m.region == 0 || len(p) > meshLimit || m.waiting != nil {
		m.t.Later(1000, func() { done(false) })
		return
	}
	data := pbBytes(pbInt(nil, 1, meshApp), 2, p)
	pkt := pbInt(pbFixed(pbBytes(pbFixed(nil, 2, 0xffffffff), 4, data), 6, rand.Uint32()|1), 9, m.hops)
	m.waiting = done
	m.toRadio(pbBytes(nil, 1, pkt))
	m.turn++
	t := m.turn
	m.t.Later(m.AirMs(len(p))*2, func() { m.settle(t, 0) }) // each repeater in range sends it once more
}

func (m *meshtastic) settle(t, tries int) {
	if t != m.turn || m.waiting == nil {
		return
	}
	if m.free <= 2 && tries <= 20 {
		m.t.Later(m.AirMs(meshLimit), func() { m.settle(t, tries+1) })
		return
	}
	f := m.waiting
	m.waiting = nil
	f(true)
}

// Input takes bytes from the radio: 0x94 0xC3, length(2), message. Anything else is debug text.
func (m *meshtastic) Input(b []byte) {
	m.in = append(m.in, b...)
	for len(m.in) >= 4 {
		n := int(m.in[2])<<8 | int(m.in[3])
		if m.in[0] != 0x94 || m.in[1] != 0xC3 || n == 0 || n > 512 {
			m.in = m.in[1:]
			continue
		}
		if len(m.in) < 4+n {
			return
		}
		m.fromRadio(m.in[4 : 4+n])
		m.in = m.in[4+n:]
	}
}

func (m *meshtastic) fromRadio(b []byte) {
	f, ok := pbRead(b)
	if !ok {
		return
	}
	if x, ok := pbRead(f.blob[3]); ok && f.blob[3] != nil {
		m.node = x.num[1]
	}
	if x, ok := pbRead(f.blob[5]); ok {
		if raw := x.blob[6]; raw != nil {
			if c, ok := pbRead(raw); ok {
				m.lora(c)
			}
		}
	}
	if id, ok := f.num[7]; ok && id == m.config {
		m.ready = true
		m.tell()
	}
	if f.num[8] == 1 { // it restarted
		m.state(radioConnecting)
		m.ask()
	}
	if q := f.blob[11]; q != nil {
		if x, ok := pbRead(q); ok {
			m.free = x.num[2]
		}
	}
	if raw := f.blob[2]; raw != nil {
		p, ok := pbRead(raw)
		if !ok || p.num[1] == m.node {
			return
		}
		if d, ok := pbRead(p.blob[4]); ok && d.num[1] == meshApp && len(d.blob[2]) > 0 {
			m.onPacket(d.blob[2])
		}
	}
}

func (m *meshtastic) lora(c pbFields) {
	m.region, m.preset = c.num[7], int(c.num[2])
	if m.hops = 3; c.num[8] > 0 {
		m.hops = min(c.num[8], 7)
	}
	bw, sf, cr := int(c.num[3]), int(c.num[4]), int(c.num[5])
	if m.custom = (loraPreset{}); c.num[1] != 1 && sf >= 7 && sf <= 12 && cr >= 5 && cr <= 8 && bw > 0 && bw <= 1600 {
		m.custom = loraPreset{bw, sf, cr}
	}
	if m.ready {
		m.tell()
	}
}

func (m *meshtastic) tell() {
	if m.region == 0 {
		m.state(radioNoRegion)
	} else {
		m.state(radioWorking)
	}
}

// As much of protobuf as this needs.

func pbInt(b []byte, field int, v uint64) []byte {
	return binary.AppendUvarint(binary.AppendUvarint(b, uint64(field)<<3), v)
}

func pbBytes(b []byte, field int, v []byte) []byte {
	return append(binary.AppendUvarint(binary.AppendUvarint(b, uint64(field)<<3|2), uint64(len(v))), v...)
}

func pbFixed(b []byte, field int, v uint32) []byte {
	return binary.LittleEndian.AppendUint32(binary.AppendUvarint(b, uint64(field)<<3|5), v)
}

type pbFields struct {
	num  map[int]uint64
	blob map[int][]byte
}

func pbRead(b []byte) (pbFields, bool) {
	f := pbFields{map[int]uint64{}, map[int][]byte{}}
	for len(b) > 0 {
		key, n := binary.Uvarint(b)
		if n <= 0 {
			return f, false
		}
		b = b[n:]
		id := int(key >> 3)
		switch key & 7 {
		case 0:
			v, n := binary.Uvarint(b)
			if n <= 0 {
				return f, false
			}
			f.num[id] = v
			b = b[n:]
		case 1:
			if len(b) < 8 {
				return f, false
			}
			b = b[8:]
		case 2:
			size, n := binary.Uvarint(b)
			if n <= 0 || size > uint64(len(b)-n) {
				return f, false
			}
			f.blob[id] = b[n : n+int(size)]
			b = b[n+int(size):]
		case 5:
			if len(b) < 4 {
				return f, false
			}
			f.num[id] = uint64(binary.LittleEndian.Uint32(b))
			b = b[4:]
		default:
			return f, false
		}
	}
	return f, true
}

// ---- two-way radio: AX.25 frames through any modem that speaks KISS ----

var callSign = regexp.MustCompile(`^[A-Z0-9]{3,6}(-([0-9]|1[0-5]))?$`)

func ax25Address(s string, last bool) []byte {
	name, id, _ := strings.Cut(s, "-")
	n := 0
	for _, c := range id {
		n = n*10 + int(c-'0')
	}
	out := make([]byte, 7)
	for i := range 6 {
		c := byte(' ')
		if i < len(name) {
			c = name[i]
		}
		out[i] = c << 1
	}
	out[6] = byte(0x60 | n<<1)
	if last {
		out[6] |= 1
	}
	return out
}

type kissRadio struct {
	t        timeline
	head     []byte
	write    func([]byte)
	onPacket func([]byte)
	in       []byte
	escaped  bool
	inside   bool
}

func newKissRadio(t timeline, call string, write func([]byte), onPacket func([]byte)) *kissRadio {
	return &kissRadio{t: t, head: append(append(ax25Address("LDCHAT", false), ax25Address(call, true)...), 0x03, 0xF0), write: write, onPacket: onPacket}
}

func (k *kissRadio) MTU() int { return 256 }

// AirMs at 1200 bit/s: 300 ms for the transmitter to start, the frame with some stuffed bits, and a short tail.
func (k *kissRadio) AirMs(n int) int64 { return 300 + int64(n+18+4)*8*1000/1200*21/20 + 50 }

func (k *kissRadio) Send(p []byte, done func(bool)) {
	out := []byte{0xC0, 0}
	for _, c := range append(append([]byte(nil), k.head...), p...) {
		switch c {
		case 0xC0:
			out = append(out, 0xDB, 0xDC)
		case 0xDB:
			out = append(out, 0xDB, 0xDD)
		default:
			out = append(out, c)
		}
	}
	k.write(append(out, 0xC0))
	k.t.Later(k.AirMs(len(p)), func() { done(true) })
}

func (k *kissRadio) Input(b []byte) {
	for _, c := range b {
		switch {
		case c == 0xC0:
			f := k.in
			k.in, k.escaped, k.inside = nil, false, true
			if len(f) > 1 && f[0]&0x0f == 0 {
				k.frame(f[1:])
			}
		case !k.inside:
		case k.escaped:
			k.escaped = false
			switch c {
			case 0xDC:
				c = 0xC0
			case 0xDD:
				c = 0xDB
			}
			k.in = append(k.in, c)
		case c == 0xDB:
			k.escaped = true
		case len(k.in) < 2000:
			k.in = append(k.in, c)
		}
	}
}

// frame accepts our own kind of frame only, also after a repeater added its address.
func (k *kissRadio) frame(f []byte) {
	if len(f) < 17 || string(f[:6]) != string(k.head[:6]) {
		return
	}
	end := 7
	for end+7 <= len(f) && f[end-1]&1 == 0 {
		end += 7
	}
	if f[end-1]&1 == 1 && end+2 < len(f) && f[end] == 0x03 && f[end+1] == 0xF0 {
		k.onPacket(f[end+2:])
	}
}
