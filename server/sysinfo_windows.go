package main

import (
	"fmt"

	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/registry"
)

func systemName() string {
	v := windows.RtlGetVersion()
	name := "Windows"
	switch {
	case v.ProductType != 1: // a server
		name = "Windows Server"
	case v.MajorVersion == 10 && v.BuildNumber >= 22000:
		name = "Windows 11"
	case v.MajorVersion == 10:
		name = "Windows 10"
	}
	return fmt.Sprintf("%s %d", name, v.BuildNumber)
}

func systemModel() string {
	k, err := registry.OpenKey(registry.LOCAL_MACHINE, `HARDWARE\DESCRIPTION\System\BIOS`, registry.QUERY_VALUE)
	if err != nil {
		return ""
	}
	defer k.Close()
	maker, _, _ := k.GetStringValue("SystemManufacturer")
	model, _, _ := k.GetStringValue("SystemProductName")
	return makerModel(maker, model)
}
