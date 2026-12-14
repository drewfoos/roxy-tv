package store

import (
	"context"
	"os"
	"path/filepath"
	"strconv"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

// A measuring tool: what the video pages ask of a large library. 5,000 films, 600 series
// of 3 seasons of 12 episodes (21,600), three provider ids an item, a profile that has
// watched a third of the episodes and half-watched 300. Each question is timed and the
// statements it took are counted:
//
//	ROXY_BIG_VIDEO=1 go test ./internal/store -run BigVideoLibrary -v
func TestBigVideoLibrary(t *testing.T) {
	if os.Getenv("ROXY_BIG_VIDEO") == "" {
		t.Skip("set ROXY_BIG_VIDEO=1 to time the video queries in a large library")
	}
	ctx := context.Background()
	st, err := Open(filepath.Join(t.TempDir(), "v.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	lib := &model.Library{Name: "TV", Kind: "series", Root: t.TempDir()}
	if err := st.CreateLibrary(ctx, lib); err != nil {
		t.Fatal(err)
	}
	if _, err := st.db.Exec(`INSERT INTO users (id, name, password_hash, created_at) VALUES ('u1', 'one', 'x', 'now')`); err != nil {
		t.Fatal(err)
	}
	if _, err := st.db.Exec(`INSERT INTO profiles (id, user_id, name, is_default, created_at) VALUES ('p1', 'u1', 'P1', 1, 'now')`); err != nil {
		t.Fatal(err)
	}
	p := func(v string) *string { return &v }
	began := time.Now()
	n := 0
	put := func(it *model.Item) {
		n++
		it.GUID, it.LibraryID = "g:"+it.ID, lib.ID
		it.Title = "Title " + strconv.Itoa((n*7919)%30011)
		it.ProviderIDs = map[string]string{"tmdb": strconv.Itoa(n), "tvdb": strconv.Itoa(n), "imdb": "tt" + strconv.Itoa(n)}
		if err := st.UpsertItem(ctx, it); err != nil {
			t.Fatal(err)
		}
	}
	for f := 0; f < 5000; f++ {
		put(&model.Item{ID: "film" + strconv.Itoa(f), Type: model.TypeMovie})
	}
	var episodes []string
	for s := 0; s < 600; s++ {
		sid := "show" + strconv.Itoa(s)
		put(&model.Item{ID: sid, Type: model.TypeSeries})
		for se := 1; se <= 3; se++ {
			season := sid + "s" + strconv.Itoa(se)
			put(&model.Item{ID: season, Type: model.TypeSeason, ParentID: p(sid), IndexAired: ip(se)})
			for e := 1; e <= 12; e++ {
				id := season + "e" + strconv.Itoa(e)
				put(&model.Item{ID: id, Type: model.TypeEpisode, ParentID: p(season), IndexAired: ip(e)})
				episodes = append(episodes, id)
			}
		}
	}
	saved := time.Since(began)
	for i, id := range episodes {
		switch {
		case i%72 == 5: // half-watched: one in each second series
			if err := st.SetProgress(ctx, "p1", "g:"+id, 600000, nil, nil); err != nil {
				t.Fatal(err)
			}
		case i%3 == 0:
			if err := st.MarkPlayed(ctx, "p1", "g:"+id, true); err != nil {
				t.Fatal(err)
			}
		}
	}
	if err := st.Analyze(ctx); err != nil {
		t.Fatal(err)
	}
	t.Logf("%d items saved in %v (%.0f µs an item, as the store saves them today)", n, saved.Round(time.Millisecond), float64(saved.Microseconds())/float64(n))
	timed := func(what string, f func() error) {
		t.Helper()
		best, statements := time.Duration(0), int64(0)
		for i := 0; i < 3; i++ {
			before := st.Statements()
			start := time.Now()
			if err := f(); err != nil {
				t.Fatalf("%s: %v", what, err)
			}
			if d := time.Since(start); i == 0 || d < best {
				best = d
			}
			statements = st.Statements() - before
		}
		t.Logf("%-40s %8.1f ms %4d statements", what, float64(best.Microseconds())/1000, statements)
	}
	timed("one item", func() error { _, err := st.GetItem(ctx, "show300s2e7"); return err })
	timed("films by title, 50 from 0", func() error {
		_, _, err := st.ListItems(ctx, ItemQuery{LibraryID: lib.ID, Types: []model.ItemType{model.TypeMovie}, SortBy: "title", Limit: 50})
		return err
	})
	timed("films by title, 50 from 4000", func() error {
		_, _, err := st.ListItems(ctx, ItemQuery{LibraryID: lib.ID, Types: []model.ItemType{model.TypeMovie}, SortBy: "title", Limit: 50, Offset: 4000})
		return err
	})
	timed("films, newest first, 50", func() error {
		_, _, err := st.ListItems(ctx, ItemQuery{LibraryID: lib.ID, Types: []model.ItemType{model.TypeMovie}, Limit: 50})
		return err
	})
	timed("every series (600)", func() error {
		_, _, err := st.ListItems(ctx, ItemQuery{LibraryID: lib.ID, Types: []model.ItemType{model.TypeSeries}, SortBy: "title"})
		return err
	})
	timed("a series' seasons and episodes (39)", func() error {
		_, _, err := st.ListItems(ctx, ItemQuery{ParentID: "show300", Recursive: true, SortBy: "index"})
		return err
	})
	var guids []string
	for _, id := range episodes[:100] {
		guids = append(guids, "g:"+id)
	}
	timed("what a profile watched of 100 items", func() error { _, err := st.UserDataForItems(ctx, "p1", guids); return err })
	timed("continue watching (20)", func() error { _, err := st.ContinueItems(ctx, "p1", 20); return err })
	timed("resume (20)", func() error { _, err := st.ResumeItems(ctx, "p1", 20); return err })
	timed("history (50)", func() error { _, err := st.HistoryItems(ctx, "p1", 50); return err })
	timed("the watchlist (favourites)", func() error {
		_, _, err := st.ListItems(ctx, ItemQuery{LibraryID: lib.ID, FavoriteOf: "p1", Limit: 50})
		return err
	})
	timed("mark a whole series watched", func() error { return st.MarkPlayedUnder(ctx, "p1", "show7", true) })
	timed("the items' counter", func() error { _, err := st.ItemsVersion(ctx); return err })
}
