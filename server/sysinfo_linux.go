package main

import (
	"os"
	"strings"
)

func systemName() string {
	raw, _ := os.ReadFile("/etc/os-release")
	for line := range strings.Lines(string(raw)) {
		if v, ok := strings.CutPrefix(line, "PRETTY_NAME="); ok {
			return strings.Trim(strings.TrimSpace(v), `"'`)
		}
	}
	return "Linux"
}

func systemModel() string {
	read := func(p string) string {
		raw, _ := os.ReadFile(p)
		return strings.TrimRight(string(raw), "\x00\n ")
	}
	if m := read("/sys/firmware/devicetree/base/model"); m != "" { // small boards, such as the Raspberry Pi
		return makerModel("", m)
	}
	return makerModel(read("/sys/class/dmi/id/sys_vendor"), read("/sys/class/dmi/id/product_name"))
}
