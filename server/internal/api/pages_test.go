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
	"github.com/roxy-media/roxy/server/internal/room"
	"github.com/roxy-media/roxy/server/internal/safefs"
	"github.com/roxy-media/roxy/server/internal/store"
)

// filmWorld is a server with one film ("film", TMDB's 603, an anime's), its series, an
// extra and another film TMDB recommends with it, over a TMDB that counts what it is asked.
type filmWorld struct {
	*Server
	t       *testing.T
	st      *store.Store
	lib     *model.Library
	router  chi.Router
	mu      sync.Mutex
	asked   []string // of TMDB, by path
	casts   int      // of AniList
	stories int      // of AniList: how a series goes on
	away    bool
	front   string            // Discover's front page, where it is another one
	hold    func(path string) // before TMDB answers
	tmdb    string            // its address
	posters map[string]string // a show's one poster, by TMDB's id: the language of its words ("null": none)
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
		away, front, hold := w.away, w.front, w.hold
		words := w.posters[strings.TrimPrefix(r.URL.Path, "/tv/")]
		w.mu.Unlock()
		if hold != nil {
			hold(r.URL.Path)
		}
		switch {
		case away:
			rw.WriteHeader(503)
		case strings.HasPrefix(r.URL.Path, "/tv/9/"):
			fmt.Fprint(rw, `{"results":[{"id":50,"name":"Alike","poster_path":"/a.jpg"}]}`)
		case strings.HasSuffix(r.URL.Path, "/recommendations"):
			fmt.Fprint(rw, `{"results":[{"id":604,"title":"Second","poster_path":"/s.jpg"},{"id":700,"title":"Elsewhere","poster_path":"/e.jpg"}]}`)
		case strings.HasPrefix(r.URL.Path, "/genre/"):
			fmt.Fprint(rw, `{"genres":[]}`)
		case r.URL.Path == "/trending/all/week" && front != "":
			fmt.Fprint(rw, front)
		case r.URL.Path == "/trending/all/week":
			fmt.Fprint(rw, `{"results":[{"id":50,"media_type":"tv","name":"New Show","poster_path":"/n.jpg"},{"id":701,"media_type":"movie","title":"New Film","poster_path":"/f.jpg"}]}`)
		case strings.HasPrefix(r.URL.Path, "/discover/") || strings.HasSuffix(r.URL.Path, "/popular") || strings.HasSuffix(r.URL.Path, "/upcoming"):
			fmt.Fprint(rw, `{"results":[]}`)
		case strings.HasPrefix(r.URL.Path, "/tv/"):
			id := strings.TrimPrefix(r.URL.Path, "/tv/")
			posters := ""
			if words != "" {
				posters = fmt.Sprintf(`{"aspect_ratio":0.667,"height":3000,"iso_639_1":%s,"file_path":"/p%s.jpg","vote_average":5.3,"vote_count":4,"width":2000}`, words, id)
			}
			fmt.Fprintf(rw, `{"images":{"backdrops":[],"logos":[],"posters":[`+posters+`]},"id":%s,"name":"Show %s","tagline":"A line.","genres":[{"id":16}],"origin_country":["JP"],"original_language":"ja","number_of_seasons":2,
				"seasons":[{"season_number":1,"name":"Season 1","episode_count":2,"air_date":"2020-01-01"},{"season_number":2,"name":"Season 2","episode_count":3,"air_date":"2021-01-01"}],
				"episode_groups":{"results":[]},"aggregate_credits":{"cast":[{"id":3,"name":"Lead","roles":[{"character":"Hero","episode_count":5}]}]}}`, id, id)
		case strings.HasPrefix(r.URL.Path, "/movie/"):
			fmt.Fprint(rw, `{"title":"Film","tagline":"One line.","credits":{"cast":[{"id":1,"name":"Lead","character":"Hero"}],"crew":[{"name":"Dee","job":"Director","department":"Directing"}]}}`)
		default:
			rw.WriteHeader(404)
		}
	}))
	t.Cleanup(tmdb.Close)
	w.tmdb = tmdb.URL
	cfg := &config.Config{DataDir: data}
	client := metadata.NewTMDBAt("k", tmdb.URL)
	w.Server = w.server(cfg, client)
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
	w.router.Get("/v1/items", w.listItems)
	w.router.Get("/v1/items/{id}/sections", w.seriesSections)
	w.router.Get("/v1/items/{id}/next", w.itemNext)
	w.router.Get("/v1/discover/tv/{tmdbId}/films", w.discoverFilms)
	w.router.Get("/v1/discover/{type}/{tmdbId}", w.discoverDetail)
	w.router.Get("/v1/discover/{type}/{tmdbId}/details", w.discoverMoreDetails)
	w.router.Get("/v1/discover/{type}/{tmdbId}/page", w.discoverPage)
	return w
}

