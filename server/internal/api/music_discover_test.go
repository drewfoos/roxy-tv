package api

import (
	"bytes"
	"encoding/json"
	"image"
	"image/color"
	"image/jpeg"
	"image/png"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/musicdiscover"
	"github.com/roxy-media/roxy/server/internal/musicsource"
	"github.com/roxy-media/roxy/server/internal/musicsource/sourcetest"
)

// The tracker of the gets looks often in these tests, and the background's calls to a
// stand-in source go a few milliseconds apart. Set before any router is made: every
// router's tracker reads them.
func init() {
	musicsource.BackgroundGap = 5 * time.Millisecond
	musicdiscover.TrackEvery = 30 * time.Millisecond
	musicdiscover.ArrivalEvery = 50 * time.Millisecond
	musicdiscover.AwayEvery = 50 * time.Millisecond
}

// discoverPage is GET /v1/music/discover as a client reads it.
type discoverPage struct {
	Source struct {
		Name      string `json:"name"`
		Problem   string `json:"problem"`
		CanGet    bool   `json:"canGet"`
		CanSearch bool   `json:"canSearch"`
	} `json:"source"`
	Making bool `json:"making"`
	Rows   []struct {
		Key   string               `json:"key"`
		Title string               `json:"title"`
		Items []musicdiscover.Card `json:"items"`
	} `json:"rows"`
	Gets   []musicdiscover.Get  `json:"gets"`
	Limits musicdiscover.Limits `json:"limits"`
}

// row is the page's row whose key begins so (nil: none).
func (p *discoverPage) row(key string) []musicdiscover.Card {
	for _, r := range p.Rows {
		if r.Key == key || strings.HasPrefix(r.Key, key+":") {
			return r.Items
		}
	}
	return nil
}

// setSource saves a source's address and key as the admin does.
func (w *musicWorld) setSource(url, key string) {
	w.t.Helper()
	if rec := w.do("PUT", "/v1/settings/music-source", w.adminTok, map[string]string{"url": url, "apiKey": key}); rec.Code != 200 {
		w.t.Fatalf("saving the source: %d %s", rec.Code, rec.Body.String())
	}
}

// eventually asks until ok says so (the source is asked behind the answers).
func (w *musicWorld) eventually(what string, ok func() bool) {
	w.t.Helper()
	deadline := time.Now().Add(15 * time.Second)
	for time.Now().Before(deadline) {
		if ok() {
			return
		}
		time.Sleep(60 * time.Millisecond)
	}
	w.t.Fatalf("it never came to pass: %s", what)
}

// discover is the profile's page once its rows are made.
func (w *musicWorld) discover(tok string) *discoverPage {
	w.t.Helper()
	var page discoverPage
	w.eventually("the rows are made", func() bool {
		w.get("/v1/music/discover", tok, 200, &page)
		return !page.Making
	})
	return &page
}

// discoverWorld is the browse world with a stand-in source saved, and alice a listener
// of "Apple" (by Ann): the source says "Pear" and "Plum" (by Zed) are like it.
func discoverWorld(t *testing.T) (*musicWorld, *sourcetest.Source) {
	t.Helper()
	w := browseWorld(t)
	src := sourcetest.New(t)
	src.Similar["Apple"] = []musicsource.Song{sourcetest.Song("Pear", "Zed", 180), sourcetest.Song("Plum", "Zed", 200)}
	src.Pictures["p-pear"] = colouredPNG(t, 900, 900)
	id := w.songIDs()
	for i := 0; i < 3; i++ {
		at := time.Now().Add(-time.Duration(i+1) * time.Hour)
		if rec := w.do("POST", "/v1/music/tracks/"+id["Apple"]+"/played", w.aliceTok, map[string]any{"at": at.UnixMilli()}); rec.Code >= 300 {
			t.Fatalf("a play: %d %s", rec.Code, rec.Body.String())
		}
	}
	w.setSource(src.URL, src.Key)
	return w, src
}

func colouredPNG(t *testing.T, wide, high int) []byte {
	t.Helper()
	img := image.NewRGBA(image.Rect(0, 0, wide, high))
	for y := 0; y < high; y++ {
		for x := 0; x < wide; x++ {
			img.Set(x, y, color.RGBA{uint8(x), uint8(y), 90, 255})
		}
	}
	var buf bytes.Buffer
	if err := png.Encode(&buf, img); err != nil {
		t.Fatal(err)
	}
	return buf.Bytes()
}

