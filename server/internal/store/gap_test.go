package store

import (
	"context"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

// showWithAGap stores a series of one season, E1, E2 and E4 with files, E3 a placeholder
// that aired [aired] ago (nothing: no date), and an OVA placeholder placed after the
// season that aired yesterday; E1 and E2 are finished.
func showWithAGap(t *testing.T, aired time.Duration, noDate bool) (*Store, context.Context) {
	t.Helper()
	s, lib, ctx := openTest(t)
	if _, err := s.db.ExecContext(ctx, `PRAGMA foreign_keys = OFF`); err != nil {
		t.Fatal(err)
	}
	up := func(it *model.Item) {
		t.Helper()
		if err := s.UpsertItem(ctx, it); err != nil {
			t.Fatal(err)
		}
	}
	up(&model.Item{ID: "sr", GUID: "g:sr", LibraryID: lib.ID, Type: model.TypeSeries, Title: "S"})
	up(&model.Item{ID: "se0", GUID: "g:se0", LibraryID: lib.ID, Type: model.TypeSeason, ParentID: strp("sr"), Title: "Specials", IndexAired: ip(0)})
	up(&model.Item{ID: "se1", GUID: "g:se1", LibraryID: lib.ID, Type: model.TypeSeason, ParentID: strp("sr"), Title: "Season 1", IndexAired: ip(1)})
	for _, n := range []int{1, 2, 4} {
		id := []string{"", "e1", "e2", "", "e4"}[n]
		up(&model.Item{ID: id, GUID: "g:" + id, LibraryID: lib.ID, Type: model.TypeEpisode, ParentID: strp("se1"), Title: id, IndexAired: ip(n), SeasonAired: ip(1)})
		if _, err := s.db.ExecContext(ctx, `INSERT INTO media_sources (id, item_id) VALUES (?, ?)`, "src"+id, id); err != nil {
			t.Fatal(err)
		}
	}
	day := func(ago time.Duration) string { return time.Now().Add(-ago).Format("2006-01-02") }
	for _, ph := range []struct {
		item *model.Item
		date string
	}{
		{&model.Item{ID: "e3", GUID: "g:e3", LibraryID: lib.ID, Type: model.TypeEpisode, ParentID: strp("se1"), Title: "e3", IndexAired: ip(3), SeasonAired: ip(1)}, day(aired)},
		{&model.Item{ID: "ova", GUID: "g:ova", LibraryID: lib.ID, Type: model.TypeEpisode, ParentID: strp("se0"), Title: "ova", IndexAired: ip(1), SeasonAired: ip(0)}, day(24 * time.Hour)},
	} {
		if _, _, err := s.EnsureVirtualItem(ctx, ph.item); err != nil {
			t.Fatal(err)
		}
		if ph.item.ID == "e3" && noDate {
			continue
		}
		if _, err := s.db.ExecContext(ctx, `UPDATE items SET premiere_date = ? WHERE id = ?`, ph.date, ph.item.ID); err != nil {
			t.Fatal(err)
		}
	}
	if err := s.SetSpecialPlacement(ctx, "ova", ip(1), ip(4), nil); err != nil { // before E4, beside the gap
		t.Fatal(err)
	}
	for _, g := range []string{"g:e1", "g:e2"} {
		if err := s.FinishPlay(ctx, "u", g); err != nil {
			t.Fatal(err)
		}
		time.Sleep(2 * time.Millisecond)
	}
	return s, ctx
}

// An episode that aired a few days ago and is not in the library yet may still be on its
// way (a download under way, a request): Continue Watching waits for it rather than
// offering the episode after it, which the viewer would then watch first. One missing for
// longer than missingMayStillCome is taken as not coming and skipped, as before; so is one
// with no date (announced, not aired) and a missing special (the library rarely has them
// all).
func TestContinueWatchingWaitsForAnEpisodeOnItsWay(t *testing.T) {
	for _, c := range []struct {
		name   string
		aired  time.Duration
		noDate bool
		want   []string
	}{
		{"aired three days ago", 3 * 24 * time.Hour, false, nil},
		{"aired yesterday", 24 * time.Hour, false, nil},
		{"aired long ago", missingMayStillCome + 48*time.Hour, false, []string{"e4"}},
		{"no date", 0, true, []string{"e4"}},
	} {
		t.Run(c.name, func(t *testing.T) {
			s, ctx := showWithAGap(t, c.aired, c.noDate)
			got := continueIDs(t, s, ctx)
			if len(got) != len(c.want) || (len(got) == 1 && got[0] != c.want[0]) {
				t.Fatalf("Continue Watching %v, want %v", got, c.want)
			}
		})
	}
	// Watched before its file went (the placeholder keeps its watch state): not a gap.
	s, ctx := showWithAGap(t, 3*24*time.Hour, false)
	if err := s.MarkPlayed(ctx, "u", "g:e3", true); err != nil {
		t.Fatal(err)
	}
	time.Sleep(2 * time.Millisecond)
	if err := s.FinishPlay(ctx, "u", "g:e2"); err != nil { // E2 again: the latest finish
		t.Fatal(err)
	}
	if got := continueIDs(t, s, ctx); len(got) != 1 || got[0] != "e4" {
		t.Fatalf("with E3 watched: %v, want [e4]", got)
	}
}
