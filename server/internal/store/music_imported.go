package store

import (
	"context"
	"database/sql"
	"errors"
	"time"
)

// A history of listens brought in from another service (a Google Takeout): the entries as
// they were read (music_imported, migration 0061), what became of each, and the listens
// they were counted as (music_plays rows of source ImportedSource). The reading of the
// file and the matching of an entry to a song are the music package's (music/imported.go).

// ImportedSource is the source of a listen counted from an imported history.
const ImportedSource = "takeout"

// What became of an imported entry (music_imported.outcome).
const (
	ImportedMissing = ""       // no song of the library is it
	ImportedListen  = "listen" // counted as a listen of its song
	ImportedShort   = "short"  // its song, but the next entry began before it could be a listen
	ImportedOther   = "other"  // its song, from the service's main site, not counted while the profile has not asked for those
)

// MusicImportedEntry is one entry of an imported history.
type MusicImportedEntry struct {
	Service string // "music" (the music service) or "video" (its main site)
	Video   string // the service's id of what was played
	Title   string
	Artist  string
	At      time.Time
	TrackID string // the song of the library it is ("" for none)
	Outcome string
	// What it was before a settling (SettleMusicImported): a listen that is no longer one
	// is taken back.
	WasTrack, WasOutcome string
}

// importedPiece is how many entries one write takes (a write holds the database for
// every other writer: docs/DATABASE.md, bounded writes).
const importedPiece = 200

// MaxMusicImported is how many entries of imported history one profile keeps: a history
// of years is a hundred thousand; a client could otherwise send entries without end. (A
// variable for the tests.)
var MaxMusicImported = 500000

// ErrImportedFull is SaveMusicImported's answer when a profile keeps MaxMusicImported.
var ErrImportedFull = errors.New("store: as many imported entries as a profile keeps")

// SaveMusicImported keeps entries of a profile's imported history. An entry kept before
// (the same file read again) is not kept twice; added says how many were not there yet.
// The limit is looked at inside each write, by what the profile keeps once the piece is
// in (two imports at once each saw room for themselves when it was looked at before
// them, and a file sent again near the limit was refused for entries it did not add).
func (s *Store) SaveMusicImported(ctx context.Context, scope string, entries []MusicImportedEntry) (added int, err error) {
	for start := 0; start < len(entries); start += importedPiece {
		piece := entries[start:min(start+importedPiece, len(entries))]
		n := 0
		err := s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
			for _, e := range piece {
				res, err := execSQL(ctx, tx, `INSERT OR IGNORE INTO music_imported (scope_id, service, video, title, artist, played_at)
					VALUES (?, ?, ?, ?, ?, ?)`, scope, e.Service, e.Video, e.Title, e.Artist, e.At.UTC().Format(TimeFormat))
				if err != nil {
					return err
				}
				if k, _ := res.RowsAffected(); k > 0 {
					n++
				}
			}
			if n == 0 {
				return nil
			}
			kept, _, err := one(ctx, tx, value[int], `SELECT COUNT(*) FROM music_imported WHERE scope_id = ?`, scope)
			if err != nil {
				return err
			}
			if kept > MaxMusicImported {
				return ErrImportedFull // (the piece is taken back)
			}
			return nil
		})
		if err != nil {
			return added, err
		}
		added += n
	}
	return added, nil
}

// MusicImportedPage is a page of a profile's imported history, in the order it was played:
// at most limit entries after the one at (afterAt, afterVideo) ("" for the first page). A
// history of years is read a page at a time: whole, half a million entries were half a
// gigabyte of a small server's memory.
func (s *Store) MusicImportedPage(ctx context.Context, scope string, afterAt time.Time, afterVideo string, limit int) ([]MusicImportedEntry, error) {
	after := ""
	if !afterAt.IsZero() {
		after = afterAt.UTC().Format(TimeFormat)
	}
	return all(ctx, s.db, func(r row) (e MusicImportedEntry, err error) {
		return e, r.Scan(&e.Service, &e.Video, &e.Title, &e.Artist, timeOf(&e.At), text(&e.TrackID), &e.Outcome)
	}, `SELECT service, video, title, artist, played_at, track_id, outcome FROM music_imported
		WHERE scope_id = ? AND (played_at > ? OR (played_at = ? AND video > ?))
		ORDER BY played_at, video LIMIT ?`, scope, after, after, afterVideo, limit)
}

