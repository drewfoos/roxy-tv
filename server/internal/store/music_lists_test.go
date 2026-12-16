package store

import (
	"context"
	"errors"
	"reflect"
	"strings"
	"sync"
	"testing"
	"time"
)

// planOf is how the database goes about a question: the lines of EXPLAIN QUERY PLAN.
func planOf(t *testing.T, st *Store, ctx context.Context, query SQL, args ...any) []string {
	t.Helper()
	rows, err := querySQL(ctx, st.DB(), `EXPLAIN QUERY PLAN `+query, args...)
	if err != nil {
		t.Fatalf("%v\n%s", err, query)
	}
	defer rows.Close()
	var lines []string
	for rows.Next() {
		var id, parent, unused int
		var detail string
		if err := rows.Scan(&id, &parent, &unused, &detail); err != nil {
			t.Fatal(err)
		}
		lines = append(lines, detail)
	}
	return lines
}

// walksAll reports the lines of a plan that read a whole table of the music (not the few
// rows of a question's own making).
func walksAll(plan []string, tables ...string) (found []string) {
	for _, line := range plan {
		for _, table := range tables {
			if strings.HasPrefix(line, "SCAN "+table+" ") || line == "SCAN "+table {
				found = append(found, line)
			}
		}
	}
	return found
}

// One album's page, and one artist's, add the profile's listens up over that album's (or
// artist's) songs. They were added up over every song the profile ever played, for each
// look at one album: a quarter of a second for a profile that has played fifty thousand.
func TestOneAlbumsListensAreAddedUpOverItsSongsAlone(t *testing.T) {
	st, _, ctx := openTest(t)
	musicRows(t, st, ctx, 40, 4)
	album := planOf(t, st, ctx, musicAlbumRowsSQL(1), "p", "al", "p", "al")
	if got := walksAll(album, "pu", "pt", "al"); len(got) != 0 {
		t.Errorf("one album's row walks a whole table: %v\n%s", got, strings.Join(album, "\n"))
	}
	// The way in is the album's songs, and from each to the profile's mark on it.
	var first string
	for _, line := range album {
		if strings.Contains(line, " pt ") || strings.Contains(line, " pu ") {
			first = line
			break
		}
	}
	if !strings.Contains(first, "pt USING INDEX music_tracks_album") {
		t.Errorf("one album's listens are not looked up from its songs: %q\n%s", first, strings.Join(album, "\n"))
	}
	artist := planOf(t, st, ctx, musicArtistRowsSQL(1), "p", "ar", "p", "ar")
	if got := walksAll(artist, "pu", "pt", "ta", "a", "t"); len(got) != 0 {
		t.Errorf("one artist's row walks a whole table: %v\n%s", got, strings.Join(artist, "\n"))
	}
	first = ""
	for _, line := range artist {
		if strings.Contains(line, " ta ") || strings.Contains(line, " pu ") || strings.Contains(line, " pt ") {
			first = line
			break
		}
	}
	if !strings.Contains(first, "ta USING INDEX music_track_artists_artist") {
		t.Errorf("one artist's listens are not looked up from their songs: %q\n%s", first, strings.Join(artist, "\n"))
	}
}

