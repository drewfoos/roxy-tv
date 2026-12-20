package store

import (
	"context"
	"database/sql"
	"encoding/json"
	"fmt"
	"time"
)

// Music Discover (migration 0072): the songs a profile asked a music source for
// (music_gets), what it does not want suggested (music_discover_hidden), and what the
// source said of the songs an imported history names (music_source_songs). What is
// suggested, and the talking to the source, are the musicdiscover package's.

// The states of a get (music_gets.state).
const (
	GetQueued   = "queued"   // asked for: the source has it waiting, or has not been told yet
	GetFetching = "fetching" // the source is fetching it
	GetLater    = "later"    // the source is holding back until RetryAt
	GetDone     = "done"     // it arrived: TrackID is the song
	GetFailed   = "failed"   // Reason says why, in a word
	GetFound    = "found"    // the library came to have it another way: TrackID is the song
	GetGone     = "gone"     // the profile took it off its list
)

// getsUnderWay are the states of a get that is still to end, as SQL.
const getsUnderWay SQL = `('queued', 'fetching', 'later')`

// MusicGetUnderWay reports whether a get in this state is still to end.
func MusicGetUnderWay(state string) bool {
	return state == GetQueued || state == GetFetching || state == GetLater
}

// MusicGet is one song a profile asked a music source for.
type MusicGet struct {
	ID      string
	Scope   string
	Ref     string // the source's name for the song
	SongKey string // which song it is, whoever names it
	Title   string
	Artist  string
	Album   string
	Seconds int
	Art     string // the source's key of its picture
	State   string
	FetchID string // the source's name for the fetch ("" until it took it)
	Reason  string
	Message string
	RetryAt *time.Time
	TrackID string
	// CreatedAt, UpdatedAt: when it was asked for, and when its state last changed.
	CreatedAt, UpdatedAt time.Time
}

const musicGetColumns SQL = `id, scope_id, ref, song_key, title, artist, album, seconds, art, state, fetch_id, reason, message, retry_at, track_id, created_at, updated_at`

func scanMusicGet(r row) (g MusicGet, err error) {
	return g, r.Scan(&g.ID, &g.Scope, &g.Ref, &g.SongKey, &g.Title, &g.Artist, &g.Album, &g.Seconds, &g.Art, &g.State, &g.FetchID,
		&g.Reason, &g.Message, timeOrNone(&g.RetryAt), text(&g.TrackID), timeOf(&g.CreatedAt), timeOf(&g.UpdatedAt))
}

// TooManyGets is CreateMusicGet's refusal: the profile has Limit gets under way, or (Day)
// has asked for Limit within a day.
type TooManyGets struct {
	Day   bool
	Limit int
}

func (e *TooManyGets) Error() string {
	if e.Day {
		return fmt.Sprintf("store: %d songs asked for within a day", e.Limit)
	}
	return fmt.Sprintf("store: %d songs being fetched at once", e.Limit)
}

