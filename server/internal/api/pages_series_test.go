package api

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"reflect"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/go-chi/chi/v5"

	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/metadata"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/seasonlist"
	"github.com/roxy-media/roxy/server/internal/store"
)

// series puts a show with seasons of so many episodes each into the world: season n is
// "<id>-s<n>", its episodes "<id>-s<n>e<m>", each with a file.
func (w *filmWorld) series(id, tmdb string, seasons map[int]int) {
	w.t.Helper()
	ctx := context.Background()
	w.put(&model.Item{ID: id, Type: model.TypeSeries, Title: "The Show " + id}, tmdb)
	for n, episodes := range seasons {
		season := fmt.Sprintf("%s-s%d", id, n)
		w.put(&model.Item{ID: season, Type: model.TypeSeason, Title: fmt.Sprintf("Arc %d", n), ParentID: &id, IndexAired: &n}, "")
		for m := 1; m <= episodes; m++ {
			runtime := int64(24 * 60_000)
			ep := fmt.Sprintf("%se%d", season, m)
			w.put(&model.Item{ID: ep, Type: model.TypeEpisode, Title: "Part " + fmt.Sprint(m), ParentID: &season, SeasonAired: &n, IndexAired: &m, RuntimeMs: &runtime, Premiered: fmt.Sprintf("20%02d-01-%02d", 10+n, m)}, "")
			src := &model.MediaSource{ID: "src-" + ep, ItemID: ep, Name: ep + ".mkv", Container: "mkv", IsPrimary: true, DurationMs: runtime,
				Parts: []model.MediaPart{{ID: "part-" + ep, SourceID: "src-" + ep, Path: "/media/" + ep + ".mkv"}}}
			if err := w.st.ReplaceSource(ctx, src, "{}"); err != nil {
				w.t.Fatal(err)
			}
		}
	}
}

// same: what the page has is what the part's own address answers.
func same(t *testing.T, what string, page, own json.RawMessage) {
	t.Helper()
	var a, b any
	if err := errors.Join(json.Unmarshal(page, &a), json.Unmarshal(own, &b)); err != nil {
		t.Fatalf("%s: %v\n%s\n%s", what, err, page, own)
	}
	if !reflect.DeepEqual(a, b) {
		t.Errorf("%s: %s\nby its own address: %s", what, page, own)
	}
}

// A series' page is one answer: what a dozen addresses said, a season's count each among
// them, and it waits for nobody.
func TestASeriesPageIsOneAnswer(t *testing.T) {
	w := newFilmWorld(t)
	w.series("long", "9", map[int]int{0: 2, 1: 3, 2: 4})
	code, page := w.get("/v1/items/long/page")
	if code != 200 || string(page["similar"]) != "null" || string(page["details"]) != "null" || string(page["discover"]) != "null" {
		t.Fatalf("the first time: %d, similar %s, details %s, discover %s", code, page["similar"], page["details"], page["discover"])
	}
	if n := w.questions(); n != 0 {
		t.Fatalf("the page asked TMDB %d times", n)
	}
	_, item := w.get("/v1/items/long")
	_, seasons := w.get("/v1/items?type=season&parent=long&sort=index")
	_, sections := w.get("/v1/items/long/sections")
	_, next := w.get("/v1/items/long/next")
	_, related := w.get("/v1/items/long/related")
	_, extras := w.get("/v1/items/long/extras")
	_, first := w.get("/v1/items?type=episode&parent=long-s1&include=sources&sort=index")
	_, similar := w.get("/v1/items/long/similar")
	_, details := w.get("/v1/items/long/details")
	_, title := w.get("/v1/discover/tv/9")
	n := w.questions()

	_, page = w.get("/v1/items/long/page")
	whole, _ := json.Marshal(item)
	same(t, "the series", page["item"], whole)
	same(t, "seasons", page["seasons"], seasons["items"])
	same(t, "sections", page["sections"], sections["sections"])
	same(t, "next", page["next"], next["item"])
	same(t, "related", page["related"], related["related"])
	same(t, "part of", page["partOf"], related["partOf"])
	same(t, "extras", page["extras"], extras["items"])
	same(t, "similar", page["similar"], similar["items"])
	whole, _ = json.Marshal(title)
	same(t, "on Discover", page["discover"], whole)
	var d, episodes map[string]json.RawMessage
	_ = json.Unmarshal(page["details"], &d)
	same(t, "facts", d["tmdb"], details["tmdb"])
	_ = json.Unmarshal(page["episodes"], &episodes)
	same(t, "the episodes", episodes["items"], first["items"])
	if string(episodes["parent"]) != `"long-s1"` || string(episodes["total"]) != "3" || !strings.Contains(string(episodes["items"]), "long-s1e1.mkv") {
		t.Errorf("opens on %s (%s episodes): %s", episodes["parent"], episodes["total"], episodes["items"])
	}
	same(t, "counts", page["counts"], json.RawMessage(`{"long-s0":2,"long-s1":3,"long-s2":4}`))
	if w.questions() != n {
		t.Fatal("the page asked TMDB")
	}

	// Read again with another season on screen: that one's; one that is gone: the opening's.
	for shown, want := range map[string]string{"long-s2": `"long-s2"`, "gone": `"long-s1"`} {
		_, page = w.get("/v1/items/long/page?episodes=" + shown)
		_ = json.Unmarshal(page["episodes"], &episodes)
		if string(episodes["parent"]) != want {
			t.Errorf("with %s on screen: the episodes of %s", shown, episodes["parent"])
		}
	}
}

