package store

import (
	"context"
	"database/sql"
	"encoding/json"
	"time"
)

// What a year of a profile's listening is made of (music/wrapped.go works it out): its
// listens of songs of the library, the entries of an imported history that are songs the
// library does not have, and when each artist was first heard.

// MusicListen is one listen of a song of the library.
type MusicListen struct {
	At                    time.Time
	TrackID, Title        string
	ArtistID, Artist      string // the song's main artist (as the library names them)
	ArtistArt             string
	AlbumID, Album        string
	AlbumArtist, AlbumArt string
	TrackArt              string
	DurationMs            int64
	Genres                []string
}

// EachMusicListen calls fn for each of a profile's listens of songs of the library from
// from (included) to to (not), in the order they were made.
func (s *Store) EachMusicListen(ctx context.Context, scope string, from, to time.Time, fn func(MusicListen) error) error {
	return each(ctx, s.db, func(r row) error {
		var l MusicListen
		var genres string
		if err := r.Scan(timeOf(&l.At), &l.TrackID, &l.Title, text(&l.ArtistID), text(&l.Artist), text(&l.ArtistArt),
			text(&l.AlbumID), text(&l.Album), text(&l.AlbumArtist), text(&l.AlbumArt), text(&l.TrackArt), &l.DurationMs, text(&genres)); err != nil {
			return err
		}
		if genres != "" {
			_ = json.Unmarshal([]byte(genres), &l.Genres) // (a list the scan wrote; none read is no genre)
		}
		return fn(l)
	}, `SELECT p.played_at, t.id, t.title, t.artist_id, COALESCE(ar.name, t.artist), ar.art,
			t.album_id, COALESCE(al.title, t.album), COALESCE(al.artist, t.album_artist), al.art, t.art, t.duration_ms, t.genres
		FROM music_plays p
		JOIN music_tracks t ON t.id = p.track_id
		LEFT JOIN music_artists ar ON ar.id = t.artist_id
		LEFT JOIN music_albums al ON al.id = t.album_id
		WHERE p.scope_id = ? AND p.played_at >= ? AND p.played_at < ?
		ORDER BY p.played_at`, scope, from.UTC().Format(TimeFormat), to.UTC().Format(TimeFormat))
}

// MusicPlayedElsewhere is an entry of an imported history that is a song the library
// does not have (of the music service: a video of the main site is no listen of music).
type MusicPlayedElsewhere struct {
	At            time.Time
	Title, Artist string
}

// EachMusicPlayedElsewhere calls fn for each such entry of a profile from from (included)
// to to (not), in order.
func (s *Store) EachMusicPlayedElsewhere(ctx context.Context, scope string, from, to time.Time, fn func(MusicPlayedElsewhere) error) error {
	return each(ctx, s.db, func(r row) error {
		var e MusicPlayedElsewhere
		if err := r.Scan(timeOf(&e.At), &e.Title, &e.Artist); err != nil {
			return err
		}
		return fn(e)
	}, `SELECT played_at, title, artist FROM music_imported
		WHERE scope_id = ? AND outcome = '' AND service = 'music' AND played_at >= ? AND played_at < ?
		ORDER BY played_at`, scope, from.UTC().Format(TimeFormat), to.UTC().Format(TimeFormat))
}

// MusicArtistFirstHeard is when a profile first heard an artist: of the library by id,
// or by the name an imported history gives (Artist set, ArtistID empty).
type MusicArtistFirstHeard struct {
	ArtistID, Artist string
	At               time.Time
}

// MusicArtistsFirstHeard is when the profile first heard each artist it has heard, in the
// library and in what it played elsewhere.
func (s *Store) MusicArtistsFirstHeard(ctx context.Context, scope string) ([]MusicArtistFirstHeard, error) {
	var out []MusicArtistFirstHeard
	err := s.view(ctx, func(ctx context.Context, tx *sql.Tx) error {
		lib, err := all(ctx, tx, func(r row) (f MusicArtistFirstHeard, err error) {
			return f, r.Scan(text(&f.ArtistID), text(&f.Artist), timeOf(&f.At))
		}, `SELECT t.artist_id, COALESCE(ar.name, t.artist), MIN(p.played_at) FROM music_plays p
			JOIN music_tracks t ON t.id = p.track_id
			LEFT JOIN music_artists ar ON ar.id = t.artist_id
			WHERE p.scope_id = ? GROUP BY t.artist_id`, scope)
		if err != nil {
			return err
		}
		elsewhere, err := all(ctx, tx, func(r row) (f MusicArtistFirstHeard, err error) {
			return f, r.Scan(&f.Artist, timeOf(&f.At))
		}, `SELECT MIN(artist), MIN(played_at) FROM music_imported
			WHERE scope_id = ? AND outcome = '' AND service = 'music' GROUP BY lower(artist)`, scope)
		if err != nil {
			return err
		}
		out = append(lib, elsewhere...)
		return nil
	})
	return out, err
}

// MusicListeningYears are the years (as UTC writes them) in which the profile listened,
// in the library or elsewhere, the latest first.
func (s *Store) MusicListeningYears(ctx context.Context, scope string) ([]int, error) {
	return all(ctx, s.db, value[int], `SELECT y FROM (
			SELECT DISTINCT CAST(substr(played_at, 1, 4) AS INTEGER) AS y FROM music_plays WHERE scope_id = ?
			UNION SELECT DISTINCT CAST(substr(played_at, 1, 4) AS INTEGER) FROM music_imported WHERE scope_id = ? AND outcome = '' AND service = 'music')
		ORDER BY y DESC`, scope, scope)
}