// CreateMusicGet keeps a get a profile asked for, in state queued. The same song under
// way for the profile already (by its ref or its key) is that get: it is answered, and
// made is false. The limits are looked at inside the write, by what the profile has
// when this one would go in: atOnce under way, perDay asked for since a day before now
// (whatever became of them: one taken off the list still counts, or asking and taking
// back would be a way round the limit). A get of the same song that failed before gives
// way to the new one.
func (s *Store) CreateMusicGet(ctx context.Context, g *MusicGet, atOnce, perDay int, now time.Time) (got *MusicGet, made bool, err error) {
	stamp := now.UTC().Format(TimeFormat)
	err = s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		had, found, err := one(ctx, tx, scanMusicGet, `SELECT `+musicGetColumns+` FROM music_gets
			WHERE scope_id = ? AND (ref = ? OR song_key = ?) AND state IN `+getsUnderWay+` ORDER BY created_at LIMIT 1`, g.Scope, g.Ref, g.SongKey)
		if err != nil {
			return err
		}
		if found {
			got = &had
			return nil
		}
		under, _, err := one(ctx, tx, value[int], `SELECT COUNT(*) FROM music_gets WHERE scope_id = ? AND state IN `+getsUnderWay, g.Scope)
		if err != nil {
			return err
		}
		if under >= atOnce {
			return &TooManyGets{Limit: atOnce}
		}
		today, _, err := one(ctx, tx, value[int], `SELECT COUNT(*) FROM music_gets WHERE scope_id = ? AND created_at > ?`,
			g.Scope, now.Add(-24*time.Hour).UTC().Format(TimeFormat))
		if err != nil {
			return err
		}
		if today >= perDay {
			return &TooManyGets{Day: true, Limit: perDay}
		}
		if _, err := execSQL(ctx, tx, `UPDATE music_gets SET state = 'gone', updated_at = ?
			WHERE scope_id = ? AND song_key = ? AND state = 'failed'`, stamp, g.Scope, g.SongKey); err != nil {
			return err
		}
		if _, err := execSQL(ctx, tx, `INSERT INTO music_gets (id, scope_id, ref, song_key, title, artist, album, seconds, art, state, created_at, updated_at)
			VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'queued', ?, ?)`, g.ID, g.Scope, g.Ref, g.SongKey, g.Title, g.Artist, g.Album, g.Seconds, g.Art, stamp, stamp); err != nil {
			return err
		}
		made = true
		c := *g
		c.State, c.CreatedAt, c.UpdatedAt = GetQueued, now.UTC(), now.UTC()
		got = &c
		return nil
	})
	return got, made, err
}

// MusicGetsOf are a profile's gets that are on its list: the ones under way, and the ones
// that ended (or were asked for) since `since`, the newest first; today says how many it
// asked for within the day before now, the ones it took off its list included.
func (s *Store) MusicGetsOf(ctx context.Context, scope string, since, now time.Time) (gets []MusicGet, today int, err error) {
	day := now.Add(-24 * time.Hour).UTC()
	rows, err := all(ctx, s.db, scanMusicGet, `SELECT `+musicGetColumns+` FROM music_gets
		WHERE scope_id = ? AND (state IN `+getsUnderWay+` OR updated_at > ? OR created_at > ?)
		ORDER BY created_at DESC, id LIMIT 500`, scope, since.UTC().Format(TimeFormat), day.Format(TimeFormat))
	if err != nil {
		return nil, 0, err
	}
	for _, g := range rows {
		if g.CreatedAt.After(day) {
			today++
		}
		if g.State != GetGone && (MusicGetUnderWay(g.State) || g.UpdatedAt.After(since)) {
			gets = append(gets, g)
		}
	}
	return gets, today, nil
}

// MusicGetsUnderWay are every profile's gets that are still to end, the oldest first.
func (s *Store) MusicGetsUnderWay(ctx context.Context) ([]MusicGet, error) {
	return all(ctx, s.db, scanMusicGet, `SELECT `+musicGetColumns+` FROM music_gets WHERE state IN `+getsUnderWay+` ORDER BY created_at, id`)
}

// GetMusicGet is one get of a profile, or nil.
func (s *Store) GetMusicGet(ctx context.Context, scope, id string) (*MusicGet, error) {
	g, found, err := one(ctx, s.db, scanMusicGet, `SELECT `+musicGetColumns+` FROM music_gets WHERE id = ? AND scope_id = ?`, id, scope)
	if err != nil || !found {
		return nil, err
	}
	return &g, nil
}

// MoveMusicGet writes how a get stands now (its state, the source's id of its fetch, why
// it failed, when it is tried again, the song it became), if it still stands as was: a
// get the profile took off its list meanwhile is not brought back by a tracker that read
// it a moment before. moved says whether it was written.
func (s *Store) MoveMusicGet(ctx context.Context, g *MusicGet, was string, now time.Time) (moved bool, err error) {
	var retry, track any
	if g.RetryAt != nil {
		retry = g.RetryAt.UTC().Format(TimeFormat)
	}
	if g.TrackID != "" {
		track = g.TrackID
	}
	res, err := execSQL(ctx, s.db, `UPDATE music_gets SET state = ?, fetch_id = ?, reason = ?, message = ?, retry_at = ?, track_id = ?, updated_at = ?
		WHERE id = ? AND state = ?`, g.State, g.FetchID, g.Reason, g.Message, retry, track, now.UTC().Format(TimeFormat), g.ID, was)
	if err != nil {
		return false, err
	}
	n, err := res.RowsAffected()
	if err == nil && n > 0 {
		g.UpdatedAt = now.UTC()
	}
	return n > 0, err
}