// What a series' page costs the database does not grow with its seasons: the TV asked for
// each season's count by itself, 34 questions for one show.
func TestASeriesPageCostsTheSameHoweverManySeasons(t *testing.T) {
	w := newFilmWorld(t)
	few, many := map[int]int{1: 2, 2: 2}, map[int]int{}
	for n := 1; n <= 34; n++ {
		many[n] = 2
	}
	w.series("few", "", few)
	w.series("many", "", many)
	cost := func(id string) int64 {
		w.get("/v1/items/" + id + "/page")
		before := w.st.Statements()
		w.get("/v1/items/" + id + "/page")
		return w.st.Statements() - before
	}
	if a, b := cost("few"), cost("many"); a != b || a > 38 {
		t.Errorf("%d statements for 2 seasons, %d for 34", a, b)
	}
}

// A series no provider knows, its names and seasons from .nfo files (One Pace): nothing is
// missing from its page, nothing is asked for, and its own words are what it shows.
func TestASeriesOfNfoFilesIsWholeAtOnce(t *testing.T) {
	ctx := context.Background()
	w := newFilmWorld(t)
	w.series("pace", "", map[int]int{1: 3, 2: 2, 3: 4})
	if err := w.st.ReplaceItemPeople(ctx, "pace", []store.ItemPerson{{Kind: "actor", Name: "Colleen", Role: "Luffy"}}); err != nil {
		t.Fatal(err)
	}
	check := func() {
		t.Helper()
		_, page := w.get("/v1/items/pace/page")
		if string(page["similar"]) != "[]" || string(page["discover"]) != "null" {
			t.Fatalf("similar %s, on Discover %s", page["similar"], page["discover"])
		}
		if d := string(page["details"]); !strings.Contains(d, "Colleen") || !strings.Contains(d, "The Show pace") {
			t.Fatalf("details %s", d)
		}
		for _, name := range []string{"Arc 1", "Arc 2", "Arc 3"} {
			if !strings.Contains(string(page["seasons"]), name) || !strings.Contains(string(page["sections"]), name) {
				t.Fatalf("no %s: %s\n%s", name, page["seasons"], page["sections"])
			}
		}
		same(t, "counts", page["counts"], json.RawMessage(`{"pace-s1":3,"pace-s2":2,"pace-s3":4}`))
	}
	check()
	w.makePagesReady(ctx, &pagesReady{good: map[string]time.Time{}, logos: map[string]bool{}}, 0)
	check()
	w.mu.Lock()
	defer w.mu.Unlock()
	for _, p := range w.asked {
		if !strings.HasPrefix(p, "/tv/9") && !strings.HasPrefix(p, "/tv/50") && strings.HasPrefix(p, "/tv/") && !strings.HasSuffix(p, "/popular") {
			t.Fatalf("TMDB was asked for %s", p)
		}
	}
}

