package store

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

// ffprobe's whole output was kept with every file and never read; on the live library it
// was a third of the database. Migration 0047 removes it and gives the space back.
func TestProbeOutputIsRemovedAndItsSpaceGivenBack(t *testing.T) {
	ctx := context.Background()
	path := filepath.Join(t.TempDir(), "roxy.db")
	old, err := openUpTo(path, "0046_request_film_scope.sql")
	if err != nil {
		t.Fatal(err)
	}
	for _, q := range []string{
		`INSERT INTO libraries (id, name, kind, root, created_at) VALUES (1, 'Movies', 'movies', '/m', 'x')`,
		`INSERT INTO items (id, guid, library_id, type, title, date_created, date_modified) VALUES ('m1', 'path:movie:1', 1, 'movie', 'Film', 'x', 'x')`,
	} {
		if _, err := old.db.ExecContext(ctx, q); err != nil {
			t.Fatal(err)
		}
	}
	big := strings.Repeat(`{"streams":[{"codec_name":"hevc"}]}`, 600) // ~20 kB, as a real probe is
	for i := 0; i < 200; i++ {
		if _, err := old.db.ExecContext(ctx, `INSERT INTO media_sources (id, item_id, name, is_primary, probe_json) VALUES (?, 'm1', 'v', 0, ?)`, "src"+string(rune('a'+i/26))+string(rune('a'+i%26)), big); err != nil {
			t.Fatal(err)
		}
	}
	if _, err := old.db.ExecContext(ctx, `PRAGMA wal_checkpoint(TRUNCATE)`); err != nil {
		t.Fatal(err)
	}
	old.Close()
	before := fileSize(t, path)

	st, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	var kept, sources int
	if err := st.db.QueryRowContext(ctx, `SELECT count(probe_json), count(*) FROM media_sources`).Scan(&kept, &sources); err != nil {
		t.Fatal(err)
	}
	if kept != 0 || sources != 200 {
		t.Fatalf("after the upgrade %d of %d sources still hold a probe (want 0 of 200)", kept, sources)
	}
	if _, err := st.db.ExecContext(ctx, `PRAGMA wal_checkpoint(TRUNCATE)`); err != nil {
		t.Fatal(err)
	}
	if after := fileSize(t, path); after > before/4 {
		t.Fatalf("the database is %d bytes after the upgrade, %d before: the freed space was not given back", after, before)
	}

	// And a new probe does not put it back.
	src := &model.MediaSource{ID: "new", ItemID: "m1", Name: "v2", IsPrimary: true}
	if err := st.ReplaceSource(ctx, src, big); err != nil {
		t.Fatal(err)
	}
	if err := st.db.QueryRowContext(ctx, `SELECT count(probe_json) FROM media_sources`).Scan(&kept); err != nil || kept != 0 {
		t.Fatalf("a probe was stored again: %d rows, err %v", kept, err)
	}
}

func fileSize(t *testing.T, path string) int64 {
	t.Helper()
	fi, err := os.Stat(path)
	if err != nil {
		t.Fatal(err)
	}
	return fi.Size()
}

