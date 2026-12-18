package api

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"reflect"
	"sort"
	"testing"

	"github.com/go-chi/chi/v5"

	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

// The library's titles are ordered as music is (music.SortName): no leading article where
// a space follows it, accents off, numbers by their size, an .nfo's sort title in the
// title's place. Each title says its key as sortTitle, which is what the web, the phone and
// the TV order Browse by: "The Apothecary Diaries" was under T, "Part 10" before "Part 2",
// "Ōkami" after Z (on the phone and the TV), and an .nfo's "Monogatari 01" before every
// title in lower case.
func TestTheLibrarysTitlesAreOrderedAsWritten(t *testing.T) {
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
	for i, title := range []string{"The Apothecary Diaries", "Part 10", "Part 2", "Ōkami", "Zatch Bell!", "Bakemonogatari", "a-ha: The Movie", "Naruto"} {
		it := &model.Item{ID: "t" + string(rune('a'+i)), GUID: "g:" + title, LibraryID: lib.ID, Type: model.TypeSeries, Title: title}
		if title == "Bakemonogatari" {
			it.SortTitle = "Monogatari 01"
		}
		if err := st.UpsertItem(ctx, it); err != nil {
			t.Fatal(err)
		}
	}
	s := &Server{cfg: &config.Config{}, store: st}
	r := chi.NewRouter()
	r.Get("/v1/items", s.listItems)
	list := func(query string) ([]string, []string) {
		t.Helper()
		rec := httptest.NewRecorder()
		r.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/v1/items?type=series&"+query, nil))
		if rec.Code != 200 {
			t.Fatalf("%d %s", rec.Code, rec.Body.String())
		}
		var out struct{ Items []model.Item }
		if err := json.Unmarshal(rec.Body.Bytes(), &out); err != nil {
			t.Fatal(err)
		}
		var titles, keys []string
		for _, it := range out.Items {
			titles, keys = append(titles, it.Title), append(keys, it.SortTitle)
		}
		return titles, keys
	}
	want := []string{"a-ha: The Movie", "The Apothecary Diaries", "Bakemonogatari", "Naruto", "Ōkami", "Part 2", "Part 10", "Zatch Bell!"}
	titles, keys := list("sort=title&limit=100")
	if !reflect.DeepEqual(titles, want) {
		t.Errorf("A-Z: %q\nwant %q", titles, want)
	}
	if keys[1] != "apothecary diaries" || keys[2] != "monogatari 0000000001" {
		t.Errorf("sort titles %q", keys)
	}
	// A client that orders the list it is sent by sortTitle (in another order: newest
	// first) makes the same A-Z.
	_, sorted := list("limit=100")
	sort.Strings(sorted)
	if !reflect.DeepEqual(sorted, keys) {
		t.Errorf("the sort titles sent, in order: %q, want %q", sorted, keys)
	}
	if titles, _ := list("sort=title&desc=1&limit=100"); titles[0] != "Zatch Bell!" || titles[len(titles)-1] != "a-ha: The Movie" {
		t.Errorf("Z-A: %q", titles)
	}
}
