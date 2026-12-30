package store

import (
	"context"
	"database/sql"
	"errors"
	"time"
)

// MusicVersion counts every change to the songs, albums and artists (migration 0056): a
// client that kept a list compares it to know whether the list is still the library, and
// a list read in pages compares it between pages to know they were read from one state.
// What a profile noted (favourites, plays, playlists) does not move it: MusicMarksVersion.
func (s *Store) MusicVersion(ctx context.Context) (int64, error) {
	var n int64
	err := queryRowSQL(ctx, s.db, `SELECT n FROM music_version WHERE id = 1`).Scan(&n)
	return n, err
}

// MusicShape counts every change to which songs, albums and artists there are and to what
// chooses and orders them in a list: all that MusicVersion counts but what is filled in
// later about a row (a picture, a loudness, lyrics found online). A list read in pages
// compares it between pages; it stands still while a library is being measured.
func (s *Store) MusicShape(ctx context.Context) (int64, error) {
	var n int64
	err := queryRowSQL(ctx, s.db, `SELECT shape FROM music_version WHERE id = 1`).Scan(&n)
	return n, err
}

// MusicVersions is MusicVersion and MusicShape read together.
func (s *Store) MusicVersions(ctx context.Context) (version, shape int64, err error) {
	err = queryRowSQL(ctx, s.db, `SELECT n, shape FROM music_version WHERE id = 1`).Scan(&version, &shape)
	return
}

// MusicMarksVersion counts every change to what one profile noted about the music: its
// favourites, its plays, its playlists and what is in them. 0 for a profile that noted
// nothing yet.
func (s *Store) MusicMarksVersion(ctx context.Context, scope string) (int64, error) {
	var n int64
	err := queryRowSQL(ctx, s.db, `SELECT n FROM music_marks_version WHERE scope_id = ?`, scope).Scan(&n)
	if errors.Is(err, sql.ErrNoRows) {
		return 0, nil
	}
	return n, err
}

// MusicPresent reports whether a track, album or artist is there to be shown: a song
// whose file is there, an album or an artist with such a song. (A song whose file went
// is kept, hidden, for a while; an album or artist can be left with nothing but those.)
func (s *Store) MusicPresent(ctx context.Context, kind, id string) (bool, error) {
	const present = `t.missing_since IS NULL`
	q := map[string]SQL{
		"track": `SELECT COUNT(*) FROM music_tracks t WHERE t.id = ? AND ` + present,
		"album": `SELECT COUNT(*) FROM music_albums al WHERE al.id = ?
			AND EXISTS (SELECT 1 FROM music_tracks t WHERE t.album_id = al.id AND ` + present + `)`,
		"artist": `SELECT COUNT(*) FROM music_artists ar WHERE ar.id = ? AND (
			EXISTS (SELECT 1 FROM music_tracks t WHERE t.artist_id = ar.id AND ` + present + `)
			OR EXISTS (SELECT 1 FROM music_track_artists ta JOIN music_tracks t ON t.id = ta.track_id WHERE ta.artist_id = ar.id AND ` + present + `)
			-- One who only is an album's artist ("Various Artists") has a page, with a heart on it.
			OR EXISTS (SELECT 1 FROM music_albums al JOIN music_tracks t ON t.album_id = al.id WHERE al.artist_id = ar.id AND ` + present + `))`,
	}[kind]
	if q == "" {
		return false, nil
	}
	var n int
	err := queryRowSQL(ctx, s.db, q, id).Scan(&n)
	return n > 0, err
}

// CarryMusicMarks moves what profiles noted about an album or an artist to the one its
// songs now belong to. moves is what a scan saw: for an old album (or artist) id, the ids
// its songs were given instead. A mark is carried only when the answer is plain: the old
// one has no song left (it is about to be removed from the catalog) and all of its songs
// that were read went to one and the same new one. An album retagged under a corrected
// name, or an artist whose name was respelled, keeps its favourite mark that way; before,
// the mark stayed with an id nothing has any more.
//
// kind is "album" or "artist". Call it before RefreshMusicCatalog, which removes what no
// song names. (The scan calls CarryPendingMusicMarks, which reads the moves that were
// written down with the songs.)
func (s *Store) CarryMusicMarks(ctx context.Context, kind string, moves map[string]map[string]bool) error {
	return s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		return carryMusicMarks(ctx, tx, kind, moves)
	})
}