// A list is counted, and its page found, with only what choosing and ordering it takes:
// the profile's listens are added up for every album (or artist) only when the list is in
// the order of listens, and its marks are part of the count only when the list is chosen
// by them. A page's rows come after, for the page alone.
func TestListsAskOnlyForWhatChoosesAndOrdersThem(t *testing.T) {
	st, _, ctx := openTest(t)
	musicRows(t, st, ctx, 40, 4)
	listens := func(plan []string) bool {
		for _, line := range plan {
			if strings.Contains(line, " pu ") || strings.Contains(line, " ap") {
				return true
			}
		}
		return false
	}
	marks := func(query SQL) bool { return strings.Contains(string(query), "music_user_data") }
	for _, sort := range []string{"", "title", "added", "year", "artist", "duration", "tracks", "favorited", "random", "plays", "recent"} {
		for _, liked := range []bool{false, true} {
			count, countArgs, page, pageArgs := musicAlbumList("p", MusicAlbumQuery{Sort: sort, Favorite: liked, Search: "a b", Genre: "rock", YearFrom: 1990, Limit: 50, Offset: 100})
			if marks(count) != liked {
				t.Errorf("albums by %q, liked %v: the count reads the profile's marks: %v", sort, liked, marks(count))
			}
			planOf(t, st, ctx, count, countArgs...) // (it is a question the database takes)
			byListens := sort == "plays" || sort == "recent"
			if got := listens(planOf(t, st, ctx, page, pageArgs...)); got != byListens {
				t.Errorf("albums by %q: the page adds up the profile's listens: %v, want %v", sort, got, byListens)
			}
			if !strings.HasPrefix(string(page), "SELECT al.id FROM") {
				t.Errorf("albums by %q: the page asks for more than ids: %.60s", sort, page)
			}
		}
	}
	for _, sort := range []string{"", "name", "tracks", "albums", "favorited", "random", "plays", "recent"} {
		for _, liked := range []bool{false, true} {
			count, countArgs, page, pageArgs := musicArtistList("p", MusicArtistQuery{Sort: sort, Favorite: liked, Search: "a", Genre: "rock", Limit: 50, Offset: 100})
			if marks(count) != liked {
				t.Errorf("artists by %q, liked %v: the count reads the profile's marks: %v", sort, liked, marks(count))
			}
			planOf(t, st, ctx, count, countArgs...)
			byListens := sort == "plays" || sort == "recent"
			if got := listens(planOf(t, st, ctx, page, pageArgs...)); got != byListens {
				t.Errorf("artists by %q: the page adds up the profile's listens: %v, want %v", sort, got, byListens)
			}
			if !strings.HasPrefix(string(page), "SELECT a.id FROM") {
				t.Errorf("artists by %q: the page asks for more than ids: %.60s", sort, page)
			}
		}
	}
	// Songs: the page is found by ids alone (whole rows were sorted, thirty-odd columns
	// each, and a page far down the list held every row before it in the sorter).
	for _, sort := range []string{"", "title", "artist", "album", "added", "plays", "recent", "favorited", "duration", "year", "random"} {
		_, _, page, pageArgs := musicTrackList("p", MusicTrackQuery{Sort: sort, Search: "a", Limit: 50, Offset: 100})
		if !strings.HasPrefix(string(page), "SELECT t.id FROM") {
			t.Errorf("songs by %q: the page asks for more than ids: %.60s", sort, page)
		}
		planOf(t, st, ctx, page, pageArgs...)
	}
}

