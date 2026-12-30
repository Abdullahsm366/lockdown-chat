package main

import (
	"archive/zip"
	"encoding/binary"
	"io"
)

// apkCode reads the versionCode out of an Android package, or gives 0.
func apkCode(path string) int64 {
	z, err := zip.OpenReader(path)
	if err != nil {
		return 0
	}
	defer z.Close()
	in, err := z.Open("AndroidManifest.xml")
	if err != nil {
		return 0
	}
	defer in.Close()
	b, err := io.ReadAll(io.LimitReader(in, 1<<20))
	if err != nil {
		return 0
	}
	return manifestCode(b)
}

// manifestCode walks Android's binary XML up to the first element, which is <manifest>.
func manifestCode(b []byte) int64 {
	const attrCode, isInt, hdr = 0x0101021b, 0x10, 36
	le := binary.LittleEndian
	var ids []byte // resource numbers of the attribute names
	if len(b) < 8 {
		return 0
	}
	for b = b[8:]; len(b) >= 8; {
		size := int64(le.Uint32(b[4:]))
		if size < 8 || size > int64(len(b)) {
			return 0
		}
		c := b[:size]
		b = b[size:]
		switch le.Uint16(c) {
		case 0x0180:
			ids = c[8:]
		case 0x0102:
			if len(c) < hdr {
				return 0
			}
			for at, n := 16+int(le.Uint16(c[24:])), int(le.Uint16(c[28:])); n > 0 && at+20 <= len(c); at, n = at+20, n-1 {
				name := int64(le.Uint32(c[at+4:])) * 4
				if name+4 <= int64(len(ids)) && le.Uint32(ids[name:]) == attrCode && c[at+15] == isInt {
					return int64(le.Uint32(c[at+16:]))
				}
			}
			return 0
		}
	}
	return 0
}
