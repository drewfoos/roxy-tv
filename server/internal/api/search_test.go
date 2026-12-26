package api

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"net/url"
	"slices"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/metadata"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

// searched is what GET /v1/search answers.
type searched struct {
	Titles, Episodes []model.Item
	Why              map[string]foundBy
	Corrected        string
}

func (w *musicWorld) search(q string) searched {
	w.t.Helper()
	var got searched
	w.get("/v1/search?q="+url.QueryEscape(q), w.aliceTok, 200, &got)
	return got
}

func itemTitles(items []model.Item) string {
	out := make([]string, len(items))
	for i, it := range items {
		out[i] = it.Title
	}
	return strings.Join(out, " | ")
}

// aLibrary puts a few shows and films in the world's library: two seasons of The
// Apothecary Diaries, and others to be told from it.
func (w *musicWorld) aLibrary() {
	w.t.Helper()
	ctx := context.Background()
	lib := &model.Library{Name: "Shows", Kind: model.KindSeries, Root: w.t.TempDir()}
	if err := w.st.CreateLibrary(ctx, lib); err != nil {
		w.t.Fatal(err)
	}
	add := func(id string, typ model.ItemType, title, parent string, season, episode int, ids map[string]string) {
		w.t.Helper()
		it := &model.Item{ID: id, GUID: "g-" + id, LibraryID: lib.ID, Type: typ, Title: title, ProviderIDs: ids}
		if parent != "" {
			it.ParentID = &parent
		}
		if season > 0 {
			if typ == model.TypeSeason {
				it.IndexAired = &season
			} else {
				it.SeasonAired, it.IndexAired = &season, &episode
			}
		}
		if err := w.st.UpsertItem(ctx, it); err != nil {
			w.t.Fatal(err)
		}
	}
	add("apo", model.TypeSeries, "The Apothecary Diaries", "", 0, 0, map[string]string{"tmdb": "220542"})
	add("apo1", model.TypeSeason, "Season 1", "apo", 1, 0, nil)
	add("apo2", model.TypeSeason, "Season 2", "apo", 2, 0, nil)
	add("apo1e1", model.TypeEpisode, "Maomao", "apo1", 1, 1, nil)
	add("apo1e2", model.TypeEpisode, "Chilly Apothecary", "apo1", 1, 2, nil)
	add("apo2e1", model.TypeEpisode, "Caravan", "apo2", 2, 1, nil)
	add("apo2e2", model.TypeEpisode, "The Moon Fairy", "apo2", 2, 2, nil)
	add("jjk", model.TypeSeries, "Jujutsu Kaisen", "", 0, 0, map[string]string{"tmdb": "95479"})
	add("spider", model.TypeMovie, "Spider-Man: Into the Spider-Verse", "", 0, 0, map[string]string{"tmdb": "324857"})
	if err := w.st.SaveSeriesCharacters(ctx, "apo", []store.SeriesCharacter{{Source: "anilist", ID: 1, Name: "Jinshi", Image: "x"}}, true); err != nil {
		w.t.Fatal(err)
	}
}

