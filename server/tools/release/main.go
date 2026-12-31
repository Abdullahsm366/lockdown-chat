// Command release makes signed updates.
//
//	release keygen -out FOLDER
//	release sign -key FILE -product server|messages|android -version 1.2.3 [-code N] [-edition public] [-notes TEXT] -out FILE.release.json FILES...
//	release bundle -out lockdown-update-1.2.3.zip -dir FOLDER FILE.release.json...
//	release check FILE.zip
package main

import (
	"crypto/ed25519"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"time"

	"lockdownchat/server/releases"
)

func main() {
	if err := run(os.Args[1:]); err != nil {
		fmt.Fprintln(os.Stderr, "release:", err)
		os.Exit(1)
	}
}

func readKey(path string) (ed25519.PrivateKey, error) {
	raw, err := os.ReadFile(path)
	if err != nil {
		return nil, err
	}
	seed, err := hex.DecodeString(strings.TrimSpace(string(raw)))
	if err != nil || len(seed) != ed25519.SeedSize {
		return nil, errors.New("this is not a release key")
	}
	return ed25519.NewKeyFromSeed(seed), nil
}

// The system and processor of each program that build.sh makes.
var systems = map[string][2]string{
	"windows": {"windows", "amd64"}, "windows-arm": {"windows", "arm64"}, "mac-apple": {"darwin", "arm64"}, "mac-intel": {"darwin", "amd64"},
	"linux": {"linux", "amd64"}, "raspberry64": {"linux", "arm64"}, "raspberry32": {"linux", "arm"},
}

// How the files of each program begin, so that one cannot be signed as the other.
var starts = map[string]string{releases.Server: "lockdown-server-", releases.Messages: "lockdown-chat-"}

func describe(path, product string) (f releases.File, err error) {
	in, err := os.Open(path)
	if err != nil {
		return f, err
	}
	defer in.Close()
	h := sha256.New()
	n, err := io.Copy(h, in)
	f = releases.File{Name: filepath.Base(path), Size: n, SHA256: hex.EncodeToString(h.Sum(nil))}
	if start, ok := starts[product]; ok {
		name, ok := strings.CutPrefix(f.Name, start)
		short, _, _ := strings.Cut(name, ".")
		s, known := systems[short]
		if !ok || !known {
			return f, fmt.Errorf("%s: unknown system", f.Name)
		}
		f.System, f.Arch = s[0], s[1]
	}
	return f, err
}

func run(args []string) error {
	if len(args) == 0 {
		return errors.New("use keygen, sign, bundle or check")
	}
	fs := flag.NewFlagSet(args[0], flag.ExitOnError)
	out := fs.String("out", "", "file or folder to write")
	key := fs.String("key", "", "private key file")
	dir := fs.String("dir", ".", "folder of the files")
	product := fs.String("product", "", "server, messages or android")
	version := fs.String("version", "", "such as 1.2.3")
	code := fs.Int64("code", 0, "Android versionCode")
	edition := fs.String("edition", "public", "edition of the build")
	notes := fs.String("notes", "", "what is new")
	fs.Parse(args[1:])
	switch args[0] {
	case "keygen":
		pub, priv, err := ed25519.GenerateKey(nil)
		if err != nil {
			return err
		}
		f, err := os.OpenFile(filepath.Join(*out, "release.key"), os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0o600) // never over an old key
		if err != nil {
			return err
		}
		if _, err = fmt.Fprintln(f, hex.EncodeToString(priv.Seed())); err == nil {
			err = f.Close()
		}
		fmt.Println(hex.EncodeToString(pub))
		return err
	case "sign":
		k, err := readKey(*key)
		if err != nil {
			return err
		}
		r := releases.Release{Product: *product, Edition: *edition, Version: *version, Code: *code, At: time.Now().UnixMilli(), Notes: *notes}
		if r.Product != releases.Android {
			r.Code = releases.CodeOf(r.Version)
		}
		for _, p := range fs.Args() {
			f, err := describe(p, r.Product)
			if err != nil {
				return err
			}
			r.Files = append(r.Files, f)
		}
		s, err := releases.Sign(r, k)
		if err != nil {
			return err
		}
		// A mistake in the key would only show on other people's devices.
		if _, err := releases.Open(s, releases.Keys()); err != nil {
			return fmt.Errorf("the programs do not trust this key: %w", err)
		}
		raw, err := json.Marshal(s)
		if err != nil {
			return err
		}
		return os.WriteFile(*out, raw, 0o644)
	case "bundle":
		var items []releases.Item
		for _, p := range fs.Args() {
			var s releases.Signed
			raw, err := os.ReadFile(p)
			if err == nil {
				err = json.Unmarshal(raw, &s)
			}
			if err != nil {
				return err
			}
			r, err := releases.Open(s, releases.Keys())
			if err != nil {
				return fmt.Errorf("%s: %w", p, err)
			}
			items = append(items, releases.Item{Signed: s, Release: r})
		}
		f, err := os.Create(*out)
		if err != nil {
			return err
		}
		err = releases.WriteBundle(f, items, func(f releases.File) string { return filepath.Join(*dir, f.Name) })
		if err = errors.Join(err, f.Close()); err != nil {
			return err
		}
		return check(*out)
	case "check":
		return check(fs.Arg(0))
	}
	return errors.New("use keygen, sign, bundle or check")
}

func check(path string) error {
	b, err := releases.OpenBundle(path, releases.Keys())
	if err != nil {
		return err
	}
	defer b.Close()
	tmp, err := os.MkdirTemp("", "release")
	if err != nil {
		return err
	}
	defer os.RemoveAll(tmp)
	for _, it := range b.Items {
		r := it.Release
		fmt.Printf("%s %s (%d, %s), signature is good\n", r.Product, r.Version, r.Code, r.Edition)
		for _, f := range r.Files {
			if err := b.Extract(f, filepath.Join(tmp, "f")); err != nil {
				return fmt.Errorf("%s: %w", f.Name, err)
			}
			fmt.Printf("  %s, %d bytes, matches\n", f.Name, f.Size)
		}
	}
	return nil
}
