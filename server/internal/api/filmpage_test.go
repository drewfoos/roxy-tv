package api

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/go-chi/chi/v5"

	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/discover"
	"github.com/roxy-media/roxy/server/internal/metadata"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/safefs"
	"github.com/roxy-media/roxy/server/internal/store"
)

// filmWorld is a server with one film ("film", TMDB's 603, an anime's), its series, an
// extra and another film TMDB recommends with it, over a TMDB that counts what it is asked.
type filmWorld struct {
	*Server
	t      *testing.T
	st     *store.Store
	lib    *model.Library
	router chi.Router
	mu     sync.Mutex
	asked  []string // of TMDB, by path
	casts  int      // of AniList
	away   bool
}

func newFilmWorld(t *testing.T) *filmWorld {
	t.Helper()
	ctx := context.Background()
	data := t.TempDir()
	safefs.Init(data)
	st, err := store.Open(filepath.Join(data, "roxy.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
	w := &filmWorld{t: t, st: st}
	tmdb := httptest.NewServer(http.HandlerFunc(func(rw http.ResponseWriter, r *http.Request) {
		w.mu.Lock()
		w.asked = append(w.asked, r.URL.Path)
		away := w.away
		w.mu.Unlock()
		switch {
		case away:
			rw.WriteHeader(503)
		case strings.HasSuffix(r.URL.Path, "/recommendations"):
			fmt.Fprint(rw, `{"results":[{"id":604,"title":"Second","poster_path":"/s.jpg"},{"id":700,"title":"Elsewhere","poster_path":"/e.jpg"}]}`)
		case strings.HasPrefix(r.URL.Path, "/genre/"):
			fmt.Fprint(rw, `{"genres":[]}`)
		case strings.HasPrefix(r.URL.Path, "/movie/"):
			fmt.Fprint(rw, `{"title":"Film","tagline":"One line.","credits":{"cast":[{"id":1,"name":"Lead","character":"Hero"}],"crew":[{"name":"Dee","job":"Director","department":"Directing"}]}}`)
		default:
			rw.WriteHeader(404)
		}
	}))
	t.Cleanup(tmdb.Close)
	cfg := &config.Config{DataDir: data}
	client := metadata.NewTMDBAt("k", tmdb.URL)
	w.Server = &Server{store: st, cfg: cfg, meta: metadata.NewWith(st, cfg, client), discover: discover.New(st, cfg, client)}
	w.lib = &model.Library{Name: "Movies", Kind: model.KindMovies, Root: t.TempDir()}
	if err := st.CreateLibrary(ctx, w.lib); err != nil {
		t.Fatal(err)
	}
	w.put(&model.Item{ID: "film", Type: model.TypeMovie, Title: "Film"}, "603")
	w.put(&model.Item{ID: "second", Type: model.TypeMovie, Title: "Second"}, "604")
	w.put(&model.Item{ID: "show", Type: model.TypeSeries, Title: "Show"}, "9")
	w.router = chi.NewRouter()
	w.router.Get("/v1/items/{id}", w.getItem)
	w.router.Get("/v1/items/{id}/page", w.itemPage)
	w.router.Get("/v1/items/{id}/related", w.related)
	w.router.Get("/v1/items/{id}/similar", w.itemSimilar)
	w.router.Get("/v1/items/{id}/extras", w.itemExtras)
	w.router.Get("/v1/items/{id}/details", w.itemDetails)
	w.router.Get("/v1/items/{id}/images/{type}", w.getItemImage)
	return w
}

func (w *filmWorld) put(it *model.Item, tmdb string) {
	w.t.Helper()
	it.GUID, it.LibraryID = "g-"+it.ID, w.lib.ID
	it.ProviderIDs = map[string]string{"tmdb": tmdb}
	if err := w.st.UpsertItem(context.Background(), it); err != nil {
		w.t.Fatal(err)
	}
	if err := w.st.SetProviderIDs(context.Background(), it.ID, it.ProviderIDs); err != nil {
		w.t.Fatal(err)
	}
}

func (w *filmWorld) get(path string) (int, map[string]json.RawMessage) {
	w.t.Helper()
	rec := httptest.NewRecorder()
	w.router.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, path, nil))
	out := map[string]json.RawMessage{}
	_ = json.Unmarshal(rec.Body.Bytes(), &out)
	return rec.Code, out
}

