package store

import (
	"context"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

// What an audit of the music's database layer found (2026-12-13), each as the case that
// showed it.

// musicRows fills a test database with music: one folder, artists ar1..arN, and songs
// t00001.. each led by ar1.
func musicRows(t *testing.T, st *Store, ctx context.Context, songs, artists int) {
	t.Helper()
	exec := func(q string, args ...any) {
		t.Helper()
		if _, err := st.DB().ExecContext(ctx, q, args...); err != nil {
			t.Fatalf("%s: %v", q, err)
		}
	}
	exec(`INSERT INTO music_folders (id, name, root, created_at) VALUES (1, 'M', '/m', 'now')`)
	exec(`WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < ?)
		INSERT INTO music_artists (id, name_key, name, sort_name, created_at) SELECT 'ar' || i, 'k' || i, 'Artist ' || i, 'Artist ' || i, 'now' FROM n`, artists)
	exec(`WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < ?)
		INSERT INTO music_tracks (id, folder_id, path, size, mtime, identity, title, sort_title, artist, artist_id, added_at, updated_at)
		SELECT printf('t%05d', i), 1, '/m/' || i || '.mp3', 1, 1, 'i' || i, 'Song ' || i, 'Song ' || i, 'Artist 1', 'ar1', 'now', 'now' FROM n`, songs)
}

// A radio's pool is read in three passes and kept until the library changes. A pass that
// was cut short (the request that asked for it was given up) ended like one that was
// read to its end, so the pool came back without an error and with part of its credits.
func TestMusicRadioRowsSaysWhenTheReadWasCutShort(t *testing.T) {
	st, _, ctx := openTest(t)
	musicRows(t, st, ctx, 1500, 20)
	// Every artist is credited on every song: thirty thousand rows for the last pass.
	if _, err := st.DB().ExecContext(ctx, `INSERT INTO music_track_artists (track_id, artist_id, position)
		SELECT t.id, a.id, CAST(substr(a.id, 3) AS INTEGER) FROM music_tracks t, music_artists a`); err != nil {
		t.Fatal(err)
	}
	credits := func(rows []MusicRadioRow) (n int) {
		for _, r := range rows {
			n += len(r.Credits)
		}
		return n
	}
	began := time.Now()
	whole, err := st.MusicRadioRows(ctx)
	took := time.Since(began)
	if err != nil || len(whole) != 1500 || credits(whole) != 30000 {
		t.Fatalf("the whole pool: %d songs, %d credits, %v", len(whole), credits(whole), err)
	}
	// The same read, given up at every point along its way (at every eighth under the
	// race detector, where each read takes fifty times as long: 83 s of the suite).
	step := 1
	if underRace {
		step = 8
	}
	for i := 0; i <= 120; i += step {
		c, cancel := context.WithTimeout(ctx, took*time.Duration(i)/100)
		rows, err := st.MusicRadioRows(c)
		cancel()
		if err == nil && (len(rows) != len(whole) || credits(rows) != credits(whole)) {
			t.Fatalf("given up after %v of %v: no error, and %d songs with %d of %d credits", took*time.Duration(i)/100, took, len(rows), credits(rows), credits(whole))
		}
	}
}

// Lyrics found online are written for the song that was asked about. The look-up walks a
// list read once, slowly; a row whose file was meanwhile put right as another song got
// the old song's words, under a fresh date, and was never asked about again.
func TestOnlineLyricsAreForTheSongThatWasAskedAbout(t *testing.T) {
	st, _, ctx := openTest(t)
	musicRows(t, st, ctx, 2, 1)
	wanted, err := st.MusicTracksWantingLyrics(ctx, 100)
	if err != nil || len(wanted) != 2 || wanted[0].Identity == "" {
		t.Fatalf("songs to ask about: %+v, %v", wanted, err)
	}
	asked := wanted[0]
	// A scan reads the file again: it is another song now.
	if _, err := st.DB().ExecContext(ctx, `UPDATE music_tracks SET identity = 'another song', title = 'Right Title' WHERE id = ?`, asked.ID); err != nil {
		t.Fatal(err)
	}
	if err := st.SetMusicOnlineLyrics(ctx, asked.ID, asked.Identity, "words of the old title", 200); err != nil {
		t.Fatal(err)
	}
	var text string
	var at int64
	if err := st.DB().QueryRowContext(ctx, `SELECT lyrics_online, lyrics_online_at FROM music_tracks WHERE id = ?`, asked.ID).Scan(&text, &at); err != nil {
		t.Fatal(err)
	}
	if text != "" || at != 0 {
		t.Errorf("the song that is now another one was given %q (asked at %d): it has the old song's words and is not asked about again", text, at)
	}
	// The other row is still the song it was: its answer is kept.
	if err := st.SetMusicOnlineLyrics(ctx, wanted[1].ID, wanted[1].Identity, "its words", 200); err != nil {
		t.Fatal(err)
	}
	if err := st.DB().QueryRowContext(ctx, `SELECT lyrics_online FROM music_tracks WHERE id = ?`, wanted[1].ID).Scan(&text); err != nil || text != "its words" {
		t.Errorf("a song that is still itself: %q, %v", text, err)
	}
}

// Removing a song, and moving its listens to the copy that stays, find a song's listens
// by the song: with an index, not by reading every profile's whole log.
func TestMusicPlaysAreFoundBySong(t *testing.T) {
	st, _, ctx := openTest(t)
	rows, err := st.DB().QueryContext(ctx, `EXPLAIN QUERY PLAN DELETE FROM music_plays WHERE track_id = ?`, "t")
	if err != nil {
		t.Fatal(err)
	}
	defer rows.Close()
	var plan string
	for rows.Next() {
		var id, parent, unused int
		var detail string
		if err := rows.Scan(&id, &parent, &unused, &detail); err != nil {
			t.Fatal(err)
		}
		plan += detail + "; "
	}
	if !strings.Contains(plan, "music_plays_track") {
		t.Errorf("a song's listens are looked for like this: %s", plan)
	}
}

// What is in a playlist moves its profile's counter, also for a profile that has no
// counter yet (its playlists are older than the counters, and it has noted nothing since).
func TestPlaylistEntriesCountForAProfileWithNoCounterYet(t *testing.T) {
	st, _, ctx := openTest(t)
	musicRows(t, st, ctx, 3, 1)
	u := &model.User{ID: "u", Name: "u"}
	if err := st.CreateUser(ctx, u); err != nil {
		t.Fatal(err)
	}
	p, err := st.CreateProfile(ctx, u.ID, "p", "", "")
	if err != nil {
		t.Fatal(err)
	}
	list, err := st.CreateMusicPlaylist(ctx, p.ID, "list", []string{"t00001", "t00002", "t00003"})
	if err != nil {
		t.Fatal(err)
	}
	// As it is after the upgrade that brought the counters: playlists, and no counter.
	if _, err := st.DB().ExecContext(ctx, `DELETE FROM music_marks_version`); err != nil {
		t.Fatal(err)
	}
	marks := func() int64 {
		t.Helper()
		n, err := st.MusicMarksVersion(ctx, p.ID)
		if err != nil {
			t.Fatal(err)
		}
		return n
	}
	if marks() != 0 {
		t.Fatalf("no counter: %d", marks())
	}
	// A song is removed for good (its file was gone too long): its entry goes with it.
	if _, err := st.DB().ExecContext(ctx, `DELETE FROM music_tracks WHERE id = 't00002'`); err != nil {
		t.Fatal(err)
	}
	if marks() == 0 {
		t.Error("a song went out of the profile's playlist, and its counter says nothing changed")
	}
	at := marks()
	if _, _, err := st.AddToMusicPlaylist(ctx, p.ID, list.ID, []string{"t00003"}); err != nil {
		t.Fatal(err)
	}
	if marks() <= at {
		t.Errorf("a song added: the counter stayed at %d", at)
	}
}

// A measurement is of the file as it was. A file replaced by one of another size with the
// same date on it is another file: it is measured again, and its old measured length is
// not given out meanwhile.
func TestAFileOfAnotherSizeIsMeasuredAgain(t *testing.T) {
	st, _, ctx := openTest(t)
	musicRows(t, st, ctx, 1, 1)
	if err := st.SetMusicLoudness(ctx, "t00001", 1, -9, -1, nil, 200_000); err != nil {
		t.Fatal(err)
	}
	if left, _ := st.MusicTracksToMeasure(ctx); len(left) != 0 {
		t.Fatalf("measured, and still to measure: %+v", left)
	}
	states, err := st.MusicFileStates(ctx, 1)
	if err != nil || len(states) != 1 {
		t.Fatalf("the folder's files: %+v, %v", states, err)
	}
	row := MusicTrackRow{ID: "t00001", FolderID: 1, Path: "/m/1.mp3", Size: 2, Mtime: 1, Identity: "i1", Title: "Song 1", SortTitle: "Song 1",
		Artist: "Artist 1", Credits: []MusicArtistRow{{ID: "ar1", Name: "Artist 1", Key: "k1", SortName: "Artist 1"}}}
	if err := st.SaveMusicTrack(ctx, &row); err != nil {
		t.Fatal(err)
	}
	if left, _ := st.MusicTracksToMeasure(ctx); len(left) != 1 {
		t.Errorf("a file of another size with the same date: %d songs to measure, want 1", len(left))
	}
	// The same file saved again (a forced scan) is not measured again.
	if err := st.SetMusicLoudness(ctx, "t00001", 1, -9, -1, nil, 200_000); err != nil {
		t.Fatal(err)
	}
	if err := st.SaveMusicTrack(ctx, &row); err != nil {
		t.Fatal(err)
	}
	if left, _ := st.MusicTracksToMeasure(ctx); len(left) != 0 {
		t.Errorf("the same file saved again: %d songs to measure, want none", len(left))
	}
}

// How many songs a list has is counted over the songs: no album, artist or mark is
// looked up for each of them to say so (it was, for every list).
func TestSongsAreCountedOverTheSongsAlone(t *testing.T) {
	st, _, ctx := openTest(t)
	plan := func(marks bool, args ...any) string {
		t.Helper()
		rows, err := querySQL(ctx, st.DB(), `EXPLAIN QUERY PLAN SELECT COUNT(*)`+musicTrackCountFrom(marks)+` WHERE t.missing_since IS NULL`, args...)
		if err != nil {
			t.Fatal(err)
		}
		defer rows.Close()
		var out string
		for rows.Next() {
			var id, parent, unused int
			var detail string
			if err := rows.Scan(&id, &parent, &unused, &detail); err != nil {
				t.Fatal(err)
			}
			out += detail + "; "
		}
		return out
	}
	for _, table := range []string{"music_albums", "music_artists", "music_user_data", " al ", " ar ", " u "} {
		if p := plan(false); strings.Contains(p, table) {
			t.Errorf("counting the songs of a list looks into %s: %s", strings.TrimSpace(table), p)
		}
	}
	// A list chosen by the profile's marks is counted with them.
	if p := plan(true, "scope"); !strings.Contains(p, "music_user_data") && !strings.Contains(p, " u ") {
		t.Errorf("counting the liked songs does not look at the marks: %s", p)
	}

	// And the numbers are the lists' own.
	musicRows(t, st, ctx, 5, 1)
	u := &model.User{ID: "u", Name: "u"}
	if err := st.CreateUser(ctx, u); err != nil {
		t.Fatal(err)
	}
	p, err := st.CreateProfile(ctx, u.ID, "p", "", "")
	if err != nil {
		t.Fatal(err)
	}
	if err := st.SetMusicFavorite(ctx, p.ID, "track", "t00002", true); err != nil {
		t.Fatal(err)
	}
	if _, err := st.DB().ExecContext(ctx, `UPDATE music_tracks SET missing_since = 'now' WHERE id = 't00005'`); err != nil {
		t.Fatal(err)
	}
	for name, c := range map[string]struct {
		q    MusicTrackQuery
		want int
	}{
		"every song that is there": {MusicTrackQuery{}, 4},
		"a page of them":           {MusicTrackQuery{Limit: 2}, 4},
		"the liked ones":           {MusicTrackQuery{Favorite: true}, 1},
		"the played ones":          {MusicTrackQuery{Played: true}, 0},
	} {
		_, total, err := st.ListMusicTracks(ctx, p.ID, c.q)
		if err != nil || total != c.want {
			t.Errorf("%s: %d in all (%v), want %d", name, total, err, c.want)
		}
	}
}

// An album whose songs are all given another album's name takes its favourite along.
// Which became which is written down with the songs, so it is still known to a pass that
// comes after one that stopped between saving the songs and carrying the marks (it was
// known only to that pass, and the favourite stayed on an id nothing has).
func TestAlbumMovesOutliveThePassThatSawThem(t *testing.T) {
	st, _, ctx := openTest(t)
	if _, err := st.DB().ExecContext(ctx, `INSERT INTO music_folders (id, name, root, created_at) VALUES (1, 'M', '/m', 'now')`); err != nil {
		t.Fatal(err)
	}
	u := &model.User{ID: "u", Name: "u"}
	if err := st.CreateUser(ctx, u); err != nil {
		t.Fatal(err)
	}
	p, err := st.CreateProfile(ctx, u.ID, "p", "", "")
	if err != nil {
		t.Fatal(err)
	}
	artist := MusicArtistRow{ID: "ar", Key: "a", Name: "A", SortName: "A"}
	album := func(id string) *MusicAlbumRow {
		return &MusicAlbumRow{ID: id, Key: "key-" + id, Title: id, SortTitle: id, Artist: artist}
	}
	save := func(id, albumID string) {
		t.Helper()
		row := MusicTrackRow{ID: id, FolderID: 1, Path: "/m/" + id + ".mp3", Size: 1, Mtime: 1, Identity: "i-" + id, Title: id, SortTitle: id,
			Artist: "A", Credits: []MusicArtistRow{artist}, Album: album(albumID)}
		if err := st.SaveMusicTrack(ctx, &row); err != nil {
			t.Fatal(err)
		}
	}
	pending := func() (n int) {
		t.Helper()
		if err := st.DB().QueryRowContext(ctx, `SELECT COUNT(*) FROM music_pending_moves`).Scan(&n); err != nil {
			t.Fatal(err)
		}
		return n
	}
	likedAlbum := func() (id string) {
		t.Helper()
		st.DB().QueryRowContext(ctx, `SELECT ref_id FROM music_user_data WHERE kind = 'album' AND is_favorite = 1`).Scan(&id)
		return id
	}
	save("one", "old")
	save("two", "old")
	if err := st.SetMusicFavorite(ctx, p.ID, "album", "old", true); err != nil {
		t.Fatal(err)
	}
	// A pass reads the first song again, under the album's new name, and stops there.
	save("one", "new")
	if pending() != 1 {
		t.Fatalf("a song given another album: %d moves written down, want 1", pending())
	}
	// The next pass: the old album still has a song of its own. Nothing is carried, and
	// the move waits.
	if err := st.CarryPendingMusicMarks(ctx); err != nil {
		t.Fatal(err)
	}
	if likedAlbum() != "old" || pending() != 1 {
		t.Fatalf("with a song still on the old album: liked %q, %d moves waiting", likedAlbum(), pending())
	}
	// A later pass reads the second song. Whichever pass carries, it knows where from.
	save("two", "new")
	if err := st.CarryPendingMusicMarks(ctx); err != nil {
		t.Fatal(err)
	}
	if likedAlbum() != "new" {
		t.Errorf("the favourite is on %q, want the album its songs are on now", likedAlbum())
	}
	if pending() != 0 {
		t.Errorf("%d moves are still written down after they were settled", pending())
	}
	// A song saved again with nothing different writes nothing down.
	save("two", "new")
	if pending() != 0 {
		t.Errorf("a song saved as it was: %d moves written down", pending())
	}
}

// A song says which file it is (rev), for a client that keeps a copy of the file: the
// name changes when the file's size or the time it was written does, and at no other
// time. A song whose sound was measured, or that was listened to, is the same file.
func TestASongsRevFollowsItsFileAndNothingElse(t *testing.T) {
	st, _, ctx := openTest(t)
	musicRows(t, st, ctx, 3, 1)
	revs := func() map[string]string {
		t.Helper()
		tracks, _, err := st.ListMusicTracks(ctx, "p", MusicTrackQuery{})
		if err != nil {
			t.Fatal(err)
		}
		out := map[string]string{}
		for _, tr := range tracks {
			if tr.Rev == "" {
				t.Fatalf("%s says no rev", tr.ID)
			}
			out[tr.ID] = tr.Rev
		}
		return out
	}
	exec := func(q string, args ...any) {
		t.Helper()
		if _, err := st.DB().ExecContext(ctx, q, args...); err != nil {
			t.Fatalf("%s: %v", q, err)
		}
	}
	before := revs()
	if len(before) != 3 {
		t.Fatalf("%d songs, want 3", len(before))
	}
	// Measured, and its lyrics looked for: the same file.
	exec(`UPDATE music_tracks SET loudness = -9.5, true_peak = -0.3, loudness_mtime = mtime, lyrics_online_at = 7, title = 'Another name' WHERE id = 't00001'`)
	if after := revs(); after["t00001"] != before["t00001"] {
		t.Errorf("a song that was measured and renamed says another file: %q, was %q", after["t00001"], before["t00001"])
	}
	// Written anew at the same size (tags changed in place): another file.
	exec(`UPDATE music_tracks SET mtime = mtime + 1 WHERE id = 't00002'`)
	// Another size at the same time: another file.
	exec(`UPDATE music_tracks SET size = size + 1 WHERE id = 't00003'`)
	after := revs()
	if after["t00002"] == before["t00002"] {
		t.Errorf("a file written anew at the same size keeps its rev %q", after["t00002"])
	}
	if after["t00003"] == before["t00003"] {
		t.Errorf("a file of another size keeps its rev %q", after["t00003"])
	}
	if after["t00001"] != before["t00001"] {
		t.Errorf("a song nothing was done to says another file")
	}
	// Two files that differ in one of the two never share a name, whichever it is.
	if model.FileRev(10, 20) == model.FileRev(20, 10) || model.FileRev(1, 36) == model.FileRev(36, 1) || model.FileRev(0, 1) == model.FileRev(1, 0) {
		t.Errorf("two files share a rev")
	}
}