// keysSeen is an address that notes every key it is sent, and answers nothing useful.
type keysSeen struct {
	mu   sync.Mutex
	keys []string
	*httptest.Server
}

func newKeysSeen(t *testing.T) *keysSeen {
	k := &keysSeen{}
	k.Server = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		k.mu.Lock()
		k.keys = append(k.keys, r.Header.Get("X-Api-Key"))
		k.mu.Unlock()
		http.NotFound(w, r)
	}))
	t.Cleanup(k.Close)
	return k
}

func (k *keysSeen) saw(key string) bool {
	k.mu.Lock()
	defer k.mu.Unlock()
	for _, got := range k.keys {
		if got == key {
			return true
		}
	}
	return false
}

// The source's address and key are the admin's to set. The key is never said back; a
// saved key is used again only for the address it was saved for, by a save and by a
// test alike; and the apps hear of Discover only once the source has answered.
func TestTheMusicSourceIsSetByTheAdmin(t *testing.T) {
	w := browseWorld(t)
	src := sourcetest.New(t)
	type settings struct {
		URL        string `json:"url"`
		APIKey     string `json:"apiKey"`
		Configured bool   `json:"configured"`
		On         bool   `json:"on"`
	}
	type me struct {
		MusicDiscover bool `json:"musicDiscover"`
	}
	var got settings
	var who me
	w.get("/v1/settings/music-source", w.adminTok, 200, &got)
	if got != (settings{}) {
		t.Fatalf("with none set: %+v", got)
	}
	w.get("/v1/auth/me", w.aliceTok, 200, &who)
	if who.MusicDiscover {
		t.Fatal("the apps are told of Discover with no source set")
	}
	if rec := w.do("GET", "/v1/music/discover", w.aliceTok, nil); rec.Code != 404 || !strings.Contains(rec.Body.String(), `"code":"no_source"`) {
		t.Fatalf("the rows with no source: %d %s", rec.Code, rec.Body.String())
	}
	for _, r := range [][2]string{{"GET", "/v1/settings/music-source"}, {"PUT", "/v1/settings/music-source"}, {"POST", "/v1/settings/music-source/test"}} {
		if rec := w.do(r[0], r[1], w.aliceTok, map[string]string{"url": src.URL, "apiKey": src.Key}); rec.Code != 403 {
			t.Errorf("%s %s as an ordinary account = %d, want 403", r[0], r[1], rec.Code)
		}
	}

	// A test asks the address what it is, and saves nothing.
	var about struct {
		Name string   `json:"name"`
		Can  []string `json:"can"`
	}
	rec := w.do("POST", "/v1/settings/music-source/test", w.adminTok, map[string]string{"url": src.URL, "apiKey": src.Key})
	if err := json.Unmarshal(rec.Body.Bytes(), &about); rec.Code != 200 || err != nil || about.Name != "Stand-in source" || !strings.Contains(strings.Join(about.Can, " "), "fetch") {
		t.Fatalf("a test of a good address: %d %s", rec.Code, rec.Body.String())
	}
	w.get("/v1/settings/music-source", w.adminTok, 200, &got)
	if got.Configured {
		t.Fatal("a test saved the source")
	}
	for name, c := range map[string]struct {
		url, key, code string
	}{
		"a wrong key":          {src.URL, "not-the-key", "source_key"},
		"not a source":         {newKeysSeen(t).URL, "any", "not_a_source"},
		"nothing there":        {"http://127.0.0.1:1", "any", "source_away"},
		"not an address":       {"ftp://example.org", "any", ""},
		"an address with more": {src.URL + "/?x=1", "any", ""},
	} {
		rec := w.do("POST", "/v1/settings/music-source/test", w.adminTok, map[string]string{"url": c.url, "apiKey": c.key})
		if c.code == "" {
			if rec.Code != 400 {
				t.Errorf("a test of %s = %d, want 400", name, rec.Code)
			}
			continue
		}
		if rec.Code != 502 || !strings.Contains(rec.Body.String(), `"code":"`+c.code+`"`) {
			t.Errorf("a test of %s = %d %s, want 502 %s", name, rec.Code, rec.Body.String(), c.code)
		}
		// What the address itself said is for the log, never for the answer.
		if strings.Contains(rec.Body.String(), "127.0.0.1") || strings.Contains(rec.Body.String(), "connection refused") {
			t.Errorf("a test of %s passes on what the address said: %s", name, rec.Body.String())
		}
	}

	// Saved: the key is masked from then on. The source is asked what it is before the
	// save is answered, so the answer says that it does, and the apps hear of Discover
	// from that moment (the page that saved it asks who it is right after).
	rec = w.do("PUT", "/v1/settings/music-source", w.adminTok, map[string]string{"url": src.URL + "/", "apiKey": src.Key})
	if err := json.Unmarshal(rec.Body.Bytes(), &got); rec.Code != 200 || err != nil || got.URL != src.URL || got.APIKey != maskedKey || !got.Configured || !got.On {
		t.Fatalf("saved: %d %s", rec.Code, rec.Body.String())
	}
	if strings.Contains(rec.Body.String(), src.Key) {
		t.Fatal("the key is said back")
	}
	w.get("/v1/auth/me", w.aliceTok, 200, &who)
	if !who.MusicDiscover {
		t.Fatal("the apps are not told Discover is on right after the save that the source answered")
	}
	w.get("/v1/settings/music-source", w.adminTok, 200, &got)
	if !got.On || got.APIKey != maskedKey {
		t.Fatalf("once it answered: %+v", got)
	}

	// The masked key stands for the saved one, at the saved address only.
	other := newKeysSeen(t)
	if rec := w.do("POST", "/v1/settings/music-source/test", w.adminTok, map[string]string{"url": src.URL, "apiKey": maskedKey}); rec.Code != 200 {
		t.Errorf("a test with the saved key at its own address = %d %s", rec.Code, rec.Body.String())
	}
	if rec := w.do("POST", "/v1/settings/music-source/test", w.adminTok, map[string]string{"url": other.URL, "apiKey": maskedKey}); rec.Code != 400 {
		t.Errorf("a test with the saved key at another address = %d, want 400", rec.Code)
	}
	if rec := w.do("PUT", "/v1/settings/music-source", w.adminTok, map[string]string{"url": other.URL, "apiKey": maskedKey}); rec.Code != 400 {
		t.Errorf("a save of another address with the saved key = %d, want 400", rec.Code)
	}
	if other.saw(src.Key) {
		t.Fatal("the saved key was sent to another address")
	}
	w.get("/v1/settings/music-source", w.adminTok, 200, &got)
	if got.URL != src.URL {
		t.Fatalf("a refused save changed the address: %+v", got)
	}
	// The same address saved again with the masked key keeps the key: the source goes on answering.
	w.setSource(src.URL, maskedKey)
	src.Forget()
	if rec := w.do("POST", "/v1/settings/music-source/test", w.adminTok, map[string]string{"url": src.URL, "apiKey": maskedKey}); rec.Code != 200 {
		t.Errorf("after a save with the masked key the source refuses: %d %s", rec.Code, rec.Body.String())
	}
	for _, c := range src.Calls("") {
		if c.Key != src.Key {
			t.Errorf("the source was sent the key %q", c.Key)
		}
	}
	// A save without a key, and one with an address that is not one, are refused.
	for name, body := range map[string]map[string]string{
		"no key":         {"url": src.URL, "apiKey": ""},
		"not an address": {"url": "file:///etc/passwd", "apiKey": "k"},
		"a key in it":    {"url": "http://user:pass@127.0.0.1:9", "apiKey": "k"},
	} {
		if rec := w.do("PUT", "/v1/settings/music-source", w.adminTok, body); rec.Code != 400 {
			t.Errorf("a save with %s = %d, want 400", name, rec.Code)
		}
	}

	// An address nothing answers at is saved all the same (the source may be down for a
	// moment), says so, and shows nothing of Discover until it answers.
	rec = w.do("PUT", "/v1/settings/music-source", w.adminTok, map[string]string{"url": "http://127.0.0.1:1", "apiKey": "k"})
	if err := json.Unmarshal(rec.Body.Bytes(), &got); rec.Code != 200 || err != nil || !got.Configured || got.On {
		t.Fatalf("saved with nothing answering: %d %s", rec.Code, rec.Body.String())
	}
	w.get("/v1/auth/me", w.aliceTok, 200, &who)
	if who.MusicDiscover {
		t.Fatal("the apps are told of Discover with a source that never answered")
	}

	// An empty address takes the source away: nothing of Discover is shown any more.
	w.setSource("", "")
	w.get("/v1/settings/music-source", w.adminTok, 200, &got)
	w.get("/v1/auth/me", w.aliceTok, 200, &who)
	if got != (settings{}) || who.MusicDiscover {
		t.Fatalf("with the source taken away: %+v, me says %v", got, who.MusicDiscover)
	}
	if rec := w.do("GET", "/v1/music/discover", w.aliceTok, nil); rec.Code != 404 {
		t.Errorf("the rows with the source taken away: %d", rec.Code)
	}
}

