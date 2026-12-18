package api

import (
	"net/http"
	"os"
	"strings"
)

// fallbackFonts are fonts a system may have that draw Chinese, Japanese and Korean, where
// Linux distributions put them, each with the family name inside it. The first one there
// is what GET /v1/subtitles/fallback-font serves. The server's image installs the first
// (Debian's fonts-droid-fallback, Apache 2.0: of its two files the 3.4 MB one, which has
// every Hangul syllable; the "Full" one has 3 of 11,172); no font is in the repository. A
// variable so tests can point it elsewhere.
var fallbackFonts = []struct{ path, family string }{
	{"/usr/share/fonts-droid-fallback/truetype/DroidSansFallback.ttf", "Droid Sans Fallback"},
	{"/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc", "Noto Sans CJK JP"},
	{"/usr/share/fonts/noto-cjk/NotoSansCJK-Regular.ttc", "Noto Sans CJK JP"},
	{"/usr/share/fonts/truetype/wqy/wqy-microhei.ttc", "WenQuanYi Micro Hei"},
}

// maxFallbackFont: a CJK font is 4 to 20 MB; a file past this is not one of them.
const maxFallbackFont = 64 << 20

// GET /v1/subtitles/fallback-font: a font for the letters a subtitle's own fonts do not
// have, Chinese, Japanese and Korean, for the web's subtitle renderer (libass in the
// browser has only the fonts it is handed, and drew a Japanese line as boxes; the app's
// mpv has its own). Its family name is in X-Roxy-Font-Family: the renderer is told to fall
// back to it by that name. 404 when this system has none.
func (s *Server) subtitleFallbackFont(w http.ResponseWriter, r *http.Request) {
	for _, c := range fallbackFonts {
		f, err := os.Open(c.path)
		if err != nil {
			continue
		}
		fi, err := f.Stat()
		// Checked of the file that was opened: a regular file, of a font's size, that
		// begins as a font.
		if err != nil || !fi.Mode().IsRegular() || fi.Size() > maxFallbackFont || !fontStart(f) {
			f.Close()
			continue
		}
		defer f.Close()
		kind := "font/ttf"
		if strings.HasSuffix(c.path, ".ttc") {
			kind = "font/collection"
		}
		h := w.Header()
		h.Set("Content-Type", kind)
		h.Set("X-Roxy-Font-Family", c.family)
		h.Set("X-Content-Type-Options", "nosniff")
		h.Set("Content-Security-Policy", "default-src 'none'; sandbox")
		h.Set("Cache-Control", "private, max-age=86400")
		http.ServeContent(w, r, "", fi.ModTime(), f)
		return
	}
	writeError(w, 404, "this server has no fallback font")
}
