package main

import (
	"encoding/json"
	"io/fs"
	"net/http"
	"path"
	"slices"
	"strings"
)

// Language is one file web/lang/<code>.json. English is the base text and also the key, so it has no
// file, and a text that a file lacks is shown in English.
type Language struct {
	Code string            `json:"code"`
	Name string            `json:"name"` // in the language itself
	Dir  string            `json:"dir"`  // ltr | rtl
	Text map[string]string `json:"text,omitempty"`
}

func loadLanguages(web fs.FS) ([]Language, error) {
	list := []Language{{Code: "en", Name: "English", Dir: "ltr"}}
	files, err := fs.Glob(web, "lang/*.json")
	if err != nil {
		return nil, err
	}
	for _, f := range files {
		raw, err := fs.ReadFile(web, f)
		if err != nil {
			return nil, err
		}
		var l Language
		if err := json.Unmarshal(raw, &l); err != nil {
			return nil, &fs.PathError{Op: "read", Path: f, Err: err}
		}
		l.Code = strings.TrimSuffix(path.Base(f), ".json")
		if l.Dir != "rtl" {
			l.Dir = "ltr"
		}
		if l.Name == "" {
			l.Name = l.Code
		}
		list = append(list, l)
	}
	return list, nil
}

// pickLanguage follows the choice made on the page, then the browser's own order, then English.
func pickLanguage(list []Language, r *http.Request) Language {
	find := func(code string) int {
		return slices.IndexFunc(list, func(l Language) bool { return strings.EqualFold(l.Code, code) })
	}
	if c, err := r.Cookie("ldc_lang"); err == nil {
		if i := find(c.Value); i >= 0 {
			return list[i]
		}
	}
	for _, part := range strings.Split(r.Header.Get("Accept-Language"), ",") {
		code, _, _ := strings.Cut(part, ";")
		code = strings.TrimSpace(code)
		// zh-Hant-TW is served by zh-Hant, then by zh.
		for code != "" {
			if i := find(code); i >= 0 {
				return list[i]
			}
			code = code[:max(strings.LastIndex(code, "-"), 0)]
		}
	}
	return list[0]
}

// langScript sends the names of all languages but the text of only one.
func langScript(web fs.FS, list []Language) http.HandlerFunc {
	names := make([]Language, len(list))
	for i, l := range list {
		l.Text = nil
		names[i] = l
	}
	return func(w http.ResponseWriter, r *http.Request) {
		l := pickLanguage(list, r)
		legal := "/legal/"
		if _, err := fs.Stat(web, "legal/"+l.Code+"/privacy.html"); err == nil {
			legal += l.Code + "/"
		}
		raw, _ := json.Marshal(map[string]any{"code": l.Code, "dir": l.Dir, "text": l.Text, "legal": legal, "all": names})
		w.Header().Set("Content-Type", "text/javascript; charset=utf-8")
		w.Write([]byte("\"use strict\";\nconst LANGUAGE = " + string(raw) + ";\n"))
	}
}