// Discover through the router: the rows of a profile, a card's picture from the
// server's own copy (also with the browser's cookie, at the server's widths), a song
// hidden, and the refusals by name.
func TestMusicDiscoverThroughTheRouter(t *testing.T) {
	w, src := discoverWorld(t)
	page := w.discover(w.aliceTok)
	cards := page.row("because")
	if len(cards) != 2 || cards[0].Title != "Pear" || cards[0].Ref != "s-pear" || cards[0].Art != "p-pear" || cards[0].Key == "" ||
		cards[0].Why != "like Apple" || len(cards[0].Artists) != 1 || cards[0].Artists[0].Name != "Zed" || cards[0].Seconds != 180 {
		t.Fatalf("the row = %+v (rows %+v)", cards, page.Rows)
	}
	if page.Source.Name != "Stand-in source" || !page.Source.CanGet || !page.Source.CanSearch || page.Source.Problem != "" {
		t.Errorf("the source = %+v", page.Source)
	}
	if page.Limits != (musicdiscover.Limits{AtOnce: 3, PerDay: 50}) || len(page.Gets) != 0 {
		t.Errorf("limits %+v, gets %+v", page.Limits, page.Gets)
	}
	// Asked again unchanged: 304.
	rec := w.do("GET", "/v1/music/discover", w.aliceTok, nil)
	if tag := rec.Header().Get("ETag"); tag == "" {
		t.Error("the rows have no ETag")
	} else if again := w.do("GET", "/v1/music/discover", w.aliceTok, nil, func(r *http.Request) { r.Header.Set("If-None-Match", tag) }); again.Code != 304 {
		t.Errorf("the rows asked again unchanged = %d, want 304", again.Code)
	}

	// The picture: the server's own JPEG, no wider than asked, at one of its widths.
	src.Forget()
	rec = w.do("GET", "/v1/music/discover/art/p-pear", w.aliceTok, nil)
	img, err := jpeg.Decode(bytes.NewReader(rec.Body.Bytes()))
	if rec.Code != 200 || err != nil || rec.Header().Get("Content-Type") != "image/jpeg" || img.Bounds().Dx() != musicsource.PictureWidth {
		t.Fatalf("the picture: %d %s %v", rec.Code, rec.Header().Get("Content-Type"), err)
	}
	rec = w.do("GET", "/v1/music/discover/art/p-pear?w=100", w.aliceTok, nil)
	img, err = jpeg.Decode(bytes.NewReader(rec.Body.Bytes()))
	if rec.Code != 200 || err != nil || img.Bounds().Dx() != snapWidth(100) {
		t.Fatalf("the picture at 100: %d %v, %d wide (want %d)", rec.Code, err, img.Bounds().Dx(), snapWidth(100))
	}
	if n := len(src.Calls("/v1/art/")); n != 1 {
		t.Errorf("the source was asked for the picture %d times, want once", n)
	}
	// With the browser's cookie alone; and a key the source never named is not asked of it.
	rec = w.do("POST", "/v1/auth/cookie", w.aliceTok, nil)
	var cookie *http.Cookie
	for _, c := range rec.Result().Cookies() {
		if c.Name == "roxy_media" {
			cookie = c
		}
	}
	if cookie == nil {
		t.Fatal("no media cookie")
	}
	with := func(r *http.Request) { r.AddCookie(cookie) }
	if rec := w.do("GET", "/v1/music/discover/art/p-pear?w=100", "", nil, with); rec.Code != 200 {
		t.Errorf("the picture with the cookie = %d", rec.Code)
	}
	if rec := w.do("GET", "/v1/music/discover", "", nil, with); rec.Code != 401 {
		t.Errorf("the cookie read the rows: %d", rec.Code)
	}
	src.Forget()
	src.Pictures["never-named"] = colouredPNG(t, 10, 10)
	if rec := w.do("GET", "/v1/music/discover/art/never-named", w.aliceTok, nil); rec.Code != 404 || len(src.Calls("")) != 0 {
		t.Errorf("a key the source never named: %d, %d calls to the source", rec.Code, len(src.Calls("")))
	}
	if rec := w.do("GET", "/v1/music/discover/art/..%2F..%2Froxy.db", w.aliceTok, nil); rec.Code != 404 {
		t.Errorf("a key that is a path = %d", rec.Code)
	}

	// Not interested: the card goes, and comes back when that is undone.
	hide := map[string]any{"kind": "song", "title": "Plum", "artists": []string{"Zed"}}
	if rec := w.do("POST", "/v1/music/discover/hide", w.aliceTok, hide); rec.Code != 204 {
		t.Fatalf("hiding: %d %s", rec.Code, rec.Body.String())
	}
	if cards := w.discover(w.aliceTok).row("because"); len(cards) != 1 || cards[0].Title != "Pear" {
		t.Errorf("after hiding Plum: %+v", cards)
	}
	hide["undo"] = true
	if rec := w.do("POST", "/v1/music/discover/hide", w.aliceTok, hide); rec.Code != 204 {
		t.Fatalf("showing again: %d", rec.Code)
	}
	if cards := w.discover(w.aliceTok).row("because"); len(cards) != 2 {
		t.Errorf("after showing Plum again: %+v", cards)
	}
	if rec := w.do("POST", "/v1/music/discover/hide", w.aliceTok, map[string]any{"kind": "film", "title": "x"}); rec.Code != 400 {
		t.Errorf("hiding a kind there is none of = %d", rec.Code)
	}

	// The refusals a client tells apart, by name.
	for name, c := range map[string]struct {
		method, path string
		body         any
		status       int
		code         string
	}{
		"a song never shown":         {"POST", "/v1/music/discover/gets", map[string]any{"ref": "s-never"}, 404, "unknown_song"},
		"a song the library has":     {"POST", "/v1/music/discover/gets", map[string]any{"ref": "s-x", "title": "Berry", "artists": []string{"Ann"}}, 409, "in_library"},
		"a get there is none of":     {"DELETE", "/v1/music/discover/gets/none", nil, 404, "not_found"},
		"an artist it knows not":     {"GET", "/v1/music/discover/artists/a-nobody", nil, 404, "not_found"},
		"songs like one never shown": {"GET", "/v1/music/discover/songs/s-never/similar", nil, 404, "unknown_song"},
	} {
		rec := w.do(c.method, c.path, w.aliceTok, c.body)
		if rec.Code != c.status || !strings.Contains(rec.Body.String(), `"code":"`+c.code+`"`) {
			t.Errorf("%s: %d %s, want %d %s", name, rec.Code, rec.Body.String(), c.status, c.code)
		}
	}
	// "In the library" says which song it is.
	rec = w.do("POST", "/v1/music/discover/gets", w.aliceTok, map[string]any{"ref": "s-x", "title": "Berry", "artists": []string{"Ann"}})
	if !strings.Contains(rec.Body.String(), `"trackId":"`+w.songIDs()["Berry"]+`"`) {
		t.Errorf("in the library: %s", rec.Body.String())
	}
	// The source away: its own failure is a 502 by name, and its words stay in the log.
	src.Lock()
	src.Status["/v1/search"], src.Refusal = 500, `{"error":"a secret of the source's"}`
	src.Unlock()
	rec = w.do("GET", "/v1/music/discover/search?q=pears", w.aliceTok, nil)
	if rec.Code != 502 || !strings.Contains(rec.Body.String(), `"code":"source_away"`) || strings.Contains(rec.Body.String(), "secret") {
		t.Errorf("a search with the source failing: %d %s", rec.Code, rec.Body.String())
	}
	src.Lock()
	src.Status["/v1/search"], src.Refusal = 503, `{"error":"holding back","code":"later","retryAfter":120}`
	src.Unlock()
	rec = w.do("GET", "/v1/music/discover/search?q=plums", w.aliceTok, nil)
	if rec.Code != 503 || !strings.Contains(rec.Body.String(), `"code":"source_later"`) || rec.Header().Get("Retry-After") == "" {
		t.Errorf("a search with the source holding back: %d %s (Retry-After %q)", rec.Code, rec.Body.String(), rec.Header().Get("Retry-After"))
	}
}