// TakeMusicGetOff takes a get off its profile's list and answers it as it was (nil: the
// profile has no such get on its list). The row stays, as "gone": it still counts for
// the day's limit.
func (s *Store) TakeMusicGetOff(ctx context.Context, scope, id string, now time.Time) (was *MusicGet, err error) {
	err = s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		g, found, err := one(ctx, tx, scanMusicGet, `SELECT `+musicGetColumns+` FROM music_gets WHERE id = ? AND scope_id = ? AND state != 'gone'`, id, scope)
		if err != nil || !found {
			return err
		}
		if _, err := execSQL(ctx, tx, `UPDATE music_gets SET state = 'gone', updated_at = ? WHERE id = ?`, now.UTC().Format(TimeFormat), id); err != nil {
			return err
		}
		was = &g
		return nil
	})
	return was, err
}

// TrimMusicGets removes the gets that ended before `before` (one under way is kept
// however old), and says how many went.
func (s *Store) TrimMusicGets(ctx context.Context, before time.Time) (int64, error) {
	res, err := execSQL(ctx, s.db, `DELETE FROM music_gets WHERE rowid IN (
		SELECT rowid FROM music_gets WHERE state NOT IN `+getsUnderWay+` AND updated_at < ? LIMIT 1000)`, before.UTC().Format(TimeFormat))
	if err != nil {
		return 0, err
	}
	return res.RowsAffected()
}

// ---- not interested ----

// MusicHidden is something a profile does not want suggested: a "song", an "album" or an
// "artist", by the key that names it whoever suggests it.
type MusicHidden struct {
	Kind   string
	Key    string
	Title  string
	Artist string
}

// MaxMusicHidden is how many things a profile may hide: a list without end is a table
// without end.
const MaxMusicHidden = 5000

// ErrTooManyHidden is SetMusicHidden's answer past MaxMusicHidden.
var ErrTooManyHidden = fmt.Errorf("store: a profile hides at most %d suggestions", MaxMusicHidden)

// MusicHiddenOf is everything a profile hid.
func (s *Store) MusicHiddenOf(ctx context.Context, scope string) ([]MusicHidden, error) {
	return all(ctx, s.db, func(r row) (h MusicHidden, err error) {
		return h, r.Scan(&h.Kind, &h.Key, &h.Title, &h.Artist)
	}, `SELECT kind, key, title, artist FROM music_discover_hidden WHERE scope_id = ? ORDER BY hidden_at DESC LIMIT `+sqlInt(MaxMusicHidden), scope)
}

// SetMusicHidden hides something from a profile's suggestions (on), or shows it again.
func (s *Store) SetMusicHidden(ctx context.Context, scope string, h MusicHidden, on bool) error {
	if !on {
		_, err := execSQL(ctx, s.db, `DELETE FROM music_discover_hidden WHERE scope_id = ? AND kind = ? AND key = ?`, scope, h.Kind, h.Key)
		return err
	}
	return s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		res, err := execSQL(ctx, tx, `INSERT INTO music_discover_hidden (scope_id, kind, key, title, artist, hidden_at)
			SELECT ?, ?, ?, ?, ?, ? WHERE NOT EXISTS (SELECT 1 FROM music_discover_hidden WHERE scope_id = ? AND kind = ? AND key = ?)`,
			scope, h.Kind, h.Key, h.Title, h.Artist, Now(), scope, h.Kind, h.Key)
		if err != nil {
			return err
		}
		if n, _ := res.RowsAffected(); n == 0 {
			return nil // hidden already
		}
		kept, _, err := one(ctx, tx, value[int], `SELECT COUNT(*) FROM music_discover_hidden WHERE scope_id = ?`, scope)
		if err != nil {
			return err
		}
		if kept > MaxMusicHidden {
			return ErrTooManyHidden // (the row is taken back)
		}
		return nil
	})
}

