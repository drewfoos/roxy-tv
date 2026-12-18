package api

import (
	"context"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/go-chi/chi/v5"

	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/sessions"
	"github.com/roxy-media/roxy/server/internal/store"
)

// An episode finished, marked or taken off Continue Watching on the phone nudges the TV
// polling for the same profile ("Play on"'s long poll answers watchState), so its Home
// reads Continue Watching again; a progress report alone does not.
func TestWatchStateChangesNudgeTheProfilesOtherPlayers(t *testing.T) {
	ctx := context.Background()
	st, err := store.Open(filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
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
	if err := st.UpsertItem(ctx, &model.Item{ID: "f", GUID: "g-f", LibraryID: lib.ID, Type: model.TypeMovie, Title: "F", RuntimeMs: &runtime}); err != nil {
		t.Fatal(err)
	}
	hub := sessions.New()
	s := &Server{store: st, hub: hub}
	poll := func() string {
		t.Helper()
		pctx, cancel := context.WithTimeout(ctx, 30*time.Millisecond)
		defer cancel()
		c, _, _ := hub.Wait(pctx, "tv", u.ID, scope, "TV", "x", nil)
		return c.Type
	}
	poll() // the TV is polling
	phone := func(req *http.Request, id string) *http.Request {
		if id != "" {
			rc := chi.NewRouteContext()
			rc.URLParams.Add("itemId", id)
			req = req.WithContext(context.WithValue(req.Context(), chi.RouteCtxKey, rc))
		}
		return req.WithContext(auth.WithPrincipal(req.Context(), &model.Principal{UserID: u.ID, User: u, ScopeID: scope, DeviceID: "phone"}))
	}
	progress := func(pos string) {
		rec := httptest.NewRecorder()
		s.progress(rec, phone(httptest.NewRequest(http.MethodPost, "/v1/me/progress", strings.NewReader(`{"itemId":"f","positionMs":`+pos+`}`)), ""))
		if rec.Code != http.StatusNoContent {
			t.Fatalf("progress: %d", rec.Code)
		}
	}
	progress("600000")
	if got := poll(); got != "" {
		t.Fatalf("after a progress report: %q, want no nudge", got)
	}
	progress("3500000")
	if got := poll(); got != sessions.WatchState {
		t.Fatalf("after the film was finished: %q, want %q", got, sessions.WatchState)
	}
	for _, c := range []struct {
		name string
		call func(w http.ResponseWriter)
	}{
		{"marked unwatched", func(w http.ResponseWriter) {
			s.played(w, phone(httptest.NewRequest(http.MethodDelete, "/v1/me/played/f", nil), "f"))
		}},
		{"taken off Continue Watching", func(w http.ResponseWriter) {
			s.removeFromContinue(w, phone(httptest.NewRequest(http.MethodDelete, "/v1/me/continue/f", nil), "f"))
		}},
	} {
		rec := httptest.NewRecorder()
		c.call(rec)
		if rec.Code >= 300 {
			t.Fatalf("%s: %d", c.name, rec.Code)
		}
		if got := poll(); got != sessions.WatchState {
			t.Fatalf("after %s: %q, want %q", c.name, got, sessions.WatchState)
		}
	}
}

// A device's newer poll ends its older one, which is answered 409 "poll_replaced": not
// 204, which a player answers by polling again at once (two polls of one device would
// end each other without a pause); an app waits after any other answer.
func TestAReplacedPollIsToldSo(t *testing.T) {
	w := newAuthWorld(t)
	first := make(chan *httptest.ResponseRecorder, 1)
	go func() { first <- w.do(http.MethodGet, "/v1/sessions/commands?wait=5", bearer(w.aliceTok)) }()
	for i := 0; !strings.Contains(w.do(http.MethodGet, "/v1/devices", bearer(w.aliceTok)).Body.String(), `"online":true`); i++ {
		if i > 200 {
			t.Fatal("the first poll never registered")
		}
		time.Sleep(5 * time.Millisecond)
	}
	second := make(chan *httptest.ResponseRecorder, 1)
	go func() { second <- w.do(http.MethodGet, "/v1/sessions/commands?wait=1", bearer(w.aliceTok)) }()
	select {
	case rec := <-first:
		if rec.Code != http.StatusConflict || !strings.Contains(rec.Body.String(), `"code":"poll_replaced"`) {
			t.Errorf("the replaced poll: %d %s", rec.Code, rec.Body)
		}
	case <-time.After(3 * time.Second):
		t.Fatal("the first poll was not ended by the second")
	}
	if rec := <-second; rec.Code != http.StatusNoContent {
		t.Errorf("the newest poll: %d %s", rec.Code, rec.Body)
	}
}
