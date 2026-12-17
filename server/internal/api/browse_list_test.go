package api

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"testing"

	"github.com/go-chi/chi/v5"

	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

// Browse's list (every series and film) says each title's audio languages and a series'
// episode count, read from every episode's files: most of its time (21 of 25 ms for 111
// titles). They are kept until the items or their files change, so a list read again
// skips both queries, and still says the same.
func TestBrowseListKeepsWhatTheFilesSay(t *testing.T) {
	st, err := store.Open(filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
	ctx := context.Background()
	lib := &model.Library{Name: "Anime", Kind: model.KindSeries, Root: t.TempDir()}
	if err := st.CreateLibrary(ctx, lib); err != nil {
		t.Fatal(err)
	}
	p := func(v string) *string { return &v }
	for _, it := range []*model.Item{
		{ID: "show", Type: model.TypeSeries, Title: "Show"}, {ID: "season", Type: model.TypeSeason, ParentID: p("show")},
		{ID: "ep1", Type: model.TypeEpisode, ParentID: p("season")}, {ID: "ep2", Type: model.TypeEpisode, ParentID: p("season")},
		{ID: "film", Type: model.TypeMovie, Title: "Film"},
	} {
		it.GUID, it.LibraryID = "g:"+it.ID, lib.ID
		if err := st.UpsertItem(ctx, it); err != nil {
			t.Fatal(err)
		}
	}
	for item, lang := range map[string]string{"ep1": "jpn", "ep2": "eng", "film": "jpn"} {
		src := &model.MediaSource{ID: "src-" + item, ItemID: item, IsPrimary: true, Parts: []model.MediaPart{{ID: "part-" + item, Path: "/m/" + item + ".mkv"}},
			Streams: []model.MediaStream{{SourceID: "src-" + item, Index: 0, Type: model.StreamAudio, Codec: "aac", Language: lang}}}
		if err := st.ReplaceSource(ctx, src, "{}"); err != nil {
			t.Fatal(err)
		}
	}
	s := &Server{cfg: &config.Config{}, store: st}
	r := chi.NewRouter()
	r.Get("/v1/items", s.listItems)
	browse := func() (int64, map[string]model.Item) {
		t.Helper()
		before := st.Statements()
		rec := httptest.NewRecorder()
		r.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/v1/items?type=series,movie&recursive=1&sort=title&limit=20000", nil))
		if rec.Code != 200 {
			t.Fatalf("%d %s", rec.Code, rec.Body.String())
		}
		var out struct{ Items []model.Item }
		if err := json.Unmarshal(rec.Body.Bytes(), &out); err != nil {
			t.Fatal(err)
		}
		byID := map[string]model.Item{}
		for _, it := range out.Items {
			byID[it.ID] = it
		}
		return st.Statements() - before, byID
	}
	first, a := browse()
	again, b := browse()
	if again != first-2 {
		t.Errorf("Browse read again cost %d statements (first %d): the languages and episode counts were read again", again, first)
	}
	for _, items := range []map[string]model.Item{a, b} {
		show, film := items["show"], items["film"]
		if len(show.AudioLanguages) != 2 || show.EpisodeCount == nil || *show.EpisodeCount != 2 || len(film.AudioLanguages) != 1 {
			t.Errorf("show %v (%v episodes), film %v: want two languages and 2 episodes, one language", show.AudioLanguages, show.EpisodeCount, film.AudioLanguages)
		}
	}
}
