package store

import (
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

// "Remove from Continue Watching" takes a show (or a film) off a profile's Continue
// Watching until it is played again: a peek does not bring it back, a viewing does.
// Another profile's list is its own.
func TestContinueWatchingRemovedUntilPlayedAgain(t *testing.T) {
	s, lib, ctx := openTest(t)
	seriesWithEpisodes(t, s, lib, ctx, 3)
	film := &model.Item{ID: "f", GUID: "g:f", LibraryID: lib.ID, Type: model.TypeMovie, Title: "F"}
	if err := s.UpsertItem(ctx, film); err != nil {
		t.Fatal(err)
	}
	if _, err := s.db.ExecContext(ctx, `INSERT INTO media_sources (id, item_id) VALUES ('srcf', 'f')`); err != nil {
		t.Fatal(err)
	}
	step := func(f func() error) {
		t.Helper()
		if err := f(); err != nil {
			t.Fatal(err)
		}
		time.Sleep(2 * time.Millisecond)
	}
	want := func(when string, ids ...string) {
		t.Helper()
		got := continueIDs(t, s, ctx)
		if len(got) != len(ids) {
			t.Fatalf("%s: %v, want %v", when, got, ids)
		}
		for i := range ids {
			if got[i] != ids[i] {
				t.Fatalf("%s: %v, want %v", when, got, ids)
			}
		}
	}
	step(func() error { return s.FinishPlay(ctx, "u", "g:e1") })
	step(func() error { return s.SetProgress(ctx, "u", "g:f", 600_000, nil, nil) })
	step(func() error { return s.SetProgress(ctx, "v", "g:f", 600_000, nil, nil) })
	want("before", "f", "e2")

	step(func() error { return s.HideFromContinue(ctx, "u", "g:sr") })
	step(func() error { return s.HideFromContinue(ctx, "u", "g:f") })
	want("both removed")
	if res, err := s.ResumeItems(ctx, "u", 20); err != nil || len(res) != 0 {
		t.Fatalf("the resume list after the film was removed: %d items, %v", len(res), err)
	}
	if res, err := s.ContinueItems(ctx, "v", 20); err != nil || len(res) != 1 || res[0].ID != "f" {
		t.Fatalf("the other profile's list: %v, %v", res, err)
	}

	// A peek (under the minimum resume point) is not playing it again.
	step(func() error { _, err := s.SetProgressMin(ctx, "u", "g:e2", nil, 10_000, 30_000, nil, nil); return err })
	want("after a peek at E2")

	step(func() error { return s.FinishPlay(ctx, "u", "g:e2") })
	want("after E2 was watched", "e3")
	step(func() error { return s.SetProgress(ctx, "u", "g:f", 700_000, nil, nil) })
	want("after the film was played again", "f", "e3")
}

// A show untouched for longer than continueMaxAge drops off Continue Watching, as does a
// film left part-way that long ago (Jellyfin's web client keeps Next Up to a year).
func TestContinueWatchingForgetsWhatWasLeftLongAgo(t *testing.T) {
	s, lib, ctx := openTest(t)
	seriesWithEpisodes(t, s, lib, ctx, 3)
	for _, id := range []string{"old", "recent"} {
		if err := s.UpsertItem(ctx, &model.Item{ID: id, GUID: "g:" + id, LibraryID: lib.ID, Type: model.TypeMovie, Title: id}); err != nil {
			t.Fatal(err)
		}
		if _, err := s.db.ExecContext(ctx, `INSERT INTO media_sources (id, item_id) VALUES (?, ?)`, "src"+id, id); err != nil {
			t.Fatal(err)
		}
	}
	ago := func(d time.Duration) string { return time.Now().Add(-d).UTC().Format(TimeFormat) }
	for _, r := range []struct {
		guid   string
		pos    int64
		played int
		at     string
	}{
		{"g:e1", 0, 1, ago(continueMaxAge + 48*time.Hour)},
		{"g:old", 600_000, 0, ago(continueMaxAge + 24*time.Hour)},
		{"g:recent", 600_000, 0, ago(continueMaxAge - 24*time.Hour)},
	} {
		if _, err := s.db.ExecContext(ctx, `INSERT INTO user_item_data (scope_id, item_guid, position_ms, play_count, played, last_played_at) VALUES ('u', ?, ?, ?, ?, ?)`,
			r.guid, r.pos, r.played, r.played, r.at); err != nil {
			t.Fatal(err)
		}
	}
	if got := continueIDs(t, s, ctx); len(got) != 1 || got[0] != "recent" {
		t.Fatalf("Continue Watching %v, want [recent]", got)
	}
	// Played again, the show is back.
	if err := s.FinishPlay(ctx, "u", "g:e2"); err != nil {
		t.Fatal(err)
	}
	if got := continueIDs(t, s, ctx); len(got) != 2 || got[0] != "e3" {
		t.Fatalf("after E2: %v, want [e3 recent]", got)
	}
}
