package store

import (
	"sort"
	"strings"
	"testing"
)

// The library's counter (migration 0056) moves when a row of the songs, albums or artists
// is written with something different in a column that is part of the music. Which
// columns are, and which only say how the server got on, is decided here by name: a
// column added to one of these tables later fails this test until someone says which of
// the two it is (and, if it counts, writes a migration that puts it in the trigger).
func TestMusicVersionKnowsEveryColumn(t *testing.T) {
	st, _, ctx := openTest(t)
	// Not part of the music: when the row was written, how often a measurement was tried,
	// when lyrics were last asked for. (loudness_mtime is: a list says measuredMs only
	// while the measurement belongs to the file as it is, so 0057 counts it.)
	notCounted := map[string][]string{
		"music_tracks": {"updated_at", "loudness_tries", "lyrics_online_at"},
		// Where a picture comes from; what is shown (art) is counted.
		"music_albums":  {"folder_art", "folder_art_from"},
		"music_artists": {"folder_art", "folder_art_from"},
	}
	triggers := map[string]string{"music_tracks": "music_version_track_update", "music_albums": "music_version_album_update", "music_artists": "music_version_artist_update"}
	for table, skip := range notCounted {
		var sql string
		if err := st.DB().QueryRowContext(ctx, `SELECT sql FROM sqlite_master WHERE type = 'trigger' AND name = ?`, triggers[table]).Scan(&sql); err != nil {
			t.Fatalf("%s: %v", triggers[table], err)
		}
		words := map[string]int{}
		for _, w := range strings.FieldsFunc(sql, func(r rune) bool {
			return !(r == '.' || r == '_' || r >= 'a' && r <= 'z' || r >= 'A' && r <= 'Z' || r >= '0' && r <= '9')
		}) {
			words[w]++
		}
		rows, err := st.DB().QueryContext(ctx, `SELECT name FROM pragma_table_info(?)`, table)
		if err != nil {
			t.Fatal(err)
		}
		var cols []string
		for rows.Next() {
			var c string
			if err := rows.Scan(&c); err != nil {
				t.Fatal(err)
			}
			cols = append(cols, c)
		}
		rows.Close()
		sort.Strings(cols)
		skipped := map[string]bool{}
		for _, c := range skip {
			skipped[c] = true
		}
		for _, c := range cols {
			inTrigger := words["OLD."+c] == 1 && words["NEW."+c] == 1
			switch {
			case skipped[c] && (words["OLD."+c] > 0 || words["NEW."+c] > 0):
				t.Errorf("%s.%s is said not to count, and the trigger compares it", table, c)
			case !skipped[c] && !inTrigger:
				t.Errorf("%s.%s: neither compared by %s (once as OLD, once as NEW) nor named here as not counting", table, c, triggers[table])
			}
			delete(skipped, c)
		}
		for c := range skipped {
			t.Errorf("%s.%s is named as not counting, and the table has no such column", table, c)
		}
	}
}

// What the counter does with writes, on rows put in by hand: a write of the same values
// does not move it, a write of bookkeeping does not, a real change does, and so does a
// row that comes or goes (also when it goes with its folder).
func TestMusicVersionCountsOnlyChanges(t *testing.T) {
	st, _, ctx := openTest(t)
	exec := func(q string, args ...any) {
		t.Helper()
		if _, err := st.DB().ExecContext(ctx, q, args...); err != nil {
			t.Fatalf("%s: %v", q, err)
		}
	}
	version := func() int64 {
		t.Helper()
		v, err := st.MusicVersion(ctx)
		if err != nil {
			t.Fatal(err)
		}
		return v
	}
	if version() != 0 {
		t.Fatalf("a library with no music: version %d", version())
	}
	exec(`INSERT INTO music_folders (id, name, root, created_at) VALUES (1, 'M', '/m', 'now')`)
	exec(`INSERT INTO music_artists (id, name_key, name, sort_name, created_at) VALUES ('ar', 'a', 'A', 'A', 'now')`)
	exec(`INSERT INTO music_albums (id, album_key, title, sort_title, artist_id, artist, added_at, created_at) VALUES ('al', 'k', 'T', 'T', 'ar', 'A', 'now', 'now')`)
	exec(`INSERT INTO music_tracks (id, folder_id, path, size, mtime, identity, title, sort_title, artist, artist_id, album_id, added_at, updated_at)
		VALUES ('t1', 1, '/m/1.mp3', 1, 1, 'i1', 'One', 'One', 'A', 'ar', 'al', 'now', 'now'), ('t2', 1, '/m/2.mp3', 1, 1, 'i2', 'Two', 'Two', 'A', 'ar', 'al', 'now', 'now')`)
	at := version()
	if at != 4 {
		t.Errorf("an artist, an album and two songs came: version %d, want 4", at)
	}
	same := func(what, q string, args ...any) {
		t.Helper()
		exec(q, args...)
		if v := version(); v != at {
			t.Errorf("%s moved the version: %d, was %d", what, v, at)
			at = v
		}
	}
	moved := func(what string, by int64, q string, args ...any) {
		t.Helper()
		exec(q, args...)
		if v := version(); v != at+by {
			t.Errorf("%s: version %d, want %d", what, v, at+by)
		}
		at = version()
	}
	same("every song written with what it held", `UPDATE music_tracks SET title = title, year = year, gain_track = gain_track, missing_since = missing_since`)
	same("every album and artist brought in line with nothing different", `UPDATE music_albums SET track_count = track_count, art = art, loudness = loudness`)
	same("the artists' pictures set to what they were", `UPDATE music_artists SET art = art`)
	same("bookkeeping", `UPDATE music_tracks SET updated_at = 'later', loudness_tries = loudness_tries + 1, lyrics_online_at = 9`)
	same("where a picture comes from, with the same picture shown", `UPDATE music_albums SET folder_art = art`)
	moved("a measurement that belongs to the file as it is now (measuredMs is said again)", 2, `UPDATE music_tracks SET loudness_mtime = mtime`)
	moved("one song's title", 1, `UPDATE music_tracks SET title = 'Uno' WHERE id = 't1'`)
	moved("a song hidden", 1, `UPDATE music_tracks SET missing_since = 'now' WHERE id = 't1'`)
	moved("and shown again", 1, `UPDATE music_tracks SET missing_since = NULL WHERE id = 't1'`)
	moved("a loudness measured (it had none)", 1, `UPDATE music_tracks SET loudness = -9.5, true_peak = -0.3, measured_ms = 1000, loudness_tries = 0 WHERE id = 't2'`)
	moved("lyrics found", 1, `UPDATE music_tracks SET lyrics_online = 'la la', lyrics_online_at = 10 WHERE id = 't2'`)
	moved("both songs, one statement", 2, `UPDATE music_tracks SET year = 1999`)
	moved("an album's count", 1, `UPDATE music_albums SET track_count = 2`)
	moved("an artist's spelling", 1, `UPDATE music_artists SET name = 'Á'`)
	// The folder goes, and its songs with it (the foreign key's doing, not a statement's).
	moved("a folder removed with two songs", 2, `DELETE FROM music_folders WHERE id = 1`)
	moved("the album nobody names any more", 1, `DELETE FROM music_albums`)
	moved("and the artist", 1, `DELETE FROM music_artists`)
}
