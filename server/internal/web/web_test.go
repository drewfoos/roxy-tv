package web

import (
	"bytes"
	"compress/gzip"
	"io"
	"io/fs"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"testing/fstest"
)

// The repository carries no build (dist/ holds only .keep), so the handler must say so
// rather than serve a blank page; with a build present it serves index.html for app
// routes. Both branches are exercised: the first against the real embed, the second by
// checking the route-to-index rewrite logic through a request that names a real file.
func TestHandlerWithoutBuild(t *testing.T) {
	sub, _ := fs.Sub(dist, "dist")
	if _, err := fs.Stat(sub, "index.html"); err == nil {
		t.Skip("a web build is present; the no-build message is not testable here")
	}
	// A browser opening a page (it says text/html): a program asking the same address is
	// taken for another server's client and answered with 404 JSON (TestAnotherServersAPIIsNotFound).
	rec := httptest.NewRecorder()
	r := httptest.NewRequest(http.MethodGet, "/series/abc", nil)
	r.Header.Set("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
	Handler().ServeHTTP(rec, r)
	if rec.Code != http.StatusNotFound || !strings.Contains(rec.Body.String(), "npm run build") {
		t.Fatalf("want a 404 that explains the missing build, got %d %q", rec.Code, rec.Body.String())
	}
}

func TestHandlerRefusesWrites(t *testing.T) {
	rec := httptest.NewRecorder()
	Handler().ServeHTTP(rec, httptest.NewRequest(http.MethodPost, "/", nil))
	if rec.Code != http.StatusMethodNotAllowed {
		t.Fatalf("POST / should be 405, got %d", rec.Code)
	}
}

func TestHandlerSetsCSP(t *testing.T) {
	rec := httptest.NewRecorder()
	Handler().ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/", nil))
	csp := rec.Header().Get("Content-Security-Policy")
	for _, want := range []string{"default-src 'self'", "script-src 'self' 'wasm-unsafe-eval'", "frame-ancestors 'none'", "object-src 'none'"} {
		if !strings.Contains(csp, want) {
			t.Errorf("CSP %q lacks %q", csp, want)
		}
	}
}

// Nothing Roxy serves may evaluate text as code: not the page, and not the subtitle
// worker, which had a policy of its own with 'unsafe-eval' while jassub 1 was used.
func TestNothingMayEval(t *testing.T) {
	if strings.Contains(CSP, "'unsafe-eval'") {
		t.Fatalf("the page CSP must not allow eval: %q", CSP)
	}
	build := testBuild()
	build["assets/worker-Ab12Cd.js"] = &fstest.MapFile{Data: []byte("self.onmessage = () => {}")}
	build["assets/jassub-worker-Ab12Cd.js"] = &fstest.MapFile{Data: []byte("self.onmessage = () => {}")}
	h := handlerFor(build)
	for _, p := range []string{"/", "/assets/index-abc123.js", "/assets/worker-Ab12Cd.js", "/assets/jassub-worker-Ab12Cd.js"} {
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, p, nil))
		if csp := rec.Header().Get("Content-Security-Policy"); csp != CSP || strings.Contains(csp, "'unsafe-eval'") {
			t.Errorf("%s is served under %q, want the page's policy", p, csp)
		}
	}
}

func testBuild() fstest.MapFS {
	return fstest.MapFS{
		"index.html":             {Data: []byte("<!doctype html><title>Roxy</title>")},
		"favicon.svg":            {Data: []byte("<svg/>")},
		"assets/index-abc123.js": {Data: []byte("console.log(1)")},
	}
}

// A tab left open across an update asks for the old build's files. They were answered
// with the app's page (200, text/html), so the browser got a page where it wanted a
// script.
func TestAMissingBuiltFileIsNotFound(t *testing.T) {
	h := handlerFor(testBuild())
	for _, p := range []string{"/assets/index-old999.js", "/assets/chunk-old.css", "/assets/", "/assets/../assets/gone.js"} {
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, p, nil))
		if rec.Code != http.StatusNotFound {
			t.Errorf("GET %s = %d, want 404", p, rec.Code)
		}
		if strings.Contains(rec.Body.String(), "<title>Roxy</title>") {
			t.Errorf("GET %s was answered with the app's page", p)
		}
		if cc := rec.Header().Get("Cache-Control"); strings.Contains(cc, "immutable") || strings.Contains(cc, "max-age") {
			t.Errorf("GET %s: a missing file must not be cacheable (%q)", p, cc)
		}
	}
}

