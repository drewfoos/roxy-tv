package store

import (
	"context"
	"database/sql"
	"fmt"
	"reflect"
	"strings"
	"testing"
)

// catalogRows is the albums and artists as they stand, every column, in order.
func catalogRows(t *testing.T, st *Store, ctx context.Context) []string {
	t.Helper()
	var out []string
	for _, table := range []SQL{"music_albums", "music_artists"} {
		cols, err := all(ctx, st.db, func(r row) (string, error) {
			var cid, notnull, pk int
			var name, typ string
			var dflt any
			return name, r.Scan(&cid, &name, &typ, &notnull, &dflt, &pk)
		}, `PRAGMA table_info(`+table+`)`)
		if err != nil {
			t.Fatal(err)
		}
		var parts []SQL
		for _, c := range cols {
			if c == "updated_at" { // (the time of the write itself)
				continue
			}
			parts = append(parts, `COALESCE(CAST(`+sqlName(c)+` AS TEXT), '(null)')`)
		}
		rows, err := all(ctx, st.db, value[string], `SELECT `+joinSQL(parts, ` || '|' || `)+` FROM `+table+` ORDER BY id`)
		if err != nil {
			t.Fatal(err)
		}
		out = append(out, string(table)+": "+fmt.Sprint(len(rows)))
		out = append(out, rows...)
	}
	return out
}

// outOfLine makes a library whose albums and artists are behind its songs in every way
// the refresh brings in line: albums and artists that lost all their songs, albums whose
// songs changed (some gone missing, some moved, their lengths and years and pictures
// different), a picture from a folder.
func outOfLine(t *testing.T) (*Store, context.Context) {
	t.Helper()
	st, ctx, _ := bigMusic(t, 900, 0, 0) // songs t0…, albums al0…al89, artists ar0…ar89
	for _, q := range []string{
		`DELETE FROM music_tracks WHERE album_id IN ('al3', 'al4')`,
		`DELETE FROM music_tracks WHERE artist_id = 'ar9'`,
		`DELETE FROM music_track_artists WHERE artist_id = 'ar9'`,
		`UPDATE music_tracks SET missing_since = 'then' WHERE album_id = 'al5' AND CAST(substr(id, 2) AS INTEGER) % 2 = 0`,
		`UPDATE music_tracks SET album_id = 'al7' WHERE album_id = 'al6'`,
		`UPDATE music_tracks SET duration_ms = duration_ms + 1000, year = 2031 WHERE album_id = 'al8'`,
		`UPDATE music_tracks SET art = 'pic-' || COALESCE(album_id, 'none') WHERE CAST(substr(id, 2) AS INTEGER) % 3 = 0`,
		`UPDATE music_albums SET folder_art = 'folder-pic' WHERE id IN ('al10', 'al11')`,
		`UPDATE music_artists SET folder_art = 'artist-folder-pic' WHERE id = 'ar12'`,
		`UPDATE music_tracks SET added_at = '2031-01-01T00:00:00.000Z' WHERE album_id = 'al13'`,
	} {
		if _, err := st.db.ExecContext(ctx, q); err != nil {
			t.Fatalf("%s: %v", q, err)
		}
	}
	return st, ctx
}

// The catalog is brought in line in short pieces, each a write of its own, and ends up
// exactly as it did when it was one long transaction: however small the pieces.
func TestTheCatalogInPiecesIsTheCatalogInOneGo(t *testing.T) {
	defer func(was int) { musicCatalogAtOnce = was }(musicCatalogAtOnce)
	whole, ctx := outOfLine(t)
	before := catalogRows(t, whole, ctx)
	if err := inOneGo(whole, ctx); err != nil {
		t.Fatal(err)
	}
	want := catalogRows(t, whole, ctx)
	if reflect.DeepEqual(before, want) {
		t.Fatal("the library made for this test was in line already: the test would prove nothing")
	}
	for _, atOnce := range []int{1, 7, 200, 100000} {
		musicCatalogAtOnce = atOnce
		st, ctx := outOfLine(t)
		if err := st.RefreshMusicCatalog(ctx, 1, nil, nil); err != nil {
			t.Fatal(err)
		}
		got := catalogRows(t, st, ctx)
		if !reflect.DeepEqual(got, want) {
			for i := range want {
				if i >= len(got) || got[i] != want[i] {
					t.Fatalf("%d at once: the catalog differs from the one brought in line in one go, first at\n got %s\nwant %s", atOnce, at(got, i), want[i])
				}
			}
			t.Fatalf("%d at once: %d rows, want %d", atOnce, len(got), len(want))
		}
		// Done again with nothing changed, it changes nothing (the library's counter stands).
		v1, s1, err := st.MusicVersions(ctx)
		if err != nil {
			t.Fatal(err)
		}
		if err := st.RefreshMusicCatalog(ctx, 1, nil, nil); err != nil {
			t.Fatal(err)
		}
		if v2, s2, _ := st.MusicVersions(ctx); v2 != v1 || s2 != s1 {
			t.Fatalf("%d at once: a second refresh with nothing changed moved the counters (%d, %d) to (%d, %d)", atOnce, v1, s1, v2, s2)
		}
	}
}

