package api

import (
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// The web's subtitle renderer is handed a font for Chinese, Japanese and Korean (it drew
// them as boxes): the first of the system's that is there and is a font, with its family
// name, which the renderer falls back to. None: 404.
func TestSubtitleFallbackFont(t *testing.T) {
	dir := t.TempDir()
	notFont := filepath.Join(dir, "not-a-font.ttf")
	font := filepath.Join(dir, "cjk.ttf")
	other := filepath.Join(dir, "other.ttc")
	for p, body := range map[string]string{notFont: "<html>", font: "\x00\x01\x00\x00 the CJK font", other: "ttcf another"} {
		if err := os.WriteFile(p, []byte(body), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	old := fallbackFonts
	t.Cleanup(func() { fallbackFonts = old })
	fallbackFonts = map[string][]fallbackFont{"cjk": {
		{filepath.Join(dir, "missing.ttf"), "Missing"}, {notFont, "Not A Font"}, {dir, "A Folder"}, {font, "Droid Sans Fallback"}, {other, "Other"},
	}}
	s := &Server{}
	rec := get(http.HandlerFunc(s.subtitleFallbackFont), "/v1/subtitles/fallback-font")
	if rec.Code != 200 || rec.Body.String() != "\x00\x01\x00\x00 the CJK font" {
		t.Fatalf("%d %q", rec.Code, rec.Body.String())
	}
	h := rec.Header()
	if h.Get("X-Roxy-Font-Family") != "Droid Sans Fallback" || h.Get("Content-Type") != "font/ttf" || h.Get("X-Content-Type-Options") != "nosniff" {
		t.Errorf("headers %v", h)
	}
	fallbackFonts["cjk"] = fallbackFonts["cjk"][:3]
	if rec := get(http.HandlerFunc(s.subtitleFallbackFont), "/v1/subtitles/fallback-font"); rec.Code != 404 {
		t.Errorf("with no font: %d %q", rec.Code, rec.Body.String())
	}
}

// Arabic and Thai were boxes too (the fallback stopped at CJK; 97 Arabic and 95 Thai
// plain tracks here): a font for each script, asked for by its name (script=arab|thai|cjk;
// none is cjk, as before). The image's are Noto Sans Arabic UI and Noto Sans Thai UI.
func TestSubtitleFallbackFontPerScript(t *testing.T) {
	dir := t.TempDir()
	put := func(name, body string) string {
		p := filepath.Join(dir, name)
		if err := os.WriteFile(p, []byte(body), 0o644); err != nil {
			t.Fatal(err)
		}
		return p
	}
	old := fallbackFonts
	t.Cleanup(func() { fallbackFonts = old })
	fallbackFonts = map[string][]fallbackFont{
		"cjk":  {{put("cjk.ttf", "\x00\x01\x00\x00 cjk"), "Droid Sans Fallback"}},
		"arab": {{filepath.Join(dir, "missing.ttf"), "Missing"}, {put("arab.ttf", "\x00\x01\x00\x00 arab"), "Noto Sans Arabic UI"}},
		"thai": {{put("thai.otf", "OTTO thai"), "Noto Sans Thai UI"}},
	}
	s := &Server{}
	for q, want := range map[string][2]string{
		"": {"Droid Sans Fallback", "cjk"}, "?script=cjk": {"Droid Sans Fallback", "cjk"},
		"?script=arab": {"Noto Sans Arabic UI", "arab"}, "?script=thai": {"Noto Sans Thai UI", "thai"},
	} {
		rec := get(http.HandlerFunc(s.subtitleFallbackFont), "/v1/subtitles/fallback-font"+q)
		if rec.Code != 200 || rec.Header().Get("X-Roxy-Font-Family") != want[0] || !strings.HasSuffix(rec.Body.String(), want[1]) {
			t.Errorf("%q: %d %q %q", q, rec.Code, rec.Header().Get("X-Roxy-Font-Family"), rec.Body.String())
		}
	}
	if ct := get(http.HandlerFunc(s.subtitleFallbackFont), "/v1/subtitles/fallback-font?script=thai").Header().Get("Content-Type"); ct != "font/otf" {
		t.Errorf("an OpenType font is sent as %q", ct)
	}
	for _, q := range []string{"?script=klingon", "?script=../etc", "?script=CJK"} {
		if rec := get(http.HandlerFunc(s.subtitleFallbackFont), "/v1/subtitles/fallback-font"+q); rec.Code != 400 {
			t.Errorf("%q: %d, want 400", q, rec.Code)
		}
	}
}
