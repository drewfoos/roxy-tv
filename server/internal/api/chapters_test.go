package api

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"reflect"
	"strings"
	"testing"

	"github.com/go-chi/chi/v5"

	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

// A file's chapters go to a player with the item it opens and with its source, and
// nowhere else: a list of a season's episodes does not carry every episode's chapters.
func TestASourceCarriesItsChapters(t *testing.T) {
	st, err := store.Open(filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
	ctx := context.Background()
	lib := &model.Library{Name: "L", Kind: model.KindMovies, Root: t.TempDir()}
	if err := st.CreateLibrary(ctx, lib); err != nil {
		t.Fatal(err)
	}
	if err := st.UpsertItem(ctx, &model.Item{ID: "m1", GUID: "test:m1", LibraryID: lib.ID, Type: model.TypeMovie, Title: "Film"}); err != nil {
		t.Fatal(err)
	}
	chapters := []model.Chapter{{StartMs: 0, Title: "Opening"}, {StartMs: 95_500, Title: "第二章"}, {StartMs: 1_200_000, Title: ""}}
	src := &model.MediaSource{ID: "s1", ItemID: "m1", Container: "mkv", IsPrimary: true, DurationMs: 1_500_000,
		Parts: []model.MediaPart{{ID: "p1", Path: "/m/film.mkv"}}, Chapters: chapters}
	if err := st.ReplaceSource(ctx, src, ""); err != nil {
		t.Fatal(err)
	}
	s := &Server{cfg: &config.Config{}, store: st}
	r := chi.NewRouter()
	r.Get("/v1/items", s.listItems)
	r.Get("/v1/items/{id}", s.getItem)
	r.Get("/v1/sources/{id}", s.getSource)
	get := func(path string) string {
		t.Helper()
		rec := httptest.NewRecorder()
		r.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, path, nil))
		if rec.Code != 200 {
			t.Fatalf("%s: %d %s", path, rec.Code, rec.Body.String())
		}
		return rec.Body.String()
	}

	var item struct {
		MediaSources []struct {
			Chapters []model.Chapter `json:"chapters"`
		} `json:"mediaSources"`
	}
	if err := json.Unmarshal([]byte(get("/v1/items/m1")), &item); err != nil {
		t.Fatal(err)
	}
	if len(item.MediaSources) != 1 || !reflect.DeepEqual(item.MediaSources[0].Chapters, chapters) {
		t.Fatalf("the item's chapters: %+v\nwant %+v", item.MediaSources, chapters)
	}
	body := get("/v1/sources/s1")
	var one struct {
		Chapters []model.Chapter `json:"chapters"`
	}
	if err := json.Unmarshal([]byte(body), &one); err != nil {
		t.Fatal(err)
	}
	if !reflect.DeepEqual(one.Chapters, chapters) {
		t.Fatalf("the source's chapters: %+v", one.Chapters)
	}
	// Each chapter says its start and its title, an empty title too (a client numbers it).
	if !strings.Contains(body, `{"startMs":1200000,"title":""}`) {
		t.Fatalf("a chapter with no title as sent: %s", body)
	}
	if list := get("/v1/items?include=sources"); !strings.Contains(list, `"id":"s1"`) || strings.Contains(list, "chapters") {
		t.Fatalf("a list carried chapters, or not the source: %s", list)
	}
}