// What the lists answer is what they answered: every order, cut into pages, is the whole
// list in that order.
func TestAListReadInPagesIsTheListReadWhole(t *testing.T) {
	st, ctx, _ := bigMusic(t, 300, 0, 0)
	for _, sort := range []string{"title", "artist", "album", "added", "plays", "recent", "favorited", "duration", "year", "random"} {
		for _, dir := range []string{"", "desc"} {
			q := MusicTrackQuery{Sort: sort, Dir: dir, Seed: 5}
			whole, total, err := st.ListMusicTracks(ctx, "p1", q)
			if err != nil {
				t.Fatal(err)
			}
			var paged []string
			for offset := 0; offset < total+70; offset += 70 {
				q.Limit, q.Offset = 70, offset
				part, n, err := st.ListMusicTracks(ctx, "p1", q)
				if err != nil || n != total {
					t.Fatalf("songs by %s %s from %d: total %d (want %d), %v", sort, dir, offset, n, total, err)
				}
				for _, tr := range part {
					paged = append(paged, tr.ID)
				}
			}
			ids := make([]string, len(whole))
			for i, tr := range whole {
				ids[i] = tr.ID
			}
			if len(ids) != total || !reflect.DeepEqual(ids, paged) {
				t.Errorf("songs by %s %s: %d in all, %d read whole, %d read in pages, the same order: %v", sort, dir, total, len(ids), len(paged), reflect.DeepEqual(ids, paged))
			}
		}
	}
	for _, sort := range []string{"title", "added", "year", "artist", "plays", "recent", "duration", "tracks", "favorited", "random"} {
		q := MusicAlbumQuery{Sort: sort, Seed: 5}
		whole, total, err := st.ListMusicAlbums(ctx, "p1", q)
		if err != nil {
			t.Fatal(err)
		}
		var paged, ids []string
		for offset := 0; offset < total+7; offset += 7 {
			q.Limit, q.Offset = 7, offset
			part, _, err := st.ListMusicAlbums(ctx, "p1", q)
			if err != nil {
				t.Fatal(err)
			}
			for _, a := range part {
				paged = append(paged, a.ID)
			}
		}
		for _, a := range whole {
			ids = append(ids, a.ID)
		}
		if len(ids) != total || total == 0 || !reflect.DeepEqual(ids, paged) {
			t.Errorf("albums by %s: %d in all, %d read whole, %d in pages", sort, total, len(ids), len(paged))
		}
	}
	for _, sort := range []string{"name", "plays", "recent", "tracks", "albums", "favorited", "random"} {
		q := MusicArtistQuery{Sort: sort, Seed: 5}
		whole, total, err := st.ListMusicArtists(ctx, "p1", q)
		if err != nil {
			t.Fatal(err)
		}
		var paged, ids []string
		for offset := 0; offset < total+7; offset += 7 {
			q.Limit, q.Offset = 7, offset
			part, _, err := st.ListMusicArtists(ctx, "p1", q)
			if err != nil {
				t.Fatal(err)
			}
			for _, a := range part {
				paged = append(paged, a.ID)
			}
		}
		for _, a := range whole {
			ids = append(ids, a.ID)
		}
		if len(ids) != total || total == 0 || !reflect.DeepEqual(ids, paged) {
			t.Errorf("artists by %s: %d in all, %d read whole, %d in pages", sort, total, len(ids), len(paged))
		}
	}
	// A page's rows carry the profile's listens, added up over those albums alone.
	albums, _, err := st.ListMusicAlbums(ctx, "p1", MusicAlbumQuery{Sort: "title", Limit: 3})
	if err != nil || len(albums) != 3 {
		t.Fatalf("%d albums, %v", len(albums), err)
	}
	for _, a := range albums {
		var plays int
		if err := st.DB().QueryRowContext(ctx, `SELECT COALESCE(SUM(u.play_count), 0) FROM music_tracks t JOIN music_user_data u ON u.ref_id = t.id AND u.kind = 'track' AND u.scope_id = 'p1'
			WHERE t.album_id = ? AND t.missing_since IS NULL`, a.ID).Scan(&plays); err != nil {
			t.Fatal(err)
		}
		if a.PlayCount != plays || plays == 0 {
			t.Errorf("album %s: %d listens, its songs have %d", a.Title, a.PlayCount, plays)
		}
		one, err := st.GetMusicAlbum(ctx, "p1", a.ID)
		if err != nil || one == nil || one.PlayCount != plays || !reflect.DeepEqual(one.Genres, a.Genres) {
			t.Errorf("album %s read by itself: %+v, %v", a.Title, one, err)
		}
		other, err := st.GetMusicAlbum(ctx, "p2", a.ID)
		if err != nil || other == nil || other.PlayCount != 0 {
			t.Errorf("album %s for a profile that heard nothing: %+v, %v", a.Title, other, err)
		}
	}
}

// The genres are worked out once for each state of the library (its counter moves with
// every change to a song): they were worked out at every look at them, and their names
// again for every album's page.
func TestGenresAreWorkedOutOncePerStateOfTheLibrary(t *testing.T) {

	st, ctx, _ := bigMusic(t, 60, 0, 0)
	names := func() []string {
		t.Helper()
		list, err := st.ListMusicGenres(ctx)
		if err != nil {
			t.Fatal(err)
		}
		out := make([]string, len(list))
		for i, g := range list {
			out[i] = g.Name
		}
		return out
	}
	before := names()
	if len(before) < 5 {
		t.Fatalf("genres: %v", before)
	}
	// What they are worked out from is spoiled behind the library's back (nothing counts
	// this): a second look does not work them out again.
	if _, err := st.DB().ExecContext(ctx, `UPDATE music_track_genres SET genre = 'Spoiled ' || genre`); err != nil {
		t.Fatal(err)
	}
	if got := names(); !reflect.DeepEqual(got, before) {
		t.Errorf("the genres were worked out again with the library as it was: %v", got)
	}
	// The list handed out is the caller's own.
	list, _ := st.ListMusicGenres(ctx)
	list[0].Name = "Mine"
	if got := names(); !reflect.DeepEqual(got, before) {
		t.Errorf("a caller's change to its list is in the next one: %v", got)
	}
	// A song changes: the library's counter moves, and they are worked out anew.
	if _, err := st.DB().ExecContext(ctx, `UPDATE music_tracks SET title = 'Another' WHERE id = 't1'`); err != nil {
		t.Fatal(err)
	}
	after := names()
	if reflect.DeepEqual(after, before) || !strings.HasPrefix(after[0], "Spoiled ") {
		t.Errorf("the library changed and the genres are as they were: %v", after)
	}
	// An album's genres are named from the same working-out.
	album, err := st.GetMusicAlbum(ctx, "p1", "al1")
	if err != nil || album == nil || len(album.Genres) == 0 || !strings.HasPrefix(album.Genres[0], "Spoiled ") {
		t.Errorf("an album's genres: %+v, %v", album, err)
	}
}