// inOneGo is the refresh as it was until 2026-12-14: the folder's pictures and the whole
// catalog in one transaction.
func inOneGo(st *Store, ctx context.Context) error {
	return st.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		changes, err := folderArtChanges(ctx, tx, 1, nil, nil)
		if err != nil {
			return err
		}
		if err := applyFolderArt(ctx, tx, changes); err != nil {
			return err
		}
		return refreshMusicCatalog(ctx, tx)
	})
}

func at(rows []string, i int) string {
	if i < len(rows) {
		return rows[i]
	}
	return "(no such row)"
}

// No write of the refresh takes more albums (or artists) than musicCatalogAtOnce: it is
// many short writes, between which anything else that wants to write gets its turn.
func TestTheCatalogIsBroughtInLineInShortWrites(t *testing.T) {
	defer func(was int) { musicCatalogAtOnce = was }(musicCatalogAtOnce)
	musicCatalogAtOnce = 25
	st, ctx := outOfLine(t)
	st.watch.Reset()
	if err := st.RefreshMusicCatalog(ctx, 1, nil, nil); err != nil {
		t.Fatal(err)
	}
	var pieces, whole int64
	for _, s := range st.watch.Snapshot().Stats {
		if strings.Contains(s.Text, "track_count = (SELECT COUNT(*)") || strings.HasPrefix(s.Text, "UPDATE music_artists SET art = CASE") {
			if strings.Contains(s.Text, "WHERE id IN (") {
				pieces += s.Count
			} else {
				whole += s.Count
			}
		}
	}
	// 88 albums and 89 artists are left after the ones nobody names went: 4 + 4 writes.
	if whole != 0 || pieces < 8 {
		t.Fatalf("the catalog's figures were written in %d writes of 25 rows at most and %d of the whole table", pieces, whole)
	}
	// The folder's pictures are read before their write begins: the one transaction of
	// the refresh holds only the few rows that changed (two albums and an artist here).
	snap := st.watch.Snapshot()
	if snap.Tx != 1 {
		t.Fatalf("%d transactions were opened for the refresh, want the one that writes the folder's changed pictures", snap.Tx)
	}
	var reads int64
	for _, s := range snap.Stats {
		if strings.Contains(s.Text, "folder_art_from IN (SELECT id FROM music_folders WHERE removed_at IS NULL)") {
			reads += s.Count
		}
	}
	if reads != 2 {
		t.Fatalf("the folder's pictures were read %d times, want once for albums and once for artists", reads)
	}
}

// A refresh that is stopped half-way (the caller left) is finished by the next one.
func TestACatalogRefreshCutShortIsFinishedByTheNext(t *testing.T) {
	defer func(was int) { musicCatalogAtOnce = was }(musicCatalogAtOnce)
	whole, ctx := outOfLine(t)
	if err := inOneGo(whole, ctx); err != nil {
		t.Fatal(err)
	}
	want := catalogRows(t, whole, ctx)

	musicCatalogAtOnce = 10
	st, ctx := outOfLine(t)
	// One album cannot be written: the refresh stops at the piece it is in, with the
	// pieces before it done and the ones after it not.
	failing(t, st, ctx, "not_this_album", "UPDATE", "music_albums", `NEW.id = 'al50'`)
	if err := st.RefreshMusicCatalog(ctx, 1, nil, nil); err == nil {
		t.Fatal("a refresh that could not write an album returned nil: the scanner would count the catalog as in line")
	}
	if _, err := st.db.ExecContext(ctx, `DROP TRIGGER not_this_album`); err != nil {
		t.Fatal(err)
	}
	if got := catalogRows(t, st, ctx); reflect.DeepEqual(got, want) {
		t.Fatal("the refresh that was cut short finished all the same: the test stops nothing")
	}
	if err := st.RefreshMusicCatalog(ctx, 1, nil, nil); err != nil {
		t.Fatal(err)
	}
	if got := catalogRows(t, st, ctx); !reflect.DeepEqual(got, want) {
		t.Fatal("after the next refresh the catalog is not the one brought in line in one go")
	}
}
