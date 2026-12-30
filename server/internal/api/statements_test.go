package api

import (
	"testing"
	"time"
)

// What a request costs the database, in statements. The ceilings are what the routes
// cost today: a change that adds a statement to every request, or brings back one that
// was taken out, fails here and has to say so. (Lower a ceiling when a route gets
// cheaper; raise one only with the reason beside it.)
//
// Until 2026-12-14 every figure here was four higher: the device by its token, its user,
// a write of when it was last seen and the profile, asked at every request (auth/who.go).
func TestStatementsPerRequest(t *testing.T) {
	w := browseWorld(t)
	id := w.songIDs()
	var albums musicList
	w.get("/v1/music/albums", w.aliceTok, 200, &albums)
	// The scan's passes (loudness, lyrics) are over before anything is counted: their
	// statements are not a request's. (With read-only connections they run beside the
	// requests, not between them, and one fell into all three goes of a route.)
	startingUp.Wait()
	// And the least of a few goes, for whatever else writes in the background ("last
	// seen" once a minute): it may add its own statements to one of them, never take
	// any away.
	count := func(method, path string, body any) int64 {
		best := int64(1 << 60)
		for i := 0; i < 3; i++ { // (three: the rate limit lets a token ask 60 times in a burst)
			before := w.st.Statements()
			if rec := w.do(method, path, w.aliceTok, body); rec.Code >= 400 {
				t.Fatalf("%s %s: %d %s", method, path, rec.Code, rec.Body.String())
			}
			if n := w.st.Statements() - before; n < best {
				best = n
			}
		}
		return best
	}
	for _, r := range []struct {
		method, path string
		body         any
		ceiling      int64
	}{
		{"GET", "/v1/auth/me", nil, 2},
		{"GET", "/v1/music/version", nil, 2},
		{"GET", "/v1/music", nil, 16},
		{"GET", "/v1/music/tracks?limit=100", nil, 5},
		{"GET", "/v1/music/albums", nil, 6},
		{"GET", "/v1/music/albums/" + albums.Albums[0].ID, nil, 7},
		{"GET", "/v1/music/artists/" + albums.Albums[0].ArtistID, nil, 10},
		{"GET", "/v1/music/genres", nil, 1},
		{"GET", "/v1/music/mixes", nil, 5},
		{"GET", "/v1/music/playlists", nil, 1},
		{"GET", "/v1/music/tracks/" + id["Apple"], nil, 3},
		{"GET", "/v1/music/search?q=apple", nil, 9},
		{"GET", "/v1/search?q=apple", nil, 3},
		{"GET", "/v1/items", nil, 3},
		{"GET", "/v1/home", nil, 9},
		{"GET", "/v1/me/resume", nil, 1},
		{"POST", "/v1/music/tracks/" + id["Apple"] + "/played", map[string]any{"at": time.Now().Unix()}, 8},
		{"POST", "/v1/music/favorites/track/" + id["Apple"], nil, 3},
	} {
		got := count(r.method, r.path, r.body)
		t.Logf("%-4s %-52s %3d statements (ceiling %d)", r.method, r.path, got, r.ceiling)
		if got > r.ceiling {
			t.Errorf("%s %s costs %d statements, its ceiling is %d", r.method, r.path, got, r.ceiling)
		}
	}
}