func (w *filmWorld) questions() int {
	w.mu.Lock()
	defer w.mu.Unlock()
	return len(w.asked)
}

// A film's page is one answer, the same as the five it was made of, and it waits for
// nobody: what TMDB was not asked yet is null, and the page asks for it by its address.
func TestAFilmsPageIsOneAnswer(t *testing.T) {
	w := newFilmWorld(t)
	code, page := w.get("/v1/items/film/page")
	if code != 200 || string(page["similar"]) != "null" || string(page["details"]) != "null" {
		t.Fatalf("the first time: %d, similar %s, details %s", code, page["similar"], page["details"])
	}
	if string(page["partOf"]) != "[]" || string(page["extras"]) != "[]" {
		t.Fatalf("nothing beside it is a list all the same: %s %s", page["partOf"], page["extras"])
	}
	if n := w.questions(); n != 0 {
		t.Fatalf("the page asked TMDB %d times", n)
	}
	_, item := w.get("/v1/items/film")
	_, similar := w.get("/v1/items/film/similar")
	_, details := w.get("/v1/items/film/details")
	n := w.questions()
	_, page = w.get("/v1/items/film/page")
	if string(page["similar"]) != string(similar["items"]) || !strings.Contains(string(page["similar"]), `"libraryItemId":"second"`) {
		t.Fatalf("similar: %s\nby its own address: %s", page["similar"], similar["items"])
	}
	var it, d map[string]json.RawMessage
	_ = json.Unmarshal(page["item"], &it)
	_ = json.Unmarshal(page["details"], &d)
	if len(item) == 0 || len(it) != len(item) {
		t.Fatalf("the film: %s\nby its own address: %v", page["item"], item)
	}
	if len(d["tmdb"]) == 0 || string(d["tmdb"]) != string(details["tmdb"]) || string(d["directors"]) != `["Dee"]` {
		t.Fatalf("details: %s\nby its own address: %s", page["details"], details["tmdb"])
	}
	if w.questions() != n {
		t.Fatal("the page asked TMDB")
	}
	for path, want := range map[string]int{"/v1/items/show/page": 404, "/v1/items/nothing/page": 404} {
		if code, _ := w.get(path); code != want {
			t.Fatalf("%s answered %d", path, code)
		}
	}
}

// What TMDB said of a film is in the database: another start of the server waits for it
// no more than the same one, and neither does a TMDB that is away.
func TestAFilmsFactsOutliveTheServer(t *testing.T) {
	w := newFilmWorld(t)
	w.get("/v1/items/film/similar")
	_, before := w.get("/v1/items/film/details")
	client := metadata.NewTMDBAt("k", "http://127.0.0.1:1")
	next := &Server{store: w.st, cfg: w.cfg, meta: metadata.NewWith(w.st, w.cfg, client), discover: discover.New(w.st, w.cfg, client)}
	w.router = chi.NewRouter()
	w.router.Get("/v1/items/{id}/page", next.itemPage)
	w.router.Get("/v1/items/{id}/details", next.itemDetails)
	_, page := w.get("/v1/items/film/page")
	if !strings.Contains(string(page["details"]), `"Dee"`) || !strings.Contains(string(page["similar"]), "Elsewhere") {
		t.Fatalf("after another start: %s %s", page["details"], page["similar"])
	}
	if _, after := w.get("/v1/items/film/details"); string(after["tmdb"]) != string(before["tmdb"]) || string(after["directors"]) != string(before["directors"]) {
		t.Fatalf("details after another start: %s\nbefore: %s", after["tmdb"], before["tmdb"])
	}
}

