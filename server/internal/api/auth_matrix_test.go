package api

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/go-chi/chi/v5"
	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/ffmpeg"
	"github.com/roxy-media/roxy/server/internal/library"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/safefs"
	"github.com/roxy-media/roxy/server/internal/store"
	"github.com/roxy-media/roxy/server/internal/trickplay"
)

// authWorld is the whole router (its real auth middleware) over a small library: a film
// with a sidecar subtitle, a font, seek previews and a poster, the film's trailer (an
// extra), and a second film; users alice (basic) and admin, and the app's update files.
type authWorld struct {
	h          http.Handler
	cfg        *config.Config // the router reads it live: a test may set fields
	st         *store.Store
	authSvc    *auth.Service
	alice      *model.User
	aliceTok   string
	aliceDev   *model.Device
	adminTok   string
	aliceProf  string // alice's default profile id
	adminProf  string // the admin's default profile id
	apiKey     string
	mediaPaths []string     // every path that serves src1's media
	asked      atomic.Int64 // requests sent by do
}

func newAuthWorld(t *testing.T) *authWorld {
	t.Helper()
	ctx := context.Background()
	base := t.TempDir()
	data, media := filepath.Join(base, "config"), filepath.Join(base, "media")
	cfg := &config.Config{DataDir: data}
	film := filepath.Join(media, "Film (2020)")
	write := func(p, body string) {
		t.Helper()
		if err := os.MkdirAll(filepath.Dir(p), 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(p, []byte(body), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	video := filepath.Join(film, "Film (2020).mkv")
	write(video, "not really a video")
	write(filepath.Join(film, "Film (2020).en.srt"), "1\n00:00:01,000 --> 00:00:02,000\nhello\n")
	write(filepath.Join(film, "Film (2020)-trailer.mkv"), "trailer")
	write(filepath.Join(media, "Other (2021)", "Other (2021).mkv"), "other")
	font := filepath.Join(cfg.AttachmentsDir(), "src1", "Font.ttf")
	write(font, "\x00\x01\x00\x00font")
	write(filepath.Join(cfg.TrickplayDir(), "src1", "manifest.json"), `{"intervalMs":10000,"width":320,"height":180,"columns":10,"rows":10,"count":1}`)
	write(filepath.Join(cfg.TrickplayDir(), "src1", "sheet_001.jpg"), "\xff\xd8\xff jpeg")
	poster := filepath.Join(cfg.ImagesDir(), "item1-poster.jpg")
	write(poster, "\xff\xd8\xff jpeg")
	write(filepath.Join(data, "apps", "tv", "latest.json"), `{"tv":{"versionCode":1,"versionName":"1","file":"tv.apk","sha256":"x"}}`)
	write(filepath.Join(data, "apps", "tv", "tv.apk"), "apk")

	safefs.Init(data)
	safefs.SetMediaRoots([]string{media})
	t.Cleanup(func() { safefs.SetMediaRoots(nil) })
	st, err := store.Open(filepath.Join(data, "roxy.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
	lib := &model.Library{Name: "Movies", Kind: model.KindMovies, Root: media}
	if err := st.CreateLibrary(ctx, lib); err != nil {
		t.Fatal(err)
	}
	item1 := "item1"
	for _, it := range []*model.Item{
		{ID: "item1", GUID: "g1", LibraryID: lib.ID, Type: model.TypeMovie, Title: "Film"},
		{ID: "trailer1", GUID: "extra:t1", LibraryID: lib.ID, Type: model.TypeExtra, Title: "Trailer", ParentID: &item1, ExtraType: "trailer"},
		{ID: "item2", GUID: "g2", LibraryID: lib.ID, Type: model.TypeMovie, Title: "Other"},
	} {
		if err := st.UpsertItem(ctx, it); err != nil {
			t.Fatal(err)
		}
	}
	for _, src := range []*model.MediaSource{
		{ID: "src1", ItemID: "item1", Name: "Film (2020).mkv", Container: "mkv", IsPrimary: true,
			Parts: []model.MediaPart{{ID: "p1", SourceID: "src1", Path: video}},
			Streams: []model.MediaStream{{SourceID: "src1", Index: 1000, Type: model.StreamSubtitle, Codec: "subrip", IsTextFormat: true,
				IsExternal: true, ExternalPath: filepath.Join(film, "Film (2020).en.srt")}},
			Attachments: []model.Attachment{{SourceID: "src1", Index: 3, Filename: "Font.ttf", Mime: "application/x-truetype-font", ExtractedPath: font}}},
		{ID: "srcT", ItemID: "trailer1", Name: "trailer", IsPrimary: true,
			Parts: []model.MediaPart{{ID: "pT", SourceID: "srcT", Path: filepath.Join(film, "Film (2020)-trailer.mkv")}}},
		{ID: "src2", ItemID: "item2", Name: "Other", IsPrimary: true,
			Parts: []model.MediaPart{{ID: "p2", SourceID: "src2", Path: filepath.Join(media, "Other (2021)", "Other (2021).mkv")}}},
	} {
		if err := st.ReplaceSource(ctx, src, "{}"); err != nil {
			t.Fatal(err)
		}
	}
	if err := st.SetItemImage(ctx, store.ItemImage{ItemID: "item1", Type: "poster", Path: poster, FetchedAt: time.Now()}); err != nil {
		t.Fatal(err)
	}

	authSvc := auth.New(st)
	w := &authWorld{st: st, authSvc: authSvc, cfg: cfg}
	newUser := func(id, role string) (*model.User, *model.Device, string, string) {
		t.Helper()
		u := &model.User{ID: id, Name: id, Role: role, IsAdmin: role == model.RoleAdmin}
		if err := st.CreateUser(ctx, u); err != nil {
			t.Fatal(err)
		}
		d, tok, err := authSvc.IssueToken(ctx, u, auth.ClientInfo{Client: "test", DeviceID: id + "-phone"})
		if err != nil {
			t.Fatal(err)
		}
		prof, err := st.DefaultProfileID(ctx, u.ID)
		if err != nil {
			t.Fatal(err)
		}
		return u, d, tok, prof
	}
	w.alice, w.aliceDev, w.aliceTok, w.aliceProf = newUser("alice", model.RoleBasic)
	_, _, w.adminTok, w.adminProf = newUser("admin", model.RoleAdmin)
	if _, err := st.DB().ExecContext(ctx, `UPDATE profiles SET avatar_path = ? WHERE id IN (?, ?)`, poster, w.aliceProf, w.adminProf); err != nil {
		t.Fatal(err)
	}
	key, err := authSvc.CreateAPIKey(ctx, "sonarr")
	if err != nil {
		t.Fatal(err)
	}
	w.apiKey = key.Token

	lb := library.New(st, nil, cfg)
	w.h = NewRouter(cfg, st, lb, &ffmpeg.FFmpeg{}, authSvc, nil, trickplay.New(st, &ffmpeg.FFmpeg{}, cfg), nil)
	w.mediaPaths = []string{
		"/v1/stream/src1",
		"/v1/sources/src1/subtitles/1000",
		"/v1/sources/src1/attachments/3",
		"/v1/sources/src1/trickplay",
		"/v1/sources/src1/trickplay/0",
		"/v1/sources/src1/remux",
		"/v1/sources/src1/transcode",
	}
	return w
}

// do sends a request through the whole router, with whatever credential set adds.
func (w *authWorld) do(method, path string, set func(r *http.Request)) *httptest.ResponseRecorder {
	r := httptest.NewRequest(method, path, nil)
	// Each request from an address of its own on the home network: these tests are about
	// who may, not how often (an address that keeps failing the sign-in is held back).
	n := w.asked.Add(1)
	r.RemoteAddr = fmt.Sprintf("192.168.%d.%d:5000", n/250%250, n%250+1)
	if set != nil {
		set(r)
	}
	rec := httptest.NewRecorder()
	w.h.ServeHTTP(rec, r)
	return rec
}

func bearer(tok string) func(*http.Request) {
	return func(r *http.Request) { r.Header.Set("Authorization", "Bearer "+tok) }
}

// Every endpoint that serves media or what plays with it, and the items they belong to,
// refuses a request without a working credential: none, a made-up token, a signed-out
// device's, an idle-expired one's, a disabled user's, an integration API key (webhooks
// only), and an account token put in the URL. A signed-in user gets through (the status is
// whatever the endpoint says; never 401/403).
func TestMediaEndpointsRefuseMissingAndRevokedCredentials(t *testing.T) {
	ctx := context.Background()
	w := newAuthWorld(t)
	paths := append(append([]string{}, w.mediaPaths...),
		"/v1/sources/src1", "/v1/sources/src1/token", "/v1/stream/srcT", "/v1/stream/src2",
		"/v1/items", "/v1/search?q=a", "/v1/items/item1", "/v1/items/item1/images/poster", "/v1/items/item1/extras",
		"/v1/items/item1/details", "/v1/home", "/v1/me/resume",
		"/v1/apps/tv/latest?package=tv", "/v1/apps/tv/download?package=tv",
		"/v1/me/profiles/"+w.aliceProf+"/avatar",
	)
	for _, p := range paths {
		rec := w.do(http.MethodGet, p, bearer(w.aliceTok))
		if rec.Code == 401 || rec.Code == 403 {
			t.Errorf("signed in: GET %s refused (%d %s)", p, rec.Code, rec.Body)
		}
		t.Logf("signed in: GET %-44s %d", p, rec.Code)
		// It needs a sign-in, so no shared cache may keep it and hand it to anyone.
		if cc := rec.Header().Get("Cache-Control"); strings.Contains(cc, "public") {
			t.Errorf("signed in: GET %s is cacheable by shared caches (%q)", p, cc)
		}
	}
	if rec := w.do(http.MethodHead, "/v1/stream/src1", bearer(w.aliceTok)); rec.Code == 401 {
		t.Error("signed in: HEAD on the stream refused")
	}

	// A second sign-in for the cases that end it.
	newDevice := func(name string) (*model.Device, string) {
		t.Helper()
		d, tok, err := w.authSvc.IssueToken(ctx, w.alice, auth.ClientInfo{Client: "test", DeviceID: name})
		if err != nil {
			t.Fatal(err)
		}
		return d, tok
	}
	signedOut, signedOutTok := newDevice("signed-out")
	if err := w.st.DeleteDevice(ctx, signedOut.ID); err != nil {
		t.Fatal(err)
	}
	idle, idleTok := newDevice("idle")
	stale := time.Now().Add(-auth.DeviceIdleExpiry - time.Hour).UTC().Format(store.TimeFormat)
	if _, err := w.st.DB().ExecContext(ctx, `UPDATE devices SET last_seen = ? WHERE id = ?`, stale, idle.ID); err != nil {
		t.Fatal(err)
	}
	bob := &model.User{ID: "bob", Name: "bob", Role: model.RoleBasic}
	if err := w.st.CreateUser(ctx, bob); err != nil {
		t.Fatal(err)
	}
	_, bobTok, err := w.authSvc.IssueToken(ctx, bob, auth.ClientInfo{Client: "test", DeviceID: "bob"})
	if err != nil {
		t.Fatal(err)
	}
	bob.IsDisabled = true
	if err := w.st.UpdateUser(ctx, bob); err != nil {
		t.Fatal(err)
	}

	for name, set := range map[string]func(*http.Request){
		"no credential":          nil,
		"a made-up token":        bearer("not-a-token"),
		"a signed-out device":    bearer(signedOutTok),
		"an idle-expired device": bearer(idleTok),
		"a disabled user":        bearer(bobTok),
		"an integration API key": bearer(w.apiKey),
		"an API key header":      func(r *http.Request) { r.Header.Set("X-Api-Key", w.apiKey) },
		"an account token in a URL": func(r *http.Request) {
			q := r.URL.Query()
			q.Set("api_key", w.aliceTok)
			r.URL.RawQuery = q.Encode()
		},
		"a malformed media token": func(r *http.Request) { r.Header.Set(auth.MediaTokenHeader, "garbage.zz") },
	} {
		for _, p := range paths {
			if rec := w.do(http.MethodGet, p, set); rec.Code != 401 {
				t.Errorf("%s: GET %s = %d, want 401", name, p, rec.Code)
			}
		}
	}
}

// A media token opens one source's stream and what plays with it, for as long as its
// device is signed in and its user enabled, and nothing else: not another source, not
// the item, its images or extras, not the account API, and it cannot mint more tokens.
func TestMediaTokenScope(t *testing.T) {
	ctx := context.Background()
	w := newAuthWorld(t)
	tok, _, err := w.authSvc.NewMediaToken(ctx, "src1", w.alice.ID, w.aliceDev.ID, "")
	if err != nil {
		t.Fatal(err)
	}
	inURL := func(tok string) func(*http.Request) {
		return func(r *http.Request) {
			q := r.URL.Query()
			q.Set("mt", tok)
			r.URL.RawQuery = q.Encode()
		}
	}
	inHeader := func(tok string) func(*http.Request) {
		return func(r *http.Request) { r.Header.Set(auth.MediaTokenHeader, tok) }
	}
	for _, p := range w.mediaPaths {
		for how, set := range map[string]func(*http.Request){"?mt=": inURL(tok), "header": inHeader(tok)} {
			if rec := w.do(http.MethodGet, p, set); rec.Code == 401 || rec.Code == 403 {
				t.Errorf("media token (%s): GET %s refused (%d)", how, p, rec.Code)
			}
		}
	}
	for _, p := range []string{
		"/v1/stream/src2", "/v1/sources/src2/subtitles/1000", "/v1/sources/src2/trickplay/0", "/v1/stream/srcT",
		"/v1/sources/src1", "/v1/sources/src1/token", "/v1/items/item1", "/v1/items/item1/images/poster",
		"/v1/items/item1/extras", "/v1/items", "/v1/home", "/v1/auth/me", "/v1/me/profiles", "/v1/devices",
		"/v1/apps/tv/download", "/v1/users", "/v1/library/folders",
		"/v1/sources/src1/../../items/item1", "/v1/sources/src1%2F..%2F..%2Fitems%2Fitem1",
	} {
		if rec := w.do(http.MethodGet, p, inURL(tok)); rec.Code != 401 && rec.Code != 404 {
			t.Errorf("media token for src1: GET %s = %d, want 401 (or 404)", p, rec.Code)
		}
	}
	if rec := w.do(http.MethodPost, "/v1/me/progress", inURL(tok)); rec.Code != 401 {
		t.Errorf("media token: POST /v1/me/progress = %d, want 401", rec.Code)
	}
	if rec := w.do(http.MethodPost, "/v1/auth/cookie", inURL(tok)); rec.Code != 401 {
		t.Errorf("media token: POST /v1/auth/cookie = %d, want 401", rec.Code)
	}

	// Its user disabled: refused; enabled again: works again (the token itself is fine).
	w.alice.IsDisabled = true
	if err := w.st.UpdateUser(ctx, w.alice); err != nil {
		t.Fatal(err)
	}
	if rec := w.do(http.MethodGet, "/v1/stream/src1", inURL(tok)); rec.Code != 401 {
		t.Errorf("media token of a disabled user: %d, want 401", rec.Code)
	}
	w.alice.IsDisabled = false
	if err := w.st.UpdateUser(ctx, w.alice); err != nil {
		t.Fatal(err)
	}
	// Its device signed out: refused everywhere.
	if err := w.st.DeleteDevice(ctx, w.aliceDev.ID); err != nil {
		t.Fatal(err)
	}
	for _, p := range w.mediaPaths {
		if rec := w.do(http.MethodGet, p, inURL(tok)); rec.Code != 401 {
			t.Errorf("media token after its device signed out: GET %s = %d, want 401", p, rec.Code)
		}
	}
}

// The browser's media cookie. It used to be the sign-in token itself, accepted for any
// GET: a browser sends a cookie to every port of its host, so every other service at
// the same address was handed a token for the whole account. It is now a value of its
// own that opens the handful of routes a page has the browser load by itself, for
// reading, and nothing else; it is not a token, and it ends with its sign-in.
func TestTheMediaCookieOpensOnlyWhatAPageLoadsByItself(t *testing.T) {
	ctx := context.Background()
	w := newAuthWorld(t)
	// Each request from an address of its own: this test asks more often than the rate
	// limit lets one address, and "too many requests" is not the refusal looked for.
	asked := 0
	do := func(method, path string, set func(r *http.Request)) *httptest.ResponseRecorder {
		asked++
		return w.do(method, path, func(r *http.Request) {
			r.RemoteAddr = fmt.Sprintf("10.%d.%d.%d:5000", asked/60000, asked/250%250, asked%250+1)
			if set != nil {
				set(r)
			}
		})
	}
	cookieOf := func(rec *httptest.ResponseRecorder, name string) *http.Cookie {
		for _, c := range rec.Result().Cookies() {
			if c.Name == name {
				return c
			}
		}
		return nil
	}
	rec := do(http.MethodPost, "/v1/auth/cookie", bearer(w.aliceTok))
	c := cookieOf(rec, auth.MediaCookie)
	if rec.Code != 204 || c == nil {
		t.Fatalf("asking for the cookie: %d %v", rec.Code, rec.Result().Cookies())
	}
	if c.Value == w.aliceTok || strings.Contains(c.Value, w.aliceTok) || !c.HttpOnly || c.SameSite != http.SameSiteStrictMode || c.Path != "/v1" {
		t.Fatalf("the cookie: %+v (token %q)", c, w.aliceTok)
	}
	if old := cookieOf(rec, "roxy_token"); old == nil || old.MaxAge >= 0 {
		t.Errorf("the cookie that carried the token is not told to go: %+v", old)
	}
	media := func(r *http.Request) { r.AddCookie(&http.Cookie{Name: auth.MediaCookie, Value: c.Value}) }

	// What it opens: pictures and a song.
	opens := []string{
		"/v1/items/item1/images/poster",
		"/v1/me/profiles/" + w.aliceProf + "/avatar",
		"/v1/sources/src1/trickplay/0",
	}
	for _, p := range opens {
		if rec := do(http.MethodGet, p, media); rec.Code != 200 {
			t.Errorf("the cookie: GET %s = %d, want 200", p, rec.Code)
		}
	}
	// (No music in this world: the routes answer, and not with "who are you".)
	for _, mp := range [][2]string{{"GET", "/v1/music/art/0123456789abcdef0123456789abcdef01234567"}, {"GET", "/v1/music/tracks/nosuch/stream"}, {"HEAD", "/v1/music/tracks/nosuch/stream"}} {
		if rec := do(mp[0], mp[1], media); rec.Code == 401 || rec.Code == 403 {
			t.Errorf("the cookie: %s %s = %d", mp[0], mp[1], rec.Code)
		}
	}

	// What it does not: every other read. The account, the lists, a film, its subtitles,
	// what a conversion costs, the settings, the app's update file.
	for _, p := range []string{
		"/v1/auth/me", "/v1/items", "/v1/items/item1", "/v1/items/item1/details", "/v1/home", "/v1/me/resume", "/v1/me/history",
		"/v1/me/profiles", "/v1/users", "/v1/devices", "/v1/sessions/active", "/v1/auth/keys", "/v1/settings/arr", "/v1/settings/tmdb",
		"/v1/library/browse", "/v1/library/folders", "/v1/discover", "/v1/legal/status",
		"/v1/sources/src1", "/v1/sources/src1/token", "/v1/stream/src1", "/v1/sources/src1/subtitles/1000", "/v1/sources/src1/attachments/3",
		"/v1/sources/src1/trickplay", "/v1/sources/src1/remux", "/v1/sources/src1/remux/start", "/v1/sources/src1/transcode",
		"/v1/items/item1/images/poster/candidates", "/v1/apps/tv/latest?package=tv", "/v1/apps/tv/download?package=tv",
		"/v1/music", "/v1/music/search?q=a", "/v1/music/tracks", "/v1/music/tracks/x", "/v1/music/tracks/x/lyrics", "/v1/music/tracks/x/waveform",
		"/v1/music/artists", "/v1/music/albums", "/v1/music/playlists", "/v1/music/folders", "/v1/music/scan",
		// Paths made to look like one of its routes.
		"/v1/music/artists/trickplay", "/v1/music/albums/images", "/v1/music/tracks/x%2Fimages%2Fposter/lyrics",
		"/v1/items/item1%2Fimages%2Fposter", "/v1/sources/src1%2Ftrickplay%2F0/token",
	} {
		if rec := do(http.MethodGet, p, media); rec.Code != 401 {
			t.Errorf("the cookie: GET %s = %d, want 401", p, rec.Code)
		}
	}
	// And no change of anything, on its own routes or any other; it cannot renew itself.
	for _, mp := range [][2]string{
		{"PUT", "/v1/items/item1/images/poster"}, {"DELETE", "/v1/items/item1/images/poster"}, {"POST", "/v1/items/item1/images/poster"},
		{"DELETE", "/v1/music/tracks/x/stream"}, {"POST", "/v1/sources/src1/trickplay/0"},
		{"POST", "/v1/me/progress"}, {"POST", "/v1/me/played/item1"}, {"POST", "/v1/me/favorite/item1"}, {"POST", "/v1/me/password"},
		{"POST", "/v1/auth/logout"}, {"POST", "/v1/auth/cookie"}, {"POST", "/v1/users"}, {"POST", "/v1/music/tracks/x/played"},
		{"POST", "/v1/music/playlists"}, {"DELETE", "/v1/me/profiles/" + w.aliceProf}, {"POST", "/v1/library/scan"},
	} {
		// 401, or 405 where the route has no such method at all: refused either way.
		if rec := do(mp[0], mp[1], media); rec.Code != 401 && rec.Code != 405 {
			t.Errorf("the cookie: %s %s = %d, want it refused", mp[0], mp[1], rec.Code)
		}
	}
	// Somebody else's picture stays theirs.
	if rec := do(http.MethodGet, "/v1/me/profiles/"+w.adminProf+"/avatar", media); rec.Code == 200 {
		t.Error("the cookie opened another login's avatar")
	}

	// It is not a token, wherever it is put.
	if rec := do(http.MethodGet, "/v1/auth/me", bearer(c.Value)); rec.Code != 401 {
		t.Errorf("the cookie's value as a Bearer token: %d", rec.Code)
	}
	if rec := do(http.MethodGet, "/v1/stream/src1?mt="+c.Value, nil); rec.Code != 401 {
		t.Errorf("the cookie's value as a media token: %d", rec.Code)
	}
	if rec := do(http.MethodGet, "/v1/items/item1/images/poster?api_key="+c.Value, nil); rec.Code != 401 {
		t.Errorf("the cookie's value in the address: %d", rec.Code)
	}
	// Nor is a media token a cookie.
	mt, _, err := w.authSvc.NewMediaToken(ctx, "src1", w.alice.ID, w.aliceDev.ID, "")
	if err != nil {
		t.Fatal(err)
	}
	if rec := do(http.MethodGet, "/v1/items/item1/images/poster", func(r *http.Request) { r.AddCookie(&http.Cookie{Name: auth.MediaCookie, Value: mt}) }); rec.Code != 401 {
		t.Errorf("a media token as the cookie: %d", rec.Code)
	}

	// The cookie from before, which IS the token: read by nothing any more, and the
	// browser is told to drop it, whatever the request.
	old := func(r *http.Request) { r.AddCookie(&http.Cookie{Name: "roxy_token", Value: w.aliceTok}) }
	for _, p := range []string{"/v1/items/item1/images/poster", "/v1/stream/src1", "/v1/auth/me", "/v1/items"} {
		rec := do(http.MethodGet, p, old)
		if rec.Code != 401 {
			t.Errorf("the token as a cookie: GET %s = %d, want 401", p, rec.Code)
		}
		if gone := cookieOf(rec, "roxy_token"); gone == nil || gone.MaxAge >= 0 {
			t.Errorf("GET %s: the browser is not told to drop the token cookie: %v", p, rec.Result().Cookies())
		}
	}
	// A tab left open through the update: its next call with a header brings the new
	// cookie back with it, so its pictures work again without a reload.
	rec = do(http.MethodGet, "/v1/auth/me", func(r *http.Request) { bearer(w.aliceTok)(r); old(r) })
	if nc := cookieOf(rec, auth.MediaCookie); rec.Code != 200 || nc == nil || nc.Value != c.Value {
		t.Errorf("a call from a browser with the old cookie: %d, new cookie %+v", rec.Code, nc)
	}
	// Without the old cookie no call hands cookies out: the apps never asked for one.
	if rec := do(http.MethodGet, "/v1/auth/me", bearer(w.aliceTok)); len(rec.Result().Cookies()) != 0 {
		t.Errorf("an ordinary call was answered with cookies: %v", rec.Result().Cookies())
	}

	// A disabled user's cookie opens nothing; enabled again, it works again.
	w.alice.IsDisabled = true
	if err := w.st.UpdateUser(ctx, w.alice); err != nil {
		t.Fatal(err)
	}
	if rec := do(http.MethodGet, opens[0], media); rec.Code != 401 {
		t.Errorf("a disabled user's cookie: %d", rec.Code)
	}
	w.alice.IsDisabled = false
	if err := w.st.UpdateUser(ctx, w.alice); err != nil {
		t.Fatal(err)
	}
	// Signing out ends it: the answer says so, and the value is dead at once.
	rec = do(http.MethodPost, "/v1/auth/logout", bearer(w.aliceTok))
	if gone := cookieOf(rec, auth.MediaCookie); rec.Code != 204 || gone == nil || gone.MaxAge >= 0 {
		t.Errorf("signing out: %d %v", rec.Code, rec.Result().Cookies())
	}
	for _, p := range opens {
		if rec := do(http.MethodGet, p, media); rec.Code != 401 {
			t.Errorf("the cookie after signing out: GET %s = %d, want 401", p, rec.Code)
		}
	}
}

// Every route named for the cookie and for the rate limit is a route the router has,
// under exactly that name: a route renamed or moved must not fall out of its rule
// without this failing. And nothing but GET and HEAD is ever named.
func TestRoutesNamedInRulesExist(t *testing.T) {
	w := newAuthWorld(t)
	have := map[string]bool{}
	err := chi.Walk(w.h.(chi.Routes), func(method, route string, _ http.Handler, _ ...func(http.Handler) http.Handler) error {
		have[method+" "+strings.TrimSuffix(route, "/")] = true
		return nil
	})
	if err != nil {
		t.Fatal(err)
	}
	for name, set := range map[string]map[string]bool{"cookieRoutes": cookieRoutes, "unmeteredRoutes": unmeteredRoutes} {
		for route := range set {
			if !have[route] {
				t.Errorf("%s names %q, which is not a route", name, route)
			}
			if !strings.HasPrefix(route, "GET ") && !strings.HasPrefix(route, "HEAD ") {
				t.Errorf("%s names %q: only reads may be named", name, route)
			}
		}
	}
	// What the cookie opens is a part of what is not counted: a page of pictures is both.
	// (An avatar is one small picture. An archive is one request, counted like any other,
	// so that one that is refused cannot be asked for without end.)
	counted := map[string]bool{"GET /v1/me/profiles/{id}/avatar": true, "GET /v1/music/albums/{id}/download": true, "GET /v1/music/playlists/{id}/download": true}
	for route := range cookieRoutes {
		if !counted[route] && !unmeteredRoutes[route] {
			t.Errorf("%q is opened by the cookie and counted against the rate limit", route)
		}
	}
	// The router's own word for a request is what the rules are looked up by.
	for path, want := range map[string]string{
		"/v1/music/tracks/8e0053e3/stream":       "GET /v1/music/tracks/{id}/stream",
		"/v1/items/abc/images/poster?w=300":      "GET /v1/items/{id}/images/{type}",
		"/v1/sources/abc/trickplay/3":            "GET /v1/sources/{id}/trickplay/{n}",
		"/v1/me/profiles/p1/avatar":              "GET /v1/me/profiles/{id}/avatar",
		"/v1/music/art/afcf5ef5":                 "GET /v1/music/art/{hash}",
		"/v1/no/such/thing":                      "",
		"/index.html":                            "",
		"/v1/music/tracks/a%2Fb/stream":          "GET /v1/music/tracks/{id}/stream", // one id, with a slash in it: still a song's route, for an id no song has
		"/v1/music/tracks/a%2Fimages%2Fb":        "GET /v1/music/tracks/{id}",
		"/v1/music/artists/trickplay":            "GET /v1/music/artists/{id}",
		"/v1/items/abc/images/poster/candidates": "GET /v1/items/{id}/images/{type}/candidates",
	} {
		if got := matchedRoute(w.h.(chi.Routes), httptest.NewRequest(http.MethodGet, path, nil)); got != want {
			t.Errorf("GET %s is the route %q, want %q", path, got, want)
		}
	}
}

// A signed-in user reaches nothing outside their permissions: another user's profile
// (its avatar, its settings) is not found; a profile header naming another user's
// profile is not honoured; a basic user gets 403 from admin endpoints, including the
// ones that touch media (refreshing, identifying, replacing artwork, scanning, folders).
func TestUsersStayWithinTheirPermissions(t *testing.T) {
	ctx := context.Background()
	w := newAuthWorld(t)
	alice := bearer(w.aliceTok)
	if rec := w.do(http.MethodGet, "/v1/me/profiles/"+w.adminProf+"/avatar", alice); rec.Code != 404 {
		t.Errorf("another user's avatar: %d, want 404", rec.Code)
	}
	if rec := w.do(http.MethodPatch, "/v1/me/profiles/"+w.adminProf, alice); rec.Code != 404 {
		t.Errorf("another user's profile: PATCH = %d, want 404", rec.Code)
	}
	if rec := w.do(http.MethodDelete, "/v1/me/profiles/"+w.adminProf, alice); rec.Code != 404 {
		t.Errorf("another user's profile: DELETE = %d, want 404", rec.Code)
	}
	// Watch state written with another user's profile in the header is refused: it lands
	// on neither profile (it used to land on alice's default one, under the other's name).
	r := httptest.NewRequest(http.MethodPost, "/v1/me/played/item1", nil)
	r.Header.Set("Authorization", "Bearer "+w.aliceTok)
	r.Header.Set("X-Roxy-Profile", w.adminProf)
	r.RemoteAddr = "192.168.1.50:5000"
	rec := httptest.NewRecorder()
	w.h.ServeHTTP(rec, r)
	if rec.Code != 409 || rec.Header().Get(auth.ProfileGoneHeader) == "" {
		t.Fatalf("mark watched on another user's profile: %d %s, want a marked 409", rec.Code, rec.Body)
	}
	if d, _ := w.st.GetUserItemData(ctx, w.adminProf, "g1"); d != nil && d.Played {
		t.Error("alice marked an item watched on the admin's profile")
	}
	if d, _ := w.st.GetUserItemData(ctx, w.aliceProf, "g1"); d != nil && d.Played {
		t.Error("a mark naming another user's profile landed on alice's own")
	}
	// Her profile list still answers with that header, so the app can pick again.
	r = httptest.NewRequest(http.MethodGet, "/v1/me/profiles", nil)
	r.Header.Set("Authorization", "Bearer "+w.aliceTok)
	r.Header.Set("X-Roxy-Profile", w.adminProf)
	r.RemoteAddr = "192.168.1.50:5000"
	rec = httptest.NewRecorder()
	w.h.ServeHTTP(rec, r)
	if rec.Code != 200 || !strings.Contains(rec.Body.String(), w.aliceProf) || strings.Contains(rec.Body.String(), w.adminProf) {
		t.Errorf("profile list with another user's profile named: %d %s", rec.Code, rec.Body)
	}
	for _, c := range []struct{ method, path string }{
		{http.MethodPost, "/v1/items/item1/refresh"}, {http.MethodGet, "/v1/items/item1/identify"},
		{http.MethodPost, "/v1/items/item1/identify"}, {http.MethodPut, "/v1/items/item1/metadata"},
		{http.MethodPut, "/v1/items/item1/images/poster"}, {http.MethodGet, "/v1/items/item1/images/poster/candidates"},
		{http.MethodPost, "/v1/libraries/scan"}, {http.MethodPost, "/v1/library/scan"},
		{http.MethodGet, "/v1/library/folders"}, {http.MethodGet, "/v1/library/browse"},
		{http.MethodGet, "/v1/library/manage"}, {http.MethodPost, "/v1/segments/detect"},
		{http.MethodGet, "/v1/users"}, {http.MethodGet, "/v1/auth/keys"}, {http.MethodGet, "/v1/settings/arr"},
		{http.MethodGet, "/v1/webhooks/events"}, {http.MethodPost, "/v1/webhooks/sonarr"},
	} {
		if rec := w.do(c.method, c.path, alice); rec.Code != 403 {
			t.Errorf("basic user: %s %s = %d, want 403", c.method, c.path, rec.Code)
		}
	}
	// The admin passes the same checks (not a blanket refusal).
	if rec := w.do(http.MethodGet, "/v1/library/folders", bearer(w.adminTok)); rec.Code != 200 {
		t.Errorf("admin: GET /v1/library/folders = %d", rec.Code)
	}
}