// The search for shows, films and episodes, as people type.
func TestSearchForWhatThereIsToWatch(t *testing.T) {
	w := newMusicWorld(t)
	w.aLibrary()
	for _, c := range []struct{ q, titles, episodes, corrected string }{
		{"apothecary", "The Apothecary Diaries", "Chilly Apothecary", ""},
		{"diaries apothecary", "The Apothecary Diaries", "", ""},
		{"apoth", "The Apothecary Diaries", "Chilly Apothecary", ""}, // half typed: nothing to correct
		{"apothacary diarys", "The Apothecary Diaries", "", "apothecary diaries"},
		{"jujitsu kaisen", "Jujutsu Kaisen", "", "jujutsu kaisen"},
		{"spiderman", "Spider-Man: Into the Spider-Verse", "", ""},
		{"apothecary season 2", "The Apothecary Diaries", "Caravan | The Moon Fairy", ""},
		{"apothecary s2e2", "The Apothecary Diaries", "The Moon Fairy", ""},
		{"apothacary s2e2", "The Apothecary Diaries", "The Moon Fairy", "apothecary s2e2"},
		{"apothecary s7", "The Apothecary Diaries", "", ""}, // a season that is not here is not another one
		{"caravan", "", "Caravan", ""},
		{"taylor swift", "", "", ""},
		{"", "", "", ""},
		{"!?", "", "", ""},
	} {
		got := w.search(c.q)
		if itemTitles(got.Titles) != c.titles || itemTitles(got.Episodes) != c.episodes || got.Corrected != c.corrected {
			t.Errorf("%q found titles %q, episodes %q, read as %q; want %q, %q, %q", c.q, itemTitles(got.Titles), itemTitles(got.Episodes), got.Corrected, c.titles, c.episodes, c.corrected)
		}
		if got.Titles == nil || got.Episodes == nil || got.Why == nil {
			t.Errorf("%q: a list or the reasons are null", c.q)
		}
	}
	// What its name does not say is said.
	if got := w.search("jinshi"); itemTitles(got.Titles) != "The Apothecary Diaries" || got.Why["apo"] != (foundBy{By: "character", Text: "Jinshi"}) {
		t.Errorf("by a character: %q, %+v", itemTitles(got.Titles), got.Why)
	}
	if got := w.search("apothecary"); len(got.Why) != 0 {
		t.Errorf("found by its name, and yet: %+v", got.Why)
	}
	// A card is a list's card: an episode says which show it is of.
	if got := w.search("caravan"); len(got.Episodes) != 1 || got.Episodes[0].SeriesTitle != "The Apothecary Diaries" {
		t.Errorf("an episode without its show: %+v", got.Episodes)
	}
}

// What came into the library, left it or was given another name is found so at once.
func TestSearchFollowsTheLibrary(t *testing.T) {
	ctx := context.Background()
	w := newMusicWorld(t)
	w.aLibrary()
	if got := w.search("kusuriya no hitorigoto"); len(got.Titles) != 0 {
		t.Fatalf("found by a name nobody told: %+v", got.Titles)
	}
	if err := w.st.SaveOtherNames(ctx, "apo", []string{"Kusuriya no Hitorigoto", "薬屋のひとりごと"}, false); err != nil {
		t.Fatal(err)
	}
	for _, q := range []string{"kusuriya no hitorigoto", "kusuriya", "薬屋"} {
		if got := w.search(q); itemTitles(got.Titles) != "The Apothecary Diaries" || got.Why["apo"].By != "otherName" {
			t.Errorf("%q: %q, %+v", q, itemTitles(got.Titles), got.Why)
		}
	}
	lib := int64(1)
	if err := w.st.UpsertItem(ctx, &model.Item{ID: "fri", GUID: "g-fri", LibraryID: lib, Type: model.TypeSeries, Title: "Frieren: Beyond Journey's End"}); err != nil {
		t.Fatal(err)
	}
	if got := w.search("freiren"); itemTitles(got.Titles) != "Frieren: Beyond Journey's End" || got.Corrected != "frieren" {
		t.Errorf("a title that just came: %q, read as %q", itemTitles(got.Titles), got.Corrected)
	}
	if err := w.st.SaveSeriesCharacters(ctx, "fri", []store.SeriesCharacter{{Source: "anilist", ID: 2, Name: "Himmel", Image: "x"}}, true); err != nil {
		t.Fatal(err)
	}
	if got := w.search("himmel"); itemTitles(got.Titles) != "Frieren: Beyond Journey's End" {
		t.Errorf("a character that was just read: %q", itemTitles(got.Titles))
	}
	if _, err := w.st.DB().ExecContext(ctx, `DELETE FROM items WHERE id = 'fri'`); err != nil {
		t.Fatal(err)
	}
	if got := w.search("frieren"); len(got.Titles) != 0 {
		t.Errorf("a title that is gone: %+v", got.Titles)
	}
}