// A series whose episodes lie in no season: the page has them all.
func TestAFlatSeriesPageHasAllItsEpisodes(t *testing.T) {
	w := newFilmWorld(t)
	flat := "flat"
	w.put(&model.Item{ID: flat, Type: model.TypeSeries, Title: "Flat"}, "")
	for m := 1; m <= 3; m++ {
		w.put(&model.Item{ID: fmt.Sprint("f", m), Type: model.TypeEpisode, Title: "E", ParentID: &flat, IndexAired: &m}, "")
	}
	_, page := w.get("/v1/items/flat/page")
	var episodes episodeList
	if err := json.Unmarshal(page["episodes"], &episodes); err != nil || episodes.Parent != flat || !episodes.Recursive || len(episodes.Items) != 3 {
		t.Fatalf("%+v (%v)", episodes, err)
	}
	same(t, "counts", page["counts"], json.RawMessage(`{}`))
}

// The page opens on the entry that holds what Play plays. The apps choose it by the same
// rule (openingSeason, OpeningNextTest): on another one they would read a season more.
func TestWhatASeriesPageOpensOn(t *testing.T) {
	in := func(id, season string) *model.Item { return &model.Item{ID: id, ParentID: &season} }
	list := []seasonlist.Section{
		{Kind: "season", SeasonID: "s1"},
		{Kind: "specials", SeasonID: "s0", EpisodeIDs: []string{"ova1", "ova2"}},
		{Kind: "movie", Item: &model.Item{ID: "film"}},
		{Kind: "season", SeasonID: "s2"},
	}
	n := func(id string, i int) model.Item { return model.Item{ID: id, IndexAired: &i} }
	seasons := []model.Item{n("s0", 0), n("s1", 1), n("s2", 2)}
	for _, c := range []struct {
		what     string
		sections []seasonlist.Section
		seasons  []model.Item
		next     *model.Item
		want     string
		film     bool
	}{
		{"the season of the next episode", list, seasons, in("e", "s2"), "s2", false},
		{"nothing to play", list, seasons, nil, "s1", false},
		{"a season that is gone", list, seasons, in("e", "gone"), "s1", false},
		{"an OVA stands in an entry of its own", list, seasons, in("ova2", "s0"), "s0", false},
		{"a film", list, seasons, in("film", "s0"), "film", true},
		{"no list: the specials last", nil, seasons, nil, "s1", false},
		{"no list, but an episode", nil, seasons, in("e", "s0"), "s0", false},
		{"no seasons", nil, nil, in("e", "show"), "", false},
	} {
		if got, film := opensOn(c.sections, c.seasons, c.next); got != c.want || film != c.film {
			t.Errorf("%s: opens on %q (a film: %v), want %q", c.what, got, film, c.want)
		}
	}
}

