//go:build !windows

package main

import (
	"os/exec"
	"runtime"
)

const hasConsole = true

func openBrowser(url string) {
	cmd := "xdg-open"
	if runtime.GOOS == "darwin" {
		cmd = "open"
	}
	exec.Command(cmd, url).Start()
}

func systemLang() string { return "en" }

func showError(string) {} // already printed to the terminal
