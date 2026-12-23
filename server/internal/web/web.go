// Package web serves Roxy Web, the browser client, from the server binary. apps/web
// builds into dist/ here (git-ignored apart from .keep) and go:embed packs it in, so one
// binary carries the API and the UI. Without a build the root answers with a short note
// instead of a blank page.
package web

import (
	"bytes"
	"compress/gzip"
	"embed"
	"io/fs"
	"net/http"
	"path"
	"strconv"
	"strings"
	"sync"
)

//go:embed all:dist
var dist embed.FS

// CSP is Roxy Web's Content-Security-Policy. Scripts only from Roxy itself (plus
// WebAssembly for jassub's libass); images also from https hosts (TMDB, AniList and
// fanart.tv art in Discover and the art picker); connect-src allows any http(s) origin
// because "Change server" probes another Roxy's /v1/system/info, which may be on any
// LAN address. No framing, no <base> or form posts elsewhere.
const CSP = "default-src 'self'; " +
	"script-src 'self' 'wasm-unsafe-eval'; " +
	"worker-src 'self' blob:; " +
	"style-src 'self' 'unsafe-inline'; " +
	"img-src 'self' data: blob: https:; " +
	"media-src 'self' blob:; " +
	"font-src 'self' data: blob:; " +
	"connect-src 'self' http: https:; " +
	"object-src 'none'; " +
	"frame-ancestors 'none'; " +
	"base-uri 'self'; " +
	"form-action 'self'"

// Every file, the subtitle worker's included, is served under CSP: nothing of Roxy
// evaluates text as code. (jassub 1's worker had a policy of its own with 'unsafe-eval':
// its libass glue built functions with new Function. jassub 2's builds none.)

// Handler serves the built app: real files as they are (hashed assets with a long
// cache), a missing file under /assets/ as 404, anything else as index.html so the
// client-side router owns the URL. API paths never reach it (the /v1 router answers
// them, found or not).
func Handler() http.Handler {
	sub, err := fs.Sub(dist, "dist")
	if err != nil {
		panic(err)
	}
	return handlerFor(sub)
}

