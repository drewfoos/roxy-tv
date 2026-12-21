package api

import (
	"context"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

// Offline audit OA-1 (2026-12-20), as it happened on the emulator: an episode was finished
// on another device minutes before the flight; the phone, which had last read it as
// unwatched, offered it, and a minute of it played on the plane. At the return that
// minute came in newer than the finish and made the episode "in progress" again on every
// device. A report that says its sender did not know the item was watched
// (knewPlayed: false) leaves it watched, unless it went past half the episode.
func TestAPositionFromAViewerWhoDidNotKnowLeavesItWatched(t *testing.T) {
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
	scope, _ := st.DefaultProfileID(ctx, u.ID)
	lib := &model.Library{Name: "TV", Kind: model.KindSeries, Root: t.TempDir()}
	if err := st.CreateLibrary(ctx, lib); err != nil {
		t.Fatal(err)
	}
	runtime := int64(1_440_000) // 24 minutes
	ids := []string{"e1", "knew", "old", "half", "end", "fresh", "nolength"}
	for _, id := range ids {
		it := &model.Item{ID: id, GUID: "g-" + id, LibraryID: lib.ID, Type: model.TypeMovie, Title: id}
		if id != "nolength" {
			it.RuntimeMs = &runtime
		}
		if err := st.UpsertItem(ctx, it); err != nil {
			t.Fatal(err)
		}
	}
	s := &Server{store: st}
	as := func(r *http.Request) *http.Request {
		return r.WithContext(auth.WithPrincipal(r.Context(), &model.Principal{UserID: u.ID, User: u, ScopeID: scope}))
	}
	progress := func(id string, pos, ageMs int64, knew string) {
		t.Helper()
		body := `{"itemId":"` + id + `","positionMs":` + strconv.FormatInt(pos, 10) + `,"ageMs":` + strconv.FormatInt(ageMs, 10)
		if knew != "" {
			body += `,"knewPlayed":` + knew
		}
		body += `}`
		rec := httptest.NewRecorder()
		s.progress(rec, as(httptest.NewRequest(http.MethodPost, "/v1/me/progress", strings.NewReader(body))))
		if rec.Code != http.StatusNoContent {
			t.Fatalf("%s: %d %s", body, rec.Code, rec.Body.String())
		}
	}
	state := func(id string) *store.UserItemData {
		t.Helper()
		d, err := st.GetUserItemData(ctx, scope, "g-"+id)
		if err != nil || d == nil {
			t.Fatalf("no data for %s: %v", id, err)
		}
		return d
	}
	// Finished on "another device" ten minutes ago.
	finishedAt := time.Now().Add(-10 * time.Minute)
	for _, id := range ids {
		if id == "fresh" {
			continue
		}
		if _, err := st.FinishPlayAsOf(ctx, scope, "g-"+id, finishedAt); err != nil {
			t.Fatal(err)
		}
	}
	before := state("e1").LastPlayedAt

	// The phone's minute of E1, made five minutes ago from its copy that said unwatched.
	progress("e1", 77_435, 5*60_000, "false")
	if d := state("e1"); !d.Played || d.PositionMs != 0 || d.PlayCount != 1 || !d.LastPlayedAt.Equal(before) {
		t.Fatalf("a minute played by a phone that did not know it was finished undid the finish: %+v", d)
	}

	// The same minute from a phone that knew it was watched is a rewatch, as before.
	progress("knew", 77_435, 5*60_000, "true")
	if d := state("knew"); d.Played || d.PositionMs != 77_435 || d.PlayCount != 1 {
		t.Fatalf("a rewatch by a phone that knew was not taken: %+v", d)
	}
	// A sender that does not say (an older app, the web) is taken as before.
	progress("old", 77_435, 5*60_000, "")
	if d := state("old"); d.Played || d.PositionMs != 77_435 {
		t.Fatalf("a report that does not say what it knew is no longer a rewatch: %+v", d)
	}

	// Past half the episode it is a rewatch whatever the phone knew.
	progress("half", 13*60_000, 5*60_000, "false")
	if d := state("half"); d.Played || d.PositionMs != 13*60_000 {
		t.Fatalf("past half the episode, the viewing was not taken: %+v", d)
	}
	// Played to its end: still watched (a finish on a watched item at its start counts no
	// second play: store.FinishPlay).
	progress("end", 1_400_000, 5*60_000, "false")
	if d := state("end"); !d.Played || d.PositionMs != 0 || d.PlayCount != 1 {
		t.Fatalf("a finish by a phone that did not know was not counted: %+v", d)
	}
	// An item nobody finished keeps the position, whatever the phone knew.
	progress("fresh", 77_435, 5*60_000, "false")
	if d := state("fresh"); d.Played || d.PositionMs != 77_435 {
		t.Fatalf("an unwatched item lost its position: %+v", d)
	}
	// With no length known, nothing says how far the viewing went: it stays watched.
	progress("nolength", 40*60_000, 5*60_000, "false")
	if d := state("nolength"); !d.Played {
		t.Fatalf("with no length known, a position undid the finish: %+v", d)
	}
}

func TestUnknowingRewatchMs(t *testing.T) {
	for _, c := range []struct{ runtime, min, want int64 }{
		{1_440_000, 72_000, 720_000},    // half of 24 minutes
		{40_000, 30_000, 30_000},        // never under the minimum
		{0, 30_000, 1<<63 - 1},          // no length: never
		{7_200_000, 120_000, 3_600_000}, // a film: an hour
	} {
		if got := store.UnknowingRewatchMs(c.runtime, c.min); got != c.want {
			t.Errorf("UnknowingRewatchMs(%d, %d) = %d, want %d", c.runtime, c.min, got, c.want)
		}
	}
}
