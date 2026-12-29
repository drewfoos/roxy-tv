package discover

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"reflect"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/metadata"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

// age makes what is kept of a title older, as time does.
func age(t *testing.T, s *Service, key string, by time.Duration) {
	t.Helper()
	ctx := context.Background()
	var k struct {
		At    time.Time       `json:"at"`
		Value json.RawMessage `json:"value"`
	}
	if have, err := s.store.GetSetting(ctx, "kept:title:"+key, &k); !have || err != nil {
		t.Fatalf("%s is not kept (%v)", key, err)
	}
	k.At = k.At.Add(-by)
	if err := s.store.SetSetting(ctx, "kept:title:"+key, k); err != nil {
		t.Fatal(err)
	}
	s.details.drop(key)
}

// groupedTMDB has one show whose seasons are an episode group's (TVDB's), and counts what
// it is asked.
func groupedTMDB(t *testing.T) (asked *atomic.Int64, url string) {
	asked = &atomic.Int64{}
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		asked.Add(1)
		switch {
		case r.URL.Path == "/tv/7":
			fmt.Fprint(w, `{"id":7,"name":"Grouped","overview":"Words.","tagline":"A line.","last_air_date":"2024-03-01","number_of_seasons":1,"number_of_episodes":4,
				"genres":[{"id":18,"name":"Drama"}],"networks":[{"name":"Net"}],"external_ids":{"tvdb_id":77,"imdb_id":"tt7"},
				"seasons":[{"season_number":1,"name":"All","episode_count":4,"air_date":"2020-01-01"}],
				"images":{"backdrops":[],"logos":[{"file_path":"/l.png","iso_639_1":"en"}],"posters":[{"file_path":"/p.jpg","iso_639_1":null}]},
				"episode_groups":{"results":[{"id":"g","name":"Seasons","type":6,"group_count":2,"episode_count":4}]}}`)
		case strings.HasPrefix(r.URL.Path, "/tv/episode_group/"):
			ep := func(n int) string {
				return fmt.Sprintf(`{"order":%d,"name":"E%d","episode_number":%d,"season_number":1,"air_date":"202%d-01-01"}`, n%2, n, n+1, n)
			}
			fmt.Fprintf(w, `{"groups":[{"name":"Season 1","order":1,"episodes":[%s,%s]},{"name":"Season 2","order":2,"episodes":[%s,%s]}]}`, ep(0), ep(1), ep(2), ep(3))
		default:
			fmt.Fprint(w, `{"genres":[],"results":[]}`)
		}
	}))
	t.Cleanup(srv.Close)
	return asked, srv.URL
}

