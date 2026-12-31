package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"os/exec"
	"runtime"
	"strings"
	"time"
)

// runHelper is this same program started by the server to talk to the operating system's radios.
// A fault in system code ends the helper and not the server.
func runHelper(name string) error {
	runtime.LockOSThread() // Windows ties its runtime to the thread that opened it
	if name == "radio" || name == "radio.all" {
		r, err := openRadio()
		if err != nil {
			return err
		}
		if b, ok := r.(interface{ hearAll() }); ok && name == "radio.all" {
			b.hearAll()
		}
		if err := serveRadio(os.Stdin, os.Stdout, r, name == "radio.all"); err != io.EOF {
			return err
		}
		return nil
	}
	return osHelper(name, os.Stdin, os.Stdout)
}

// callHelper runs one short job in a helper.
func callHelper(ctx context.Context, name string, in, out any) error {
	exe, err := os.Executable()
	if err != nil {
		return err
	}
	ctx, cancel := context.WithTimeout(ctx, 90*time.Second)
	defer cancel()
	raw, err := json.Marshal(in)
	if err != nil {
		return err
	}
	cmd := exec.CommandContext(ctx, exe, "-helper", name)
	cmd.Stdin = bytes.NewReader(raw)
	var so, se bytes.Buffer
	cmd.Stdout, cmd.Stderr = &so, &se
	err = cmd.Run()
	var res struct {
		Err string          `json:"err"`
		Out json.RawMessage `json:"out"`
	}
	if json.Unmarshal(so.Bytes(), &res) != nil {
		return fmt.Errorf("helper: %v %s", err, strings.TrimSpace(se.String()))
	}
	if res.Err != "" {
		return errors.New(res.Err)
	}
	if out == nil {
		return nil
	}
	return json.Unmarshal(res.Out, out)
}

func helperReply(w io.Writer, v any, err error) error {
	res := obj{"out": v}
	if err != nil {
		res["err"] = err.Error()
	}
	return json.NewEncoder(w).Encode(res)
}
