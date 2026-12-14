package store

import (
	"context"
	"database/sql"
	"fmt"
	"os"
	"strconv"
	"testing"
	"time"
)

// bigMusic fills a new database with a made-up library: songs songs, a tenth as many
// albums and artists (every fifth song credits a guest), a genre a song, and a profile
// "p1" that has played every other song and likes every twentieth. With lists > 0 the
// profile also has that many playlists of entries songs each.
func bigMusic(t *testing.T, songs, lists, entries int) (*Store, context.Context, []string) {
	t.Helper()
	st, _, ctx := openTest(t)
	return st, ctx, bigMusicInto(t, st, ctx, songs, lists, entries)
}

// bigMusicInto is bigMusic's library put into st (the mixed load fills a file it keeps).
func bigMusicInto(t testing.TB, st *Store, ctx context.Context, songs, lists, entries int) []string {
	t.Helper()
	tx, err := st.DB().BeginTx(ctx, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer tx.Rollback()
	exec := func(q string, args ...any) {
		t.Helper()
		if _, err := tx.ExecContext(ctx, q, args...); err != nil {
			t.Fatalf("%s: %v", q, err)
		}
	}
	prep := func(q string) *sql.Stmt {
		t.Helper()
		s, err := tx.PrepareContext(ctx, q)
		if err != nil {
			t.Fatalf("%s: %v", q, err)
		}
		return s
	}
	now := "2026-12-01T00:00:00.000Z"
	exec(`INSERT INTO users (id, name, password_hash, created_at) VALUES ('u1', 'one', 'x', ?), ('u2', 'two', 'x', ?)`, now, now)
	exec(`INSERT INTO profiles (id, user_id, name, is_default, created_at) VALUES ('p1', 'u1', 'P1', 1, ?), ('p2', 'u2', 'P2', 1, ?)`, now, now)
	exec(`INSERT INTO music_folders (id, name, root, created_at) VALUES (1, 'M', '/m', ?)`, now)
	groups := max(songs/10, 1)
	artist := prep(`INSERT INTO music_artists (id, name_key, name, sort_name, created_at) VALUES (?, ?, ?, ?, ?)`)
	album := prep(`INSERT INTO music_albums (id, album_key, title, sort_title, artist_id, artist, track_count, duration_ms, added_at, created_at) VALUES (?, ?, ?, ?, ?, ?, 10, 2000000, ?, ?)`)
	for i := 0; i < groups; i++ {
		n := strconv.Itoa(i)
		if _, err := artist.ExecContext(ctx, "ar"+n, "artist "+n, "Artist "+n, fmt.Sprintf("artist %06d", i), now); err != nil {
			t.Fatal(err)
		}
		if _, err := album.ExecContext(ctx, "al"+n, "artist "+n+"\x1falbum "+n, "Album "+n, fmt.Sprintf("album %06d", i), "ar"+n, "Artist "+n, now, now); err != nil {
			t.Fatal(err)
		}
	}
	genres := []string{"Rock", "Pop", "Hip-Hop", "Hip Hop", "Jazz", "Metal", "Classical", "Electronic", "Folk", "R&B"}
	track := prep(`INSERT INTO music_tracks (id, folder_id, path, size, mtime, identity, title, sort_title, artist, artist_id, album_id, album, album_artist,
		disc, track, year, genres, duration_ms, search, added_at, updated_at) VALUES (?, 1, ?, ?, 1, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?, ?, 200000, ?, ?, ?)`)
	credit := prep(`INSERT INTO music_track_artists (track_id, artist_id, position) VALUES (?, ?, ?)`)
	genre := prep(`INSERT INTO music_track_genres (track_id, genre_key, genre, position) VALUES (?, ?, ?, 0)`)
	heard := prep(`INSERT INTO music_user_data (scope_id, kind, ref_id, play_count, last_played_at, is_favorite, favorited_at) VALUES ('p1', 'track', ?, ?, ?, ?, ?)`)
	ids := make([]string, songs)
	for i := 0; i < songs; i++ {
		id, g := "t"+strconv.Itoa(i), i/10
		ids[i] = id
		n, mixed := strconv.Itoa(g), (i*7919)%songs
		var albumID any = "al" + n
		if i%37 == 0 {
			albumID = nil
		}
		name := genres[(i*31)%len(genres)]
		added := fmt.Sprintf("2026-%02d-%02dT00:00:%02d.000Z", i%11+1, i%28+1, i%60)
		if _, err := track.ExecContext(ctx, id, "/m/"+strconv.Itoa(i)+".mp3", 1000+i, "id"+strconv.Itoa(i), "Title "+strconv.Itoa(mixed), fmt.Sprintf("title %06d", mixed),
			"Artist "+n, "ar"+n, albumID, "Album "+n, "Artist "+n, i%10+1, 1990+i%35, `["`+name+`"]`, "title "+strconv.Itoa(mixed)+" artist "+n+" album "+n, added, now); err != nil {
			t.Fatal(err)
		}
		if _, err := credit.ExecContext(ctx, id, "ar"+n, 0); err != nil {
			t.Fatal(err)
		}
		if i%5 == 0 {
			if _, err := credit.ExecContext(ctx, id, "ar"+strconv.Itoa((g*31+7)%groups), 1); err != nil && groups > 1 {
				// (the guest can be the lead in a tiny library: one credit is enough)
				_ = err
			}
		}
		if _, err := genre.ExecContext(ctx, id, GenreKey(name), name); err != nil {
			t.Fatal(err)
		}
		if i%2 == 0 {
			liked, at := 0, any(nil)
			if i%20 == 0 {
				liked, at = 1, now
			}
			if _, err := heard.ExecContext(ctx, id, i%50+1, fmt.Sprintf("2026-11-%02dT10:00:00.000Z", i%28+1), liked, at); err != nil {
				t.Fatal(err)
			}
		}
	}
	exec(`UPDATE music_tracks SET missing_since = ? WHERE rowid % 100 = 0`, now)
	list := prep(`INSERT INTO music_playlists (id, scope_id, name, created_at, updated_at) VALUES (?, 'p1', ?, ?, ?)`)
	entry := prep(`INSERT INTO music_playlist_tracks (playlist_id, track_id, position, added_at) VALUES (?, ?, ?, ?)`)
	for l := 0; l < lists; l++ {
		id := "pl" + strconv.Itoa(l)
		if _, err := list.ExecContext(ctx, id, "List "+strconv.Itoa(l), now, now); err != nil {
			t.Fatal(err)
		}
		for e := 0; e < entries; e++ {
			if _, err := entry.ExecContext(ctx, id, ids[(e*7+l*13)%songs], e, now); err != nil {
				t.Fatal(err)
			}
		}
	}
	if err := tx.Commit(); err != nil {
		t.Fatal(err)
	}
	if _, err := st.DB().ExecContext(ctx, `ANALYZE`); err != nil {
		t.Fatal(err)
	}
	return ids
}

// TestBigMusicLibrary says how long the music pages' questions take in a library of a
// hundred thousand songs (and with as many playlist entries as a profile may have). It measures and
// prints; it is not run unless asked for:
//
//	ROXY_BIG_MUSIC=1 go test ./internal/store -run BigMusicLibrary -v
func TestBigMusicLibrary(t *testing.T) {
	if os.Getenv("ROXY_BIG_MUSIC") == "" {
		t.Skip("set ROXY_BIG_MUSIC=1 to time the music queries in a large library")
	}
	st, ctx, ids := bigMusic(t, 100000, MaxPlaylistEntriesInAll/MaxPlaylistEntries, MaxPlaylistEntries)
	timed := func(what string, f func() error) {
		t.Helper()
		best := time.Duration(0)
		for i := 0; i < 3; i++ {
			start := time.Now()
			if err := f(); err != nil {
				t.Fatalf("%s: %v", what, err)
			}
			if d := time.Since(start); i == 0 || d < best {
				best = d
			}
		}
		t.Logf("%-46s %8.1f ms", what, float64(best.Microseconds())/1000)
	}
	for _, scope := range []string{"p1", "p2"} {
		t.Logf("--- profile %s", scope)
		timed("one album", func() error { _, err := st.GetMusicAlbum(ctx, scope, "al5000"); return err })
		timed("one artist", func() error { _, err := st.GetMusicArtist(ctx, scope, "ar5000"); return err })
		timed("one song", func() error { _, err := st.GetMusicTrack(ctx, scope, ids[5000]); return err })
		for _, sort := range []string{"title", "plays", "random"} {
			for _, offset := range []int{0, 50000, 90000} {
				timed(fmt.Sprintf("songs by %s, 1000 from %d", sort, offset), func() error {
					_, _, err := st.ListMusicTracks(ctx, scope, MusicTrackQuery{Sort: sort, Seed: 7, Limit: 1000, Offset: offset})
					return err
				})
			}
		}
		for _, sort := range []string{"title", "plays"} {
			timed("albums by "+sort+", 100 from 0", func() error {
				_, _, err := st.ListMusicAlbums(ctx, scope, MusicAlbumQuery{Sort: sort, Limit: 100})
				return err
			})
			timed("albums by "+sort+", 1000 from 8000", func() error {
				_, _, err := st.ListMusicAlbums(ctx, scope, MusicAlbumQuery{Sort: sort, Limit: 1000, Offset: 8000})
				return err
			})
		}
		for _, sort := range []string{"name", "plays"} {
			timed("artists by "+sort+", 100 from 0", func() error {
				_, _, err := st.ListMusicArtists(ctx, scope, MusicArtistQuery{Sort: sort, Limit: 100})
				return err
			})
			timed("artists by "+sort+", 1000 from 8000", func() error {
				_, _, err := st.ListMusicArtists(ctx, scope, MusicArtistQuery{Sort: sort, Limit: 1000, Offset: 8000})
				return err
			})
		}
		timed("genres", func() error { _, err := st.ListMusicGenres(ctx); return err })
		timed("playlists", func() error { _, err := st.ListMusicPlaylists(ctx, scope); return err })
		timed("one playlist", func() error { _, err := st.GetMusicPlaylist(ctx, scope, "pl7"); return err })
		timed("one playlist's songs", func() error { _, err := st.MusicPlaylistEntries(ctx, scope, "pl7"); return err })
	}
}