// MusicImportScopes are the profiles with an imported entry that is not a listen of a
// song: a song a scan brings in may be one of theirs.
func (s *Store) MusicImportScopes(ctx context.Context) ([]string, error) {
	return all(ctx, s.db, value[string], `SELECT DISTINCT scope_id FROM music_imported WHERE outcome != 'listen' OR track_id IS NULL`)
}

// SettleMusicImported writes what became of entries of a profile's imported history (each
// by its time and id: TrackID and Outcome as they are to be, WasTrack and WasOutcome as
// they were read), and counts a listen of each that became one, as a player's report
// would (music_user_data's count and last time), with the listen's time as the entry's to
// the second: an entry settled twice is one listen. An entry that was a listen and is no
// longer one (the profile no longer counts the main site's songs) takes its listen back.
// An entry that is not there any more (the import was taken back meanwhile) is let be:
// its listen would be one nothing could take back. listens says how many listens were new.
func (s *Store) SettleMusicImported(ctx context.Context, scope string, entries []MusicImportedEntry) (listens int, err error) {
	for start := 0; start < len(entries); start += importedPiece {
		piece := entries[start:min(start+importedPiece, len(entries))]
		n := 0
		err := s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
			for _, e := range piece {
				stamp := e.At.UTC().Format(TimeFormat)
				var track any
				if e.TrackID != "" {
					track = e.TrackID
				}
				res, err := execSQL(ctx, tx, `UPDATE music_imported SET track_id = ?, outcome = ?
					WHERE scope_id = ? AND played_at = ? AND video = ?`, track, e.Outcome, scope, stamp, e.Video)
				if err != nil {
					return err
				}
				if k, _ := res.RowsAffected(); k == 0 {
					continue
				}
				at := e.At.Truncate(time.Second).UTC()
				was := e.WasOutcome == ImportedListen && e.WasTrack != ""
				is := e.Outcome == ImportedListen && e.TrackID != ""
				if was && (!is || e.WasTrack != e.TrackID) {
					if err := forgetImportedListen(ctx, tx, scope, e.WasTrack, at); err != nil {
						return err
					}
				}
				if !is {
					continue
				}
				res, err = execSQL(ctx, tx, `INSERT OR IGNORE INTO music_plays (scope_id, track_id, reported, played_at, source)
					VALUES (?, ?, ?, ?, ?)`, scope, e.TrackID, at.UnixMilli(), at.Format(TimeFormat), ImportedSource)
				if err != nil {
					return err
				}
				if k, _ := res.RowsAffected(); k == 0 {
					continue // counted before
				}
				if _, err := execSQL(ctx, tx, `INSERT INTO music_user_data (scope_id, kind, ref_id, play_count, last_played_at) VALUES (?, 'track', ?, 1, ?)
					ON CONFLICT(scope_id, kind, ref_id) DO UPDATE SET play_count = music_user_data.play_count + 1,
						last_played_at = CASE WHEN music_user_data.last_played_at IS NULL OR music_user_data.last_played_at < excluded.last_played_at
							THEN excluded.last_played_at ELSE music_user_data.last_played_at END`, scope, e.TrackID, at.Format(TimeFormat)); err != nil {
					return err
				}
				n++
			}
			return nil
		})
		if err != nil {
			return listens, err
		}
		listens += n
	}
	return listens, nil
}

