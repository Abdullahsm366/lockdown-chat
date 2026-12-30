package main

import (
	"encoding/hex"
	"os"
	"os/exec"
	"testing"
)

// TestBrowserCrypto runs the browser code on the published vectors, then opens here what it sealed.
func TestBrowserCrypto(t *testing.T) {
	if _, err := exec.LookPath("node"); err != nil {
		t.Skip("node is not installed")
	}
	if _, err := os.Stat("webcrypto/node_modules"); err != nil {
		t.Skip("run npm install in webcrypto first")
	}
	cmd := exec.Command("node", "test.js")
	cmd.Dir = "webcrypto"
	out, err := cmd.Output()
	if err != nil {
		t.Fatal(err)
	}
	raw, _ := hex.DecodeString(string(out))
	if got, err := open(raw, boxFrom(t, fill(4))); err != nil || string(got) != `{"k":"text","text":"from the browser, ñ 漢"}` {
		t.Fatal("Go cannot open what the browser sealed", err)
	}
}