// The music's search: a letter wrong, the words of a song and its artist in any order,
// and what a profile plays before what it does not.
func TestMusicSearchAsPeopleType(t *testing.T) {
	w := newMusicWorld(t)
	for _, s := range [][3]string{
		{"Counting Stars", "OneRepublic", "Native"}, {"Run", "OneRepublic", "Human"}, {"Apologize", "OneRepublic", "Dreaming Out Loud"},
		{"Teenagers", "My Chemical Romance", "The Black Parade"}, {"Bad Romance", "Lady Gaga", "The Fame Monster"},
	} {
		w.song(s[1]+"/"+s[0]+".mp3", nil, "title", s[0], "artist", s[1], "album", s[2], "__duration", "100")
	}
	if rec := w.do("POST", "/v1/music/folders", w.adminTok, map[string]string{"path": w.root}); rec.Code != 201 {
		t.Fatalf("adding the folder: %d %s", rec.Code, rec.Body.String())
	}
	w.scanned()
	type answer struct {
		musicList
		Corrected string
	}
	find := func(q string) answer {
		t.Helper()
		var got answer
		w.get("/v1/music/search?q="+url.QueryEscape(q), w.aliceTok, 200, &got)
		return got
	}
	for _, c := range []struct{ q, tracks, artists, corrected string }{
		{"counting star one republic", "Counting Stars", "", ""},
		{"onerepublic stars", "Counting Stars", "", ""},
		{"countin starz", "Counting Stars", "", "counting stars"},
		{"teenagers my chemical", "Teenagers", "", ""},
		{"my chemcal romance", "Teenagers", "My Chemical Romance", "my chemical romance"},
		{"nothing of the kind", "", "", ""},
	} {
		got := find(c.q)
		if trackTitles(got.Tracks) != c.tracks || artistNames(got.Artists) != c.artists || got.Corrected != c.corrected {
			t.Errorf("%q found songs %q, artists %q, read as %q; want %q, %q, %q", c.q, trackTitles(got.Tracks), artistNames(got.Artists), got.Corrected, c.tracks, c.artists, c.corrected)
		}
	}
	// Three songs of one artist fit its name alike: the one that is played comes first.
	for _, song := range []string{"Run", "Apologize"} {
		id := ""
		for _, tr := range find("onerepublic").Tracks {
			if tr.Title == song {
				id = tr.ID
			}
		}
		for i := range 5 {
			if rec := w.do("POST", "/v1/music/tracks/"+id+"/played", w.aliceTok, map[string]any{"at": time.Now().Add(-time.Duration(10*(i+1)) * time.Minute).Unix()}); rec.Code >= 400 {
				t.Fatalf("a play: %d %s", rec.Code, rec.Body.String())
			}
		}
		if got := find("onerepublic"); len(got.Tracks) != 3 || got.Tracks[0].Title != song && song == "Run" {
			t.Errorf("after five plays of %s: %q", song, trackTitles(got.Tracks))
		}
	}
	if got := find("onerepublic"); got.Tracks[2].Title != "Counting Stars" {
		t.Errorf("the one never played is not last: %q", trackTitles(got.Tracks))
	}
}