// ---- what a source said of the songs a history names ----

// MusicKnown is a name another service has for a song, as an imported history holds it
// (music_imported.service and .video).
type MusicKnown struct {
	Service string
	ID      string
}

// MusicSourceArtist is an artist as a source names them.
type MusicSourceArtist struct {
	Name string `json:"name"`
	Ref  string `json:"ref,omitempty"`
}

// MusicSourceSong is what the source said of a song an imported history names. Ref "":
// the source did not know it.
type MusicSourceSong struct {
	Known      MusicKnown
	Ref        string
	Title      string
	Artists    []MusicSourceArtist
	Album      string
	AlbumRef   string
	Seconds    int
	Year       int
	Art        string
	ResolvedAt time.Time
}

// MusicSourceSongs is what is kept of the songs these names stand for, by name.
func (s *Store) MusicSourceSongs(ctx context.Context, names []MusicKnown) (map[MusicKnown]MusicSourceSong, error) {
	out := map[MusicKnown]MusicSourceSong{}
	const part = 500
	for start := 0; start < len(names); start += part {
		piece := names[start:min(start+part, len(names))]
		args := make([]any, len(piece))
		for i, n := range piece {
			args[i] = n.ID
		}
		if err := each(ctx, s.db, func(r row) error {
			var k MusicSourceSong
			var artists string
			if err := r.Scan(&k.Known.Service, &k.Known.ID, &k.Ref, &k.Title, &artists, &k.Album, &k.AlbumRef, &k.Seconds, &k.Year, &k.Art, timeOf(&k.ResolvedAt)); err != nil {
				return err
			}
			if json.Unmarshal([]byte(artists), &k.Artists) != nil {
				k.Artists = nil // (a list that cannot be read is no list, as the store reads its others)
			}
			out[k.Known] = k
			return nil
		}, `SELECT service, video, ref, title, artists, album, album_ref, seconds, year, art, resolved_at
			FROM music_source_songs WHERE video IN (`+placeholders(len(piece))+`)`, args...); err != nil {
			return nil, err
		}
	}
	return out, nil
}

// SaveMusicSourceSongs keeps what the source said of songs (the newer word replaces the older).
func (s *Store) SaveMusicSourceSongs(ctx context.Context, songs []MusicSourceSong) error {
	const piece = 200
	for start := 0; start < len(songs); start += piece {
		part := songs[start:min(start+piece, len(songs))]
		if err := s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
			for _, k := range part {
				artists, err := json.Marshal(k.Artists)
				if err != nil || k.Artists == nil {
					artists = []byte("[]")
				}
				if _, err := execSQL(ctx, tx, `INSERT INTO music_source_songs (service, video, ref, title, artists, album, album_ref, seconds, year, art, resolved_at)
					VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
					ON CONFLICT(service, video) DO UPDATE SET ref = excluded.ref, title = excluded.title, artists = excluded.artists, album = excluded.album,
						album_ref = excluded.album_ref, seconds = excluded.seconds, year = excluded.year, art = excluded.art, resolved_at = excluded.resolved_at`,
					k.Known.Service, k.Known.ID, k.Ref, k.Title, string(artists), k.Album, k.AlbumRef, k.Seconds, k.Year, k.Art, k.ResolvedAt.UTC().Format(TimeFormat)); err != nil {
					return err
				}
			}
			return nil
		}); err != nil {
			return err
		}
	}
	return nil
}

// ForgetMusicSource forgets what one source said, for another one's sake: what it said
// of the history's songs goes (a ref is one source's), in pieces, and every get that is
// under way ends as failed with the reason given (its fetch is the old source's).
func (s *Store) ForgetMusicSource(ctx context.Context, reason string, now time.Time) error {
	for {
		res, err := execSQL(ctx, s.db, `DELETE FROM music_source_songs WHERE rowid IN (SELECT rowid FROM music_source_songs LIMIT 1000)`)
		if err != nil {
			return err
		}
		if n, _ := res.RowsAffected(); n == 0 {
			break
		}
	}
	_, err := execSQL(ctx, s.db, `UPDATE music_gets SET state = 'failed', reason = ?, message = '', retry_at = NULL, updated_at = ?
		WHERE state IN `+getsUnderWay, reason, now.UTC().Format(TimeFormat))
	return err
}

