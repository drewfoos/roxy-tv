package store

import (
	"context"
	"fmt"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

// seriesWithEpisodes stores a series with one season of n real episodes (guids g:e1..)
// plus a placeholder for episode n+1 (g:e<n+1>).
func seriesWithEpisodes(t *testing.T, s *Store, lib *model.Library, ctx context.Context, n int) {
	t.Helper()
	// The profile row does not matter here.
	if _, err := s.db.ExecContext(ctx, `PRAGMA foreign_keys = OFF`); err != nil {
		t.Fatal(err)
	}
	series := &model.Item{ID: "sr", GUID: "g:sr", LibraryID: lib.ID, Type: model.TypeSeries, Title: "S"}
	season := &model.Item{ID: "se", GUID: "g:se", LibraryID: lib.ID, Type: model.TypeSeason, ParentID: &series.ID, Title: "Season 1", IndexAired: ip(1)}
	for _, it := range []*model.Item{series, season} {
		if err := s.UpsertItem(ctx, it); err != nil {
			t.Fatal(err)
		}
	}
	for i := 1; i <= n; i++ {
		ep := &model.Item{ID: fmt.Sprintf("e%d", i), GUID: fmt.Sprintf("g:e%d", i), LibraryID: lib.ID, Type: model.TypeEpisode, ParentID: &season.ID, Title: "E", IndexAired: ip(i), SeasonAired: ip(1)}
		if err := s.UpsertItem(ctx, ep); err != nil {
			t.Fatal(err)
		}
		if _, err := s.db.ExecContext(ctx, `INSERT INTO media_sources (id, item_id) VALUES (?, ?)`, "src"+ep.ID, ep.ID); err != nil {
			t.Fatal(err)
		}
	}
	ph := &model.Item{ID: fmt.Sprintf("e%d", n+1), GUID: fmt.Sprintf("g:e%d", n+1), LibraryID: lib.ID, Type: model.TypeEpisode, ParentID: &season.ID, Title: "E", IndexAired: ip(n + 1), SeasonAired: ip(1)}
	if _, _, err := s.EnsureVirtualItem(ctx, ph); err != nil {
		t.Fatal(err)
	}
}

func continueIDs(t *testing.T, s *Store, ctx context.Context) []string {
	t.Helper()
	items, err := s.ContinueItems(ctx, "u", 20)
	if err != nil {
		t.Fatal(err)
	}
	var ids []string
	for _, it := range items {
		ids = append(ids, it.ID)
	}
	return ids
}

// Marking a season watched leaves its placeholders alone: the file that later arrives
// under the placeholder's GUID is not already watched.
func TestMarkPlayedUnderSkipsPlaceholders(t *testing.T) {
	s, lib, ctx := openTest(t)
	seriesWithEpisodes(t, s, lib, ctx, 2)
	if err := s.MarkPlayedUnder(ctx, "u", "se", true); err != nil {
		t.Fatal(err)
	}
	for guid, want := range map[string]bool{"g:e1": true, "g:e2": true, "g:e3": false} {
		d, _ := s.GetUserItemData(ctx, "u", guid)
		if got := d != nil && d.Played; got != want {
			t.Errorf("%s played = %v, want %v", guid, got, want)
		}
	}
}

// A rewatch keeps the show in Continue Watching: a watched episode started again is
// resumable, and finishing one offers the next in order although it is watched too.
func TestContinueWatchingRewatch(t *testing.T) {
	s, lib, ctx := openTest(t)
	seriesWithEpisodes(t, s, lib, ctx, 3)
	for _, g := range []string{"g:e1", "g:e2", "g:e3"} {
		if err := s.FinishPlay(ctx, "u", g); err != nil {
			t.Fatal(err)
		}
		time.Sleep(2 * time.Millisecond)
	}
	// Finished the whole show (the placeholder E4 does not count): nothing to continue.
	if ids := continueIDs(t, s, ctx); len(ids) != 0 {
		t.Fatalf("after the finale: %v, want nothing", ids)
	}
	// Rewatching E1, half way.
	if err := s.SetProgress(ctx, "u", "g:e1", 60_000, nil, nil); err != nil {
		t.Fatal(err)
	}
	if ids := continueIDs(t, s, ctx); len(ids) != 1 || ids[0] != "e1" {
		t.Fatalf("rewatch in progress: %v, want [e1]", ids)
	}
	time.Sleep(2 * time.Millisecond)
	if err := s.FinishPlay(ctx, "u", "g:e1"); err != nil {
		t.Fatal(err)
	}
	if ids := continueIDs(t, s, ctx); len(ids) != 1 || ids[0] != "e2" {
		t.Fatalf("after rewatching E1: %v, want [e2]", ids)
	}
	// A first watch still skips what is already watched: unwatch E3, finish E1 again.
	if err := s.MarkPlayed(ctx, "u", "g:e3", false); err != nil {
		t.Fatal(err)
	}
	time.Sleep(2 * time.Millisecond)
	if err := s.FinishPlay(ctx, "u", "g:e1"); err != nil {
		t.Fatal(err)
	}
	if ids := continueIDs(t, s, ctx); len(ids) != 1 || ids[0] != "e3" {
		t.Fatalf("with E3 unwatched: %v, want [e3]", ids)
	}
}

// twoSeasonsWithSpecials stores a series of two seasons (s1e1, s1e2; s2e1, s2e2), an OVA
// placed after season 1 ("ova") and a special the season list keeps at its foot
// ("extra"), every one with a file.
func twoSeasonsWithSpecials(t *testing.T, s *Store, lib *model.Library, ctx context.Context) {
	t.Helper()
	if _, err := s.db.ExecContext(ctx, `PRAGMA foreign_keys = OFF`); err != nil {
		t.Fatal(err)
	}
	up := func(it *model.Item) {
		t.Helper()
		if err := s.UpsertItem(ctx, it); err != nil {
			t.Fatal(err)
		}
		if it.Type == model.TypeEpisode {
			if _, err := s.db.ExecContext(ctx, `INSERT INTO media_sources (id, item_id) VALUES (?, ?)`, "src"+it.ID, it.ID); err != nil {
				t.Fatal(err)
			}
		}
	}
	up(&model.Item{ID: "sr", GUID: "g:sr", LibraryID: lib.ID, Type: model.TypeSeries, Title: "S"})
	for _, n := range []int{0, 1, 2} {
		up(&model.Item{ID: fmt.Sprintf("se%d", n), GUID: fmt.Sprintf("g:se%d", n), LibraryID: lib.ID, Type: model.TypeSeason, ParentID: strp("sr"), Title: "Season", IndexAired: ip(n)})
	}
	ep := func(id string, season, n int) {
		up(&model.Item{ID: id, GUID: "g:" + id, LibraryID: lib.ID, Type: model.TypeEpisode, ParentID: strp(fmt.Sprintf("se%d", season)), Title: id, IndexAired: ip(n), SeasonAired: ip(season)})
	}
	ep("s1e1", 1, 1)
	ep("s1e2", 1, 2)
	ep("s2e1", 2, 1)
	ep("s2e2", 2, 2)
	ep("ova", 0, 1)
	ep("extra", 0, 2)
	if err := s.SetSpecialPlacement(ctx, "ova", nil, nil, ip(1)); err != nil {
		t.Fatal(err)
	}
}

func finish(t *testing.T, s *Store, ctx context.Context, ids ...string) {
	t.Helper()
	for _, id := range ids {
		if err := s.FinishPlay(ctx, "u", "g:"+id); err != nil {
			t.Fatal(err)
		}
		time.Sleep(2 * time.Millisecond)
	}
}

// A finish starts a rewatch (the next episode in order offered although it is watched)
// only when the episode had been watched before: a special or an OVA watched for the first
// time after the finale, or the last gap of a show watched out of order filled, is the end
// of the show, not the start of a rewatch. It offered the first episode again (a special
// at the list's foot: "next" counted from the top), the season after an OVA that came in
// late, or the episode after the one just filled in.
func TestOnlyASecondViewingStartsARewatch(t *testing.T) {
	t.Run("a special at the foot watched after the finale", func(t *testing.T) {
		s, lib, ctx := openTest(t)
		twoSeasonsWithSpecials(t, s, lib, ctx)
		finish(t, s, ctx, "s1e1", "s1e2", "ova", "s2e1", "s2e2")
		finish(t, s, ctx, "extra")
		if ids := continueIDs(t, s, ctx); len(ids) != 0 {
			t.Fatalf("after the extra: %v, want nothing", ids)
		}
		// Watched a second time it starts nothing either: a special is not where a rewatch runs from.
		if err := s.SetProgress(ctx, "u", "g:extra", 60_000, nil, nil); err != nil {
			t.Fatal(err)
		}
		time.Sleep(2 * time.Millisecond)
		finish(t, s, ctx, "extra")
		if ids := continueIDs(t, s, ctx); len(ids) != 0 {
			t.Fatalf("after the extra again: %v, want nothing", ids)
		}
	})
	t.Run("an OVA that came in after the finale", func(t *testing.T) {
		s, lib, ctx := openTest(t)
		twoSeasonsWithSpecials(t, s, lib, ctx)
		finish(t, s, ctx, "s1e1", "s1e2", "s2e1", "s2e2", "extra")
		finish(t, s, ctx, "ova")
		if ids := continueIDs(t, s, ctx); len(ids) != 0 {
			t.Fatalf("after the OVA: %v, want nothing", ids)
		}
	})
	t.Run("the last gap filled in", func(t *testing.T) {
		s, lib, ctx := openTest(t)
		seriesWithEpisodes(t, s, lib, ctx, 3)
		finish(t, s, ctx, "e1", "e3", "e2")
		if ids := continueIDs(t, s, ctx); len(ids) != 0 {
			t.Fatalf("after E2, the last one left: %v, want nothing", ids)
		}
	})
	t.Run("a rewatch still goes on", func(t *testing.T) {
		s, lib, ctx := openTest(t)
		twoSeasonsWithSpecials(t, s, lib, ctx)
		finish(t, s, ctx, "s1e1", "s1e2", "ova", "s2e1", "s2e2", "extra")
		if err := s.SetProgress(ctx, "u", "g:s1e2", 60_000, nil, nil); err != nil {
			t.Fatal(err)
		}
		time.Sleep(2 * time.Millisecond)
		finish(t, s, ctx, "s1e2")
		if ids := continueIDs(t, s, ctx); len(ids) != 1 || ids[0] != "ova" {
			t.Fatalf("after rewatching S1E2: %v, want [ova]", ids)
		}
	})
}

// A history brought in from elsewhere may hold watched rows that count no play (or one):
// such a row is one viewing. Its finish starts no rewatch, and watched again here it does:
// a watched item whose rewatch begins counts at least the one play it had.
func TestRewatchOfAHistoryBroughtIn(t *testing.T) {
	for _, plays := range []int{0, 1} {
		t.Run(fmt.Sprintf("play count %d", plays), func(t *testing.T) {
			s, lib, ctx := openTest(t)
			seriesWithEpisodes(t, s, lib, ctx, 3)
			for i, id := range []string{"e1", "e3", "e2"} {
				if _, err := s.db.ExecContext(ctx, `INSERT INTO user_item_data (scope_id, item_guid, play_count, played, last_played_at) VALUES ('u', ?, ?, 1, ?)`,
					"g:"+id, plays, fmt.Sprintf("2026-01-0%dT10:00:00.000Z", i+1)); err != nil {
					t.Fatal(err)
				}
			}
			if ids := continueIDs(t, s, ctx); len(ids) != 0 {
				t.Fatalf("as brought in: %v, want nothing", ids)
			}
			if err := s.SetProgress(ctx, "u", "g:e1", 60_000, nil, nil); err != nil {
				t.Fatal(err)
			}
			time.Sleep(2 * time.Millisecond)
			finish(t, s, ctx, "e1")
			if ids := continueIDs(t, s, ctx); len(ids) != 1 || ids[0] != "e2" {
				t.Fatalf("after rewatching E1: %v, want [e2]", ids)
			}
			d, err := s.GetUserItemData(ctx, "u", "g:e1")
			if err != nil {
				t.Fatal(err)
			}
			if d.PlayCount != max(plays, 1)+1 {
				t.Fatalf("E1's play count %d, want %d", d.PlayCount, max(plays, 1)+1)
			}
		})
	}
}
