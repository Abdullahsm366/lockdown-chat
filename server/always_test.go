//go:build !windows

package main

import (
	"os"
	"strings"
	"testing"
)

func TestAutostart(t *testing.T) {
	home := t.TempDir()
	t.Setenv("HOME", home)
	t.Setenv("XDG_CONFIG_HOME", home+"/config")
	exe, args := `/opt/my "50%" $x/server`, []string{"-no-browser", "-data", `/tmp/a b`}
	path, _, err := autostartFile(exe, args)
	if err != nil || !strings.HasPrefix(path, home) {
		t.Fatal(path, err)
	}
	if err := setAutostart(false, exe, args); err != nil {
		t.Fatal("turning off what was never on: ", err)
	}
	if err := setAutostart(true, exe, args); err != nil {
		t.Fatal(err)
	}
	raw, _ := os.ReadFile(path)
	if strings.HasSuffix(path, ".desktop") && !strings.Contains(string(raw), `Exec="/opt/my \\"50%%\\" \\$x/server" "-no-browser" "-data" "/tmp/a b"`+"\n") {
		t.Fatal(string(raw))
	}
	if err := setAutostart(false, exe, args); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(path); !os.IsNotExist(err) {
		t.Fatal("the file stayed behind")
	}
}

func TestClockVote(t *testing.T) {
	h := newHub(nil)
	if h.clockVote("a", true) || h.clockVote("a", true) || h.clockVote("b", true) {
		t.Fatal("two people are not enough")
	}
	if !h.clockVote("c", true) || h.clockOdd() != 3 {
		t.Fatal("three out of three agree")
	}
	for _, x := range []string{"d", "e", "f"} {
		h.clockVote(x, false)
	}
	if h.clockVote("a", true) {
		t.Fatal("half is not a majority")
	}
}
