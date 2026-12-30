package main

import (
	"encoding/binary"
	"hash/crc32"
)

// Bluetooth carries small writes, so frames are cut into chunks: flags(1) seq(2) data.
// The first chunk's data starts with total(4) crc32(4). The phone apps use the same format.
const (
	chunkFirst   = 1
	chunkLast    = 2
	minChunk     = 20
	maxBLEChunk  = 512
	maxPeerFrame = 256 << 10
)

func splitFrame(frame []byte, size int) [][]byte {
	size = min(max(size, minChunk), maxBLEChunk)
	body := make([]byte, 0, len(frame)+8)
	body = binary.BigEndian.AppendUint32(body, uint32(len(frame)))
	body = binary.BigEndian.AppendUint32(body, crc32.ChecksumIEEE(frame))
	body = append(body, frame...)
	var out [][]byte
	for i := 0; len(body) > 0; i++ {
		n := min(size-3, len(body))
		var flags byte
		if i == 0 {
			flags |= chunkFirst
		}
		if n == len(body) {
			flags |= chunkLast
		}
		out = append(out, append([]byte{flags, byte(i >> 8), byte(i)}, body[:n]...))
		body = body[n:]
	}
	return out
}

type joiner struct {
	buf    []byte
	active bool
	next   int
	total  int
	crc    uint32
}

// add returns a whole frame when its last chunk arrives intact. Any gap drops the frame.
func (j *joiner) add(c []byte) []byte {
	if len(c) < 3 {
		*j = joiner{}
		return nil
	}
	flags, seq, data := c[0], int(binary.BigEndian.Uint16(c[1:])), c[3:]
	if flags&chunkFirst != 0 {
		*j = joiner{}
		if seq != 0 || len(data) < 8 {
			return nil
		}
		total := binary.BigEndian.Uint32(data)
		if total == 0 || total > maxPeerFrame {
			return nil
		}
		j.active, j.total, j.crc = true, int(total), binary.BigEndian.Uint32(data[4:])
		data = data[8:]
	}
	if !j.active || seq != j.next || len(j.buf)+len(data) > j.total {
		*j = joiner{}
		return nil
	}
	j.buf = append(j.buf, data...)
	j.next++
	if flags&chunkLast == 0 {
		return nil
	}
	frame, ok := j.buf, len(j.buf) == j.total && crc32.ChecksumIEEE(j.buf) == j.crc
	*j = joiner{}
	if !ok {
		return nil
	}
	return frame
}