// The films are read before anybody opens one, a film TMDB did not answer for again
// later, and what is kept of a title goes with it.
func TestFilmsAreMadeReadyAheadOfTheirPages(t *testing.T) {
	ctx := context.Background()
	w := newFilmWorld(t)
	st := &filmsReady{good: map[string]time.Time{}, logos: map[string]bool{}}
	w.away = true
	w.makeFilmsReady(ctx, st, 0)
	if _, page := w.get("/v1/items/film/page"); string(page["details"]) != "null" {
		t.Fatalf("TMDB is away, and the page has %s", page["details"])
	}
	w.mu.Lock()
	w.away, w.asked = false, nil
	w.mu.Unlock()
	w.makeFilmsReady(ctx, st, 0)
	if n := w.questions(); n != 0 {
		t.Fatalf("asked %d times again at once", n)
	}
	st.good = map[string]time.Time{}
	w.makeFilmsReady(ctx, st, 0)
	n := w.questions()
	for _, id := range []string{"film", "second"} {
		if _, page := w.get("/v1/items/" + id + "/page"); string(page["details"]) == "null" || string(page["similar"]) == "null" {
			t.Fatalf("%s is not ready: %s %s", id, page["details"], page["similar"])
		}
	}
	w.mu.Lock()
	series := slices.ContainsFunc(w.asked, func(p string) bool { return strings.HasPrefix(p, "/tv/9") })
	w.mu.Unlock()
	if w.questions() != n || series {
		t.Fatalf("asked by the pages: %d, about the series: %v", w.questions()-n, series)
	}
	w.makeFilmsReady(ctx, st, 0)
	if w.questions() != n {
		t.Fatal("asked again about films that are ready")
	}

	if err := w.st.DeleteItem(ctx, "second"); err != nil {
		t.Fatal(err)
	}
	st.swept = time.Time{}
	w.makeFilmsReady(ctx, st, 0)
	for prefix, want := range map[string]string{"kept:facts:": "kept:facts:movie:603", "kept:similar:": "kept:similar:movie:603"} {
		if keys, err := w.st.SettingKeys(ctx, prefix); err != nil || len(keys) != 1 || keys[0] != want {
			t.Fatalf("kept under %s: %v (%v)", prefix, keys, err)
		}
	}
}

// An anime film's voice casts are read with it, and its page does not wait for them.
func TestAnAnimeFilmsCastIsMadeReadyToo(t *testing.T) {
	ctx := context.Background()
	w := newFilmWorld(t)
	w.voice = &voiceCasts{
		wait: 5 * time.Second,
		read: func(context.Context, int, string, int, bool) (*metadata.VoiceCast, error) {
			w.mu.Lock()
			defer w.mu.Unlock()
			w.casts++
			return bunnyCast(), nil
		},
		person: func(context.Context, string) (int, error) { return 0, nil },
	}
	if err := w.st.SetProviderIDs(ctx, "film", map[string]string{"tmdb": "603", "anilist": "7"}); err != nil {
		t.Fatal(err)
	}
	w.get("/v1/items/film/similar")
	w.keptFacts().Get(ctx, factsKey(true, 603))
	if _, page := w.get("/v1/items/film/page"); string(page["details"]) != "null" {
		t.Fatalf("the casts were not read, and the page has %s", page["details"])
	}
	st := &filmsReady{good: map[string]time.Time{}, logos: map[string]bool{}}
	w.makeFilmsReady(ctx, st, 0)
	if _, page := w.get("/v1/items/film/page"); !strings.Contains(string(page["details"]), "Stephen Fu") {
		t.Fatalf("no casts: %s", page["details"])
	}
	if w.casts != 1 {
		t.Fatalf("AniList was asked %d times", w.casts)
	}
}

