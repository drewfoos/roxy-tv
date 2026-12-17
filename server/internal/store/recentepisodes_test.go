package store

import (
	"context"
	"fmt"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

// Home's "Recently Added Episodes" picks in the statement what it used to pick in Go out
// of the 200 newest episodes (the newest of each series, newest first, at most 20): the
// same episodes in the same order, for a library of many series, with episodes added
// together (the same moment, told apart by season and number), episodes without a file
// and episodes outside season folders (neither is listed).
func TestRecentEpisodesPerSeriesPicksWhatTheOldWayDid(t *testing.T) {
	s, err := Open(filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	ctx := context.Background()
	lib := &model.Library{Name: "Anime", Kind: "series", Root: t.TempDir()}
	if err := s.CreateLibrary(ctx, lib); err != nil {
		t.Fatal(err)
	}
	p := func(v string) *string { return &v }
	n := func(v int) *int { return &v }
	up := func(it *model.Item) {
		t.Helper()
		it.GUID, it.LibraryID = "g:"+it.ID, lib.ID
		if err := s.UpsertItem(ctx, it); err != nil {
			t.Fatal(err)
		}
	}
	file := func(id string) {
		t.Helper()
		if err := s.ReplaceSource(ctx, &model.MediaSource{ID: "src-" + id, ItemID: id, IsPrimary: true, Parts: []model.MediaPart{{ID: "part-" + id, Path: "/m/" + id + ".mkv"}}}, "{}"); err != nil {
			t.Fatal(err)
		}
	}
	// 30 series of 2 seasons; each season's episodes added at one moment, a series a day.
	for sr := 0; sr < 30; sr++ {
		series := fmt.Sprintf("s%02d", sr)
		up(&model.Item{ID: series, Type: model.TypeSeries, Title: "Series " + series})
		for se := 1; se <= 2; se++ {
			season := fmt.Sprintf("%s-se%d", series, se)
			up(&model.Item{ID: season, Type: model.TypeSeason, ParentID: p(series), IndexAired: n(se)})
			for ep := 1; ep <= 8; ep++ {
				id := fmt.Sprintf("%s-e%d", season, ep)
				day := (sr*7 + se*3) % 40
				up(&model.Item{ID: id, Type: model.TypeEpisode, ParentID: p(season), Title: id, SeasonAired: n(se), IndexAired: n(ep),
					DateCreated: time.Date(2026, 11, 1+day%28, 10, 0, 0, 0, time.UTC)})
				if ep != 8 || sr%3 != 0 { // some newest episodes have no file yet
					file(id)
				}
			}
		}
		up(&model.Item{ID: series + "-flat", Type: model.TypeEpisode, ParentID: p(series), Title: "flat", DateCreated: time.Date(2026, 12, 31, 10, 0, 0, 0, time.UTC)})
		file(series + "-flat") // straight under the series: not in the row, as before
	}
	// The old way: the window newest episodes in one statement (as it was, the id added to
	// settle ties), then the first of each series in Go.
	old := func(window, limit int) []string {
		rows, err := s.db.QueryContext(ctx, `SELECT e.id, sr.id FROM items e
			JOIN items se ON se.id = e.parent_id JOIN items sr ON sr.id = se.parent_id
			WHERE e.type = 'episode' AND EXISTS (SELECT 1 FROM media_sources ms WHERE ms.item_id = e.id)
			ORDER BY e.date_created DESC, e.season_aired DESC, e.index_aired DESC, e.id DESC LIMIT ?`, window)
		if err != nil {
			t.Fatal(err)
		}
		defer rows.Close()
		seen, ids := map[string]bool{}, []string{}
		for rows.Next() {
			var id, series string
			if err := rows.Scan(&id, &series); err != nil {
				t.Fatal(err)
			}
			if !seen[series] && len(ids) < limit {
				seen[series] = true
				ids = append(ids, id+"@"+series)
			}
		}
		return ids
	}
	for _, c := range []struct{ window, limit int }{{200, 20}, {30, 20}, {200, 5}, {500, 100}} {
		got, err := s.RecentEpisodesPerSeries(ctx, c.window, c.limit)
		if err != nil {
			t.Fatal(err)
		}
		ids := []string{}
		for _, ep := range got {
			ids = append(ids, ep.ID+"@"+ep.SeriesID)
			if ep.SeriesTitle == "" || ep.GUID == "" {
				t.Errorf("%s came without its series' title or its own fields", ep.ID)
			}
		}
		if want := old(c.window, c.limit); !reflect.DeepEqual(ids, want) {
			t.Errorf("window %d, limit %d:\n got %v\nwant %v", c.window, c.limit, ids, want)
		}
	}
}

// The newest episodes are walked in date order and the walk stops at the window. With a
// real library's statistics (nearly every item an episode) SQLite read every episode by
// library and sorted them all instead: 15 of Home's 29 ms.
func TestRecentEpisodesAreWalkedNewestFirst(t *testing.T) {
	s, err := Open(filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	ctx := context.Background()
	lib := &model.Library{Name: "Anime", Kind: "series", Root: t.TempDir()}
	if err := s.CreateLibrary(ctx, lib); err != nil {
		t.Fatal(err)
	}
	p := func(v string) *string { return &v }
	for sr := 0; sr < 20; sr++ {
		series := fmt.Sprintf("s%02d", sr)
		for _, it := range []*model.Item{{ID: series, Type: model.TypeSeries}, {ID: series + "-se", Type: model.TypeSeason, ParentID: p(series)}} {
			it.GUID, it.LibraryID = "g:"+it.ID, lib.ID
			if err := s.UpsertItem(ctx, it); err != nil {
				t.Fatal(err)
			}
		}
		for ep := 0; ep < 50; ep++ {
			id := fmt.Sprintf("%s-e%02d", series, ep)
			if err := s.UpsertItem(ctx, &model.Item{ID: id, GUID: "g:" + id, LibraryID: lib.ID, Type: model.TypeEpisode, ParentID: p(series + "-se"), DateCreated: time.Date(2026, 1, 1+ep%28, sr, 0, 0, 0, time.UTC)}); err != nil {
				t.Fatal(err)
			}
		}
	}
	if err := s.Analyze(ctx); err != nil {
		t.Fatal(err)
	}
	plan := strings.Join(planOf(t, s, ctx, recentEpisodesWith+` SELECT e.id `+recentEpisodesFrom, 200, 20), "\n")
	if !strings.Contains(plan, "SEARCH e USING INDEX items_type_created") {
		t.Errorf("the newest episodes are not walked in date order:\n%s", plan)
	}
}