// handlerFor is Handler over any build folder (the tests bring their own).
func handlerFor(sub fs.FS) http.Handler {
	files := http.FS(sub)
	fileServer := http.FileServer(files)
	_, statErr := fs.Stat(sub, "index.html")
	haveIndex := statErr == nil
	var zipped sync.Map // path -> []byte, the file gzipped (a build's files never change)
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Security-Policy", CSP)
		w.Header().Set("X-Content-Type-Options", "nosniff")
		p := path.Clean("/" + r.URL.Path)
		// A client of another server (its token headers say so): Roxy is not that server.
		if foreignClient(r) {
			notRoxy(w)
			return
		}
		if r.Method != http.MethodGet && r.Method != http.MethodHead {
			http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
			return
		}
		if !haveIndex {
			// A server built without the web answers another server's client as one with it
			// does (below): a program asking a path that is not "/" is not a page load. (CI's
			// Go jobs build without the web; the rule held only where the web was built.)
			if p != "/" && !asksForPage(r.Header.Get("Accept")) {
				notRoxy(w)
				return
			}
			w.Header().Set("Content-Type", "text/plain; charset=utf-8")
			http.Error(w, "Roxy Server is running. Roxy Web is not built into this binary: run `npm run build` in apps/web, then rebuild the server.", http.StatusNotFound)
			return
		}
		if p != "/" {
			if f, err := sub.Open(strings.TrimPrefix(p, "/")); err == nil {
				if st, err := f.Stat(); err == nil && !st.IsDir() {
					f.Close()
					if strings.HasPrefix(p, "/assets/") {
						w.Header().Set("Cache-Control", "public, max-age=31536000, immutable")
					}
					if serveGzipped(w, r, sub, p, &zipped) {
						return
					}
					fileServer.ServeHTTP(w, r)
					return
				}
				f.Close()
			}
		}
		if p == "/assets" || strings.HasPrefix(p, "/assets/") {
			// A built file that is not in this build: a tab left open across an update
			// asking for the old build's script or style. Answering with the shell (200,
			// text/html) gave the browser a page where it wanted a script, which fails
			// with a baffling error and, behind a cache, can be kept; a plain 404 lets
			// the app see the chunk is gone.
			w.Header().Set("Cache-Control", "no-store")
			http.Error(w, "not found", http.StatusNotFound)
			return
		}
		// Not a route of the app: a dotfile (/.git/HEAD, /.env) or a file by name
		// (/roxy.db, /backup.zip, /index.html.map). No route has a dot in its last part
		// or a part that starts with one. The shell answered these with 200, which is
		// not a leak (it is the same page every time) but tells every scanner, and
		// anyone checking by status, that the file is there.
		if looksLikeFile(p) {
			w.Header().Set("Cache-Control", "no-store")
			http.Error(w, "not found", http.StatusNotFound)
			return
		}
		// Not a page load: a browser asks for every page it opens with text/html in Accept
		// (a link followed, an address typed, a reload, a deep link from the TV's QR code).
		// What else asks for a path that is neither a file of the build nor an API route is
		// a program that takes Roxy for another server: Sonarr's or Radarr's "Emby /
		// Jellyfin" connection (GET /System/Configuration is its whole Test), a Jellyfin
		// app (/System/Info/Public), Lidarr's or a Subsonic app's /rest/ping, a Plex or Kodi
		// tool. The page with 200 told each of them it had found its server: the arr's
		// Test passed, and every import after it failed where only the arr's log said so.
		// "/" itself stays the page for anyone: it is no other server's API, and a monitor
		// pointed at a server's front door reads it.
		if p != "/" && !asksForPage(r.Header.Get("Accept")) {
			notRoxy(w)
			return
		}
		// A route of the app (/series/abc, /watch/xyz): the shell, never cached. What the
		// same address answers depends on Accept, which a cache must know.
		w.Header().Set("Cache-Control", "no-cache")
		w.Header().Add("Vary", "Accept")
		r.URL.Path = "/"
		fileServer.ServeHTTP(w, r)
	})
}

// foreignClient: the request carries another media server's credential, which no
// browser and no Roxy client sends to a page: Jellyfin's and Emby's token headers (the
// arr apps' "Emby / Jellyfin" connection sends X-MediaBrowser-Token), their
// "MediaBrowser" / "Emby" Authorization scheme, or Plex's token.
func foreignClient(r *http.Request) bool {
	for _, h := range []string{"X-Emby-Token", "X-MediaBrowser-Token", "X-Emby-Authorization", "X-Plex-Token"} {
		if r.Header.Get(h) != "" {
			return true
		}
	}
	if r.URL.Query().Get("X-Plex-Token") != "" {
		return true
	}
	scheme, _, _ := strings.Cut(strings.TrimSpace(r.Header.Get("Authorization")), " ")
	return strings.EqualFold(scheme, "MediaBrowser") || strings.EqualFold(scheme, "Emby")
}

// asksForPage: the Accept header names an HTML page (text/html or XHTML) and does not
// refuse it (q=0). "*/*" alone is not a page: it is what programs send.
func asksForPage(accept string) bool {
	for _, part := range strings.Split(accept, ",") {
		name, params, _ := strings.Cut(strings.TrimSpace(part), ";")
		name = strings.TrimSpace(name)
		if strings.EqualFold(name, "text/html") || strings.EqualFold(name, "application/xhtml+xml") {
			if !refused(params) {
				return true
			}
		}
	}
	return false
}

// refused: a media range's parameters give it q=0.
func refused(params string) bool {
	for _, p := range strings.Split(params, ";") {
		k, v, _ := strings.Cut(strings.TrimSpace(p), "=")
		if strings.EqualFold(strings.TrimSpace(k), "q") {
			q, err := strconv.ParseFloat(strings.TrimSpace(v), 64)
			return err == nil && q <= 0
		}
	}
	return false
}

