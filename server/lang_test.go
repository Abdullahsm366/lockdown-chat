package main

import (
	"net/http/httptest"
	"strings"
	"testing"
	"testing/fstest"
)

func TestLanguages(t *testing.T) {
	web := fstest.MapFS{
		"lang/zh.json":          {Data: []byte(`{"name":"中文","text":{"Join":"加入"}}`)},
		"lang/pt-BR.json":       {Data: []byte(`{"name":"Português (Brasil)","dir":"ltr","text":{"Join":"Entrar </script>"}}`)},
		"lang/he.json":          {Data: []byte(`{"name":"Hebrew","dir":"rtl","text":{}}`)},
		"legal/he/privacy.html": {},
	}
	list, err := loadLanguages(web)
	if err != nil || len(list) != 4 {
		t.Fatal(list, err)
	}
	for _, c := range []struct{ accept, cookie, want string }{
		{"", "", "en"},
		{"zh-Hant-TW,en;q=0.8", "", "zh"},
		{"xx, pt-br;q=0.9, zh;q=0.1", "", "pt-BR"},
		{"en-GB,zh", "", "en"},
		{"zh", "he", "he"},
		{"zh", "../x", "zh"},
	} {
		r := httptest.NewRequest("GET", "/lang.js", nil)
		r.Header.Set("Accept-Language", c.accept)
		if c.cookie != "" {
			r.Header.Set("Cookie", "ldc_lang="+c.cookie)
		}
		if got := pickLanguage(list, r).Code; got != c.want {
			t.Errorf("%q with choice %q gave %s, want %s", c.accept, c.cookie, got, c.want)
		}
		w := httptest.NewRecorder()
		langScript(web, list)(w, r)
		if b := w.Body.String(); strings.Contains(b, "</script>") || strings.Contains(b, `"legal":"/legal/he/"`) != (c.want == "he") {
			t.Error(b)
		}
	}
	web["lang/bad.json"] = &fstest.MapFile{Data: []byte("{")}
	if _, err := loadLanguages(web); err == nil {
		t.Error("a broken language file was accepted")
	}
}