// ---- what the rows are made from ----

// MusicImportedMiss is a song of a profile's imported history that is no song of the
// library: the title and artist its newest entry gave, the service's name for it there,
// how often it was played and when last.
type MusicImportedMiss struct {
	Known  MusicKnown
	Title  string
	Artist string
	Plays  int
	LastAt time.Time
}

// MusicImportedMisses are the songs of a profile's imported history (the music service's
// entries) that match no song of the library and were played at least minPlays times,
// the most played first (at most limit).
func (s *Store) MusicImportedMisses(ctx context.Context, scope string, minPlays, limit int) ([]MusicImportedMiss, error) {
	// (With one MAX in it, SQLite takes the other columns from the row that has the
	// maximum: the newest entry's spelling and its name at the service.)
	return all(ctx, s.db, func(r row) (m MusicImportedMiss, err error) {
		return m, r.Scan(&m.Known.Service, &m.Known.ID, &m.Title, &m.Artist, &m.Plays, timeOf(&m.LastAt))
	}, `SELECT service, video, title, artist, COUNT(*) AS plays, MAX(played_at) AS last_at FROM music_imported
		WHERE scope_id = ? AND outcome = '' AND service = 'music'
		GROUP BY lower(title), lower(artist) HAVING COUNT(*) >= ?
		ORDER BY plays DESC, last_at DESC LIMIT ?`, scope, minPlays, limit)
}

// MusicPlayedMostSince are the songs a profile played most since then, the most played
// first (at most limit), by id.
func (s *Store) MusicPlayedMostSince(ctx context.Context, scope string, since time.Time, limit int) ([]string, error) {
	return all(ctx, s.db, value[string], `SELECT p.track_id FROM music_plays p
		JOIN music_tracks t ON t.id = p.track_id AND t.missing_since IS NULL
		WHERE p.scope_id = ? AND p.played_at >= ?
		GROUP BY p.track_id ORDER BY COUNT(*) DESC, MAX(p.played_at) DESC, p.track_id LIMIT ?`, scope, since.UTC().Format(TimeFormat), limit)
}

// MusicKnownNames are the names imported histories have for songs of the library, by
// song: the name most entries gave first (at most three a song).
func (s *Store) MusicKnownNames(ctx context.Context, trackIDs []string) (map[string][]MusicKnown, error) {
	out := map[string][]MusicKnown{}
	const part = 500
	for start := 0; start < len(trackIDs); start += part {
		piece := trackIDs[start:min(start+part, len(trackIDs))]
		args := make([]any, len(piece))
		for i, id := range piece {
			args[i] = id
		}
		if err := each(ctx, s.db, func(r row) error {
			var id string
			var k MusicKnown
			var n int
			if err := r.Scan(&id, &k.Service, &k.ID, &n); err != nil {
				return err
			}
			if len(out[id]) < 3 {
				out[id] = append(out[id], k)
			}
			return nil
		}, `SELECT track_id, service, video, COUNT(*) AS n FROM music_imported WHERE track_id IN (`+placeholders(len(piece))+`)
			GROUP BY track_id, service, video ORDER BY n DESC, video`, args...); err != nil {
			return nil, err
		}
	}
	return out, nil
}

// MusicAlbumToMatch is an album of the library by its title and artist.
type MusicAlbumToMatch struct {
	Title  string
	Artist string
}

// MusicAlbumsToMatch is every album of the library with a song that is there.
func (s *Store) MusicAlbumsToMatch(ctx context.Context) ([]MusicAlbumToMatch, error) {
	return all(ctx, s.db, func(r row) (a MusicAlbumToMatch, err error) {
		return a, r.Scan(&a.Title, &a.Artist)
	}, `SELECT title, artist FROM music_albums WHERE track_count > 0`)
}