// A film of an anime library that AniList was not matched for has its cast found by title.
// Only the page called it an anime: it asked for the casts, nobody ever read them, and the
// page was never whole (2026-12-28).
func TestAnAnimeLibrarysFilmWithoutAnAniListIDHasItsCastToo(t *testing.T) {
	for _, by := range []string{"the pass", "the details"} {
		t.Run(by, func(t *testing.T) {
			ctx := context.Background()
			w := newFilmWorld(t)
			w.voice = &voiceCasts{
				wait: 5 * time.Second,
				read: func(context.Context, int, string, int, bool) (*metadata.VoiceCast, error) {
					return bunnyCast(), nil
				},
				person: func(context.Context, string) (int, error) { return 0, nil },
			}
			w.lib.AnimeMode = true
			if err := w.st.UpdateLibrary(ctx, w.lib); err != nil {
				t.Fatal(err)
			}
			if by == "the pass" {
				w.makeFilmsReady(ctx, &filmsReady{good: map[string]time.Time{}, logos: map[string]bool{}}, 0)
			} else if _, d := w.get("/v1/items/film/details"); !strings.Contains(string(d["casts"]), "Stephen Fu") {
				t.Fatalf("no casts in the details: %s", d["casts"])
			}
			if _, page := w.get("/v1/items/film/page"); !strings.Contains(string(page["details"]), "Stephen Fu") {
				t.Fatalf("no casts: %s", page["details"])
			}
		})
	}
}

// A cast AniList did not answer for keeps no page waiting, now or later: it is asked for
// again behind the answer.
func TestACastThatFailedIsAskedForBehindThePage(t *testing.T) {
	ctx := context.Background()
	w := newFilmWorld(t)
	away, reads := true, make(chan bool, 8)
	w.voice = &voiceCasts{
		wait: 5 * time.Second,
		read: func(context.Context, int, string, int, bool) (*metadata.VoiceCast, error) {
			w.mu.Lock()
			defer w.mu.Unlock()
			reads <- true
			if away {
				return nil, errors.New("AniList is away")
			}
			return bunnyCast(), nil
		},
		person: func(context.Context, string) (int, error) { return 0, nil },
	}
	if err := w.st.SetProviderIDs(ctx, "film", map[string]string{"tmdb": "603", "anilist": "7"}); err != nil {
		t.Fatal(err)
	}
	w.makeFilmsReady(ctx, &filmsReady{good: map[string]time.Time{}, logos: map[string]bool{}}, 0)
	details := func() string {
		_, page := w.get("/v1/items/film/page")
		return string(page["details"])
	}
	if d := details(); d == "null" || len(reads) != 1 {
		t.Fatalf("after %d readings: %s", len(reads), d)
	}
	w.mu.Lock()
	away = false
	w.mu.Unlock()
	w.voice.mu.Lock()
	for k := range w.voice.failed {
		w.voice.failed[k] = time.Now().Add(-2 * voiceCastRetry)
	}
	w.voice.mu.Unlock()
	if d := details(); d == "null" {
		t.Fatal("the page waits for AniList again")
	}
	for end := time.Now().Add(10 * time.Second); !strings.Contains(details(), "Stephen Fu"); {
		if time.Now().After(end) {
			t.Fatalf("never read again (%d readings)", len(reads))
		}
		time.Sleep(5 * time.Millisecond)
	}
}