// A playlist says how many songs it has, how long it plays and what its cover is made of.
// The list of a profile's playlists found the two figures in one walk a playlist each,
// and the cover in another over every entry; they come from one walk over all the lists,
// and the cover from a list's first songs.
func TestPlaylistsFiguresAndCovers(t *testing.T) {
	st, ctx, ids := bigMusic(t, 600, 0, 0)
	exec := func(q string, args ...any) {
		t.Helper()
		if _, err := st.DB().ExecContext(ctx, q, args...); err != nil {
			t.Fatalf("%s: %v", q, err)
		}
	}
	// Covers: a song's own, else its album's. The songs of the first album have one
	// picture, and so on.
	exec(`UPDATE music_tracks SET art = 'pic-' || COALESCE(album_id, 'none')`)
	a, err := st.CreateMusicPlaylist(ctx, "p1", "A", []string{ids[1], ids[2], ids[11], ids[1], ids[21], ids[31], ids[41]})
	if err != nil {
		t.Fatal(err)
	}
	b, err := st.CreateMusicPlaylist(ctx, "p1", "B", []string{ids[51]})
	if err != nil {
		t.Fatal(err)
	}
	empty, err := st.CreateMusicPlaylist(ctx, "p1", "Empty", nil)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := st.CreateMusicPlaylist(ctx, "p2", "Theirs", []string{ids[61], ids[62]}); err != nil {
		t.Fatal(err)
	}
	// One of A's songs goes: it is no longer counted, and its picture is no cover.
	exec(`UPDATE music_tracks SET missing_since = 'now' WHERE id = ?`, ids[11])
	lists, err := st.ListMusicPlaylists(ctx, "p1")
	if err != nil || len(lists) != 3 {
		t.Fatalf("%d playlists, %v", len(lists), err)
	}
	byID := map[string]int{}
	for i, l := range lists {
		byID[l.ID] = i
	}
	gotA, gotB, gotEmpty := lists[byID[a.ID]], lists[byID[b.ID]], lists[byID[empty.ID]]
	if gotA.TrackCount != 6 || gotA.DurationMs != 6*200000 {
		t.Errorf("A: %d songs, %d ms", gotA.TrackCount, gotA.DurationMs)
	}
	if want := []string{"pic-al0", "pic-al2", "pic-al3", "pic-al4"}; !reflect.DeepEqual(gotA.Art, want) {
		t.Errorf("A's cover: %v, want %v", gotA.Art, want)
	}
	if gotB.TrackCount != 1 || gotB.DurationMs != 200000 || len(gotB.Art) != 1 {
		t.Errorf("B: %+v", gotB)
	}
	if gotEmpty.TrackCount != 0 || gotEmpty.DurationMs != 0 || gotEmpty.Art == nil || len(gotEmpty.Art) != 0 {
		t.Errorf("an empty playlist: %+v", gotEmpty)
	}
	one, err := st.GetMusicPlaylist(ctx, "p1", a.ID)
	if err != nil || one == nil || one.TrackCount != gotA.TrackCount || one.DurationMs != gotA.DurationMs || !reflect.DeepEqual(one.Art, gotA.Art) {
		t.Errorf("A read by itself: %+v, %v", one, err)
	}
	if entries, err := st.MusicPlaylistEntries(ctx, "p1", a.ID); err != nil || len(entries) != 6 {
		t.Errorf("A's songs: %d, %v", len(entries), err)
	}
	if entries, err := st.MusicPlaylistEntries(ctx, "p2", a.ID); err != nil || entries != nil {
		t.Errorf("A's songs for another profile: %v, %v", entries, err)
	}

	// The cover is made from a list's first songs, not looked for through all of it: a
	// long list of one album's songs, and another album's after them.
	var first, later []string
	for i := 0; i < playlistArtFrom; i++ {
		first = append(first, ids[100+i%9])
	}
	later = append(later, ids[211], ids[221], ids[231])
	long, err := st.CreateMusicPlaylist(ctx, "p1", "Long", append(first[:playlistArtFrom-2:playlistArtFrom-2], ids[201], ids[202]))
	if err != nil {
		t.Fatal(err)
	}
	if _, _, err := st.AddToMusicPlaylist(ctx, "p1", long.ID, later); err != nil {
		t.Fatal(err)
	}
	got, err := st.GetMusicPlaylist(ctx, "p1", long.ID)
	if err != nil || got == nil {
		t.Fatal(err)
	}
	if want := []string{"pic-al10", "pic-al20"}; !reflect.DeepEqual(got.Art, want) || got.TrackCount != playlistArtFrom+3 {
		t.Errorf("a long list's cover: %v, want %v (its first %d songs); %d songs", got.Art, want, playlistArtFrom, got.TrackCount)
	}
}

