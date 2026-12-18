package api

import (
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/go-chi/chi/v5"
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
	// (Not even made: a bucket nobody has is a full one.)
	if b := rl.buckets["10.0.0.1|d"]; b != nil && b.tokens != 4 {
		t.Errorf("own bucket after 10 refusals by the address = %v tokens, want 4 (untouched)", b.tokens)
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

// A request refused by the limiter leaves nothing behind, and what a client is kept
// under is a short name whatever it sent. Each refused request with a new Authorization
// header used to leave a bucket whose key was the header itself: made-up 64-character
// tokens grew a server by 430 MB a minute, 16 KB ones took a 2 GB server down in ten
// seconds, without an account.
func TestARefusedRequestLeavesNoBucket(t *testing.T) {
	rl := &rateLimiter{buckets: map[string]*bucket{}, rate: 0, burst: 60} // no refill: counts are exact
	h := withRoute(chi.NewRouter())(rl.middleware(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) { w.WriteHeader(http.StatusNoContent) })))
	filler := strings.Repeat("x", 16<<10)
	refused := 0
	for i := 0; i < 10000; i++ {
		req := httptest.NewRequest(http.MethodGet, "/v1/auth/me", nil)
		req.RemoteAddr = "192.0.2.7:5555"
		req.Header.Set("Authorization", fmt.Sprintf("Bearer %d-%s", i, filler))
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, req)
		if rec.Code == http.StatusTooManyRequests {
			refused++
		}
	}
	if refused < 9000 {
		t.Fatalf("only %d of 10,000 made-up tokens from one address were refused: the address's limit is not working", refused)
	}
	// The address's bucket, and one for each request it let through (3 x 60).
	if n := rl.size(); n > 3*60+2 {
		t.Errorf("%d buckets after 10,000 requests from one address, %d of them refused: refused requests leave buckets", n, refused)
	}
	for k := range rl.buckets {
		if len(k) > 100 {
			t.Fatalf("a bucket is kept under a key of %d bytes: the credential itself, not a short name for it", len(k))
		}
	}
}

// However many addresses ask, the limiter keeps at most maxBuckets: a tailnet or an IPv6
// network has addresses enough to fill any map.
func TestBucketsAreBoundedWhateverTheAddresses(t *testing.T) {
	rl := &rateLimiter{buckets: map[string]*bucket{}, rate: 0, burst: 60} // nothing fills up again by itself
	h := withRoute(chi.NewRouter())(rl.middleware(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) { w.WriteHeader(http.StatusNoContent) })))
	most := 0
	for i := 0; i < 100000; i++ {
		req := httptest.NewRequest(http.MethodGet, "/v1/auth/me", nil)
		req.RemoteAddr = fmt.Sprintf("10.%d.%d.%d:5555", i>>16&255, i>>8&255, i&255)
		req.Header.Set("Authorization", fmt.Sprintf("Bearer %d", i))
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, req)
		if rec.Code != http.StatusNoContent {
			t.Fatalf("request %d, the first from its address, answered %d", i, rec.Code)
		}
		if n := rl.size(); n > most {
			most = n
		}
	}
	if most > maxBuckets {
		t.Errorf("the limiter held %d buckets at most, past its limit of %d", most, maxBuckets)
	}
	// Buckets that are full again are the first to go, and lose nothing: one that is
	// spending is kept.
	rl = &rateLimiter{buckets: map[string]*bucket{}, rate: 1000, burst: 60, max: 10}
	for i := 0; i < 5; i++ {
		rl.allow("spender")
	}
	time.Sleep(70 * time.Millisecond) // 60 tokens at 1000 a second: every other bucket is full again
	rl.mu.Lock()
	rl.buckets["spender"].tokens = -1e9 // one that has spent far ahead
	rl.mu.Unlock()
	for i := 0; i < 20; i++ {
		rl.allow(fmt.Sprintf("other%d", i))
		time.Sleep(70 * time.Millisecond)
	}
	if _, ok := rl.buckets["spender"]; !ok {
		t.Error("a bucket in use was dropped while full ones could have gone")
	}
}

// A request that fails the sign-in counts against its address even on the media routes
// (which are outside the limit for players that are signed in): one address sent 27,000
// made-up tokens a second at a film's stream, each answered after a hash and two reads
// of the database, and every other client's answers slowed four times.
func TestUnsignedRequestsToMediaAreMetered(t *testing.T) {
	w := newAuthWorld(t)
	before := w.st.Statements()
	answers := map[int]int{}
	for i := 0; i < 500; i++ {
		rec := w.do(http.MethodGet, "/v1/stream/src1", func(r *http.Request) {
			r.RemoteAddr = "192.0.2.9:4000"
			r.Header.Set("Authorization", fmt.Sprintf("Bearer made-up-%d", i))
		})
		answers[rec.Code]++
	}
	if answers[http.StatusTooManyRequests] < 400 {
		t.Errorf("500 made-up tokens from one address at a stream: %v; most should be refused before the sign-in", answers)
	}
	// Two reads a refused sign-in (the device, then the API key), for the address's
	// burst of failures and what it refilled meanwhile.
	if n := w.st.Statements() - before; n > 2*60+40 {
		t.Errorf("%d statements for 500 made-up tokens: the sign-in looked each one up", n)
	}
	// A player that is signed in, at another address, is not held back by it.
	for i := 0; i < 100; i++ {
		rec := w.do(http.MethodGet, "/v1/stream/src1", func(r *http.Request) {
			r.RemoteAddr = "192.0.2.10:4000"
			r.Header.Set("Authorization", "Bearer "+w.aliceTok)
			r.Header.Set("Range", "bytes=0-3")
		})
		if rec.Code == http.StatusTooManyRequests || rec.Code == http.StatusUnauthorized {
			t.Fatalf("a signed-in player's range read %d answered %d", i, rec.Code)
		}
	}
}
