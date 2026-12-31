package main

import (
	"context"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"testing"

	"lockdownchat/server/releases"
)

func asMessages(t *testing.T) {
	product = releases.Messages
	t.Cleanup(func() { product = releases.Server })
}

// Each program installs its own updates only, and a server passes on those of the other.
func TestProgramsKeepApart(t *testing.T) {
	put := func(u *Updates, product string) {
		r := releases.Release{Product: product, Edition: edition, Version: "99.0.0", Code: releases.CodeOf("99.0.0")}
		u.held[product] = releases.Item{Release: r}
	}
	server := newUpdates(t.TempDir(), nil)
	put(server, releases.Messages)
	if _, err := server.Prepare(context.Background(), "x"); err != errOld {
		t.Error("the server would install the messages: ", err)
	}
	if v := server.View()[releases.Messages].(obj); v["newer"] != false {
		t.Error("the server offers the messages as its own update")
	}
	put(server, releases.Server)
	if _, err := server.Prepare(context.Background(), "x"); err != errNoProgram {
		t.Error("the server does not look at its own: ", err)
	}
	asMessages(t)
	chat := newUpdates(t.TempDir(), nil)
	put(chat, releases.Server)
	if _, err := chat.Prepare(context.Background(), "x"); err != errOld {
		t.Error("the messages would install the server: ", err)
	}
	if about(releases.Messages, "1.2.3") == about(releases.Server, "1.2.3") {
		t.Error("the two give the same answer")
	}
}

func TestWhoTakesOver(t *testing.T) {
	mine := gate{Port: 1, Product: releases.Messages, Version: version}
	old, newer := mine, mine
	old.Version, newer.Version = "0.12.0", "99.0.0"
	if (gate{Port: 1}).outranks() || mine.outranks() {
		t.Error("the server program takes over")
	}
	asMessages(t)
	if !(gate{Port: 1}).outranks() || !(gate{Port: 1, Product: releases.Server, Version: "99.0.0"}).outranks() {
		t.Error("it does not take over from the server program")
	}
	if mine.outranks() || newer.outranks() || version != old.Version && !old.outranks() {
		t.Error("wrong order of versions")
	}
}

func TestServerBeside(t *testing.T) {
	n := startNode(t, t.TempDir(), "", "")
	defer n.cancel()
	at := func(address string) string {
		f := filepath.Join(t.TempDir(), "port")
		u, _ := url.Parse(address)
		os.WriteFile(f, []byte(u.Port()+"\n"), 0o600)
		return f
	}
	file := at("http://" + n.http)
	see := func(what, file string, here, bt bool) {
		t.Helper()
		if h, b := askServer(context.Background(), file); h != here || b != bt {
			t.Errorf("%s: %v %v", what, h, b)
		}
	}
	see("Bluetooth off", file, true, false)
	n.st.UpdateSettings(func(s *Settings) { s.Bluetooth = true })
	see("Bluetooth on", file, true, radioSupported)
	see("no file", filepath.Join(t.TempDir(), "port"), false, false)
	old := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/v1/info" {
			http.NotFound(w, r)
			return
		}
		reply(w, obj{"app": "lockdownchat"})
	}))
	see("version 0.11", at(old.URL), true, true)
	old.Close()
	see("closed", at(old.URL), false, false)
	other := httptest.NewServer(http.NotFoundHandler())
	defer other.Close()
	see("another program", at(other.URL), false, false)
}