// What must not change: built files are served as they are, and the app's own routes
// (which are not files) get the page.
func TestBuiltFilesAndAppRoutesAreServed(t *testing.T) {
	h := handlerFor(testBuild())
	get := func(p string) *httptest.ResponseRecorder {
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, pageLoad(p))
		return rec
	}
	if rec := get("/assets/index-abc123.js"); rec.Code != http.StatusOK || rec.Body.String() != "console.log(1)" || !strings.Contains(rec.Header().Get("Cache-Control"), "immutable") {
		t.Errorf("built file: %d %q cache %q", rec.Code, rec.Body.String(), rec.Header().Get("Cache-Control"))
	}
	if rec := get("/favicon.svg"); rec.Code != http.StatusOK || rec.Body.String() != "<svg/>" {
		t.Errorf("favicon: %d %q", rec.Code, rec.Body.String())
	}
	for _, p := range []string{"/", "/series/abc", "/watch/xyz", "/assetsfoo", "/library/assets/x"} {
		rec := get(p)
		if rec.Code != http.StatusOK || !strings.Contains(rec.Body.String(), "<title>Roxy</title>") || rec.Header().Get("Cache-Control") != "no-cache" {
			t.Errorf("GET %s = %d %q (cache %q), want the app's page", p, rec.Code, rec.Body.String(), rec.Header().Get("Cache-Control"))
		}
	}
}

// A path that names a file and is not in the build was answered with the app's page:
// 200 for /.git/HEAD, /.env, /roxy.db. The same page every time, so nothing leaked, but
// by status the file "was there". The app's routes have no such names.
func TestAFileThatIsNotThereIsNotFound(t *testing.T) {
	h := handlerFor(testBuild())
	for _, p := range []string{"/.git/HEAD", "/.git/config", "/.env", "/roxy.db", "/config/roxy.db", "/index.html.map", "/backup.zip", "/.well-known/security.txt", "/a/.hidden/page", "/..%2f..%2fetc/passwd.txt"} {
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, p, nil))
		if rec.Code != http.StatusNotFound {
			t.Errorf("GET %s = %d, want 404", p, rec.Code)
		}
		if strings.Contains(rec.Body.String(), "<title>Roxy</title>") {
			t.Errorf("GET %s was answered with the app's page", p)
		}
	}
	// The app's own pages still get the shell, a sign-in link among them.
	for _, p := range []string{"/link/ABC234", "/discover/tv/1234", "/account/addresses"} {
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, pageLoad(p))
		if rec.Code != http.StatusOK || !strings.Contains(rec.Body.String(), "<title>Roxy</title>") {
			t.Errorf("GET %s = %d, want the app's page", p, rec.Code)
		}
	}
}

// The app's script went out uncompressed: 509 kB where 158 kB would do. Built text
// files are gzipped for a browser that takes gzip; everything else is as it was.
func TestBuiltTextFilesAreGzipped(t *testing.T) {
	script := []byte(strings.Repeat("function roxy(){return 'the same words again and again'}\n", 200))
	font := []byte(strings.Repeat("wOF2 font bytes ", 200))
	build := testBuild()
	build["assets/app-abc.js"] = &fstest.MapFile{Data: script}
	build["assets/font-abc.woff2"] = &fstest.MapFile{Data: font}
	h := handlerFor(build)
	get := func(p string, hdr map[string]string) *httptest.ResponseRecorder {
		req := httptest.NewRequest(http.MethodGet, p, nil)
		for k, v := range hdr {
			req.Header.Set(k, v)
		}
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, req)
		return rec
	}
	for i := 0; i < 2; i++ { // the second answer comes from the kept copy
		rec := get("/assets/app-abc.js", map[string]string{"Accept-Encoding": "gzip, deflate, br"})
		if rec.Code != http.StatusOK || rec.Header().Get("Content-Encoding") != "gzip" {
			t.Fatalf("script: %d encoding %q, want gzip", rec.Code, rec.Header().Get("Content-Encoding"))
		}
		if rec.Body.Len() >= len(script)/4 {
			t.Errorf("script went out as %d bytes of %d", rec.Body.Len(), len(script))
		}
		zr, err := gzip.NewReader(rec.Body)
		if err != nil {
			t.Fatal(err)
		}
		plain, _ := io.ReadAll(zr)
		if !bytes.Equal(plain, script) {
			t.Errorf("the gzipped script does not unpack to the file")
		}
		if ct := rec.Header().Get("Content-Type"); !strings.HasPrefix(ct, "text/javascript") {
			t.Errorf("script type %q", ct)
		}
		if !strings.Contains(rec.Header().Get("Cache-Control"), "immutable") || !strings.Contains(rec.Header().Get("Vary"), "Accept-Encoding") {
			t.Errorf("script headers: cache %q vary %q", rec.Header().Get("Cache-Control"), rec.Header().Get("Vary"))
		}
	}
	plainCases := []struct {
		name, path string
		hdr        map[string]string
		want       []byte
	}{
		{"no gzip asked", "/assets/app-abc.js", nil, script},
		{"gzip refused", "/assets/app-abc.js", map[string]string{"Accept-Encoding": "br, gzip;q=0"}, script},
		{"a font", "/assets/font-abc.woff2", map[string]string{"Accept-Encoding": "gzip"}, font},
		{"a small file", "/assets/index-abc123.js", map[string]string{"Accept-Encoding": "gzip"}, []byte("console.log(1)")},
	}
	for _, c := range plainCases {
		rec := get(c.path, c.hdr)
		if rec.Code != http.StatusOK || rec.Header().Get("Content-Encoding") != "" || !bytes.Equal(rec.Body.Bytes(), c.want) {
			t.Errorf("%s: %d encoding %q, %d bytes; want the file as it is", c.name, rec.Code, rec.Header().Get("Content-Encoding"), rec.Body.Len())
		}
	}
	// A part of the file is a part of the file itself, never of its gzipped form.
	rec := get("/assets/app-abc.js", map[string]string{"Accept-Encoding": "gzip", "Range": "bytes=0-9"})
	if rec.Code != http.StatusPartialContent || rec.Header().Get("Content-Encoding") != "" || !bytes.Equal(rec.Body.Bytes(), script[:10]) {
		t.Errorf("range: %d encoding %q body %q", rec.Code, rec.Header().Get("Content-Encoding"), rec.Body.String())
	}
}

