//go:build !windows

package main

import (
	"context"
	"encoding/xml"
	"errors"
	"io/fs"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
)

// autostartFile gives the file that starts the program at sign-in, and its content.
func autostartFile(exe string, args []string) (string, string, error) {
	if runtime.GOOS == "darwin" {
		home, err := os.UserHomeDir()
		if err != nil {
			return "", "", err
		}
		var b strings.Builder
		for _, a := range append([]string{exe}, args...) {
			b.WriteString("<string>")
			xml.EscapeText(&b, []byte(a))
			b.WriteString("</string>")
		}
		return filepath.Join(home, "Library", "LaunchAgents", "chat.lockdown.server.plist"), `<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
<key>Label</key><string>chat.lockdown.server</string>
<key>ProgramArguments</key><array>` + b.String() + `</array>
<key>RunAtLoad</key><true/>
</dict></plist>
`, nil
	}
	dir, err := os.UserConfigDir()
	if err != nil {
		return "", "", err
	}
	line := []string{}
	for _, a := range append([]string{exe}, args...) {
		// The quoting rules of the Exec key: first the quoted string, then the file's own backslashes.
		q := strings.NewReplacer(`\`, `\\`, `"`, `\"`, "`", "\\`", `$`, `\$`).Replace(a)
		line = append(line, `"`+strings.NewReplacer(`\`, `\\`, `%`, `%%`).Replace(q)+`"`)
	}
	return filepath.Join(dir, "autostart", "lockdown-chat-server.desktop"), "[Desktop Entry]\nType=Application\nName=Lockdown Chat server\nExec=" + strings.Join(line, " ") + "\n", nil
}

func setAutostart(on bool, exe string, args []string) error {
	path, text, err := autostartFile(exe, args)
	if err != nil {
		return err
	}
	if !on {
		if err := os.Remove(path); err != nil && !errors.Is(err, fs.ErrNotExist) {
			return err
		}
		return nil
	}
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		return err
	}
	return os.WriteFile(path, []byte(text), 0o644)
}

// holdAwake uses the system's own tool. Both end by themselves if this program dies.
func holdAwake(ctx context.Context) error {
	if runtime.GOOS == "darwin" {
		return exec.CommandContext(ctx, "caffeinate", "-i", "-w", strconv.Itoa(os.Getpid())).Run()
	}
	return exec.CommandContext(ctx, "systemd-inhibit", "--what=sleep:idle", "--who=Lockdown Chat", "--why=The server is running", "tail", "--pid="+strconv.Itoa(os.Getpid()), "-f", "/dev/null").Run()
}