// carryMusicMarks is CarryMusicMarks inside a transaction that is open.
func carryMusicMarks(ctx context.Context, tx *sql.Tx, kind string, moves map[string]map[string]bool) error {
	if len(moves) == 0 {
		return nil
	}
	// Whether anything that is there is left under the old id: for an album, a song; for
	// an artist, a song they lead or are credited on. A song whose file went (kept hidden
	// for a while) does not hold the mark back: with one such song the mark of a renamed
	// album stayed on the old id, which lists nothing, and was lost when the row was purged.
	left := map[string]SQL{
		"album": `SELECT (SELECT COUNT(*) FROM music_tracks WHERE album_id = ?1 AND missing_since IS NULL)`,
		"artist": `SELECT (SELECT COUNT(*) FROM music_tracks WHERE artist_id = ?1 AND missing_since IS NULL)
			+ (SELECT COUNT(*) FROM music_track_artists ta JOIN music_tracks t ON t.id = ta.track_id WHERE ta.artist_id = ?1 AND t.missing_since IS NULL)`,
	}[kind]
	table := map[string]SQL{"album": "music_albums", "artist": "music_artists"}[kind]
	if left == "" {
		return errors.New("marks are carried for albums and artists")
	}
	for from, heirs := range moves {
		if len(heirs) != 1 {
			continue // its songs went more than one way: nobody can say which is "it"
		}
		var to string
		for id := range heirs {
			to = id
		}
		if to == "" || to == from {
			continue
		}
		var n, there int
		if err := queryRowSQL(ctx, tx, left, from).Scan(&n); err != nil {
			return err
		}
		if n > 0 {
			continue // some of its songs are still its own
		}
		if err := queryRowSQL(ctx, tx, `SELECT COUNT(*) FROM `+table+` WHERE id = ?`, to).Scan(&there); err != nil {
			return err
		}
		if there == 0 {
			continue
		}
		if _, err := execSQL(ctx, tx, `INSERT INTO music_user_data (scope_id, kind, ref_id, play_count, last_played_at, is_favorite, favorited_at)
			SELECT scope_id, kind, ?, play_count, last_played_at, is_favorite, favorited_at FROM music_user_data WHERE kind = ? AND ref_id = ?
			ON CONFLICT(scope_id, kind, ref_id) DO UPDATE SET
				play_count = music_user_data.play_count + excluded.play_count,
				last_played_at = CASE WHEN excluded.last_played_at IS NULL OR music_user_data.last_played_at > excluded.last_played_at
					THEN music_user_data.last_played_at ELSE excluded.last_played_at END,
				is_favorite = MAX(music_user_data.is_favorite, excluded.is_favorite),
				favorited_at = COALESCE(music_user_data.favorited_at, excluded.favorited_at)`, to, kind, from); err != nil {
			return err
		}
		if _, err := execSQL(ctx, tx, `DELETE FROM music_user_data WHERE kind = ? AND ref_id = ?`, kind, from); err != nil {
			return err
		}
	}
	return nil
}

// MusicRadioRow is what a radio goes by of one song (music.RadioSong).
type MusicRadioRow struct {
	ID       string
	ArtistID string
	AlbumID  string // "" for none
	Year     int
	Genres   []string // their keys
	Credits  []string // everyone credited, the lead artist too
}

