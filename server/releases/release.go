// Package releases is the format of a signed update, shared by the server and by the tool that makes updates.
//
// The owner's key signs a short description that has the size and SHA-256 of every file. A file is used
// only if it matches the description, so it does not matter who passed it on.
package releases

import (
	"archive/tar"
	"archive/zip"
	"compress/gzip"
	"crypto/ed25519"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"regexp"
	"strconv"
	"strings"
	"unicode/utf8"
)

const (
	Android  = "android"
	Server   = "server"
	Messages = "messages" // the program for the person at a computer

	context     = "LDC1-release\n" // so that this key's signature can never be taken for anything else
	manifestExt = ".release.json"
	MaxSigned   = 64 << 10
	maxFile     = 200 << 20
	maxFiles    = 20
	maxNotes    = 2000
)

var (
	ErrFormat    = errors.New("not_update")
	ErrSignature = errors.New("bad_signature")
)

type File struct {
	Name   string `json:"name"`
	System string `json:"system,omitempty"` // Go's names, for programs of computers
	Arch   string `json:"arch,omitempty"`
	Size   int64  `json:"size"`
	SHA256 string `json:"sha256"`
}

type Release struct {
	Product string `json:"product"`
	Edition string `json:"edition"` // a build takes updates of its own edition only
	Version string `json:"version"`
	Code    int64  `json:"code"` // grows with every release; Android's versionCode, or CodeOf(version) for the programs of computers
	At      int64  `json:"at"`   // for display only
	Notes   string `json:"notes,omitempty"`
	Files   []File `json:"files"`
}

// Signed carries the exact bytes that were signed, so nobody has to rebuild them.
type Signed struct {
	Release []byte `json:"release"`
	Sig     []byte `json:"sig"`
}

var (
	nameRe    = regexp.MustCompile(`^[a-z0-9][a-z0-9._-]{0,79}$`)
	hashRe    = regexp.MustCompile(`^[0-9a-f]{64}$`)
	editionRe = regexp.MustCompile(`^[a-z0-9-]{1,20}$`)
	versionRe = regexp.MustCompile(`^(\d{1,3})\.(\d{1,3})\.(\d{1,3})$`)
)

// IsHash tells whether a text from outside is safe to use as the name of a stored file.
func IsHash(s string) bool { return hashRe.MatchString(s) }

// CodeOf orders versions: 1.2.3 gives 1002003. It gives 0 for anything else.
func CodeOf(version string) int64 {
	m := versionRe.FindStringSubmatch(version)
	if m == nil {
		return 0
	}
	code := int64(0)
	for _, p := range m[1:] {
		n, _ := strconv.ParseInt(p, 10, 64)
		code = code*1000 + n
	}
	return code
}

func (r Release) check() error {
	if r.Product != Android && r.Product != Server && r.Product != Messages || !editionRe.MatchString(r.Edition) || r.Code < 1 || CodeOf(r.Version) == 0 ||
		r.Product != Android && r.Code != CodeOf(r.Version) || len(r.Notes) > maxNotes || !utf8.ValidString(r.Notes) ||
		len(r.Files) < 1 || len(r.Files) > maxFiles || r.Product == Android && len(r.Files) != 1 {
		return ErrFormat
	}
	seen := map[string]bool{}
	for _, f := range r.Files {
		if !nameRe.MatchString(f.Name) || strings.HasSuffix(f.Name, manifestExt) || !hashRe.MatchString(f.SHA256) || f.Size < 1 || f.Size > maxFile || seen[f.Name] || seen[f.SHA256] {
			return ErrFormat
		}
		seen[f.Name], seen[f.SHA256] = true, true
	}
	return nil
}

// For gives the program for one kind of computer.
func (r Release) For(system, arch string) (File, bool) {
	for _, f := range r.Files {
		if f.System == system && f.Arch == arch {
			return f, true
		}
	}
	return File{}, false
}

// Sign describes and signs a release.
func Sign(r Release, key ed25519.PrivateKey) (Signed, error) {
	if err := r.check(); err != nil {
		return Signed{}, err
	}
	raw, err := json.Marshal(r)
	if err != nil {
		return Signed{}, err
	}
	return Signed{raw, ed25519.Sign(key, append([]byte(context), raw...))}, nil
}

// Open checks the signature before it reads anything else.
func Open(s Signed, keys []ed25519.PublicKey) (r Release, err error) {
	if len(s.Release) > MaxSigned || len(s.Sig) != ed25519.SignatureSize {
		return r, ErrFormat
	}
	msg, ok := append([]byte(context), s.Release...), false
	for _, k := range keys {
		ok = ok || ed25519.Verify(k, msg, s.Sig)
	}
	if !ok {
		return r, ErrSignature
	}
	if json.Unmarshal(s.Release, &r) != nil {
		return Release{}, ErrFormat
	}
	return r, r.check()
}

