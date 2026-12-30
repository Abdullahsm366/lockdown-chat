package main

import (
	"bytes"
	"encoding/json"
	"errors"
	"os"
	"strings"
	"testing"
)

// TestWifiReasons follows every reason from the helper program to the words on the control page.
func TestWifiReasons(t *testing.T) {
	page, err := os.ReadFile("web/admin.js")
	if err != nil {
		t.Fatal(err)
	}
	for _, want := range wifiErrs {
		var pipe bytes.Buffer
		helperReply(&pipe, nil, want)
		var res struct{ Err string }
		if err := json.Unmarshal(pipe.Bytes(), &res); err != nil {
			t.Fatal(err)
		}
		if code := wifiErr(knownErr(errors.New(res.Err))); code != want.Error() {
			t.Errorf("%v became %s", want, code)
		}
		if !strings.Contains(string(page), want.Error()+": t(") {
			t.Errorf("the page has no words for %v", want)
		}
	}
	if code := wifiErr(errors.New("something else")); code != "wifi_failed" {
		t.Fatal(code)
	}
}