// The films' pictures are made at the sizes their pages ask for, before they are asked:
// the first copy of a banner took a third of a second.
func TestFilmPicturesAreMadeAtTheSizesAskedFor(t *testing.T) {
	ctx := context.Background()
	w := newFilmWorld(t)
	itemPictures = newCoverResizer(2)
	picture := func(id, typ, name string, b []byte, width, height int) string {
		t.Helper()
		dir := filepath.Join(w.cfg.ImagesDir(), id)
		if err := os.MkdirAll(dir, 0o755); err != nil {
			t.Fatal(err)
		}
		p := filepath.Join(dir, name)
		if err := os.WriteFile(p, b, 0o644); err != nil {
			t.Fatal(err)
		}
		if err := w.st.SetItemImage(ctx, store.ItemImage{ItemID: id, Type: typ, Path: p, Width: width, Height: height, SourceURL: "https://images.example/" + id + name}); err != nil {
			t.Fatal(err)
		}
		return dir
	}
	first := picture("film", "backdrop", "backdrop.jpg", jpegOf(t, 1920, 1080), 1920, 1080)
	picture("film", "logo", "logo.png", pngOf(t, 780, 780), 780, 780)
	second := picture("second", "backdrop", "backdrop.jpg", jpegOf(t, 1920, 1080), 1920, 1080)
	picture("second", "logo", "logo.png", pngOf(t, 780, 390), 780, 390)
	show := picture("show", "backdrop", "backdrop.jpg", jpegOf(t, 1920, 1080), 1920, 1080)
	there := func(dir, name string) bool {
		_, err := os.Stat(filepath.Join(dir, name))
		return err == nil
	}
	image := func(path string) {
		t.Helper()
		if code, _ := w.get(path); code != 200 {
			t.Fatalf("%s answered %d", path, code)
		}
	}

	// A list's pictures are not a page's.
	image("/v1/items/film/images/backdrop?w=300")
	if got := w.Server.asked.sizes(); len(got) != 0 {
		t.Fatalf("noted without a page: %v", got)
	}
	w.Server.asked.mu.Lock()
	w.Server.asked.early[0].p.At = time.Now().Add(-2 * askedEarly) // (the list was looked at for a while)
	w.Server.asked.mu.Unlock()
	w.get("/v1/items/film/page")
	image("/v1/items/film/images/backdrop?w=1560")
	image("/v1/items/film/images/logo?w=560&h=236")
	if !there(first, "backdrop.w1600.jpg") || !there(first, "logo.w320.png") {
		t.Fatal("the film's own copies are not those asked for (a square logo is as wide as its box is tall)")
	}
	st := &filmsReady{good: map[string]time.Time{}, logos: map[string]bool{}}
	w.makeFilmsReady(ctx, st, 0)
	if !there(second, "backdrop.w1600.jpg") || !there(second, "logo.w480.png") {
		t.Fatal("the other film's pictures were not made")
	}
	if there(second, "backdrop.w320.jpg") || there(show, "backdrop.w1600.jpg") {
		t.Fatal("made a size no page asks for, or a series'")
	}

	// Another start of the server knows the sizes.
	var again askedPictures
	again.load(ctx, w.st)
	if got := again.sizes(); len(got) != 2 {
		t.Fatalf("after another start: %v", got)
	}
}

// A page asks for its pictures and itself in one moment, and the pictures may be there
// first: nothing was remembered then, and no copy was made ahead on a phone (2026-12-28).
func TestAPictureThatOvertakesItsPageCounts(t *testing.T) {
	var a askedPictures
	a.note("film", askedPicture{Type: "backdrop", W: 1440})
	a.note("other", askedPicture{Type: "backdrop", W: 300})
	if got := a.sizes(); len(got) != 0 {
		t.Fatalf("noted without a page: %v", got)
	}
	a.opened("film")
	if got := a.sizes(); len(got) != 1 || got[0].W != 1440 {
		t.Fatalf("remembered: %v", got)
	}
	// One of long ago was a list's, and what waits is few.
	a.early[0].p.At = time.Now().Add(-2 * askedEarly)
	a.opened("other")
	if got := a.sizes(); len(got) != 1 {
		t.Fatalf("a list's counts: %v", got)
	}
	for i := 0; i < 3*askedEarlyMax; i++ {
		a.note(fmt.Sprint("item", i), askedPicture{Type: "backdrop", W: 300})
	}
	if len(a.early) != askedEarlyMax {
		t.Fatalf("%d wait", len(a.early))
	}
}

// The sizes remembered are the last ones asked for, and few.
func TestTheSizesRememberedAreFew(t *testing.T) {
	var a askedPictures
	a.opened("film")
	for h := 1; h <= askedMax+10; h++ {
		a.note("film", askedPicture{Type: "logo", W: 500, H: h})
	}
	got := a.sizes()
	if len(got) != askedMax || got[len(got)-1].H != askedMax+10 || slices.ContainsFunc(got, func(p askedPicture) bool { return p.H <= 10 }) {
		t.Fatalf("remembered %d: %v", len(got), got)
	}
	a.note("film", askedPicture{Type: "backdrop", W: 1500})
	a.note("film", askedPicture{Type: "backdrop", W: 1600})
	if n := len(slices.DeleteFunc(a.sizes(), func(p askedPicture) bool { return p.Type != "backdrop" })); n != 1 {
		t.Fatalf("one copy is remembered %d times", n)
	}
}