// The query planner chooses indexes by statistics SQLite only gathers when asked
// (statistics.go). A database that never had any gets them at a start, in full: the
// figures are the true ones, not the "401" a limited look writes for an index whose
// first column has few values. A start soon after does not gather them again; a scan
// that changed the library does, an hour apart at the least; closing never does.
func TestPlannerStatisticsAreGathered(t *testing.T) {
	ctx := context.Background()
	path := filepath.Join(t.TempDir(), "roxy.db")
	stat := func(st *Store, index string) (figures string) {
		t.Helper()
		// sqlite_stat1 does not exist until something was analysed.
		var n int
		if err := st.db.QueryRowContext(ctx, `SELECT count(*) FROM sqlite_master WHERE name = 'sqlite_stat1'`).Scan(&n); err != nil || n == 0 {
			return ""
		}
		err := st.db.QueryRowContext(ctx, `SELECT stat FROM sqlite_stat1 WHERE idx = ?`, index).Scan(&figures)
		if err != nil && !errors.Is(err, sql.ErrNoRows) {
			t.Fatal(err)
		}
		return figures
	}
	films := func(st *Store, from, n int) {
		t.Helper()
		for i := from; i < from+n; i++ {
			id := fmt.Sprintf("m%04d", i)
			if _, err := st.db.ExecContext(ctx, `INSERT INTO items (id, guid, library_id, type, title, date_created, date_modified) VALUES (?, ?, 1, 'movie', 'Film', 'x', 'x')`, id, "g:"+id); err != nil {
				t.Fatal(err)
			}
		}
	}
	// (Made here, through the migrations: a copy would bring its note with it.)
	st := newDatabase(t, path)
	if st.StatisticsAt().IsZero() {
		t.Fatal("a new database's statistics are not noted as gathered")
	}
	if _, err := st.db.ExecContext(ctx, `INSERT INTO libraries (id, name, kind, root, created_at) VALUES (1, 'Movies', 'movies', '/m', 'x')`); err != nil {
		t.Fatal(err)
	}
	films(st, 0, 900)
	// As a database written by a build that never gathered any: no statistics, no note.
	for _, q := range []string{`DELETE FROM sqlite_stat1`, `DELETE FROM settings WHERE key = 'db.statistics'`} {
		if _, err := st.db.ExecContext(ctx, q); err != nil {
			t.Fatal(err)
		}
	}
	if err := st.Close(); err != nil {
		t.Fatal(err)
	}

	st, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	// Every film is of one library and one type: 900 rows for each value of both columns.
	if got := stat(st, "items_library_type"); got != "900 900 900" {
		t.Fatalf("the statistics of the items by library and type are %q after a start, want the true \"900 900 900\"", got)
	}
	gathered := st.StatisticsAt()
	if gathered.IsZero() || time.Since(gathered) > time.Minute {
		t.Fatalf("gathered at %v", gathered)
	}

	// Closing gathers nothing (it would be the short look, written over the full one).
	films(st, 900, 100)
	if err := st.Close(); err != nil {
		t.Fatal(err)
	}
	raw, err := sql.Open("sqlite", path) // looked at without the store
	if err != nil {
		t.Fatal(err)
	}
	if got := stat(&Store{db: raw}, "items_library_type"); got != "900 900 900" {
		t.Fatalf("after closing the statistics are %q: something looked again", got)
	}
	raw.Close()

	// A start soon after: they are a moment old, nothing ran, nothing is gathered.
	st, err = Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	if got := stat(st, "items_library_type"); got != "900 900 900" {
		t.Fatalf("a start a moment later gathered again: %q", got)
	}
	if at := st.StatisticsAt(); !at.Equal(gathered) {
		t.Fatalf("the time they were gathered was not read back: %v, was %v", at, gathered)
	}
	// A scan that changed nothing asks: nothing happens. One that changed the library,
	// within the hour: nothing yet. After the hour: gathered, and exact again.
	if ran, err := st.MaintainStatistics(ctx); ran || err != nil {
		t.Fatalf("gathered with nothing changed: %v %v", ran, err)
	}
	st.StatisticsStale()
	if ran, err := st.MaintainStatistics(ctx); ran || err != nil {
		t.Fatalf("gathered again within the hour: %v %v", ran, err)
	}
	st.stats.state.Lock()
	st.stats.at = time.Now().Add(-statisticsApart - time.Minute)
	st.stats.state.Unlock()
	if ran, err := st.MaintainStatistics(ctx); !ran || err != nil {
		t.Fatalf("not gathered an hour after, with the library changed: %v %v", ran, err)
	}
	if got := stat(st, "items_library_type"); got != "1000 1000 1000" {
		t.Fatalf("after the scan's gathering the statistics are %q, want \"1000 1000 1000\"", got)
	}
	if ran, _ := st.MaintainStatistics(ctx); ran {
		t.Fatal("gathered twice for one change")
	}
	// An hour on with nothing changed: a scan's asking still gathers nothing.
	st.stats.state.Lock()
	st.stats.at = time.Now().Add(-statisticsApart - time.Minute)
	st.stats.state.Unlock()
	if ran, _ := st.MaintainStatistics(ctx); ran {
		t.Fatal("gathered an hour later though nothing had changed")
	}
}

// A day-old gathering is done again at a start, and so is one before a migration.
func TestPlannerStatisticsAtAStart(t *testing.T) {
	ctx := context.Background()
	path := filepath.Join(t.TempDir(), "roxy.db")
	reopen := func(change func(st *Store)) time.Time {
		t.Helper()
		// (The first of these makes the database here, through the migrations: a copy
		// would bring the note of its own gathering with it.)
		st := newDatabase(t, path)
		at := st.StatisticsAt()
		if change != nil {
			change(st)
		}
		if err := st.Close(); err != nil {
			t.Fatal(err)
		}
		return at
	}
	first := reopen(nil)
	if first.IsZero() {
		t.Fatal("not gathered at the first start")
	}
	if again := reopen(nil); !again.Equal(first) {
		t.Fatalf("gathered again at a start a moment later (%v, was %v)", again, first)
	}
	// As if the last gathering were more than a day ago.
	old := time.Now().Add(-statisticsKept - time.Hour).UTC()
	reopen(func(st *Store) {
		if err := st.SetSetting(ctx, statisticsKey, statisticsNote{At: old.Format(TimeFormat)}); err != nil {
			t.Fatal(err)
		}
	})
	if at := reopen(nil); !at.After(first) {
		t.Fatalf("a gathering more than a day old was not done again at a start (%v)", at)
	}
	// A migration applied at this start: gathered again though the last is a moment old.
	path = filepath.Join(t.TempDir(), "older.db")
	older, err := openUpTo(path, "0059_music_moves_and_folder_art.sql")
	if err != nil {
		t.Fatal(err)
	}
	before := older.StatisticsAt()
	if err := older.Close(); err != nil {
		t.Fatal(err)
	}
	time.Sleep(5 * time.Millisecond)
	if at := reopen(nil); before.IsZero() || !at.After(before) {
		t.Fatalf("not gathered again after a migration (%v, was %v)", at, before)
	}
}