// notRoxyAnswer is what a program that took Roxy for another server is told, as JSON
// like the API's own refusals: what Roxy is not, and where Sonarr and Radarr go instead.
var notRoxyAnswer = []byte(`{"error":"No such address. Roxy is not a Jellyfin, Emby, Plex, Kodi or Subsonic server: its API is under /v1. Sonarr and Radarr tell Roxy about imports through a Webhook connection to /v1/webhooks/sonarr or /v1/webhooks/radarr (docs/api/arr-webhooks.md).","code":"not_found"}` + "\n")

// notRoxy answers 404 with notRoxyAnswer, kept by no cache (the same address is a page
// for a browser).
func notRoxy(w http.ResponseWriter) {
	h := w.Header()
	h.Set("Content-Type", "application/json; charset=utf-8")
	h.Set("Cache-Control", "no-store")
	h.Add("Vary", "Accept")
	h.Set("Content-Length", strconv.Itoa(len(notRoxyAnswer)))
	w.WriteHeader(http.StatusNotFound)
	_, _ = w.Write(notRoxyAnswer)
}

// gzipTypes are the built files worth compressing, with the type each is sent as. The
// app's script went out as 509 kB where 158 kB would do, on every deploy and over
// whatever link the browser is on; fonts and images are compressed already.
var gzipTypes = map[string]string{
	".js":   "text/javascript; charset=utf-8",
	".css":  "text/css; charset=utf-8",
	".html": "text/html; charset=utf-8",
	".svg":  "image/svg+xml",
	".json": "application/json",
	".wasm": "application/wasm",
}

// serveGzipped answers with the file gzipped when the browser takes gzip and asked for
// the whole file. Each file is compressed once and kept. False: nothing was written,
// and the file goes out as it is.
func serveGzipped(w http.ResponseWriter, r *http.Request, sub fs.FS, p string, cache *sync.Map) bool {
	ctype, ok := gzipTypes[path.Ext(p)]
	if !ok {
		return false
	}
	w.Header().Add("Vary", "Accept-Encoding")
	if r.Header.Get("Range") != "" || !AcceptsGzip(r.Header.Get("Accept-Encoding")) {
		return false
	}
	body, ok := cache.Load(p)
	if !ok {
		raw, err := fs.ReadFile(sub, strings.TrimPrefix(p, "/"))
		if err != nil || len(raw) < 1024 {
			return false
		}
		var buf bytes.Buffer
		zw, _ := gzip.NewWriterLevel(&buf, gzip.BestCompression)
		if _, err := zw.Write(raw); err != nil || zw.Close() != nil || buf.Len() >= len(raw) {
			return false
		}
		body, _ = cache.LoadOrStore(p, buf.Bytes())
	}
	b := body.([]byte)
	w.Header().Set("Content-Type", ctype)
	w.Header().Set("Content-Encoding", "gzip")
	w.Header().Set("Content-Length", strconv.Itoa(len(b)))
	w.WriteHeader(http.StatusOK)
	if r.Method != http.MethodHead {
		_, _ = w.Write(b)
	}
	return true
}

// AcceptsGzip: the Accept-Encoding header names gzip and does not refuse it (q=0).
func AcceptsGzip(header string) bool {
	for _, part := range strings.Split(header, ",") {
		name, params, _ := strings.Cut(strings.TrimSpace(part), ";")
		if strings.EqualFold(strings.TrimSpace(name), "gzip") {
			q := strings.TrimSpace(params)
			return q != "q=0" && q != "q=0.0" && q != "q=0.00" && q != "q=0.000"
		}
	}
	return false
}

// looksLikeFile: the cleaned path names a file and not a page of the app: a part that
// starts with a dot, or a last part with a dot in it.
func looksLikeFile(p string) bool {
	parts := strings.Split(strings.Trim(p, "/"), "/")
	for _, part := range parts {
		if strings.HasPrefix(part, ".") {
			return true
		}
	}
	return strings.Contains(parts[len(parts)-1], ".")
}