// A title's facts outlive the server whole: with what no answer carries (the episodes of
// each season as Sonarr counts them, the last air date) and the vertical banner chosen.
func TestATitlesFactsOutliveTheServer(t *testing.T) {
	ctx := context.Background()
	st, err := store.Open(filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
	asked, url := groupedTMDB(t)
	cfg := &config.Config{}
	first := New(st, cfg, metadata.NewTMDBAt("k", url))
	was, err := first.detailBase(ctx, "tv", 7)
	if err != nil {
		t.Fatal(err)
	}
	if was.SeasonLayout != "episodeGroup" || len(was.groupEpisodes) == 0 || was.lastAir == "" || was.Hero == "" || was.Logo == "" {
		t.Fatalf("the stand-in's title does not have what is looked for: %+v", was)
	}
	n := asked.Load()
	next := New(st, cfg, metadata.NewTMDBAt("k", url))
	is, err := next.detailBase(ctx, "tv", 7)
	if err != nil {
		t.Fatal(err)
	}
	if !reflect.DeepEqual(was, is) {
		t.Errorf("after another start: %+v\nbefore: %+v", is, was)
	}
	if pick, known := next.heroPicks.get("tv:7"); !known || pick != "/p.jpg" {
		t.Errorf("the banner chosen: %q (%v)", pick, known)
	}
	if asked.Load() != n {
		t.Errorf("TMDB was asked %d times more", asked.Load()-n)
	}
}

// Facts past detailsLife are shown at once and say that they are old; whatever is decided
// by them waits for TMDB.
func TestOldFactsAreShownAndNotDecidedBy(t *testing.T) {
	ctx := context.Background()
	f, s, _ := newFakeTMDB(t, 0)
	if _, ok := s.DetailAtHand(ctx, "tv", 7); ok {
		t.Fatal("a title nobody asked about is at hand")
	}
	if n, _ := f.count("/tv/7"); n != 0 {
		t.Fatalf("TMDB was asked %d times by a page that waits for nobody", n)
	}
	if _, err := s.Detail(ctx, "tv", 7); err != nil {
		t.Fatal(err)
	}
	if d, ok := s.DetailAtHand(ctx, "tv", 7); !ok || d.Stale {
		t.Fatalf("just read: %v, %+v", ok, d)
	}
	age(t, s, "tv:7", 2*detailsLife)
	if d, ok := s.DetailAtHand(ctx, "tv", 7); !ok || !d.Stale || d.Title != "Show 7" {
		t.Fatalf("old: %v, %+v", ok, d)
	}
	for end := time.Now().Add(5 * time.Second); ; time.Sleep(time.Millisecond) {
		if d, _ := s.DetailAtHand(ctx, "tv", 7); d != nil && !d.Stale {
			break
		}
		if time.Now().After(end) {
			t.Fatal("never read again behind the answer")
		}
	}
	age(t, s, "tv:7", 2*detailsLife)
	n, _ := f.count("/tv/7")
	if d, err := s.Detail(ctx, "tv", 7); err != nil || d.Stale {
		t.Fatalf("%+v, %v", d, err)
	}
	if again, _ := f.count("/tv/7"); again != n+1 {
		t.Fatalf("decided by facts %s old", 2*detailsLife)
	}
	// Taken out of the database they are as old as they were there.
	age(t, s, "tv:7", detailsLife/2)
	if _, err := s.Detail(ctx, "tv", 7); err != nil {
		t.Fatal(err)
	}
	s.details.mu.Lock()
	old := time.Since(s.details.data["tv:7"].at)
	s.details.mu.Unlock()
	if old < detailsLife/2 {
		t.Fatalf("read %s ago, and remembered as read %s ago", detailsLife/2, old)
	}
}

// The films on a series' page wait for nobody: not AniList when it was never asked, nor
// Radarr when it does not answer at once; links of yesterday do, and are read again.
func TestFilmsAtHandWaitForNobody(t *testing.T) {
	ctx := context.Background()
	w := newFilmWorld(t)
	det, err := w.s.Detail(ctx, "tv", 100)
	if err != nil {
		t.Fatal(err)
	}
	if films, ok := w.s.FilmsAtHand(ctx, det); ok {
		t.Fatalf("nobody asked AniList, and at hand is %+v", films)
	}
	want, err := w.s.Films(ctx, 100)
	if err != nil || len(want.Films) == 0 {
		t.Fatalf("%+v, %v", want, err)
	}
	if got, ok := w.s.FilmsAtHand(ctx, det); !ok || !reflect.DeepEqual(got, want) {
		t.Fatalf("at hand (%v): %+v\nby their own address: %+v", ok, got, want)
	}
	w.aDayLater()
	if got, ok := w.s.FilmsAtHand(ctx, det); !ok || !reflect.DeepEqual(got, want) {
		t.Fatalf("a day later (%v): %+v", ok, got)
	}
	for end := time.Now().Add(5 * time.Second); ; time.Sleep(time.Millisecond) {
		var sc storyCache
		if _, err := w.st.GetSetting(ctx, storyKey(100), &sc); err != nil {
			t.Fatal(err)
		} else if sc.fresh() {
			break
		}
		if time.Now().After(end) {
			t.Fatal("never read again behind the answer")
		}
	}

	hung := make(chan struct{})
	slow := httptest.NewServer(http.HandlerFunc(func(http.ResponseWriter, *http.Request) { <-hung }))
	t.Cleanup(slow.Close)
	t.Cleanup(func() { close(hung) })
	cfg := w.s.ArrSettings()
	cfg.Radarr.URL = slow.URL
	if err := w.st.SetSetting(ctx, settingsKey, cfg); err != nil {
		t.Fatal(err)
	}
	w.s.loadArr(ctx)
	w.s.radarrHas = newTTLCache[bool](2*time.Minute, 500)
	start := time.Now()
	if films, ok := w.s.FilmsAtHand(ctx, det); ok {
		t.Fatalf("Radarr did not say what it has, and at hand is %+v", films)
	}
	if took := time.Since(start); took > 5*radarrAtHand {
		t.Fatalf("Radarr was waited for %s", took)
	}
}

// The front page's titles are known without anybody opening it, the first of each row
// before the others, each once, and the rows are not made again for the asking.
func TestTheFrontPageIsKnownAheadOfItsOpening(t *testing.T) {
	ctx := context.Background()
	f, s, st := newFakeTMDB(t, 0)
	if err := st.CreateUser(ctx, &model.User{ID: "a", Name: "a"}); err != nil {
		t.Fatal(err)
	}
	if err := st.UpsertRequest(ctx, &store.Request{ID: "r", UserID: "a", MediaType: "tv", TMDBID: 7, Title: "Asked for", Status: "pending"}); err != nil {
		t.Fatal(err)
	}
	front, err := s.FrontPage(ctx)
	if err != nil {
		t.Fatal(err)
	}
	seen, tail := map[string]bool{}, false
	for _, x := range front {
		key := titleKey(x.Kind, x.TMDBID)
		if seen[key] || x.Head && tail {
			t.Fatalf("%s comes again, or late: %+v", key, front)
		}
		seen[key], tail = true, tail || !x.Head
	}
	rows, _ := s.Rows(ctx)
	for _, r := range rows {
		for _, it := range r.Items {
			if !seen[titleKey(it.Type, it.TMDBID)] {
				t.Errorf("%s is on the page and not among them", it.Title)
			}
		}
	}
	if !seen["tv:7"] {
		t.Error("nor is what was asked for")
	}
	n, bg := f.count("/trending/all/week")
	if n != 1 || bg != 1 {
		t.Errorf("the rows were made %d times, %d as work nobody waits for", n, bg)
	}
}
