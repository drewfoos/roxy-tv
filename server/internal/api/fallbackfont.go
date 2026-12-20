package api

import (
	"net/http"
	"strings"
)

// fallbackFont is a font a system may have, where Linux distributions put it, with the
// family name inside it.
type fallbackFont struct{ path, family string }

// fallbackFonts are, for each script the web's subtitle renderer has no letters for (its
// one font is Liberation Sans), fonts that draw it. The first one there is what GET
// /v1/subtitles/fallback-font?script= serves. The server's image installs the first of
// each, and no font is in the repository:
//   - cjk (Chinese, Japanese, Korean): Debian's fonts-droid-fallback, Apache 2.0: of its
//     two files the 3.4 MB one, which has every Hangul syllable (the "Full" one has 3 of
//     11,172);
//   - arab (Arabic) and thai (Thai): Debian's fonts-noto-ui-core, OFL 1.1: Noto Sans
//     Arabic UI (270 KB) and Noto Sans Thai UI (40 KB). Plain subtitles in these were
//     drawn as boxes (97 Arabic and 95 Thai tracks here).
//
// A variable so tests can point it elsewhere.
var fallbackFonts = map[string][]fallbackFont{
	"cjk": {
		{"/usr/share/fonts-droid-fallback/truetype/DroidSansFallback.ttf", "Droid Sans Fallback"},
		{"/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc", "Noto Sans CJK JP"},
		{"/usr/share/fonts/noto-cjk/NotoSansCJK-Regular.ttc", "Noto Sans CJK JP"},
		{"/usr/share/fonts/truetype/wqy/wqy-microhei.ttc", "WenQuanYi Micro Hei"},
	},
	"arab": {
		{"/usr/share/fonts/truetype/noto/NotoSansArabicUI-Regular.ttf", "Noto Sans Arabic UI"},
		{"/usr/share/fonts/truetype/noto/NotoSansArabic-Regular.ttf", "Noto Sans Arabic"},
		{"/usr/share/fonts/noto/NotoSansArabic-Regular.ttf", "Noto Sans Arabic"},
		{"/usr/share/fonts/opentype/fonts-hosny-amiri/Amiri-Regular.ttf", "Amiri"},
	},
	"thai": {
		{"/usr/share/fonts/truetype/noto/NotoSansThaiUI-Regular.ttf", "Noto Sans Thai UI"},
		{"/usr/share/fonts/truetype/noto/NotoSansThai-Regular.ttf", "Noto Sans Thai"},
		{"/usr/share/fonts/noto/NotoSansThai-Regular.ttf", "Noto Sans Thai"},
		{"/usr/share/fonts/truetype/tlwg/Loma.ttf", "Loma"},
	},
}

// maxFallbackFont: a CJK font is 4 to 20 MB; a file past this is not one of them.
const maxFallbackFont = 64 << 20

// GET /v1/subtitles/fallback-font?script=cjk|arab|thai: a font for the letters a
// subtitle's own fonts do not have, for the web's subtitle renderer (libass in the
// browser has only the fonts it is handed, and drew a Japanese, an Arabic and a Thai line
// as boxes; the app's mpv has the system's). No script is cjk (what it served alone
// before). Its family name is in X-Roxy-Font-Family: the renderer is told to fall back to
// it by that name. 404 when this system has none for the script, 400 for a script it
// does not know.
func (s *Server) subtitleFallbackFont(w http.ResponseWriter, r *http.Request) {
	script := r.URL.Query().Get("script")
	if script == "" {
		script = "cjk"
	}
	fonts, known := fallbackFonts[script]
	if !known {
		writeError(w, 400, "no such script: cjk, arab or thai")
		return
	}
	for _, c := range fonts {
		if serveFont(w, r, []string{c.path}, c.family) {
			return
		}
	}
	writeError(w, 404, "this server has no fallback font for "+script)
}

// serveFont sends the first of paths that is a font (see openFont), its family name in
// X-Roxy-Font-Family; false, with nothing sent, when none is.
func serveFont(w http.ResponseWriter, r *http.Request, paths []string, family string) bool {
	f, fi := openFont(paths)
	if f == nil {
		return false
	}
	defer f.Close()
	kind := "font/ttf"
	switch {
	case strings.HasSuffix(f.Name(), ".ttc"):
		kind = "font/collection"
	case strings.HasSuffix(f.Name(), ".otf"):
		kind = "font/otf"
	}
	h := w.Header()
	h.Set("Content-Type", kind)
	h.Set("X-Roxy-Font-Family", family)
	h.Set("X-Content-Type-Options", "nosniff")
	h.Set("Content-Security-Policy", "default-src 'none'; sandbox")
	h.Set("Cache-Control", "private, max-age=86400")
	http.ServeContent(w, r, "", fi.ModTime(), f)
	return true
}