// forgetImportedListen takes back one listen an imported entry counted: the log's line,
// and the count it raised (the song's last time is then its newest listen left).
func forgetImportedListen(ctx context.Context, tx *sql.Tx, scope, track string, at time.Time) error {
	res, err := execSQL(ctx, tx, `DELETE FROM music_plays WHERE scope_id = ? AND track_id = ? AND reported = ? AND source = ?`,
		scope, track, at.UnixMilli(), ImportedSource)
	if err != nil {
		return err
	}
	if k, _ := res.RowsAffected(); k == 0 {
		return nil
	}
	_, err = execSQL(ctx, tx, `UPDATE music_user_data SET play_count = MAX(play_count - 1, 0),
			last_played_at = (SELECT MAX(played_at) FROM music_plays WHERE scope_id = ? AND track_id = ?)
		WHERE scope_id = ? AND kind = 'track' AND ref_id = ?`, scope, track, scope, track)
	return err
}

// MusicImportSummary says what a profile's imported history came to.
type MusicImportSummary struct {
	Entries int `json:"entries"` // entries kept
	Listens int `json:"listens"` // counted as listens
	Short   int `json:"short"`   // songs of the library played too briefly to be listens
	Other   int `json:"other"`   // songs of the library played on the main site, not counted
	Missing int `json:"missing"` // entries of the music service that are no song of the library
	// The songs not in the library that were played most (music service entries only).
	Misses []MusicImportMiss `json:"misses"`
}

// MusicImportMiss is a song of an imported history that is not in the library.
type MusicImportMiss struct {
	Title  string `json:"title"`
	Artist string `json:"artist"`
	Plays  int    `json:"plays"`
}

// MusicImportSummaryOf is what a profile's imported history came to, with the misses
// played most (at most misses of them).
func (s *Store) MusicImportSummaryOf(ctx context.Context, scope string, misses int) (MusicImportSummary, error) {
	out := MusicImportSummary{Misses: []MusicImportMiss{}}
	err := s.view(ctx, func(ctx context.Context, tx *sql.Tx) error {
		if err := each(ctx, tx, func(r row) error {
			return r.Scan(&out.Entries, &out.Listens, &out.Short, &out.Other, &out.Missing)
		}, `SELECT COUNT(*),
				COALESCE(SUM(outcome = 'listen' AND track_id IS NOT NULL), 0),
				COALESCE(SUM(outcome = 'short'), 0),
				COALESCE(SUM(outcome = 'other'), 0),
				COALESCE(SUM(outcome = '' AND service = 'music'), 0)
			FROM music_imported WHERE scope_id = ?`, scope); err != nil {
			return err
		}
		list, err := all(ctx, tx, func(r row) (m MusicImportMiss, err error) {
			return m, r.Scan(&m.Title, &m.Artist, &m.Plays)
		}, `SELECT MIN(title), MIN(artist), COUNT(*) AS plays FROM music_imported
			WHERE scope_id = ? AND outcome = '' AND service = 'music'
			GROUP BY lower(title), lower(artist) ORDER BY plays DESC, MIN(title) LIMIT ?`, scope, misses)
		if err != nil {
			return err
		}
		if list != nil {
			out.Misses = list
		}
		return nil
	})
	return out, err
}