// MusicRadioRows lists every song that is there with its lead artist, album, year, genres
// and credits: three passes over the tables, not one question a song.
func (s *Store) MusicRadioRows(ctx context.Context) ([]MusicRadioRow, error) {
	var out []MusicRadioRow
	at := map[string]int{}
	if err := each(ctx, s.db, func(rows row) error {
		var r MusicRadioRow
		if err := rows.Scan(&r.ID, &r.ArtistID, &r.AlbumID, &r.Year); err != nil {
			return err
		}
		at[r.ID] = len(out)
		out = append(out, r)
		return nil
	}, `SELECT id, artist_id, COALESCE(album_id, ''), year FROM music_tracks WHERE missing_since IS NULL ORDER BY id`); err != nil {
		return nil, err
	}
	// Err, not Close: a read that was cut short (its asker left, the disk failed) ends the
	// loop like the last row does, and Close says nothing of it. Half a library was
	// handed back as the whole, and kept as the radio's pool until the library changed.

	for _, pass := range []struct {
		query SQL
		add   func(r *MusicRadioRow, v string)
	}{
		{`SELECT track_id, genre_key FROM music_track_genres ORDER BY track_id, position`, func(r *MusicRadioRow, v string) { r.Genres = append(r.Genres, v) }},
		{`SELECT track_id, artist_id FROM music_track_artists ORDER BY track_id, position`, func(r *MusicRadioRow, v string) { r.Credits = append(r.Credits, v) }},
	} {
		if err := each(ctx, s.db, func(rows row) error {
			var id, v string
			if err := rows.Scan(&id, &v); err != nil {
				return err
			}
			if i, ok := at[id]; ok { // (a hidden song's genres and credits are still in their tables)
				pass.add(&out[i], v)
			}
			return nil
		}, pass.query); err != nil {
			return nil, err
		}
	}
	return out, nil
}

// MusicPlayed is how often a profile listened to a song, and when last.
type MusicPlayed struct {
	Plays  int
	LastAt time.Time
}

// MusicPlayedBy is every song a profile listened to.
func (s *Store) MusicPlayedBy(ctx context.Context, scope string) (map[string]MusicPlayed, error) {
	out := map[string]MusicPlayed{}
	if err := each(ctx, s.db, func(r row) error {
		var id string
		var p MusicPlayed
		if err := r.Scan(&id, &p.Plays, timeOf(&p.LastAt)); err != nil {
			return err
		}
		out[id] = p
		return nil
	}, `SELECT ref_id, play_count, COALESCE(last_played_at, '') FROM music_user_data WHERE scope_id = ? AND kind = 'track' AND play_count > 0`, scope); err != nil {
		return nil, err
	}
	return out, nil
}

// MusicPlay is one listen of the log: when, and which song.
type MusicPlay struct {
	At      time.Time
	TrackID string
	// Reported is the time the player gave for it, as it gave it (what tells two reports of
	// one listen from two listens); with At and TrackID it names the row.
	Reported int64
}

// MusicPlaysQuery pages through a profile's listens, the latest first.
type MusicPlaysQuery struct {
	Limit int
	// Before: only listens that come after this one in the list (earlier in time); the
	// zero value starts at the latest.
	Before MusicPlay
	// Since: only listens at or after this time (zero: all of them).
	Since time.Time
	// TrackID: only the listens of one song.
	TrackID string
}

