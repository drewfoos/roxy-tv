package api

import (
	"github.com/go-chi/chi/v5"
	"net/http"
	"net/http/httptest"
	"testing"
)

// A request refused because the address as a whole is over its limit costs the client's
// own bucket nothing (and one refused by the client's own bucket costs the address
// nothing). The two used to be charged one after the other, so the first was spent on
// requests that were then refused.
func TestRateLimitRefusalCostsNothing(t *testing.T) {
	rl := &rateLimiter{buckets: map[string]*bucket{}, rate: 0, burst: 4} // no refill: counts are exact
	const ip = "ip|10.0.0.1"
	// Three other clients at the address use up its bucket (3 x 4 = 12 tokens).
	for _, key := range []string{"10.0.0.1|a", "10.0.0.1|b", "10.0.0.1|c"} {
		for i := 0; i < 4; i++ {
			if !rl.allowBoth(key, ip) {
				t.Fatalf("%s request %d refused inside both limits", key, i)
			}
		}
	}
	// A fourth is refused: the address has nothing left. Its own bucket stays full.
	for i := 0; i < 10; i++ {
		if rl.allowBoth("10.0.0.1|d", ip) {
			t.Fatal("allowed past the address's limit")
		}
	}
	if got := rl.buckets["10.0.0.1|d"].tokens; got != 4 {
		t.Errorf("own bucket after 10 refusals by the address = %v tokens, want 4 (untouched)", got)
	}

	// The other way round: a client over its own limit takes nothing from its address.
	rl = &rateLimiter{buckets: map[string]*bucket{}, rate: 0, burst: 4}
	for i := 0; i < 10; i++ {
		rl.allowBoth("10.0.0.1|a", ip)
	}
	if got := rl.buckets[ip].tokens; got != 8 {
		t.Errorf("address bucket after 4 allowed and 6 refused = %v tokens, want 8", got)
	}
}

// A page of music tiles asks for a cover each, and a song is read in ranges: neither is
// counted against the limit for JSON calls. The lists themselves still are. Which a
// request is goes by the route the router matches for it, not by the look of its path:
// it went by "has /trickplay in it" and "has /images/ in it", on the decoded path, and
// /v1/music/artists/trickplay or a track id with %2Fimages%2F in it was never counted.
func TestMusicMediaIsNotRateLimited(t *testing.T) {
	root := newAuthWorld(t).h.(chi.Routes)
	for _, c := range []struct {
		method, path string
		exempt       bool
	}{
		{"GET", "/v1/music/art/afcf5ef500f46ecc0f2157c8ec3310e3439e6143", true},
		{"GET", "/v1/music/tracks/8e0053e3/stream", true},
		{"HEAD", "/v1/music/tracks/8e0053e3/stream", true},
		{"GET", "/v1/stream/abc", true},
		{"HEAD", "/v1/stream/abc", true},
		{"GET", "/v1/items/abc/images/poster", true},
		{"GET", "/v1/sources/abc/subtitles/3", true},
		{"GET", "/v1/sources/abc/attachments/3", true},
		{"GET", "/v1/sources/abc/trickplay", true},
		{"GET", "/v1/sources/abc/trickplay/4", true},
		{"GET", "/v1/music/tracks", false},
		{"GET", "/v1/music/tracks/8e0053e3/lyrics", false},
		{"POST", "/v1/music/tracks/8e0053e3/played", false},
		{"GET", "/v1/music/playlists", false},
		{"GET", "/v1/music", false},
		{"GET", "/v1/items", false},
		// Only reading media is exempt. A picture's upload, or the list of pictures a
		// provider offers (a call to the provider each time), is limited like any call.
		{"PUT", "/v1/items/abc/images/poster", false},
		{"DELETE", "/v1/items/abc/images/poster", false},
		{"GET", "/v1/items/abc/images/poster/candidates", false},
		{"POST", "/v1/stream/abc", false},
		// Conversions are counted by the limit for JSON calls AND by their own (convlimit.go).
		{"GET", "/v1/sources/abc/transcode", false},
		{"GET", "/v1/sources/abc/remux", false},
		// Paths that only look like media.
		{"GET", "/v1/music/artists/trickplay", false},
		{"GET", "/v1/music/albums/attachments", false},
		{"GET", "/v1/music/tracks/x%2Fimages%2Fy/waveform", false},
		{"GET", "/v1/music/tracks/x%2Fsubtitles%2Fy/lyrics", false},
		{"GET", "/v1/items/abc%2Fimages%2Fposter", false},
		{"GET", "/v1/discover/search?q=/images/", false},
		{"GET", "/v1/no/such/images/route", false},
	} {
		if got := unmeteredRoutes[matchedRoute(root, httptest.NewRequest(c.method, c.path, nil))]; got != c.exempt {
			t.Errorf("%s %s: outside the rate limit = %v, want %v", c.method, c.path, got, c.exempt)
		}
	}
	// Through the middleware: 200 covers in a burst all pass, where 200 list calls do not.
	rl := newRateLimiter(20, 60)
	h := withRoute(root)(rl.middleware(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) { w.WriteHeader(http.StatusNoContent) })))
	count := func(path string) (refused int) {
		for i := 0; i < 200; i++ {
			rec := httptest.NewRecorder()
			req := httptest.NewRequest(http.MethodGet, path, nil)
			req.RemoteAddr = "192.0.2.7:5555"
			h.ServeHTTP(rec, req)
			if rec.Code == http.StatusTooManyRequests {
				refused++
			}
		}
		return refused
	}
	if n := count("/v1/music/art/afcf5ef500f46ecc0f2157c8ec3310e3439e6143"); n != 0 {
		t.Errorf("%d of 200 cover requests were refused", n)
	}
	if n := count("/v1/music/tracks"); n == 0 {
		t.Error("200 list calls in a burst were all let through: the limiter is not working in this test")
	}
	if n := count("/v1/music/artists/trickplay"); n == 0 {
		t.Error("200 calls of a path that only looks like a seek preview were all let through")
	}
}