// A get through the router, with the server's own tracker and scanner: asked for (202),
// asked for again (200, the same get), fetched by the source into a music folder, found
// there by a scan and matched back to its card; and how many may be under way.
func TestAGetThroughTheRouter(t *testing.T) {
	w, src := discoverWorld(t)
	w.discover(w.aliceTok)
	// The source "fetches" by writing the song into the music folder, as a real one
	// does, and says it arrived (under a title of its own: found by its tags).
	src.OnFetch = func(id, ref, by string) {
		if ref != "s-pear" {
			return
		}
		w.song("Zed/Pears/01 - Pear.mp3", nil, "title", "Pear (Remastered)", "artist", "Zed", "album", "Pears", "__duration", "180")
		src.Set(id, func(f *musicsource.Fetch) {
			f.State = musicsource.FetchDone
			f.Arrived = &musicsource.Arrived{Title: "Pear (Remastered)", Artists: []string{"Zed"}, Album: "Pears", Seconds: 180, Codec: "mp3"}
		})
	}
	var got musicdiscover.Get
	rec := w.do("POST", "/v1/music/discover/gets", w.aliceTok, map[string]any{"ref": "s-pear"})
	if err := json.Unmarshal(rec.Body.Bytes(), &got); rec.Code != 202 || err != nil || got.ID == "" || got.Title != "Pear" || got.Artist != "Zed" || got.Art != "p-pear" {
		t.Fatalf("asked for: %d %s", rec.Code, rec.Body.String())
	}
	var again musicdiscover.Get
	rec = w.do("POST", "/v1/music/discover/gets", w.aliceTok, map[string]any{"ref": "s-pear"})
	if err := json.Unmarshal(rec.Body.Bytes(), &again); rec.Code != 200 || err != nil || again.ID != got.ID {
		t.Fatalf("asked for again: %d %s", rec.Code, rec.Body.String())
	}
	var list struct {
		Gets   []musicdiscover.Get  `json:"gets"`
		Limits musicdiscover.Limits `json:"limits"`
	}
	w.eventually("the song arrives and is found in the library", func() bool {
		w.get("/v1/music/discover/gets", w.aliceTok, 200, &list)
		return len(list.Gets) == 1 && list.Gets[0].State == "done"
	})
	g := list.Gets[0]
	if g.TrackID == "" || g.Track == nil || g.Track.Title != "Pear (Remastered)" || g.Track.Artist != "Zed" {
		t.Fatalf("the get once arrived = %+v", g)
	}
	if n := len(src.Calls("/v1/fetches")); n < 2 {
		t.Errorf("the source was asked about its fetches %d times", n)
	}
	// The card is the library's own song now, and the song is in the library's lists.
	cards := w.discover(w.aliceTok).row("because")
	if len(cards) == 0 || cards[0].Title != "Pear" || cards[0].Track == nil || cards[0].Track.ID != g.TrackID || cards[0].Get == nil || cards[0].Get.State != "done" {
		t.Fatalf("the card once arrived = %+v", cards)
	}
	if id := w.songIDs()["Pear (Remastered)"]; id != g.TrackID {
		t.Errorf("the library's song is %q, the get's %q", id, g.TrackID)
	}
	// Nothing is under way: the source is asked nothing more.
	startingUp.Wait()
	src.Forget()
	time.Sleep(4 * musicdiscover.TrackEvery)
	if calls := src.Calls("/v1/fetches"); len(calls) != 0 {
		t.Errorf("with nothing under way the source was asked %d times", len(calls))
	}
	// Taken off the list: the song stays in the library, and the source is not asked to take anything back.
	if rec := w.do("DELETE", "/v1/music/discover/gets/"+g.ID, w.aliceTok, nil); rec.Code != 204 {
		t.Fatalf("taking it off the list: %d %s", rec.Code, rec.Body.String())
	}
	if w.songIDs()["Pear (Remastered)"] == "" || len(src.Calls("")) != 0 {
		t.Errorf("after taking it off the list: the song is %q, %d calls to the source", w.songIDs()["Pear (Remastered)"], len(src.Calls("")))
	}

	// Three under way at most: the fourth is refused by name, and another profile's are its own.
	src.Lock()
	src.Similar["Apple"] = append(src.Similar["Apple"], sourcetest.Song("Quince", "Zed", 100), sourcetest.Song("Rowan", "Zed", 100), sourcetest.Song("Sloe", "Zed", 100))
	src.Unlock()
	for _, ref := range []string{"s-plum", "s-quince", "s-rowan"} {
		body := map[string]any{"ref": ref, "title": strings.TrimPrefix(ref, "s-"), "artists": []string{"Zed"}}
		if rec := w.do("POST", "/v1/music/discover/gets", w.aliceTok, body); rec.Code != 202 {
			t.Fatalf("getting %s: %d %s", ref, rec.Code, rec.Body.String())
		}
	}
	rec = w.do("POST", "/v1/music/discover/gets", w.aliceTok, map[string]any{"ref": "s-sloe", "title": "Sloe", "artists": []string{"Zed"}})
	if rec.Code != 429 || !strings.Contains(rec.Body.String(), `"code":"too_many_gets"`) || !strings.Contains(rec.Body.String(), `"limit":"at_once"`) {
		t.Fatalf("a fourth at once: %d %s", rec.Code, rec.Body.String())
	}
	if rec := w.do("POST", "/v1/music/discover/gets", w.adminTok, map[string]any{"ref": "s-sloe", "title": "Sloe", "artists": []string{"Zed"}}); rec.Code != 202 {
		t.Errorf("another profile's get: %d %s", rec.Code, rec.Body.String())
	}
	// One given up is told to the source, and makes room.
	w.get("/v1/music/discover/gets", w.aliceTok, 200, &list)
	var plum musicdiscover.Get
	for _, g := range list.Gets {
		if g.Ref == "s-plum" {
			plum = g
		}
	}
	w.eventually("the source has the fetch", func() bool { return src.FetchOf("s-plum") != "" })
	fetch := src.FetchOf("s-plum")
	if rec := w.do("DELETE", "/v1/music/discover/gets/"+plum.ID, w.aliceTok, nil); rec.Code != 204 {
		t.Fatalf("giving it up: %d", rec.Code)
	}
	if calls := src.Calls("/v1/fetches/" + fetch); len(calls) != 1 || calls[0].Method != "DELETE" {
		t.Errorf("the source was told of the giving up: %+v", calls)
	}
	if rec := w.do("POST", "/v1/music/discover/gets", w.aliceTok, map[string]any{"ref": "s-sloe", "title": "Sloe", "artists": []string{"Zed"}}); rec.Code != 200 && rec.Code != 202 {
		t.Errorf("after one was given up: %d %s", rec.Code, rec.Body.String())
	}
}

// What the pages of Discover cost the database: the rows are looked at against the
// library, the hidden things and the gets at every request, in a few statements.
func TestWhatMusicDiscoverCosts(t *testing.T) {
	w, _ := discoverWorld(t)
	w.discover(w.aliceTok)
	startingUp.Wait()
	for _, r := range []struct {
		path    string
		ceiling int64
	}{
		{"/v1/music/discover", 2},
		{"/v1/music/discover/gets", 1},
	} {
		best := int64(1 << 60)
		for i := 0; i < 3; i++ {
			before := w.st.Statements()
			if rec := w.do("GET", r.path, w.aliceTok, nil); rec.Code != 200 {
				t.Fatalf("GET %s: %d %s", r.path, rec.Code, rec.Body.String())
			}
			if n := w.st.Statements() - before; n < best {
				best = n
			}
		}
		t.Logf("GET %-28s %d statements (ceiling %d)", r.path, best, r.ceiling)
		if best > r.ceiling {
			t.Errorf("GET %s costs %d statements, its ceiling is %d", r.path, best, r.ceiling)
		}
	}
}
