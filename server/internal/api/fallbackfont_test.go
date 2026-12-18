package api

import (
	"net/http"
	"os"
	"path/filepath"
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
	fallbackFonts = []struct{ path, family string }{
		{filepath.Join(dir, "missing.ttf"), "Missing"}, {notFont, "Not A Font"}, {dir, "A Folder"}, {font, "Droid Sans Fallback"}, {other, "Other"},
	}
	s := &Server{}
	rec := get(http.HandlerFunc(s.subtitleFallbackFont), "/v1/subtitles/fallback-font")
	if rec.Code != 200 || rec.Body.String() != "\x00\x01\x00\x00 the CJK font" {
		t.Fatalf("%d %q", rec.Code, rec.Body.String())
	}
	h := rec.Header()
	if h.Get("X-Roxy-Font-Family") != "Droid Sans Fallback" || h.Get("Content-Type") != "font/ttf" || h.Get("X-Content-Type-Options") != "nosniff" {
		t.Errorf("headers %v", h)
	}
	fallbackFonts = fallbackFonts[:3]
	if rec := get(http.HandlerFunc(s.subtitleFallbackFont), "/v1/subtitles/fallback-font"); rec.Code != 404 {
		t.Errorf("with no font: %d %q", rec.Code, rec.Body.String())
	}
}
