package api

import (
	"net/http"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/store"
)

// The media cookie ends with an idle sign-in, as the device's token does: a device nobody
// has used for DeviceIdleExpiry is signed out. Using the cookie never moves when the
// device was last seen, and it used to be asked only whether the device was there, so a
// cookie taken from a device unused for a year still opened its songs and pictures.
func TestTheMediaCookieEndsWithAnIdleSignIn(t *testing.T) {
	w := browseWorld(t)
	song := "/v1/music/tracks/" + w.songIDs()["Apple"] + "/stream"
	rec := w.do("POST", "/v1/auth/cookie", w.aliceTok, nil)
	var cookie *http.Cookie
	for _, c := range rec.Result().Cookies() {
		if c.Name == auth.MediaCookie {
			cookie = c
		}
	}
	if rec.Code >= 300 || cookie == nil {
		t.Fatalf("asking for the cookie: %d %s", rec.Code, rec.Body.String())
	}
	stale := time.Now().Add(-auth.DeviceIdleExpiry - time.Hour).UTC().Format(store.TimeFormat)
	if _, err := w.st.DB().Exec(`UPDATE devices SET last_seen = ?`, stale); err != nil {
		t.Fatal(err)
	}
	if got := w.do("GET", song, "", nil, func(r *http.Request) { r.AddCookie(cookie) }).Code; got != 401 {
		t.Errorf("a song by the cookie of a device idle past %s: %d, want 401", auth.DeviceIdleExpiry, got)
	}

	// A device seen within it keeps its cookie.
	recent := time.Now().Add(-auth.DeviceIdleExpiry + 24*time.Hour).UTC().Format(store.TimeFormat)
	if _, err := w.st.DB().Exec(`UPDATE devices SET last_seen = ?`, recent); err != nil {
		t.Fatal(err)
	}
	// (A refusal is not remembered: the next request asks again.)
	if got := w.do("GET", song, "", nil, func(r *http.Request) { r.AddCookie(cookie) }).Code; got != 200 {
		t.Errorf("a song by the cookie of a device seen within %s: %d, want 200", auth.DeviceIdleExpiry, got)
	}
}