// One profile's playlists hold only so many songs together: the list of its playlists is
// a look at every entry of them all.
func TestAProfilesPlaylistsHoldOnlySoManySongsTogether(t *testing.T) {
	old := MaxPlaylistEntriesInAll
	MaxPlaylistEntriesInAll = 40
	t.Cleanup(func() { MaxPlaylistEntriesInAll = old })
	st, ctx, ids := bigMusic(t, 30, 0, 0)
	full, err := st.CreateMusicPlaylist(ctx, "p1", "Full", ids[:3])
	if err != nil {
		t.Fatal(err)
	}
	// The profile's other playlists hold all but three of what is left.
	for _, songs := range [][]string{ids[:20], ids[10:24]} {
		if _, err := st.CreateMusicPlaylist(ctx, "p1", "Fill", songs); err != nil {
			t.Fatal(err)
		}
	}
	if n, ok, err := st.AddToMusicPlaylist(ctx, "p1", full.ID, ids[3:6]); err != nil || !ok || n != 3 {
		t.Fatalf("the last three that fit: %d, %v, %v", n, ok, err)
	}
	if _, _, err := st.AddToMusicPlaylist(ctx, "p1", full.ID, ids[6:7]); !errors.Is(err, ErrTooManyPlaylistEntries) {
		t.Errorf("one more than a profile's playlists hold: %v", err)
	}
	if _, err := st.CreateMusicPlaylist(ctx, "p1", "One More", ids[:1]); !errors.Is(err, ErrTooManyPlaylistEntries) {
		t.Errorf("a new playlist with a song, past what they hold: %v", err)
	}
	if lists, err := st.ListMusicPlaylists(ctx, "p1"); err != nil || len(lists) != 3 {
		t.Errorf("the playlist that could not be made is there, or one is gone: %d, %v", len(lists), err)
	}
	// An empty one can still be made, and another profile is not held to this one's count.
	if _, err := st.CreateMusicPlaylist(ctx, "p1", "Empty", nil); err != nil {
		t.Errorf("an empty playlist: %v", err)
	}
	if _, err := st.CreateMusicPlaylist(ctx, "p2", "Theirs", ids[:5]); err != nil {
		t.Errorf("another profile's playlist: %v", err)
	}
	// Songs taken out make room.
	entries, err := st.MusicPlaylistEntries(ctx, "p1", full.ID)
	if err != nil || len(entries) != 6 {
		t.Fatalf("%d entries, %v", len(entries), err)
	}
	if _, err := st.RemoveFromMusicPlaylist(ctx, "p1", full.ID, []int64{entries[0].EntryID}); err != nil {
		t.Fatal(err)
	}
	if n, _, err := st.AddToMusicPlaylist(ctx, "p1", full.ID, ids[6:7]); err != nil || n != 1 {
		t.Errorf("after one was taken out: %d, %v", n, err)
	}
}

