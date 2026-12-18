package api

import (
	"net/http"
	"strings"
	"testing"

	"github.com/go-chi/chi/v5"
)

// Streams, conversions, songs, archives and long polls ask a reverse proxy not to buffer
// them (X-Accel-Buffering: no): behind nginx with its defaults, a conversion was read to
// its end into the proxy's temporary file for a player that had paused after 2 MB, a
// whole film converted in 62 s. JSON answers are left to the proxy.
func TestStreamsAskProxiesNotToBuffer(t *testing.T) {
	w := newAuthWorld(t)
	routes := map[string]bool{}
	_ = chi.Walk(w.h.(chi.Routes), func(method, route string, _ http.Handler, _ ...func(http.Handler) http.Handler) error {
		routes[method+" "+strings.TrimSuffix(route, "/")] = true
		return nil
	})
	for route := range unbufferedRoutes {
		if !routes[route] {
			t.Errorf("%s is named in unbufferedRoutes but the router has no such route", route)
		}
	}
	for _, c := range []struct {
		method, path string
		unbuffered   bool
	}{
		{"GET", "/v1/stream/src1", true},
		{"HEAD", "/v1/stream/src1", true},
		{"GET", "/v1/sources/src1/transcode", true},
		{"GET", "/v1/sources/src1/remux", true},
		{"GET", "/v1/music/tracks/nope/stream", true},
		{"GET", "/v1/music/albums/nope/download", true},
		{"GET", "/v1/apps/tv/download?package=tv", true},
		{"GET", "/v1/sessions/commands?wait=0", true},
		{"GET", "/v1/items", false},
		{"GET", "/v1/items/item1/images/poster", false},
		{"GET", "/v1/sources/src1/remux/start", false},
	} {
		rec := w.do(c.method, c.path, bearer(w.aliceTok))
		if got := rec.Header().Get("X-Accel-Buffering") == "no"; got != c.unbuffered {
			t.Errorf("%s %s (answered %d): X-Accel-Buffering %q, want unbuffered = %v", c.method, c.path, rec.Code, rec.Header().Get("X-Accel-Buffering"), c.unbuffered)
		}
	}
	// The film itself, read as a player reads it.
	rec := w.do("GET", "/v1/stream/src1", func(r *http.Request) {
		bearer(w.aliceTok)(r)
		r.Header.Set("Range", "bytes=0-3")
	})
	if rec.Code != http.StatusPartialContent || rec.Header().Get("X-Accel-Buffering") != "no" {
		t.Errorf("a range of the film: %d, X-Accel-Buffering %q", rec.Code, rec.Header().Get("X-Accel-Buffering"))
	}
}
