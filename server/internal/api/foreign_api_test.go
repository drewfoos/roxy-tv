package api

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

// Sonarr's and Radarr's "Emby / Jellyfin" connection pointed at Roxy tests itself with a
// GET of /System/Configuration that only looks for an error. Roxy answered it with the web
// app's page and 200, so the Test passed and every import after it failed, said only in
// the arr's log. Through the whole router: that Test (as recorded from Sonarr 4: the
// integration key in X-MediaBrowser-Token and in Authorization, no Accept) and a Subsonic
// ping are 404 JSON now; the arr's Webhook connection, which is what the arr apps use with
// Roxy, answers as it did, with the key in its own header or in Jellyfin's.
func TestAnArrsJellyfinConnectionFailsItsTest(t *testing.T) {
	w := newAuthWorld(t)
	arrTest := func(r *http.Request) {
		r.Header.Set("X-MediaBrowser-Token", w.apiKey)
		r.Header.Set("Authorization", `MediaBrowser Client="Sonarr", Token="`+w.apiKey+`"`)
		r.Header.Set("User-Agent", "Sonarr/4.0.20.3014 (alpine 3.24.3)")
	}
	for _, c := range []struct {
		method, path string
		set          func(*http.Request)
	}{
		{http.MethodGet, "/System/Configuration", arrTest},
		{http.MethodGet, "/Items?recursive=true&includeItemTypes=Series&fields=Path%2CProviderIds&years=2020", arrTest},
		{http.MethodPost, "/Library/Media/Updated", arrTest},
		{http.MethodGet, "/rest/ping?u=lidarr&p=x&c=Lidarr&v=1.15.0", nil},
		{http.MethodGet, "/System/Info/Public", func(r *http.Request) { r.Header.Set("Accept", "application/json") }},
	} {
		rec := w.do(c.method, c.path, c.set)
		if rec.Code != http.StatusNotFound || !strings.HasPrefix(rec.Header().Get("Content-Type"), "application/json") ||
			!strings.Contains(rec.Body.String(), `"code":"not_found"`) {
			t.Errorf("%s %s = %d %q %q, want 404 JSON", c.method, c.path, rec.Code, rec.Header().Get("Content-Type"), rec.Body.String())
		}
	}
	// The Webhook connection: unchanged.
	for name, set := range map[string]func(*http.Request){
		"X-Api-Key":            func(r *http.Request) { r.Header.Set("X-Api-Key", w.apiKey) },
		"X-MediaBrowser-Token": func(r *http.Request) { r.Header.Set("X-MediaBrowser-Token", w.apiKey) },
	} {
		r := httptest.NewRequest(http.MethodPost, "/v1/webhooks/sonarr", strings.NewReader(`{"eventType":"Test","series":{"title":"Test Title","path":"C:\\testpath"}}`))
		r.Header.Set("Content-Type", "application/json")
		r.RemoteAddr = "192.168.1.60:5000"
		set(r)
		rec := httptest.NewRecorder()
		w.h.ServeHTTP(rec, r)
		if rec.Code != 200 || !strings.Contains(rec.Body.String(), `"result":"ok"`) {
			t.Errorf("webhook with the key in %s: %d %s", name, rec.Code, rec.Body)
		}
	}
}