// While the library goes on changing (a scan saving songs, a pass measuring them), the
// genres are not worked out anew at every look: each look was a walk over every song's
// genres, and every album's page asks for it. The list says which state of the library
// it is of, so that a client that keeps it asks again; once the working-out is old
// enough, the next look has the library as it is.
func TestGenresAreNotWorkedOutAtEveryLookWhileTheLibraryChanges(t *testing.T) {
	// (As in a library large enough for the working-out to be slow.)
	old := musicGenresGoodFor
	musicGenresGoodFor = func(time.Duration) time.Duration { return time.Hour }
	t.Cleanup(func() { musicGenresGoodFor = old })
	st, ctx, _ := bigMusic(t, 60, 0, 0)
	st.MusicScanning(true)
	defer st.MusicScanning(false)
	first, version, shape, err := st.ListMusicGenresAt(ctx)
	if err != nil || len(first) == 0 {
		t.Fatalf("%d genres, %v", len(first), err)
	}
	if v, s, _ := st.MusicVersions(ctx); v != version || s != shape {
		t.Fatalf("the first list is of state %d/%d, the library is at %d/%d", version, shape, v, s)
	}
	// A scan saves a song of a genre nothing had.
	if _, err := st.DB().ExecContext(ctx, `INSERT INTO music_tracks (id, folder_id, path, size, mtime, identity, title, sort_title, artist, artist_id, added_at, updated_at)
		VALUES ('new', 1, '/m/new.mp3', 1, 1, 'i-new', 'New', 'new', 'Artist 0', 'ar0', 'now', 'now')`); err != nil {
		t.Fatal(err)
	}
	if _, err := st.DB().ExecContext(ctx, `INSERT INTO music_track_genres (track_id, genre_key, genre, position) VALUES ('new', 'zydeco', 'Zydeco', 0)`); err != nil {
		t.Fatal(err)
	}
	now, _, _ := st.MusicVersions(ctx)
	if now == version {
		t.Fatal("the library's counter did not move: this test would prove nothing")
	}
	again, v2, s2, err := st.ListMusicGenresAt(ctx)
	if err != nil || len(again) != len(first) {
		t.Errorf("a look while the library changes worked the genres out anew: %d genres, were %d (%v)", len(again), len(first), err)
	}
	if v2 != version || s2 != shape {
		t.Errorf("the list is the one of state %d/%d and says it is of %d/%d", version, shape, v2, s2)
	}
	// Old enough: the next look has the library as it is, and says so.
	musicGenresGoodFor = func(time.Duration) time.Duration { return 0 }
	fresh, v3, _, err := st.ListMusicGenresAt(ctx)
	if err != nil || len(fresh) != len(first)+1 || v3 != now {
		t.Errorf("after its time: %d genres (were %d), of state %d (the library is at %d), %v", len(fresh), len(first), v3, now, err)
	}
}

// Once no scan is under way, a look has the library as it is, however slow the last
// working-out was: on CI's runner (the race detector) the genres were said as they were
// before a scan for two seconds after it, and the list was that far behind in a library of
// a hundred thousand, for as long as the time ran, after its last change.
func TestGenresAreTheLibrarysOnceNoScanRuns(t *testing.T) {
	during(t, &musicGenresGoodFor, func(time.Duration) time.Duration { return time.Hour })
	st, ctx, _ := bigMusic(t, 60, 0, 0)
	first, _, _, err := st.ListMusicGenresAt(ctx)
	if err != nil || len(first) == 0 {
		t.Fatalf("%d genres, %v", len(first), err)
	}
	if _, err := st.DB().ExecContext(ctx, `INSERT INTO music_tracks (id, folder_id, path, size, mtime, identity, title, sort_title, artist, artist_id, added_at, updated_at)
		VALUES ('new', 1, '/m/new.mp3', 1, 1, 'i-new', 'New', 'new', 'Artist 0', 'ar0', 'now', 'now')`); err != nil {
		t.Fatal(err)
	}
	if _, err := st.DB().ExecContext(ctx, `INSERT INTO music_track_genres (track_id, genre_key, genre, position) VALUES ('new', 'zydeco', 'Zydeco', 0)`); err != nil {
		t.Fatal(err)
	}
	now, _, _ := st.MusicVersions(ctx)
	fresh, v, _, err := st.ListMusicGenresAt(ctx)
	if err != nil || len(fresh) != len(first)+1 || v != now {
		t.Errorf("no scan runs: %d genres (were %d), of state %d (the library is at %d), %v", len(fresh), len(first), v, now, err)
	}
}