// The other names are asked of TMDB once a title, kept, and asked for again when it could
// not answer; a title that left meanwhile is no error.
func TestOtherNamesAreAskedOnce(t *testing.T) {
	ctx := context.Background()
	w := newMusicWorld(t)
	w.aLibrary()
	var asked atomic.Int64
	var down atomic.Bool
	tmdb := httptest.NewServer(http.HandlerFunc(func(rw http.ResponseWriter, r *http.Request) {
		asked.Add(1)
		if down.Load() {
			http.Error(rw, "{}", http.StatusBadRequest)
			return
		}
		if r.URL.Query().Get("append_to_response") != "alternative_titles" {
			t.Errorf("asked %s", r.URL.Path)
		}
		switch r.URL.Path {
		case "/tv/220542":
			_ = json.NewEncoder(rw).Encode(map[string]any{"name": "The Apothecary Diaries", "original_name": "薬屋のひとりごと", "alternative_titles": map[string]any{
				"results": []map[string]string{{"title": "Kusuriya no Hitorigoto"}, {"title": " "}, {"title": "kusuriya no hitorigoto"}, {"title": strings.Repeat("x", 500)}}}})
		case "/movie/324857":
			_ = json.NewEncoder(rw).Encode(map[string]any{"title": "Spider-Man", "original_title": "Spider-Man", "alternative_titles": map[string]any{
				"titles": []map[string]string{{"title": "Un Nuevo Universo"}}}})
		default:
			http.Error(rw, `{"status_code":34}`, http.StatusNotFound)
		}
	}))
	defer tmdb.Close()
	client := metadata.NewTMDBAt("k", tmdb.URL)
	names, err := client.OtherNames(ctx, "220542", false)
	if err != nil || !slices.Equal(names, []string{"薬屋のひとりごと", "The Apothecary Diaries", "Kusuriya no Hitorigoto"}) {
		t.Fatalf("the names of a series: %q, %v", names, err)
	}
	for _, id := range []string{"", "abc", "1/../2"} {
		if names, err := client.OtherNames(ctx, id, false); len(names) != 0 || err != nil {
			t.Errorf("asked for %q: %q, %v", id, names, err)
		}
	}
	asked.Store(0)

	s := &Server{store: w.st, cfg: &config.Config{}}
	down.Store(true)
	if n := s.otherNamesFrom(ctx, client, time.Millisecond); n != 3 || asked.Load() == 0 {
		t.Fatalf("a batch of %d, %d asked", n, asked.Load())
	}
	// It could not answer: not asked again at once, and again a day later.
	down.Store(false)
	asked.Store(0)
	if n := s.otherNamesFrom(ctx, client, time.Millisecond); n != 0 || asked.Load() != 0 {
		t.Errorf("asked again at once: %d, %d", n, asked.Load())
	}
	if _, err := w.st.DB().ExecContext(ctx, `UPDATE item_other_names SET asked_at = '2020-01-01T00:00:00Z'`); err != nil {
		t.Fatal(err)
	}
	if n := s.otherNamesFrom(ctx, client, time.Millisecond); n != 3 || asked.Load() != 3 {
		t.Errorf("a day later: a batch of %d, %d asked", n, asked.Load())
	}
	if got := w.search("kusuriya"); itemTitles(got.Titles) != "The Apothecary Diaries" {
		t.Errorf("by a name that was asked for: %q", itemTitles(got.Titles))
	}
	if got := w.search("nuevo universo"); itemTitles(got.Titles) != "Spider-Man: Into the Spider-Verse" {
		t.Errorf("a film by a name that was asked for: %q", itemTitles(got.Titles))
	}
	// Answered: nobody asks again for months, the one TMDB does not know included.
	if n := s.otherNamesFrom(ctx, client, time.Millisecond); n != 0 {
		t.Errorf("asked again: %d", n)
	}
	if err := w.st.SaveOtherNames(ctx, "gone", []string{"x"}, false); err != nil {
		t.Errorf("a title that left meanwhile: %v", err)
	}
	// A later failure keeps the names there were.
	if err := w.st.SaveOtherNames(ctx, "apo", nil, true); err != nil {
		t.Fatal(err)
	}
	if got := w.search("kusuriya"); len(got.Titles) != 1 {
		t.Error("a failure took the names away")
	}
}

// What is kept stands while the library does; a slow one is answered as it was while a
// new one is made behind it, and the first is never missing.
func TestWhatASearchKeeps(t *testing.T) {
	ctx := context.Background()
	var k kept[int]
	made := 0
	make := func(context.Context) (*int, error) { made++; n := made; return &n, nil }
	for i, c := range []struct {
		version string
		want    int
	}{{"a", 1}, {"a", 1}, {"b", 2}, {"b", 2}} {
		if v, err := k.get(ctx, "test", c.version, make); err != nil || v == nil || *v != c.want {
			t.Fatalf("%d: %v, %v; want %d", i, v, err, c.want)
		}
	}
	k.took = time.Second // it was slow
	k.at = time.Now()
	if v, _ := k.get(ctx, "test", "c", make); *v != 2 || made != 2 {
		t.Errorf("a slow one was made again at once: %d, %d made", *v, made)
	}
	k.at = time.Now().Add(-time.Hour)
	if v, _ := k.get(ctx, "test", "c", make); *v != 2 {
		t.Errorf("waited for a slow one: %d", *v)
	}
	for end := time.Now().Add(5 * time.Second); time.Now().Before(end); time.Sleep(time.Millisecond) {
		if v, _ := k.get(ctx, "test", "c", make); *v == 3 {
			return
		}
	}
	t.Error("the new one never came")
}
