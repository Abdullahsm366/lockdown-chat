package main

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"time"
)

// A computer has one Bluetooth and one Wi-Fi. While a server runs here too, the Wi-Fi is the server's, and the
// Bluetooth as well if its owner turned that on. When the server closes, they are free again.

const besideEvery = 2 * time.Second

// serverPortFile is where a server with the usual data folder says its port. One with another folder is not found.
func serverPortFile(dir string) string {
	return filepath.Join(filepath.Dir(dir), "LockdownChatServer", "port")
}

// askServer tells whether a server runs on this computer, and whether it uses the Bluetooth.
func askServer(ctx context.Context, portFile string) (here, bluetooth bool) {
	port, err := os.ReadFile(portFile)
	if err != nil {
		return false, false
	}
	ctx, cancel := context.WithTimeout(ctx, 3*time.Second)
	defer cancel()
	get := func(path string, out any) int {
		r, err := http.NewRequestWithContext(ctx, "GET", "http://127.0.0.1:"+strings.TrimSpace(string(port))+path, nil)
		if err != nil {
			return 0
		}
		res, err := localClient.Do(r)
		if err != nil {
			return 0
		}
		defer res.Body.Close()
		if res.StatusCode == http.StatusOK && json.NewDecoder(io.LimitReader(res.Body, 4096)).Decode(out) != nil {
			return 0
		}
		return res.StatusCode
	}
	var now struct{ Bluetooth bool }
	switch get("/v1/here", &now) {
	case http.StatusOK:
		return true, now.Bluetooth
	case http.StatusNotFound: // a server up to 0.11, which does not say: it had the Bluetooth then
		var info struct{ App string }
		get("/v1/info", &info)
		return info.App == "lockdownchat", info.App == "lockdownchat"
	}
	return false, false
}

var localClient = &http.Client{Transport: &http.Transport{Proxy: nil, DisableKeepAlives: true}, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}

func (u *User) RunBeside(ctx context.Context, portFile string) {
	for ctx.Err() == nil {
		here, bt := askServer(ctx, portFile)
		u.mu.Lock()
		if here != u.here || bt != u.beside {
			u.here, u.beside = here, bt
			u.changed("state")
		}
		u.mu.Unlock()
		select {
		case <-ctx.Done():
		case <-time.After(besideEvery):
		}
	}
}