// A pass that measures the songs moves the library's version and not its shape: the
// genres are not worked out again for it (it runs for hours in a large library, and every
// album's page names its genres from the list), and the list says it is of the library as
// it is, so that a client does not ask again for nothing.
func TestGenresAreNotWorkedOutForWhatAMeasuringPassChanges(t *testing.T) {
	st, ctx, _ := bigMusic(t, 60, 0, 0)
	if _, _, _, err := st.ListMusicGenresAt(ctx); err != nil {
		t.Fatal(err)
	}
	st.genreMu.Lock()
	was := st.genres.at
	st.genreMu.Unlock()
	if _, err := st.DB().ExecContext(ctx, `UPDATE music_tracks SET loudness = -9.5 WHERE id = (SELECT MIN(id) FROM music_tracks)`); err != nil {
		t.Fatal(err)
	}
	version, shape, _ := st.MusicVersions(ctx)
	_, v, sh, err := st.ListMusicGenresAt(ctx)
	if err != nil || v != version || sh != shape {
		t.Fatalf("the list says %d/%d, the library is at %d/%d (%v)", v, sh, version, shape, err)
	}
	st.genreMu.Lock()
	again := st.genres.at
	st.genreMu.Unlock()
	if !again.Equal(was) {
		t.Error("the genres were worked out again for a song's measured loudness")
	}
}

// How long a working-out is good for goes by what it cost: a quick one (a library of
// thousands) is done at every look, a slow one at most a hundredth of the time.
func TestGenresGoodForWhatTheyCost(t *testing.T) {
	for took, want := range map[time.Duration]time.Duration{
		0:                      0,
		3 * time.Millisecond:   0,
		19 * time.Millisecond:  0,
		20 * time.Millisecond:  2 * time.Second,
		350 * time.Millisecond: 35 * time.Second,
	} {
		if got := musicGenresGoodFor(took); got != want {
			t.Errorf("a working-out of %v is good for %v, want %v", took, got, want)
		}
	}
}

// A profile keeps so much imported history and no more: a client could send entries
// without end.
func TestMusicImportedHasALimit(t *testing.T) {
	during(t, &MaxMusicImported, 3)
	st, ctx, _ := bigMusic(t, 10, 0, 0)
	at := time.Date(2024, 3, 1, 12, 0, 0, 0, time.UTC)
	entries := func(n int) []MusicImportedEntry {
		var out []MusicImportedEntry
		for i := 0; i < n; i++ {
			out = append(out, MusicImportedEntry{Service: "music", Video: "aaaaaaaaaaa", Title: "T", Artist: "A", At: at})
			at = at.Add(time.Minute)
		}
		return out
	}
	first := entries(2)
	if n, err := st.SaveMusicImported(ctx, "p1", first); err != nil || n != 2 {
		t.Fatalf("two entries: %d, %v", n, err)
	}
	// The same file again with one entry more: what is kept already does not count twice.
	if n, err := st.SaveMusicImported(ctx, "p1", append(first, entries(1)...)); err != nil || n != 1 {
		t.Errorf("sent again with one more, at the limit: %d, %v", n, err)
	}
	if _, err := st.SaveMusicImported(ctx, "p1", entries(1)); !errors.Is(err, ErrImportedFull) {
		t.Errorf("past the limit: %v", err)
	}
	if n, err := st.SaveMusicImported(ctx, "p2", entries(3)); err != nil || n != 3 {
		t.Errorf("another profile's own: %d, %v", n, err)
	}
}

// Two imports at once cannot take a profile past its limit between them: each piece looks
// at what is kept once it is in.
func TestMusicImportedLimitHoldsForTwoAtOnce(t *testing.T) {
	during(t, &MaxMusicImported, 300)
	st, ctx, _ := bigMusic(t, 10, 0, 0)
	batch := func(from int) []MusicImportedEntry {
		var out []MusicImportedEntry
		for i := 0; i < 200; i++ {
			out = append(out, MusicImportedEntry{Service: "music", Video: "aaaaaaaaaaa", Title: "T", Artist: "A", At: time.Date(2024, 3, 1, 0, from+i, 0, 0, time.UTC)})
		}
		return out
	}
	var wg sync.WaitGroup
	for _, from := range []int{0, 1000} {
		wg.Add(1)
		go func() {
			defer wg.Done()
			_, _ = st.SaveMusicImported(ctx, "p1", batch(from))
		}()
	}
	wg.Wait()
	if sum, err := st.MusicImportSummaryOf(ctx, "p1", 1); err != nil || sum.Entries > 300 {
		t.Errorf("kept after two imports at once: %d (the limit is 300), %v", sum.Entries, err)
	}
}