// server is a server over the world's database that asks client about titles, and nobody
// at all how an anime's story goes on (AniList: no series here has a film).
func (w *filmWorld) server(cfg *config.Config, client *metadata.TMDB) *Server {
	s := &Server{store: w.st, cfg: cfg, meta: metadata.NewWith(w.st, cfg, client), discover: discover.New(w.st, cfg, client)}
	s.discover.StoriesFrom(func(context.Context, int, string, int) (*metadata.StoryGraph, error) {
		w.mu.Lock()
		w.stories++
		w.mu.Unlock()
		return &metadata.StoryGraph{}, nil
	})
	return s
}

func (w *filmWorld) put(it *model.Item, tmdb string) {
	w.t.Helper()
	it.GUID, it.LibraryID = "g-"+it.ID, w.lib.ID
	it.ProviderIDs = map[string]string{}
	if tmdb != "" {
		it.ProviderIDs["tmdb"] = tmdb
	}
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
	if string(page["partOf"]) != "[]" || string(page["extras"]) != "[]" || string(page["related"]) != "[]" {
		t.Fatalf("nothing beside it is a list all the same: %s %s", page["partOf"], page["extras"])
	}
	if n := w.questions(); n != 0 {
		t.Fatalf("the page asked TMDB %d times", n)
	}
	if err := w.store.ReplaceRelations(context.Background(), "film", []store.ItemRelation{{Relation: "sequel", Provider: "tmdb", ProviderID: "604", Title: "Second"}}); err != nil {
		t.Fatal(err)
	}
	_, item := w.get("/v1/items/film")
	_, similar := w.get("/v1/items/film/similar")
	_, details := w.get("/v1/items/film/details")
	_, related := w.get("/v1/items/film/related")
	n := w.questions()
	_, page = w.get("/v1/items/film/page")
	if string(page["related"]) != string(related["related"]) || !strings.Contains(string(page["related"]), `"id":"second"`) {
		t.Fatalf("related: %s\nby its own address: %s", page["related"], related["related"])
	}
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
	show := "show"
	w.put(&model.Item{ID: "season", Type: model.TypeSeason, Title: "Season 1", ParentID: &show}, "")
	for path, want := range map[string]int{"/v1/items/season/page": 404, "/v1/items/nothing/page": 404} {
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
	next := w.server(w.cfg, client)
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

// The library's titles and Discover's front page are read before anybody opens one, a title
// TMDB did not answer for again later, and what is kept of a title goes with it.
func TestTitlesAreMadeReadyAheadOfTheirPages(t *testing.T) {
	ctx := context.Background()
	w := newFilmWorld(t)
	st := &pagesReady{good: map[string]time.Time{}, logos: map[string]bool{}}
	w.away = true
	w.makePagesReady(ctx, st, 0)
	if _, page := w.get("/v1/items/film/page"); string(page["details"]) != "null" {
		t.Fatalf("TMDB is away, and the page has %s", page["details"])
	}
	for key, until := range st.good {
		if time.Until(until) > pagesReadyRetry {
			t.Fatalf("%s failed, and is let be until %s", key, until)
		}
	}
	if len(st.good) < 3 {
		t.Fatalf("tried only %v", st.good)
	}
	w.mu.Lock()
	w.away, w.asked = false, nil
	w.mu.Unlock()
	w.makePagesReady(ctx, st, 0)
	w.mu.Lock()
	for _, p := range w.asked { // (the front page is, it has no titles yet)
		if strings.HasPrefix(p, "/movie/60") || strings.HasPrefix(p, "/tv/9") {
			t.Fatalf("asked for %s again at once", p)
		}
	}
	w.mu.Unlock()
	st.good = map[string]time.Time{}
	w.makePagesReady(ctx, st, 0)
	n := w.questions()
	for path, parts := range map[string][]string{
		"/v1/items/film/page": {"details", "similar"}, "/v1/items/second/page": {"details", "similar"},
		"/v1/items/show/page":         {"details", "similar", "discover"},
		"/v1/discover/movie/701/page": {"title", "films", "details"},
	} {
		_, page := w.get(path)
		for _, part := range parts {
			if v := string(page[part]); v == "null" || v == "" {
				t.Fatalf("%s is not ready: its %s is %q", path, part, v)
			}
		}
	}
	if w.questions() != n {
		t.Fatalf("the pages asked %d times", w.questions()-n)
	}
	w.makePagesReady(ctx, st, 0)
	if w.questions() != n {
		t.Fatal("asked again about titles that are ready")
	}

	if err := w.st.DeleteItem(ctx, "second"); err != nil {
		t.Fatal(err)
	}
	st.swept = time.Time{}
	w.makePagesReady(ctx, st, 0)
	for prefix, want := range map[string]string{"kept:facts:": "movie:603 movie:701 tv:50 tv:9", "kept:similar:": "movie:603 tv:9", "kept:title:": "movie:701 tv:50 tv:9"} {
		keys, err := w.st.SettingKeys(ctx, prefix)
		for i := range keys {
			keys[i] = strings.TrimPrefix(keys[i], prefix)
		}
		slices.Sort(keys)
		if err != nil || strings.Join(keys, " ") != want {
			t.Fatalf("kept under %s: %v (%v), want %s", prefix, keys, err, want)
		}
	}
}

// An anime film's voice casts are read with it, and its page does not wait for them.
func TestAnAnimeFilmsCastIsMadeReadyToo(t *testing.T) {
	ctx := context.Background()
	w := newFilmWorld(t)
	w.voice = &voiceCasts{
		wait: 5 * time.Second,
		read: func(_ context.Context, _ int, title string, _ int, _ bool) (*metadata.VoiceCast, error) {
			w.mu.Lock()
			defer w.mu.Unlock()
			if title == "Film" { // (Discover's front page has an anime of its own)
				w.casts++
			}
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
	st := &pagesReady{good: map[string]time.Time{}, logos: map[string]bool{}}
	w.makePagesReady(ctx, st, 0)
	if _, page := w.get("/v1/items/film/page"); !strings.Contains(string(page["details"]), "Stephen Fu") {
		t.Fatalf("no casts: %s", page["details"])
	}
	if w.casts != 1 {
		t.Fatalf("AniList was asked %d times", w.casts)
	}
}

// An anime far along its row on Discover is ready too, after the pages opened most: AniList
// answers thirty questions a minute. (It was left out, and its page waited three seconds.)
func TestAnAnimeFarAlongItsRowIsReadyInItsTurn(t *testing.T) {
	ctx := context.Background()
	w := newFilmWorld(t)
	var row []string
	for i := 1; i <= 14; i++ {
		row = append(row, fmt.Sprintf(`{"id":%d,"media_type":"tv","name":"Show %d","poster_path":"/n.jpg"}`, 100+i, 100+i))
	}
	w.front = `{"results":[` + strings.Join(row, ",") + `]}`
	var order []string
	w.voice = &voiceCasts{
		wait: 5 * time.Second,
		read: func(_ context.Context, _ int, title string, _ int, _ bool) (*metadata.VoiceCast, error) {
			w.mu.Lock()
			defer w.mu.Unlock()
			if len(title) == len("Show 101") {
				order = append(order, title)
				// (Its facts are kept when its page is ready; the title itself is read with the rows.)
				if have, _ := w.st.GetSetting(ctx, "kept:facts:tv:114", new(json.RawMessage)); title > "Show 110" && !have {
					t.Errorf("%s was asked about while the page of another was not ready", title)
				}
			}
			return bunnyCast(), nil
		},
		person: func(context.Context, string) (int, error) { return 0, nil },
	}
	st := &pagesReady{good: map[string]time.Time{}, logos: map[string]bool{}}
	w.makePagesReady(ctx, st, 0)
	if len(order) != 14 || !slices.IsSorted(order) {
		t.Fatalf("AniList was asked about %v", order)
	}
	for _, id := range []int{101, 111, 114} {
		_, page := w.get(fmt.Sprintf("/v1/discover/tv/%d/page", id))
		if !strings.Contains(string(page["details"]), "Stephen Fu") || string(page["films"]) == "null" {
			t.Fatalf("title %d: details %s, films %s", id, page["details"], page["films"])
		}
	}
	w.makePagesReady(ctx, st, 0)
	if len(order) != 14 || w.stories != 14 {
		t.Fatalf("asked again about titles that are ready: %d casts, %d stories", len(order), w.stories)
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
				w.makePagesReady(ctx, &pagesReady{good: map[string]time.Time{}, logos: map[string]bool{}}, 0)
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
		read: func(_ context.Context, _ int, title string, _ int, _ bool) (*metadata.VoiceCast, error) {
			w.mu.Lock()
			defer w.mu.Unlock()
			if title == "Film" { // (Discover's front page has an anime of its own)
				reads <- true
			}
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
	w.makePagesReady(ctx, &pagesReady{good: map[string]time.Time{}, logos: map[string]bool{}}, 0)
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

// The titles' pictures are made at the sizes their pages ask for, before they are asked:
// the first copy of a banner took a third of a second.
func TestTitlePicturesAreMadeAtTheSizesAskedFor(t *testing.T) {
	ctx := context.Background()
	w := newFilmWorld(t)
	// Pictures are made only while the disk has room: not a matter of the machine this runs on.
	floor := room.Floor
	room.Floor = 0
	defer func() { room.Floor = floor }()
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
	st := &pagesReady{good: map[string]time.Time{}, logos: map[string]bool{}}
	w.makePagesReady(ctx, st, 0)
	if !there(second, "backdrop.w1600.jpg") || !there(second, "logo.w480.png") {
		t.Fatal("the other film's pictures were not made")
	}
	if there(second, "backdrop.w320.jpg") || !there(show, "backdrop.w1600.jpg") {
		t.Fatal("made a size no page asks for, or not a series' too")
	}

	// Another start of the server knows the sizes.
	var again askedPictures
	again.load(ctx, w.st)
	if got := again.sizes(); len(got) != 2 {
		t.Fatalf("after another start: %v", got)
	}
}

// The vertical banners of Discover's front page are there before anybody opens a title: at
// the width a phone of this house asked for, read from TMDB once each, the title's own
// words picking none where every poster carries some. Where no phone asks, none is read.
func TestTheBannersOfDiscoversFrontPageAreMadeReady(t *testing.T) {
	ctx := context.Background()
	w := newFilmWorld(t)
	itemPictures = newCoverResizer(2)
	floor := room.Floor
	room.Floor = 0
	defer func() { room.Floor = floor }()
	var row []string
	for i := 1; i <= 4; i++ {
		row = append(row, fmt.Sprintf(`{"id":%d,"media_type":"tv","name":"Show %d","poster_path":"/n.jpg"}`, 100+i, 100+i))
	}
	w.front = `{"results":[` + strings.Join(row, ",") + `]}`
	w.posters = map[string]string{"101": "null", "102": "null", "103": `"en"`, "104": "null"}
	pics := &picturesOf{picture: pngOf(t, 2000, 3000)}
	w.Server = w.server(w.cfg, metadata.NewTMDBThrough("k", w.tmdb, pics))
	w.router.Get("/v1/discover/{type}/{tmdbId}/images/hero", w.discoverHero)
	kept := func(id int) (names []string) {
		files, _ := filepath.Glob(filepath.Join(w.cfg.CacheDir(), "discover", fmt.Sprintf("tv-%d-*.jpg", id)))
		for _, f := range files {
			_, size, _ := strings.Cut(filepath.Base(f), ".")
			names = append(names, size)
		}
		return names
	}

	st := &pagesReady{good: map[string]time.Time{}, logos: map[string]bool{}}
	w.makePagesReady(ctx, st, 0)
	if n := pics.reads.Load(); n != 0 {
		t.Fatalf("%d banners were read for a house without a phone", n)
	}
	if code, _ := w.get("/v1/discover/tv/101/images/hero?w=1080"); code != 200 {
		t.Fatalf("the banner answered %d", code)
	}
	w.makePagesReady(ctx, st, 0)
	for _, id := range []int{101, 102, 104} {
		if got := kept(id); !slices.Equal(got, []string{"w1080.jpg"}) {
			t.Errorf("title %d has the copies %v, want the width asked for", id, got)
		}
	}
	if got := kept(103); len(got) != 0 || pics.reads.Load() != 3 {
		t.Fatalf("%d pictures were read, the title with no banner has %v", pics.reads.Load(), got)
	}
	w.makePagesReady(ctx, st, 0)
	if n := pics.reads.Load(); n != 3 {
		t.Fatalf("read again: %d", n)
	}
}

// Until a phone asks for one of Discover's banners their width is that of the library's.
func TestTheWidthOfDiscoversBannersIsKnownFromTheLibrarys(t *testing.T) {
	tv := askedPicture{Type: "backdrop", W: 1920}
	library := askedPicture{Type: "hero", W: 1280}
	own := askedPicture{Type: discoverBanner, W: 1080}
	for _, c := range []struct {
		asked []askedPicture
		want  []int
	}{
		{[]askedPicture{tv}, nil},
		{[]askedPicture{tv, library}, []int{1280}},
		{[]askedPicture{library, own, tv}, []int{1080}},
	} {
		if got := bannerWidths(c.asked); !slices.Equal(got, c.want) {
			t.Errorf("asked for %v: %v, want %v", c.asked, got, c.want)
		}
	}
}

// With TMDB's pictures away a round does not try every title's.
func TestBannersThatDoNotComeEndTheRound(t *testing.T) {
	ctx := context.Background()
	w := newFilmWorld(t)
	floor := room.Floor
	room.Floor = 0
	defer func() { room.Floor = floor }()
	var row []string
	w.posters = map[string]string{}
	for i := 1; i <= 20; i++ {
		row = append(row, fmt.Sprintf(`{"id":%d,"media_type":"tv","name":"Show %d","poster_path":"/n.jpg"}`, 100+i, 100+i))
		w.posters[fmt.Sprint(100+i)] = "null"
	}
	w.front = `{"results":[` + strings.Join(row, ",") + `]}`
	pics := &picturesOf{picture: []byte("not a picture")}
	w.Server = w.server(w.cfg, metadata.NewTMDBThrough("k", w.tmdb, pics))
	w.Server.asked.always(askedPicture{Type: discoverBanner, W: 1080})
	w.makePagesReady(ctx, &pagesReady{good: map[string]time.Time{}, logos: map[string]bool{}}, 0)
	if n := pics.reads.Load(); n != bannersFailMax {
		t.Fatalf("%d pictures were asked for, want %d", n, bannersFailMax)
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