// browserAccept is what Chrome and Firefox send when they open a page.
const browserAccept = "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8"

// pageLoad is a browser opening p.
func pageLoad(p string) *http.Request {
	r := httptest.NewRequest(http.MethodGet, p, nil)
	r.Header.Set("Accept", browserAccept)
	return r
}

// Another server's API asked of Roxy was answered with the app's page and 200. Sonarr's
// and Radarr's "Emby / Jellyfin" connection pointed at Roxy passed its Test (a GET of
// /System/Configuration that only checks for an error) and then failed at every import,
// which only the arr's log said; a Jellyfin app, Lidarr's or a Subsonic app's /rest/ping
// and Plex tools were told the same. Now: 404, as JSON, saying what Roxy is not.
func TestAnotherServersAPIIsNotFound(t *testing.T) {
	// With the web built in, and without it (CI's Go jobs build no web: the rule held only
	// where it was built, and a server without it answered these with its plain-text note).
	for _, build := range []struct {
		name string
		fs   fs.FS
	}{{"with the web", testBuild()}, {"without the web", fstest.MapFS{}}} {
		t.Run(build.name, func(t *testing.T) { anotherServersAPIIsNotFound(t, handlerFor(build.fs)) })
	}
	// A browser's page load on a server without the web still reads the note.
	r := httptest.NewRequest("GET", "/series/abc", nil)
	r.Header.Set("Accept", "text/html,application/xhtml+xml")
	rec := httptest.NewRecorder()
	handlerFor(fstest.MapFS{}).ServeHTTP(rec, r)
	if rec.Code != http.StatusNotFound || !strings.Contains(rec.Body.String(), "Roxy Web is not built") {
		t.Errorf("a page load without the web: %d %q", rec.Code, rec.Body.String())
	}
}

