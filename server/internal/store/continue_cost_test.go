package store

import (
	"context"
	"fmt"
	"math/rand"
	"reflect"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

// lately is a moment of the day before yesterday: what was watched more than a year ago is
// not continued, so that a date written down here would be right for a year only.
func lately(seconds int) string {
	day := time.Now().UTC().AddDate(0, 0, -2).Truncate(24 * time.Hour)
	return day.Add(time.Duration(seconds) * time.Second).Format(TimeFormat)
}

// manyShows stores n series ("s0"…), each one season of perShow episodes with files, and
// returns a function that sets what profile "u" did with an episode: where it stopped
// (ms; 0 for nowhere), whether it is watched, and when (a time that only has to sort).
func manyShows(t *testing.T, s *Store, lib *model.Library, ctx context.Context, n, perShow int) func(show, ep int, positionMs int64, played bool, at string) {
	t.Helper()
	if _, err := s.db.ExecContext(ctx, `PRAGMA foreign_keys = OFF`); err != nil { // (the profile row does not matter here)
		t.Fatal(err)
	}
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer tx.Rollback()
	put := func(id, kind, parent string, index int) {
		t.Helper()
		var p, ix any
		if parent != "" {
			p = parent
		}
		if index > 0 {
			ix = index
		}
		if _, err := tx.ExecContext(ctx, `INSERT INTO items (id, guid, library_id, type, parent_id, title, sort_title, index_aired, date_created, date_modified)
			VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'now', 'now')`, id, "g:"+id, lib.ID, kind, p, id, id, ix); err != nil {
			t.Fatal(err)
		}
	}
	for i := 0; i < n; i++ {
		show := fmt.Sprintf("s%d", i)
		put(show, "series", "", 0)
		put(show+"-1", "season", show, 1)
		for e := 1; e <= perShow; e++ {
			id := fmt.Sprintf("%s-e%d", show, e)
			put(id, "episode", show+"-1", e)
			if _, err := tx.ExecContext(ctx, `INSERT INTO media_sources (id, item_id) VALUES (?, ?)`, "src-"+id, id); err != nil {
				t.Fatal(err)
			}
		}
	}
	if err := tx.Commit(); err != nil {
		t.Fatal(err)
	}
	return func(show, ep int, positionMs int64, played bool, at string) {
		t.Helper()
		if _, err := s.db.ExecContext(ctx, `INSERT INTO user_item_data (scope_id, item_guid, position_ms, played, last_played_at) VALUES ('u', ?, ?, ?, ?)
			ON CONFLICT(scope_id, item_guid) DO UPDATE SET position_ms = excluded.position_ms, played = excluded.played, last_played_at = excluded.last_played_at`,
			fmt.Sprintf("g:s%d-e%d", show, ep), positionMs, boolInt(played), at); err != nil {
			t.Fatal(err)
		}
	}
}

// What Continue Watching asks of the database does not grow with how many shows the
// profile has an episode behind it in: it asked for each of them in turn (five statements
// and more a show, up to 300 shows).
func TestContinueWatchingCostDoesNotGrowWithTheShowsWatched(t *testing.T) {
	cost := func(shows int) (int64, []string) {
		s, lib, ctx := openTest(t)
		did := manyShows(t, s, lib, ctx, shows, 3)
		for i := 0; i < shows; i++ {
			did(i, 1, 0, true, lately(i)) // the later the show, the more recent
		}
		before := s.Statements()
		items, err := s.ContinueItems(ctx, "u", 20)
		if err != nil {
			t.Fatal(err)
		}
		var ids []string
		for _, it := range items {
			ids = append(ids, it.ID)
		}
		return s.Statements() - before, ids
	}
	few, fewIDs := cost(25)
	many, manyIDs := cost(250)
	if len(fewIDs) != 20 || len(manyIDs) != 20 || fewIDs[0] != "s24-e2" || manyIDs[0] != "s249-e2" || manyIDs[19] != "s230-e2" {
		t.Fatalf("the lists: %v\n%v", fewIDs, manyIDs)
	}
	if many > few || many > 16 {
		t.Fatalf("Continue Watching took %d statements with 25 shows behind the profile and %d with 250; it should take the same, 16 at most", few, many)
	}
}

// The shows are looked at a chunk at a time and the looking stops when the list is full.
// Neither may change the answer: it is the same whatever the size of the chunk, for
// profiles with half-watched episodes, finished ones, shows watched to their end,
// rewatches and many things done at the same moment.
func TestContinueWatchingIsTheSameHoweverItIsChunked(t *testing.T) {
	defer func(was int) { continueChunk = was }(continueChunk)
	for seed := int64(1); seed <= 12; seed++ {
		r := rand.New(rand.NewSource(seed))
		s, lib, ctx := openTest(t)
		const shows, perShow = 30, 4
		did := manyShows(t, s, lib, ctx, shows, perShow)
		longAgo := time.Now().UTC().AddDate(0, -18, 0).Format(TimeFormat)
		at := func() string { return lately(r.Intn(8)) } // (few moments: many ties)
		for i := 0; i < shows; i++ {
			switch r.Intn(6) {
			case 0: // nothing watched
			case 1: // the first episode half-watched
				did(i, 1, 5000, false, at())
			case 2: // one finished, the next waiting
				did(i, 1+r.Intn(perShow-1), 0, true, at())
			case 3: // one finished and a later one half-watched, either the more recent
				did(i, 1, 0, true, at())
				did(i, 2, 7000, false, at())
			case 4: // watched to its end
				for e := 1; e <= perShow; e++ {
					did(i, e, 0, true, at())
				}
			case 5: // every episode watched, and one of them again
				for e := 1; e <= perShow; e++ {
					did(i, e, 0, true, longAgo)
				}
				did(i, 1+r.Intn(perShow), 0, true, at())
			}
		}
		for _, limit := range []int{1, 3, 20} {
			var want []string
			for _, chunk := range []int{1000, 1, 2, 7} {
				continueChunk = chunk
				items, err := s.ContinueItems(ctx, "u", limit)
				if err != nil {
					t.Fatal(err)
				}
				got := make([]string, len(items))
				for i, it := range items {
					got[i] = it.ID
				}
				if chunk == 1000 {
					want = got
					continue
				}
				if !reflect.DeepEqual(got, want) {
					t.Fatalf("seed %d, a list of %d: taken %d shows at a time it is\n%v\nand all at once\n%v", seed, limit, chunk, got, want)
				}
			}
			if limit == 20 && len(want) == 0 {
				t.Fatalf("seed %d: nothing to continue in a profile that watched things", seed)
			}
		}
	}
}

// A show has one entry: when its latest activity is a finished episode, what comes after
// that one, in place of an episode left half-watched before; when the half-watched one
// is the more recent, that one.
func TestContinueWatchingOneEntryAShow(t *testing.T) {
	s, lib, ctx := openTest(t)
	did := manyShows(t, s, lib, ctx, 2, 4)
	// Show 0: episode 1 left half-way, then episode 2 watched to its end.
	did(0, 1, 5000, false, lately(1))
	did(0, 2, 0, true, lately(5))
	// Show 1: episode 1 watched to its end, then episode 3 left half-way.
	did(1, 1, 0, true, lately(2))
	did(1, 3, 7000, false, lately(4))
	if got, want := continueIDs(t, s, ctx), []string{"s0-e3", "s1-e3"}; !reflect.DeepEqual(got, want) {
		t.Fatalf("Continue Watching is %v, want %v", got, want)
	}
}
