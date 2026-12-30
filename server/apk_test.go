package main

import (
	"os"
	"path/filepath"
	"testing"
)

func TestApkFile(t *testing.T) {
	d := t.TempDir()
	a := &App{apk: filepath.Join(d, "data.apk"), apkBeside: filepath.Join(d, "beside.apk")}
	if a.apkFile() != "" {
		t.Fatal("found a file that is not there")
	}
	for _, want := range []string{a.apkBeside, a.apk} { // the data folder wins once it has one
		os.WriteFile(want, []byte("x"), 0o600)
		if got := a.apkFile(); got != want {
			t.Fatal(got, want)
		}
	}
}
