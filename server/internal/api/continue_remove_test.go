package api

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"testing"

	"github.com/go-chi/chi/v5"

	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

// DELETE /v1/me/continue/{id} on a Continue Watching card's episode takes its show off the
// caller's profile's Continue Watching; a film is taken off itself; a library is refused.
func TestRemoveFromContinueWatching(t *testing.T) {
	ctx := context.Background()
	st, err := store.Open(filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
	lib := &model.Library{Name: "TV", Kind: model.KindSeries, Root: "/tv"}
	if err := st.CreateLibrary(ctx, lib); err != nil {
		t.Fatal(err)
	}
	u := &model.User{ID: "u1", Name: "drew"}
	if err := st.CreateUser(ctx, u); err != nil {
		t.Fatal(err)
	}
	scope, err := st.DefaultProfileID(ctx, u.ID)
	if err != nil {
		t.Fatal(err)
	}
	up := func(it *model.Item) {
		t.Helper()
		if err := st.UpsertItem(ctx, it); err != nil {
			t.Fatal(err)
		}
		if it.Type == model.TypeEpisode || it.Type == model.TypeMovie {
			if err := st.ReplaceSource(ctx, &model.MediaSource{ID: "src-" + it.ID, ItemID: it.ID, IsPrimary: true, Parts: []model.MediaPart{{ID: "p-" + it.ID, Path: "/tv/" + it.ID}}}, "{}"); err != nil {
				t.Fatal(err)
			}
		}
	}
	series, season, one := "show", "season1", 1
	up(&model.Item{ID: series, GUID: "g-show", LibraryID: lib.ID, Type: model.TypeSeries, Title: "Show"})
	up(&model.Item{ID: season, GUID: "g-season1", LibraryID: lib.ID, Type: model.TypeSeason, ParentID: &series, IndexAired: &one})
	for e := 1; e <= 2; e++ {
		id, n := fmt.Sprintf("e%d", e), e
		up(&model.Item{ID: id, GUID: "g-" + id, LibraryID: lib.ID, Type: model.TypeEpisode, ParentID: &season, SeasonAired: &one, IndexAired: &n, Title: id})
	}
	up(&model.Item{ID: "film", GUID: "g-film", LibraryID: lib.ID, Type: model.TypeMovie, Title: "Film"})
	if err := st.FinishPlay(ctx, scope, "g-e1"); err != nil {
		t.Fatal(err)
	}
	if err := st.SetProgress(ctx, scope, "g-film", 600_000, nil, nil); err != nil {
		t.Fatal(err)
	}
	s := &Server{store: st}
	remove := func(id string) int {
		req := httptest.NewRequest(http.MethodDelete, "/v1/me/continue/"+id, nil)
		rc := chi.NewRouteContext()
		rc.URLParams.Add("itemId", id)
		req = req.WithContext(context.WithValue(req.Context(), chi.RouteCtxKey, rc))
		req = req.WithContext(auth.WithPrincipal(req.Context(), &model.Principal{UserID: u.ID, User: u, ScopeID: scope}))
		rec := httptest.NewRecorder()
		s.removeFromContinue(rec, req)
		return rec.Code
	}
	count := func() int {
		t.Helper()
		items, err := st.ContinueItems(ctx, scope, 20)
		if err != nil {
			t.Fatal(err)
		}
		return len(items)
	}
	if n := count(); n != 2 {
		t.Fatalf("before: %d entries, want 2", n)
	}
	if code := remove("e2"); code != http.StatusNoContent {
		t.Fatalf("removing the card's episode: %d", code)
	}
	if n := count(); n != 1 {
		t.Fatalf("after removing the show: %d entries, want 1 (the film)", n)
	}
	if code := remove("film"); code != http.StatusNoContent || count() != 0 {
		t.Fatalf("removing the film: %d, %d entries left", code, count())
	}
	if code := remove("nothing"); code != http.StatusNotFound {
		t.Fatalf("an unknown item: %d, want 404", code)
	}
}