func anotherServersAPIIsNotFound(t *testing.T, h http.Handler) {
	cases := []struct {
		name, method, path string
		hdr                map[string]string
	}{
		// The arr apps' "Emby / Jellyfin" connection, as recorded: no Accept, the key in
		// X-MediaBrowser-Token and in Authorization.
		{"arr Jellyfin test", "GET", "/System/Configuration", map[string]string{"X-MediaBrowser-Token": "k", "Authorization": `MediaBrowser Token="k"`}},
		{"arr Jellyfin lookup", "GET", "/Items?recursive=true&includeItemTypes=Series&fields=Path,ProviderIds", map[string]string{"X-MediaBrowser-Token": "k"}},
		{"arr Jellyfin update", "POST", "/Library/Media/Updated", map[string]string{"X-MediaBrowser-Token": "k", "Content-Type": "application/json"}},
		{"Jellyfin app", "GET", "/System/Info/Public", map[string]string{"Accept": "application/json"}},
		{"Emby token on the front door", "GET", "/", map[string]string{"X-Emby-Token": "k"}},
		{"Emby authorization", "GET", "/Users/AuthenticateByName", map[string]string{"Authorization": `Emby Client="x", Token="k"`}},
		{"Lidarr's Subsonic ping", "GET", "/rest/ping?u=lidarr&p=x&c=Lidarr&v=1.15.0", nil},
		{"a Subsonic app", "GET", "/rest/getLicense?f=json", map[string]string{"Accept": "*/*"}},
		{"Plex", "GET", "/identity", map[string]string{"X-Plex-Token": "k"}},
		{"Plex token in the address", "GET", "/library/sections?X-Plex-Token=k", nil},
		{"Kodi", "GET", "/jsonrpc", map[string]string{"Accept": "application/json"}},
		{"curl", "HEAD", "/emby/System/Info/Public", map[string]string{"Accept": "*/*"}},
	}
	for _, c := range cases {
		r := httptest.NewRequest(c.method, c.path, nil)
		for k, v := range c.hdr {
			r.Header.Set(k, v)
		}
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, r)
		if rec.Code != http.StatusNotFound {
			t.Errorf("%s: %s %s = %d, want 404", c.name, c.method, c.path, rec.Code)
			continue
		}
		if strings.Contains(rec.Body.String(), "<title>Roxy</title>") {
			t.Errorf("%s: answered with the app's page", c.name)
		}
		if !strings.HasPrefix(rec.Header().Get("Content-Type"), "application/json") || rec.Header().Get("Cache-Control") != "no-store" {
			t.Errorf("%s: type %q cache %q, want JSON kept by no cache", c.name, rec.Header().Get("Content-Type"), rec.Header().Get("Cache-Control"))
		}
		if c.method != "HEAD" && (!strings.Contains(rec.Body.String(), `"code":"not_found"`) || !strings.Contains(rec.Body.String(), "/v1/webhooks/sonarr")) {
			t.Errorf("%s: body %q", c.name, rec.Body.String())
		}
	}
}

// What must not change: whatever a browser opens is a page of the app, the Jellyfin- or
// Plex-looking addresses too (the app's own router sends an unknown one Home); the front
// door answers anyone; the build's files are served to anyone (a script is asked for
// with */*); a file that is not there is still a plain 404.
func TestPagesStillReachBrowsers(t *testing.T) {
	h := handlerFor(testBuild())
	accepts := []string{
		browserAccept,
		"text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8", // Firefox, Safari
		"TEXT/HTML", "application/xhtml+xml", " text/html ; level=1 ",
	}
	for _, accept := range accepts {
		for _, p := range []string{"/", "/series/abc", "/watch/xyz", "/link", "/link/ABC234", "/account/profiles", "/music/song/1", "/System/Info/Public", "/rest/ping"} {
			r := httptest.NewRequest(http.MethodGet, p, nil)
			r.Header.Set("Accept", accept)
			rec := httptest.NewRecorder()
			h.ServeHTTP(rec, r)
			if rec.Code != http.StatusOK || !strings.Contains(rec.Body.String(), "<title>Roxy</title>") {
				t.Errorf("Accept %q: GET %s = %d %q, want the app's page", accept, p, rec.Code, rec.Body.String())
			}
			if !strings.Contains(rec.Header().Get("Vary"), "Accept") {
				t.Errorf("Accept %q: GET %s: the page does not say it varies by Accept", accept, p)
			}
		}
	}
	for _, accept := range []string{"", "*/*", "application/json, text/plain, */*"} {
		r := httptest.NewRequest(http.MethodGet, "/", nil)
		if accept != "" {
			r.Header.Set("Accept", accept)
		}
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, r)
		if rec.Code != http.StatusOK || !strings.Contains(rec.Body.String(), "<title>Roxy</title>") {
			t.Errorf("Accept %q: GET / = %d, want the app's page", accept, rec.Code)
		}
	}
	for _, p := range []string{"/assets/index-abc123.js", "/favicon.svg"} {
		r := httptest.NewRequest(http.MethodGet, p, nil)
		r.Header.Set("Accept", "*/*")
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, r)
		if rec.Code != http.StatusOK {
			t.Errorf("GET %s with */* = %d, want the file", p, rec.Code)
		}
	}
	// A page refused outright (q=0) is not a page load.
	r := httptest.NewRequest(http.MethodGet, "/series/abc", nil)
	r.Header.Set("Accept", "text/html;q=0, application/json")
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, r)
	if rec.Code != http.StatusNotFound {
		t.Errorf("text/html;q=0: %d, want 404", rec.Code)
	}
	// A dotfile asked by a browser is still the plain 404 it was.
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, pageLoad("/.env"))
	if rec.Code != http.StatusNotFound || strings.Contains(rec.Body.String(), "<title>Roxy</title>") {
		t.Errorf("/.env: %d %q", rec.Code, rec.Body.String())
	}
}
