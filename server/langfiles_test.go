package main

import (
	"encoding/json"
	"io/fs"
	"regexp"
	"slices"
	"strings"
	"testing"

	"golang.org/x/net/html"
)

var (
	quoted  = `("(?:[^"\\\n]|\\.)*")`
	callOne = regexp.MustCompile(`\bt\(` + quoted)
	callTwo = regexp.MustCompile(`\btn\((?:[^"\n]*?), ` + quoted + `, ` + quoted)
	letters = regexp.MustCompile(`[A-Za-z]`)
	holes   = regexp.MustCompile(`\{\d\}`)
	// Shown as they are in every language
	same = []string{"Lockdown Chat", "Wi-Fi", "%AUTHOR%", "XXXX-XXXX-XXXX-XXXX"}
)

// pageTexts collects what the pages show: the calls in the scripts and the words in the HTML.
func pageTexts(t *testing.T) (plain, counted map[string]bool, source string) {
	plain, counted = map[string]bool{}, map[string]bool{}
	unquote := func(s string) string {
		var out string
		if err := json.Unmarshal([]byte(s), &out); err != nil {
			t.Fatal(s, err)
		}
		return out
	}
	files, _ := fs.Glob(webFS, "web/*.js")
	for _, f := range files {
		raw, _ := webFS.ReadFile(f)
		source += string(raw)
		for _, m := range callOne.FindAllStringSubmatch(string(raw), -1) {
			plain[unquote(m[1])] = true
		}
		for _, m := range callTwo.FindAllStringSubmatch(string(raw), -1) {
			counted[unquote(m[2])] = true
		}
	}
	files, _ = fs.Glob(webFS, "web/*.html")
	for _, f := range files {
		raw, _ := webFS.ReadFile(f)
		z := html.NewTokenizer(strings.NewReader(string(raw)))
		skip := ""
		for {
			kind := z.Next()
			if kind == html.ErrorToken {
				break
			}
			tok := z.Token()
			switch kind {
			case html.StartTagToken, html.SelfClosingTagToken:
				if tok.Data == "script" || tok.Data == "style" {
					skip = tok.Data
				}
				for _, a := range tok.Attr {
					if slices.Contains([]string{"placeholder", "aria-label", "alt"}, a.Key) && letters.MatchString(a.Val) {
						plain[a.Val] = true
					}
				}
			case html.EndTagToken:
				if tok.Data == skip {
					skip = ""
				}
			case html.TextToken:
				if s := strings.TrimSpace(tok.Data); skip == "" && letters.MatchString(s) {
					plain[s] = true
				}
			}
		}
	}
	return plain, counted, source
}

// TestLanguageFiles finds texts that a language lacks, texts that no page shows any more, and lost {0} marks.
func TestLanguageFiles(t *testing.T) {
	sub, _ := fs.Sub(webFS, "web")
	list, err := loadLanguages(sub)
	if err != nil {
		t.Fatal(err)
	}
	plain, counted, source := pageTexts(t)
	if len(plain) < 900 || len(counted) < 10 {
		t.Fatal("the texts of the pages were not found", len(plain), len(counted))
	}
	marks := func(s string) string {
		m := holes.FindAllString(s, -1)
		slices.Sort(m)
		return strings.Join(slices.Compact(m), "")
	}
	for _, l := range list[1:] {
		for k := range plain {
			if l.Text[k] == "" && !slices.Contains(same, k) {
				t.Errorf("%s lacks %q", l.Code, k)
			}
		}
		for k := range counted {
			for _, form := range []string{"one", "other"} {
				if l.Text[k+"|"+form] == "" {
					t.Errorf("%s lacks %q", l.Code, k+"|"+form)
				}
			}
		}
		for k, v := range l.Text {
			base, form, many := strings.Cut(k, "|")
			if many && (!counted[base] || !slices.Contains([]string{"zero", "one", "two", "few", "many", "other"}, form)) {
				t.Errorf("%s: %q is not a counted text", l.Code, k)
			}
			js, _ := json.Marshal(base)
			if !plain[base] && !counted[base] && !strings.Contains(source, strings.Trim(string(js), `"`)) && !strings.Contains(source, base) && !slices.Contains(goTexts, base) {
				t.Errorf("%s: no page shows %q", l.Code, k)
			}
			// One, two and none can be said in words
			if want, got := marks(base), marks(v); want != got && !(many && form != "few" && form != "many" && form != "other" && got == strings.ReplaceAll(want, "{0}", "")) {
				t.Errorf("%s: %q has %q, want %q", l.Code, k, got, want)
			}
		}
	}
}

// goTexts are shown by the program itself, not by a page.
var goTexts = []string{errOldLocked.Error()}