// ListMusicPlays reads a page of a profile's listening log, the latest listen first,
// and says whether there are more after it. Listens of songs whose files went are left
// out (and come back with the file, as the songs do).
//
// The list is read by place, not by count: "after this listen", so that listens made
// while it is being read (which arrive at its head) do not shift the pages.
func (s *Store) ListMusicPlays(ctx context.Context, scope string, q MusicPlaysQuery) (plays []MusicPlay, more bool, err error) {
	where := []SQL{`p.scope_id = ?`, `t.missing_since IS NULL`}
	args := []any{scope}
	if !q.Before.At.IsZero() {
		where = append(where, `(p.played_at, p.reported, p.track_id) < (?, ?, ?)`)
		args = append(args, q.Before.At.UTC().Format(TimeFormat), q.Before.Reported, q.Before.TrackID)
	}
	if !q.Since.IsZero() {
		where = append(where, `p.played_at >= ?`)
		args = append(args, q.Since.UTC().Format(TimeFormat))
	}
	if q.TrackID != "" {
		where = append(where, `p.track_id = ?`)
		args = append(args, q.TrackID)
	}
	limit := q.Limit
	if limit <= 0 {
		limit = 100
	}
	args = append(args, limit+1)

	if err := each(ctx, s.db, func(rows row) error {
		var at string
		var p MusicPlay
		if err := rows.Scan(&at, &p.Reported, &p.TrackID); err != nil {
			return err
		}
		if p.At, err = time.Parse(TimeFormat, at); err != nil {
			return err
		}
		plays = append(plays, p)
		return nil
	}, `SELECT p.played_at, p.reported, p.track_id FROM music_plays p JOIN music_tracks t ON t.id = p.track_id
		WHERE `+joinSQL(where, " AND ")+` ORDER BY p.played_at DESC, p.reported DESC, p.track_id DESC LIMIT ?`, args...); err != nil {
		return nil, false, err
	}

	if len(plays) > limit {
		plays, more = plays[:limit], true
	}
	return plays, more, nil
}

// endRows closes rows that were read to their end and says whether that was their end:
// what stopped the reading, if something did. rows.Close alone answers nil for a read
// that a cancelled context or a failing disk cut short.
func endRows(rows *sql.Rows) error {
	err := rows.Err()
	if cerr := rows.Close(); err == nil {
		err = cerr
	}
	return err
}

// pendingMovesKept is how long a move that could not be settled is kept: an album that
// goes on holding songs of its own never is.
const pendingMovesKept = 30 * 24 * time.Hour

// CarryPendingMusicMarks carries the marks of the albums and artists whose songs were
// given others (CarryMusicMarks), from the moves SaveMusicTrack wrote down, and lets go
// of the moves that are settled: an old one with nothing left under it has been carried
// (or its songs went several ways, and nobody can say which is "it"). Moves of an album
// that still holds songs wait: the rest of its songs may be read at a later pass. Call
// it before RefreshMusicCatalog.
func (s *Store) CarryPendingMusicMarks(ctx context.Context) error {
	// One transaction: the marks carried and the moves let go of together, or neither.
	return s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		moves := map[string]map[string]map[string]bool{"album": {}, "artist": {}}
		if err := each(ctx, tx, func(rows row) error {
			var kind, from, to string
			if err := rows.Scan(&kind, &from, &to); err != nil {
				return err
			}
			if moves[kind] == nil {
				return nil
			}
			if moves[kind][from] == nil {
				moves[kind][from] = map[string]bool{}
			}
			moves[kind][from][to] = true
			return nil
		}, `SELECT kind, from_id, to_id FROM music_pending_moves`); err != nil {
			return err
		}

		if len(moves["album"])+len(moves["artist"]) == 0 {
			return nil
		}
		for _, kind := range []string{"album", "artist"} {
			if err := carryMusicMarks(ctx, tx, kind, moves[kind]); err != nil {
				return err
			}
		}
		for _, q := range []SQL{
			`DELETE FROM music_pending_moves WHERE kind = 'album'
				AND NOT EXISTS (SELECT 1 FROM music_tracks t WHERE t.album_id = music_pending_moves.from_id AND t.missing_since IS NULL)`,
			`DELETE FROM music_pending_moves WHERE kind = 'artist'
				AND NOT EXISTS (SELECT 1 FROM music_tracks t WHERE t.artist_id = music_pending_moves.from_id AND t.missing_since IS NULL)
				AND NOT EXISTS (SELECT 1 FROM music_track_artists ta JOIN music_tracks t ON t.id = ta.track_id
					WHERE ta.artist_id = music_pending_moves.from_id AND t.missing_since IS NULL)`,
		} {
			if _, err := execSQL(ctx, tx, q); err != nil {
				return err
			}
		}
		_, err := execSQL(ctx, tx, `DELETE FROM music_pending_moves WHERE noted_at < ?`, time.Now().Add(-pendingMovesKept).UTC().Format(TimeFormat))
		return err
	})
}
