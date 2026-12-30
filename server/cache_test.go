package main

import (
	"io"
	"net/http"
	"regexp"
	"strings"
	"testing"
)

// TestNoOldLook: after an update a browser must not mix new pages with stored files of the old version.
func TestNoOldLook(t *testing.T) {
	n := startNode(t, t.TempDir(), "", testKey)
	defer n.cancel()
	get := func(path string) (string, string) {
		res, err := http.Get("http://" + n.http + path)
		if err != nil {
			t.Fatal(err)
		}
		defer res.Body.Close()
		b, _ := io.ReadAll(res.Body)
		if res.StatusCode != 200 {
			t.Fatal(path, res.StatusCode)
		}
		return string(b), res.Header.Get("Cache-Control")
	}
	links := 0
	for _, path := range []string{"/", "/style.css"} {
		body, cache := get(path)
		if cache != "no-store" {
			t.Fatal(path, cache)
		}
		for _, l := range regexp.MustCompile(`"/(?:brand|art)/[^"]+`).FindAllString(body, -1) {
			links++
			if !strings.HasSuffix(l, "?v="+version) {
				t.Error("no version in", l)
			}
			if _, cache := get(l[1:]); !strings.HasPrefix(cache, "max-age") {
				t.Error("sent again on every visit:", l)
			}
		}
	}
	if links < 5 {
		t.Fatal("links found:", links)
	}
	if _, cache := get("/brand/tokens/tokens.css"); cache != "no-store" {
		t.Fatal("kept without a version:", cache)
	}
}
