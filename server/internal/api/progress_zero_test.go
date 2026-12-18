package api

import (
	"context"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

// A report at 0 or below says nothing of where the viewer is (a player that lost its
// clock, a stalled stream): it leaves the resume point alone. It was taken as 0, which on
// an unwatched item is under the minimum resume point and cleared it.
func TestProgressAtZeroKeepsTheResumePoint(t *testing.T) {
	st, err := store.Open(filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
	ctx := context.Background()
	u := &model.User{ID: "u1", Name: "drew"}
	if err := st.CreateUser(ctx, u); err != nil {
		t.Fatal(err)
	}
	scope, err := st.DefaultProfileID(ctx, u.ID)
	if err != nil {
		t.Fatal(err)
	}
	lib := &model.Library{Name: "Films", Kind: model.KindMovies, Root: t.TempDir()}
	if err := st.CreateLibrary(ctx, lib); err != nil {
		t.Fatal(err)
	}
	runtime := int64(3_600_000)
	it := &model.Item{ID: "f1", GUID: "g-f1", LibraryID: lib.ID, Type: model.TypeMovie, Title: "F1", RuntimeMs: &runtime}
	if err := st.UpsertItem(ctx, it); err != nil {
		t.Fatal(err)
	}
	s := &Server{store: st}
	post := func(body string) {
		t.Helper()
		req := httptest.NewRequest(http.MethodPost, "/v1/me/progress", strings.NewReader(body))
		req = req.WithContext(auth.WithPrincipal(req.Context(), &model.Principal{UserID: u.ID, User: u, ScopeID: scope}))
		rec := httptest.NewRecorder()
		s.progress(rec, req)
		if rec.Code != http.StatusNoContent {
			t.Fatalf("%s: status %d (%s)", body, rec.Code, rec.Body.String())
		}
	}
	at := func() int64 {
		t.Helper()
		d, err := st.GetUserItemData(ctx, scope, it.GUID)
		if err != nil || d == nil {
			t.Fatalf("no watch state: %v", err)
		}
		return d.PositionMs
	}
	post(`{"itemId":"f1","positionMs":600000}`)
	if got := at(); got != 600_000 {
		t.Fatalf("resume point %d, want 600000", got)
	}
	for _, body := range []string{
		`{"itemId":"f1","positionMs":0}`,
		`{"itemId":"f1","positionMs":-2000}`,
		`{"itemId":"f1","positionMs":0,"ageMs":0,"subtitleIndex":3}`,
	} {
		post(body)
		if got := at(); got != 600_000 {
			t.Fatalf("after %s: resume point %d, want 600000 kept", body, got)
		}
	}
	// A real position under the minimum is still "started over and stopped": no resume point.
	post(`{"itemId":"f1","positionMs":20000}`)
	if got := at(); got != 0 {
		t.Fatalf("after a report at 20 s: resume point %d, want 0", got)
	}
}