// A settling that comes after its entry went (the import was taken back meanwhile) counts
// nothing: its listen would be one that nothing could take back.
func TestAnImportedListenOfAnEntryThatWentIsNotCounted(t *testing.T) {
	st, ctx, ids := bigMusic(t, 10, 0, 0)
	logged, _ := st.MusicPlayCount(ctx, "p1", ids[0])
	e := MusicImportedEntry{Service: "music", Video: "aaaaaaaaaaa", Title: "T", Artist: "A", At: time.Date(2024, 3, 1, 12, 0, 0, 0, time.UTC), TrackID: ids[0], Outcome: ImportedListen}
	if n, err := st.SettleMusicImported(ctx, "p1", []MusicImportedEntry{e}); err != nil || n != 0 {
		t.Errorf("settled an entry that is not there: %d listens, %v", n, err)
	}
	if n, _ := st.MusicPlayCount(ctx, "p1", ids[0]); n != logged {
		t.Errorf("listens in the log: %d, were %d", n, logged)
	}
}

// A listen an entry counted is taken back when the entry is no longer one (the profile no
// longer counts the main site's songs), the count with it.
func TestAnImportedListenThatIsNoLongerOneGoes(t *testing.T) {
	st, ctx, ids := bigMusic(t, 10, 0, 0)
	before, _ := st.GetMusicTrack(ctx, "p1", ids[0])
	e := MusicImportedEntry{Service: "video", Video: "aaaaaaaaaaa", Title: "T", Artist: "A", At: time.Date(2024, 3, 1, 12, 0, 0, 0, time.UTC)}
	if _, err := st.SaveMusicImported(ctx, "p1", []MusicImportedEntry{e}); err != nil {
		t.Fatal(err)
	}
	e.TrackID, e.Outcome = ids[0], ImportedListen
	if n, err := st.SettleMusicImported(ctx, "p1", []MusicImportedEntry{e}); err != nil || n != 1 {
		t.Fatalf("counted: %d, %v", n, err)
	}
	e.WasTrack, e.WasOutcome, e.Outcome = ids[0], ImportedListen, ImportedOther
	if _, err := st.SettleMusicImported(ctx, "p1", []MusicImportedEntry{e}); err != nil {
		t.Fatal(err)
	}
	if after, _ := st.GetMusicTrack(ctx, "p1", ids[0]); after.PlayCount != before.PlayCount {
		t.Errorf("the song's count: %d, was %d before the listen", after.PlayCount, before.PlayCount)
	}
	if sum, _ := st.MusicImportSummaryOf(ctx, "p1", 1); sum.Listens != 0 || sum.Other != 1 {
		t.Errorf("the summary: %+v", sum)
	}
}

// An imported entry settled as a listen twice (two matchings at once; a song that went and
// came back) is one listen: its time, to the second, names it.
func TestAnImportedListenIsCountedOnce(t *testing.T) {
	st, ctx, ids := bigMusic(t, 10, 0, 0)
	at := time.Date(2024, 3, 1, 12, 0, 0, 500_000_000, time.UTC)
	e := MusicImportedEntry{Service: "music", Video: "aaaaaaaaaaa", Title: "T", Artist: "A", At: at}
	if _, err := st.SaveMusicImported(ctx, "p1", []MusicImportedEntry{e}); err != nil {
		t.Fatal(err)
	}
	e.TrackID, e.Outcome = ids[0], ImportedListen
	before, err := st.GetMusicTrack(ctx, "p1", ids[0])
	if err != nil {
		t.Fatal(err)
	}
	logged, _ := st.MusicPlayCount(ctx, "p1", ids[0])
	for i, want := range []int{1, 0} {
		if n, err := st.SettleMusicImported(ctx, "p1", []MusicImportedEntry{e}); err != nil || n != want {
			t.Errorf("settled the %d. time: %d listens, %v (want %d)", i+1, n, err, want)
		}
	}
	if n, _ := st.MusicPlayCount(ctx, "p1", ids[0]); n != logged+1 {
		t.Errorf("listens in the log: %d, were %d", n, logged)
	}
	if tr, err := st.GetMusicTrack(ctx, "p1", ids[0]); err != nil || tr.PlayCount != before.PlayCount+1 {
		t.Errorf("the song's count: %d, was %d (%v)", tr.PlayCount, before.PlayCount, err)
	}
}