// ForgetMusicImported takes a profile's import back: the entries go, then the listens they
// counted, and the counts those raised are lowered again (a song's last time is then its
// newest listen left in the log). The entries go first: a matching that runs meanwhile
// settles only an entry that is there, so it cannot count a listen after the listens were
// taken back. listens says how many listens went.
func (s *Store) ForgetMusicImported(ctx context.Context, scope string) (listens int, err error) {
	// The entries, in pieces: a history of years is a hundred thousand of them.
	for {
		res, err := execSQL(ctx, s.db, `DELETE FROM music_imported WHERE rowid IN (
			SELECT rowid FROM music_imported WHERE scope_id = ? LIMIT 1000)`, scope)
		if err != nil {
			return 0, err
		}
		if n, _ := res.RowsAffected(); n == 0 {
			break
		}
	}
	type counted struct {
		track string
		n     int
	}
	tracks, err := all(ctx, s.db, func(r row) (c counted, err error) {
		return c, r.Scan(&c.track, &c.n)
	}, `SELECT track_id, COUNT(*) FROM music_plays WHERE scope_id = ? AND source = ? GROUP BY track_id`, scope, ImportedSource)
	if err != nil {
		return 0, err
	}
	for start := 0; start < len(tracks); start += importedPiece {
		piece := tracks[start:min(start+importedPiece, len(tracks))]
		err := s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
			for _, c := range piece {
				res, err := execSQL(ctx, tx, `DELETE FROM music_plays WHERE scope_id = ? AND track_id = ? AND source = ?`, scope, c.track, ImportedSource)
				if err != nil {
					return err
				}
				n, _ := res.RowsAffected()
				if _, err := execSQL(ctx, tx, `UPDATE music_user_data SET play_count = MAX(play_count - ?, 0),
						last_played_at = (SELECT MAX(played_at) FROM music_plays WHERE scope_id = ? AND track_id = ?)
					WHERE scope_id = ? AND kind = 'track' AND ref_id = ?`, n, scope, c.track, scope, c.track); err != nil {
					return err
				}
				listens += int(n)
			}
			return nil
		})
		if err != nil {
			return listens, err
		}
	}
	return listens, nil
}

// MusicTrackToMatch is what an imported entry is matched against: a song of the library
// that is there, with every artist it credits.
type MusicTrackToMatch struct {
	ID         string
	Title      string
	Artist     string // as the tag has it
	Credits    []string
	DurationMs int64
}

// MusicTracksToMatch is every song of the library that is there, with its credits.
func (s *Store) MusicTracksToMatch(ctx context.Context) ([]MusicTrackToMatch, error) {
	var out []MusicTrackToMatch
	err := s.view(ctx, func(ctx context.Context, tx *sql.Tx) error {
		at := map[string]int{}
		if err := each(ctx, tx, func(r row) error {
			var t MusicTrackToMatch
			if err := r.Scan(&t.ID, &t.Title, &t.Artist, &t.DurationMs); err != nil {
				return err
			}
			at[t.ID] = len(out)
			out = append(out, t)
			return nil
		}, `SELECT id, title, artist, duration_ms FROM music_tracks WHERE missing_since IS NULL ORDER BY id`); err != nil {
			return err
		}
		return each(ctx, tx, func(r row) error {
			var id, name string
			if err := r.Scan(&id, &name); err != nil {
				return err
			}
			if i, ok := at[id]; ok {
				out[i].Credits = append(out[i].Credits, name)
			}
			return nil
		}, `SELECT ta.track_id, ar.name FROM music_track_artists ta JOIN music_artists ar ON ar.id = ta.artist_id
			ORDER BY ta.track_id, ta.position`)
	})
	return out, err
}

// MusicImportedMatch is entries of an imported history that were taken for one song: the
// title and artist they gave, how many, and the song.
type MusicImportedMatch struct {
	Title, Artist                    string
	Plays                            int
	TrackID, TrackTitle, TrackArtist string
}

// MusicImportedMatches are a profile's imported entries that were taken for songs of the
// library, one line for each title and artist they gave and the song they were taken for.
func (s *Store) MusicImportedMatches(ctx context.Context, scope string) ([]MusicImportedMatch, error) {
	return all(ctx, s.db, func(r row) (m MusicImportedMatch, err error) {
		return m, r.Scan(&m.Title, &m.Artist, &m.TrackID, &m.TrackTitle, &m.TrackArtist, &m.Plays)
	}, `SELECT mi.title, mi.artist, mi.track_id, t.title, t.artist, COUNT(*) FROM music_imported mi
		JOIN music_tracks t ON t.id = mi.track_id
		WHERE mi.scope_id = ? AND mi.track_id IS NOT NULL
		GROUP BY mi.title, mi.artist, mi.track_id`, scope)
}