// Check reads a whole file and compares it with its description.
func (f File) Check(path string) error {
	in, err := os.Open(path)
	if err != nil {
		return err
	}
	defer in.Close()
	h := sha256.New()
	n, err := io.Copy(h, io.LimitReader(in, f.Size+1))
	if err != nil {
		return err
	}
	if n != f.Size || hex.EncodeToString(h.Sum(nil)) != f.SHA256 {
		return ErrSignature
	}
	return nil
}

// Item is one release inside an update file.
type Item struct {
	Signed  Signed
	Release Release
}

// Bundle is an update file that a person can carry on a USB stick: a zip with one or more releases.
type Bundle struct {
	Items []Item
	zip   *zip.ReadCloser
}

func OpenBundle(path string, keys []ed25519.PublicKey) (*Bundle, error) {
	z, err := zip.OpenReader(path)
	if err != nil {
		return nil, ErrFormat
	}
	b := &Bundle{zip: z}
	for _, f := range z.File {
		if !strings.HasSuffix(f.Name, manifestExt) {
			continue
		}
		var s Signed
		in, err := f.Open()
		if err == nil {
			err = json.NewDecoder(io.LimitReader(in, 2*MaxSigned)).Decode(&s)
			in.Close()
		}
		if err != nil || len(b.Items) == 4 {
			z.Close()
			return nil, ErrFormat
		}
		r, err := Open(s, keys)
		if err != nil {
			z.Close()
			return nil, err
		}
		b.Items = append(b.Items, Item{s, r})
	}
	if len(b.Items) == 0 {
		z.Close()
		return nil, ErrFormat
	}
	return b, nil
}

func (b *Bundle) Close() error { return b.zip.Close() }

// Extract writes one file and checks it.
func (b *Bundle) Extract(f File, to string) error {
	for _, z := range b.zip.File {
		if z.Name != f.Name {
			continue
		}
		in, err := z.Open()
		if err != nil {
			return ErrFormat
		}
		defer in.Close()
		return f.write(in, to)
	}
	return ErrFormat
}

func (f File) write(in io.Reader, to string) error {
	out, err := os.OpenFile(to, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, 0o600)
	if err != nil {
		return err
	}
	_, err = io.Copy(out, io.LimitReader(in, f.Size+1))
	if err == nil {
		err = out.Sync()
	}
	if cerr := out.Close(); err == nil {
		err = cerr
	}
	if err == nil {
		err = f.Check(to)
	}
	if err != nil {
		os.Remove(to)
	}
	return err
}

// WriteBundle packs releases. path finds the content of a file.
func WriteBundle(w io.Writer, items []Item, path func(File) string) error {
	z := zip.NewWriter(w)
	for _, it := range items {
		raw, err := json.Marshal(it.Signed)
		if err != nil {
			return err
		}
		out, err := z.Create(it.Release.Product + manifestExt)
		if err == nil {
			_, err = out.Write(raw)
		}
		if err != nil {
			return err
		}
		for _, f := range it.Release.Files {
			in, err := os.Open(path(f))
			if err != nil {
				return err
			}
			// The files are compressed already.
			out, err := z.CreateHeader(&zip.FileHeader{Name: f.Name, Method: zip.Store})
			if err == nil {
				_, err = io.Copy(out, in)
			}
			in.Close()
			if err != nil {
				return err
			}
		}
	}
	return z.Close()
}

// Program copies the program out of a downloaded .zip or .tar.gz, which holds just that.
func Program(archive, name string, out io.Writer) error {
	copyOut := func(in io.Reader) error {
		n, err := io.Copy(out, io.LimitReader(in, maxFile+1))
		if err == nil && (n == 0 || n > maxFile) {
			err = ErrFormat
		}
		return err
	}
	if strings.HasSuffix(name, ".zip") {
		z, err := zip.OpenReader(archive)
		if err != nil {
			return err
		}
		defer z.Close()
		if len(z.File) != 1 {
			return fmt.Errorf("%w: %d files", ErrFormat, len(z.File))
		}
		in, err := z.File[0].Open()
		if err != nil {
			return err
		}
		defer in.Close()
		return copyOut(in)
	}
	in, err := os.Open(archive)
	if err != nil {
		return err
	}
	defer in.Close()
	g, err := gzip.NewReader(in)
	if err != nil {
		return err
	}
	t := tar.NewReader(g)
	h, err := t.Next()
	if err != nil {
		return err
	}
	if h.Typeflag != tar.TypeReg {
		return ErrFormat
	}
	return copyOut(t)
}