// The page of a title on Discover: waited for once, and never again, not after another
// start of the server either, nor with TMDB away.
func TestADiscoverPageIsWaitedForOnce(t *testing.T) {
	w := newFilmWorld(t)
	w.voice = &voiceCasts{
		wait:   5 * time.Second,
		read:   func(context.Context, int, string, int, bool) (*metadata.VoiceCast, error) { return bunnyCast(), nil },
		person: func(context.Context, string) (int, error) { return 0, nil },
	}
	// (TMDB answers neither question about the title before both are out: they are not asked in turn.)
	var out atomic.Int32
	both := make(chan struct{})
	w.hold = func(path string) {
		if path != "/tv/50" {
			return
		}
		if out.Add(1) == 2 {
			close(both)
		}
		select {
		case <-both:
		case <-time.After(3 * time.Second):
			t.Error("the facts are asked for only after the title")
		}
	}
	code, page := w.get("/v1/discover/tv/50/page")
	w.mu.Lock()
	w.hold = nil
	w.mu.Unlock()
	if code != 200 || !strings.Contains(string(page["title"]), `"Show 50"`) {
		t.Fatalf("%d %s", code, page["title"])
	}
	if string(page["films"]) != "null" || string(page["details"]) != "null" {
		t.Fatalf("AniList was waited for: films %s, details %s", page["films"], page["details"])
	}
	_, details := w.get("/v1/discover/tv/50/details")
	_, title := w.get("/v1/discover/tv/50")
	if !strings.Contains(string(details["casts"]), "Stephen Fu") {
		t.Fatalf("details: %s", details["casts"])
	}
	n := w.questions()
	_, page = w.get("/v1/discover/tv/50/page")
	whole, _ := json.Marshal(title)
	same(t, "the title", page["title"], whole)
	whole, _ = json.Marshal(details)
	same(t, "details", page["details"], whole)
	if w.questions() != n {
		t.Fatal("asked TMDB again")
	}
	if code, _ := w.get("/v1/discover/person/5/page"); code != 400 {
		t.Errorf("a person's page: %d", code)
	}

	client := metadata.NewTMDBAt("k", "http://127.0.0.1:1")
	next := w.server(w.cfg, client)
	next.voice = w.voice
	w.router = chi.NewRouter()
	w.router.Get("/v1/discover/{type}/{tmdbId}/page", next.discoverPage)
	_, again := w.get("/v1/discover/tv/50/page")
	same(t, "the title after another start", again["title"], page["title"])
	same(t, "the details after another start", again["details"], page["details"])

	// Facts of yesterday, and TMDB away: they are what the page shows, and it says so.
	var kept map[string]json.RawMessage
	if have, err := w.st.GetSetting(context.Background(), "kept:title:tv:50", &kept); !have || err != nil {
		t.Fatal(have, err)
	}
	kept["at"], _ = json.Marshal(time.Now().Add(-24 * time.Hour))
	if err := w.st.SetSetting(context.Background(), "kept:title:tv:50", kept); err != nil {
		t.Fatal(err)
	}
	old := w.server(w.cfg, client)
	old.voice = w.voice
	w.router = chi.NewRouter()
	w.router.Get("/v1/discover/{type}/{tmdbId}/page", old.discoverPage)
	code, again = w.get("/v1/discover/tv/50/page")
	if title := string(again["title"]); code != 200 || !strings.Contains(title, `"Show 50"`) || !strings.Contains(title, `"stale":true`) {
		t.Fatalf("yesterday's: %d %s", code, title)
	}
}

// A failed request on such a page has the owner's words for the owner alone (requestFor).
func TestAPagesRequestIsShownAsEverywhere(t *testing.T) {
	ctx := context.Background()
	w := newFilmWorld(t)
	w.series("long", "9", map[int]int{1: 1})
	member := &model.Principal{UserID: "m", ScopeID: "m", User: &model.User{ID: "m", Name: "member", PasswordHash: "x", Role: model.RoleRequester}}
	if err := w.st.CreateUser(ctx, member.User); err != nil {
		t.Fatal(err)
	}
	const said = "cannot write to /data/Anime"
	if err := w.st.UpsertRequest(ctx, &store.Request{ID: "r", UserID: "m", MediaType: "tv", TMDBID: 9, Title: "Show", Status: "failed", Error: said}); err != nil {
		t.Fatal(err)
	}
	w.get("/v1/discover/tv/9")
	for _, path := range []string{"/v1/items/long/page", "/v1/discover/tv/9/page"} {
		for _, p := range []*model.Principal{member, {UserID: "a", ScopeID: "a", IsAdmin: true, User: &model.User{ID: "a", Role: model.RoleAdmin}}} {
			req := httptest.NewRequest(http.MethodGet, path, nil)
			rec := httptest.NewRecorder()
			w.router.ServeHTTP(rec, req.WithContext(auth.WithPrincipal(req.Context(), p)))
			if body := rec.Body.String(); strings.Contains(body, said) != p.IsAdmin || !strings.Contains(body, `"errorRef"`) {
				t.Errorf("%s to %s (an admin: %v): %s", path, p.UserID, p.IsAdmin, body)
			}
		}
	}
}
