package store

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"math"
	"sort"
	"strings"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

// Music: the folders, what a scan writes, and the lists the clients read.

// ---- folders ----

func (s *Store) MusicFolders(ctx context.Context) ([]model.MusicFolder, error) {
	var out []model.MusicFolder
	if err := each(ctx, s.db, func(rows row) error {
		var f model.MusicFolder
		var created string
		if err := rows.Scan(&f.ID, &f.Name, &f.Root, &created); err != nil {
			return err
		}
		f.CreatedAt = ParseTime(created)
		out = append(out, f)
		return nil
	}, `SELECT id, name, root, created_at FROM music_folders WHERE removed_at IS NULL ORDER BY id`); err != nil {
		return nil, err
	}
	return out, nil
}

func (s *Store) GetMusicFolder(ctx context.Context, id int64) (*model.MusicFolder, error) {
	var f model.MusicFolder
	var created string
	err := queryRowSQL(ctx, s.db, `SELECT id, name, root, created_at FROM music_folders WHERE id = ? AND removed_at IS NULL`, id).Scan(&f.ID, &f.Name, &f.Root, &created)
	if errors.Is(err, sql.ErrNoRows) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	f.CreatedAt = ParseTime(created)
	return &f, nil
}

// CreateMusicFolder adds a music folder. A folder at that path that was removed and whose
// songs are still kept (see DeleteMusicFolder) is the one added again: it is in the
// library once more, its songs come back as the scan finds their files, and its directory
// is taken as it is now (an admin adding a folder says it is the one).
func (s *Store) CreateMusicFolder(ctx context.Context, f *model.MusicFolder) error {
	now := Now()
	return s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var id int64
		err := queryRowSQL(ctx, tx, `SELECT id FROM music_folders WHERE root = ? AND removed_at IS NOT NULL`, f.Root).Scan(&id)
		switch {
		case err == nil:
			if _, err := execSQL(ctx, tx, `UPDATE music_folders SET name = ?, created_at = ?, removed_at = NULL, root_identity = '' WHERE id = ?`, f.Name, now, id); err != nil {
				return err
			}
			f.ID = id
		case errors.Is(err, sql.ErrNoRows):
			res, err := execSQL(ctx, tx, `INSERT INTO music_folders (name, root, created_at) VALUES (?, ?, ?)`, f.Name, f.Root, now)
			if err != nil {
				return err
			}
			if f.ID, err = res.LastInsertId(); err != nil {
				return err
			}
		default:
			return err
		}
		f.CreatedAt = ParseTime(now)
		return nil
	})
}

// MusicFolderRootIdentity is the music folder as a directory, as the last scan that read
// it recorded it ("" if none has).
func (s *Store) MusicFolderRootIdentity(ctx context.Context, id int64) (string, error) {
	var v string
	err := queryRowSQL(ctx, s.db, `SELECT root_identity FROM music_folders WHERE id = ?`, id).Scan(&v)
	if errors.Is(err, sql.ErrNoRows) {
		return "", nil
	}
	return v, err
}

// SetMusicFolderRootIdentity records the music folder's identity as a directory.
func (s *Store) SetMusicFolderRootIdentity(ctx context.Context, id int64, v string) error {
	_, err := execSQL(ctx, s.db, `UPDATE music_folders SET root_identity = ? WHERE id = ?`, v, id)
	return err
}

// MusicFolderTrackCounts says how many songs (files that are there) each folder holds.
func (s *Store) MusicFolderTrackCounts(ctx context.Context) (map[int64]int, error) {
	out := map[int64]int{}
	if err := each(ctx, s.db, func(rows row) error {
		var id int64
		var n int
		if err := rows.Scan(&id, &n); err != nil {
			return err
		}
		out[id] = n
		return nil
	}, `SELECT folder_id, COUNT(*) FROM music_tracks WHERE missing_since IS NULL GROUP BY folder_id`); err != nil {
		return nil, err
	}
	return out, nil
}

// MusicAnySongs reports whether the library has any song row at all, hidden ones too.
func (s *Store) MusicAnySongs(ctx context.Context) (bool, error) {
	n, _, err := one(ctx, s.db, value[int], `SELECT EXISTS (SELECT 1 FROM music_tracks)`)
	return n == 1, err
}

// DeleteMusicFolder takes a folder out of the library (the files stay on disk). Its songs
// are not deleted: they are hidden as songs whose file is gone are, with their listens,
// favourites and playlist places, and kept as long as such songs are (the scanner's
// missingKept, PurgeRemovedMusicFolders), so that a folder that brings them back takes
// them over: the same folder added again, the folder moved to another path, another
// holding the same files. The folder's row is kept with them. Its songs used to be
// deleted at once, and with them every listen of theirs (26,140 of them on one server).
func (s *Store) DeleteMusicFolder(ctx context.Context, id int64) error {
	now := Now()
	return s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		if _, err := execSQL(ctx, tx, `UPDATE music_tracks SET missing_since = ? WHERE folder_id = ? AND missing_since IS NULL`, now, id); err != nil {
			return err
		}
		if _, err := execSQL(ctx, tx, `UPDATE music_folders SET removed_at = ?, root_identity = '' WHERE id = ? AND removed_at IS NULL`, now, id); err != nil {
			return err
		}
		// (The folder pictures of what is left are their own folders' and stay as they are.)
		return refreshMusicCatalog(ctx, tx)
	})
}

// RemovedMusicFolderStates lists the songs of the folders taken out of the library (all
// of them hidden): a file new to a folder may be one of them come back (see
// DeleteMusicFolder).
func (s *Store) RemovedMusicFolderStates(ctx context.Context) ([]MusicFileState, error) {
	var out []MusicFileState
	if err := each(ctx, s.db, func(rows row) error {
		var f MusicFileState
		if err := rows.Scan(&f.ID, &f.Path, &f.Size, &f.Mtime, &f.Identity, &f.DurationMs, &f.Lyrics, &f.HasText, &f.Missing, &f.AlbumID, &f.ArtistID, &f.Art, &f.Artist, &f.Title); err != nil {
			return err
		}
		out = append(out, f)
		return nil
	}, `SELECT id, path, size, mtime, identity, duration_ms, lyrics, lyrics_text <> '', missing_since IS NOT NULL,
		COALESCE(album_id, ''), artist_id, art, artist, title
		FROM music_tracks WHERE folder_id IN (SELECT id FROM music_folders WHERE removed_at IS NOT NULL)`); err != nil {
		return nil, err
	}
	return out, nil
}

// PurgeRemovedMusicFolders deletes the songs of folders taken out of the library that
// have been gone since before `before`, with what profiles noted about them, and the
// folders that have no song left. It returns how many songs went.
func (s *Store) PurgeRemovedMusicFolders(ctx context.Context, before time.Time) (int, error) {
	cut := before.UTC().Format(TimeFormat)
	n := 0
	err := s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		const removed = `SELECT id FROM music_folders WHERE removed_at IS NOT NULL`
		if _, err := execSQL(ctx, tx, `DELETE FROM music_user_data WHERE kind = 'track' AND ref_id IN
			(SELECT id FROM music_tracks WHERE folder_id IN (`+removed+`) AND missing_since IS NOT NULL AND missing_since < ?)`, cut); err != nil {
			return err
		}
		res, err := execSQL(ctx, tx, `DELETE FROM music_tracks WHERE folder_id IN (`+removed+`) AND missing_since IS NOT NULL AND missing_since < ?`, cut)
		if err != nil {
			return err
		}
		gone, _ := res.RowsAffected()
		n = int(gone)
		if _, err := execSQL(ctx, tx, `DELETE FROM music_folders WHERE removed_at IS NOT NULL
			AND NOT EXISTS (SELECT 1 FROM music_tracks t WHERE t.folder_id = music_folders.id)`); err != nil {
			return err
		}
		if n == 0 {
			return nil
		}
		return refreshMusicCatalog(ctx, tx)
	})
	return n, err
}

// ---- what a scan reads and writes ----

// MusicFileState is what the scanner remembers of a file it has read before.
type MusicFileState struct {
	ID         string
	Path       string
	Size       int64
	Mtime      int64
	Ctime      int64 // 0: not known (a row saved before it was kept)
	Identity   string
	DurationMs int64
	Lyrics     string // 'lrc' | 'txt' | 'embedded' | ''
	HasText    bool   // the file itself carries lyrics
	Missing    bool
	AlbumID    string // the album the row is on ("" for none) and the artist who leads it,
	ArtistID   string // as they were before this scan (see CarryMusicMarks)
	Art        string // the file's own picture (its hash; "" for none)
	Artist     string // the artist tag as written, and the title: what the file said,
	Title      string // whatever the library made of it (see music.TagKey)
	// AlbumArtist is the album's artist, one name ("" for a song on no album; the
	// folders' artist pictures go by it: MusicFileStates only).
	AlbumArtist string
}

// MusicFileStates lists every track row of a folder, the hidden (missing) ones too.
func (s *Store) MusicFileStates(ctx context.Context, folderID int64) ([]MusicFileState, error) {
	var out []MusicFileState
	if err := each(ctx, s.db, func(rows row) error {
		var f MusicFileState
		if err := rows.Scan(&f.ID, &f.Path, &f.Size, &f.Mtime, &f.Ctime, &f.Identity, &f.DurationMs, &f.Lyrics, &f.HasText, &f.Missing, &f.AlbumID, &f.ArtistID, &f.Art, &f.Artist, &f.Title, &f.AlbumArtist); err != nil {
			return err
		}
		out = append(out, f)
		return nil
	}, `SELECT id, path, size, mtime, ctime, identity, duration_ms, lyrics, lyrics_text <> '', missing_since IS NOT NULL,
		COALESCE(album_id, ''), artist_id, art, artist, title, album_artist
		FROM music_tracks WHERE folder_id = ?`, folderID); err != nil {
		return nil, err
	}
	return out, nil
}

// MusicPresentElsewhere says, for each of these songs (by identity), the row of it that is
// there in ANOTHER music folder: the copy that stays when this folder's copy goes.
func (s *Store) MusicPresentElsewhere(ctx context.Context, folderID int64, identities []string) (map[string]string, error) {
	out := map[string]string{}
	for len(identities) > 0 {
		n := min(len(identities), 500)
		args := append([]any{folderID}, anys(identities[:n])...)

		if err := each(ctx, s.db, func(rows row) error {
			var identity, id string
			if err := rows.Scan(&identity, &id); err != nil {
				return err
			}
			out[identity] = id
			return nil
		}, `SELECT identity, MIN(id) FROM music_tracks
			WHERE folder_id <> ? AND missing_since IS NULL AND identity IN (`+placeholders(n)+`) GROUP BY identity`, args...); err != nil {
			return nil, err
		}

		identities = identities[n:]
	}
	return out, nil
}

// MusicArtistNames lists the names of the artists the library has, as they are spelled.
func (s *Store) MusicArtistNames(ctx context.Context) ([]string, error) {
	var out []string
	if err := each(ctx, s.db, func(rows row) error {
		var name string
		if err := rows.Scan(&name); err != nil {
			return err
		}
		out = append(out, name)
		return nil
	}, `SELECT name FROM music_artists`); err != nil {
		return nil, err
	}
	return out, nil
}

// MusicArtistRow is an artist as a scan names one.
type MusicArtistRow struct {
	ID, Key, Name, SortName string
}

// MusicAlbumRow is an album as a scan names one.
type MusicAlbumRow struct {
	ID, Key, Title, SortTitle string
	Artist                    MusicArtistRow // the album's artist
}

// MusicTrackRow is everything a scan writes about one file.
type MusicTrackRow struct {
	ID       string
	FolderID int64
	Path     string
	Size     int64
	Mtime    int64
	// Ctime is the file's change time (ns; 0 when the system does not say): it moves at
	// any write, whatever a tool does with the modification time.
	Ctime       int64
	Identity    string
	Title       string
	SortTitle   string
	Artist      string
	Credits     []MusicArtistRow // everyone credited, the main artist first (never empty)
	Album       *MusicAlbumRow   // nil: the song names no album
	AlbumArtist string
	Disc, Track int
	Year        int
	Genres      []string
	DurationMs  int64
	Container   string
	Codec       string
	Bitrate     int
	SampleRate  int
	BitDepth    int
	Channels    int
	Art         string
	Lyrics      string
	LyricsText  string
	MBRecording string
	MBAlbum     string
	// MBReleaseGroup: the MusicBrainz release group the file is tagged with ("" none).
	MBReleaseGroup string
	GainTrack      *float64
	PeakTrack      *float64
	GainAlbum      *float64
	PeakAlbum      *float64
	Search         string
	AddedAt        time.Time // used for a new row only: a row that exists keeps its own
}

// SaveMusicTrack writes one file's row (new, or the row with this id), with the artists
// and the album it names. A row that was hidden as missing is shown again.
func (s *Store) SaveMusicTrack(ctx context.Context, t *MusicTrackRow) error {
	return s.write(ctx, func(ctx context.Context, tx *sql.Tx) error { return saveMusicTrack(ctx, tx, t) })
}

// saveMusicTrack is SaveMusicTrack inside a transaction that is open.
func saveMusicTrack(ctx context.Context, tx *sql.Tx, t *MusicTrackRow) error {
	if len(t.Credits) == 0 {
		return errors.New("a track needs an artist")
	}
	now := Now()
	// An artist and an album are spelled as the file read last spells them. They kept the
	// spelling of the first file ever read: tags put right ("the beatles" to "The Beatles",
	// the same artist and album to the library) changed the songs and nothing else.
	const artistUpsert = `INSERT INTO music_artists (id, name_key, name, sort_name, created_at) VALUES (?, ?, ?, ?, ?)
		ON CONFLICT(id) DO UPDATE SET name = excluded.name, sort_name = excluded.sort_name
		WHERE music_artists.name <> excluded.name OR music_artists.sort_name <> excluded.sort_name`
	for _, a := range t.Credits {
		if _, err := execSQL(ctx, tx, artistUpsert, a.ID, a.Key, a.Name, a.SortName, now); err != nil {
			return err
		}
	}
	var albumID sql.NullString
	if al := t.Album; al != nil {
		if _, err := execSQL(ctx, tx, artistUpsert, al.Artist.ID, al.Artist.Key, al.Artist.Name, al.Artist.SortName, now); err != nil {
			return err
		}
		if _, err := execSQL(ctx, tx, `INSERT INTO music_albums (id, album_key, title, sort_title, artist_id, artist, added_at, created_at)
			VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT(id) DO UPDATE SET title = excluded.title, sort_title = excluded.sort_title, artist = excluded.artist
			WHERE music_albums.title <> excluded.title OR music_albums.sort_title <> excluded.sort_title OR music_albums.artist <> excluded.artist`,
			al.ID, al.Key, al.Title, al.SortTitle, al.Artist.ID, al.Artist.Name, now, now); err != nil {
			return err
		}
		albumID = sql.NullString{String: al.ID, Valid: true}
	}
	genres := ""
	if len(t.Genres) > 0 {
		b, _ := json.Marshal(t.Genres)
		genres = string(b)
	}
	added := now
	if !t.AddedAt.IsZero() {
		added = t.AddedAt.UTC().Format(TimeFormat)
	}
	// The album and the lead artist the song had until now: when they are others from
	// here on, that is written down with the song (see CarryPendingMusicMarks).
	var wasAlbum, wasArtist string
	if err := queryRowSQL(ctx, tx, `SELECT COALESCE(album_id, ''), artist_id FROM music_tracks WHERE id = ?`, t.ID).Scan(&wasAlbum, &wasArtist); err != nil && !errors.Is(err, sql.ErrNoRows) {
		return err
	}
	for _, move := range [][3]string{{"album", wasAlbum, albumID.String}, {"artist", wasArtist, t.Credits[0].ID}} {
		if move[1] == "" || move[2] == "" || move[1] == move[2] {
			continue
		}
		if _, err := execSQL(ctx, tx, `INSERT INTO music_pending_moves (kind, from_id, to_id, noted_at) VALUES (?, ?, ?, ?)
			ON CONFLICT(kind, from_id, to_id) DO NOTHING`, move[0], move[1], move[2], now); err != nil {
			return err
		}
	}
	if _, err := execSQL(ctx, tx, `INSERT INTO music_tracks (
			id, folder_id, path, size, mtime, identity, title, sort_title, artist, artist_id, album_id, album, album_artist,
			disc, track, year, genres, duration_ms, container, codec, bitrate, sample_rate, bit_depth, channels,
			art, lyrics, lyrics_text, mb_recording, mb_album, gain_track, peak_track, gain_album, peak_album, search,
			missing_since, added_at, updated_at, ctime, mb_release_group)
		VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, ?, ?, ?, ?)
		ON CONFLICT(id) DO UPDATE SET
			folder_id = excluded.folder_id, path = excluded.path, size = excluded.size, mtime = excluded.mtime,
			identity = excluded.identity, title = excluded.title, sort_title = excluded.sort_title,
			artist = excluded.artist, artist_id = excluded.artist_id, album_id = excluded.album_id, album = excluded.album,
			album_artist = excluded.album_artist, disc = excluded.disc, track = excluded.track, year = excluded.year,
			genres = excluded.genres, duration_ms = excluded.duration_ms, container = excluded.container,
			codec = excluded.codec, bitrate = excluded.bitrate, sample_rate = excluded.sample_rate,
			bit_depth = excluded.bit_depth, channels = excluded.channels, art = excluded.art, lyrics = excluded.lyrics,
			lyrics_text = excluded.lyrics_text, mb_recording = excluded.mb_recording, mb_album = excluded.mb_album,
			gain_track = excluded.gain_track, peak_track = excluded.peak_track, gain_album = excluded.gain_album,
			peak_album = excluded.peak_album, search = excluded.search, missing_since = NULL, updated_at = excluded.updated_at,
			ctime = excluded.ctime, mb_release_group = excluded.mb_release_group,
			-- Lyrics found online were found for the song the row was then (its artist and
			-- title). A file put right as another song is asked about afresh: it kept the
			-- other song's words for good, or was not asked about for a month.
			lyrics_online = CASE WHEN music_tracks.identity <> excluded.identity THEN '' ELSE music_tracks.lyrics_online END,
			lyrics_online_at = CASE WHEN music_tracks.identity <> excluded.identity THEN 0 ELSE music_tracks.lyrics_online_at END,
			loudness_tries = CASE WHEN music_tracks.mtime <> excluded.mtime OR music_tracks.size <> excluded.size THEN 0 ELSE music_tracks.loudness_tries END,
			-- A measurement is of the file as it was. Whether it still holds went by the
			-- file's date alone: a file replaced by one of another size with the same date
			-- on it (a converter or a sync that keeps dates) kept the old file's loudness
			-- and, worse, its measured length, which players trust.
			loudness_mtime = CASE WHEN music_tracks.size <> excluded.size THEN 0 ELSE music_tracks.loudness_mtime END`,
		t.ID, t.FolderID, t.Path, t.Size, t.Mtime, t.Identity, t.Title, t.SortTitle, t.Artist, t.Credits[0].ID, albumID, t.Album.title(), t.AlbumArtist,
		t.Disc, t.Track, t.Year, genres, t.DurationMs, t.Container, t.Codec, t.Bitrate, t.SampleRate, t.BitDepth, t.Channels,
		t.Art, t.Lyrics, t.LyricsText, t.MBRecording, t.MBAlbum, nullF(t.GainTrack), nullF(t.PeakTrack), nullF(t.GainAlbum), nullF(t.PeakAlbum), t.Search,
		added, now, t.Ctime, t.MBReleaseGroup); err != nil {
		return err
	}
	if _, err := execSQL(ctx, tx, `DELETE FROM music_track_artists WHERE track_id = ?`, t.ID); err != nil {
		return err
	}
	for i, a := range t.Credits {
		if _, err := execSQL(ctx, tx, `INSERT OR IGNORE INTO music_track_artists (track_id, artist_id, position) VALUES (?, ?, ?)`, t.ID, a.ID, i); err != nil {
			return err
		}
	}
	// Its genres, a row each: what the list of genres and "songs of this genre" go by.
	if _, err := execSQL(ctx, tx, `DELETE FROM music_track_genres WHERE track_id = ?`, t.ID); err != nil {
		return err
	}
	for i, g := range t.Genres {
		key := GenreKey(g)
		if key == "" {
			continue
		}
		if _, err := execSQL(ctx, tx, `INSERT OR IGNORE INTO music_track_genres (track_id, genre_key, genre, position) VALUES (?, ?, ?, ?)`, t.ID, key, strings.TrimSpace(g), i); err != nil {
			return err
		}
	}
	return nil
}

// GenreKey is what a genre is found and counted by: its name with ASCII letters in lower
// case and without spaces, hyphens or underscores, so that "Hip-Hop", "hip hop" and
// "HipHop" are one genre (a library tagged by many hands has all three). Nothing else is
// folded: "R&B" and "RnB" stay two. (ASCII only, as the database's own lower() is: the
// rows written when the table was made were keyed by that.)
func GenreKey(name string) string {
	b := make([]byte, 0, len(name))
	for i := 0; i < len(name); i++ {
		switch c := name[i]; {
		case c >= 'A' && c <= 'Z':
			b = append(b, c+'a'-'A')
		case c == ' ' || c == '-' || c == '_':
		default:
			b = append(b, c)
		}
	}
	return strings.TrimSpace(string(b))
}

func (a *MusicAlbumRow) title() string {
	if a == nil {
		return ""
	}
	return a.Title
}

func nullF(f *float64) sql.NullFloat64 {
	if f == nil {
		return sql.NullFloat64{}
	}
	return sql.NullFloat64{Float64: *f, Valid: true}
}

// SetMusicTrackLyrics records where a track's lyrics are now (a lyrics file appeared
// beside it, or went).
func (s *Store) SetMusicTrackLyrics(ctx context.Context, id, kind string) error {
	_, err := execSQL(ctx, s.db, `UPDATE music_tracks SET lyrics = ? WHERE id = ?`, kind, id)
	return err
}

// MusicLyricsWanted is a song with no lyrics of its own, to be looked up.
type MusicLyricsWanted struct {
	ID         string
	Identity   string // which song the row was when it was listed (see SetMusicOnlineLyrics)
	Title      string
	Artist     string // the artist the song is filed under
	Album      string
	DurationMs int64
}

// MusicTracksWantingLyrics lists the songs that have no lyrics of their own and none
// found online, and were not asked about since `since` (Unix seconds): newest first.
func (s *Store) MusicTracksWantingLyrics(ctx context.Context, since int64) ([]MusicLyricsWanted, error) {
	var out []MusicLyricsWanted
	if err := each(ctx, s.db, func(rows row) error {
		var w MusicLyricsWanted
		if err := rows.Scan(&w.ID, &w.Identity, &w.Title, &w.Artist, &w.Album, &w.DurationMs); err != nil {
			return err
		}
		out = append(out, w)
		return nil
	}, `SELECT t.id, t.identity, t.title, COALESCE(NULLIF(ar.name, ''), t.artist), t.album, t.duration_ms
		FROM music_tracks t LEFT JOIN music_artists ar ON ar.id = t.artist_id
		WHERE t.missing_since IS NULL AND t.lyrics = '' AND t.lyrics_online = '' AND t.lyrics_online_at < ?
		ORDER BY t.added_at DESC, t.id`, since); err != nil {
		return nil, err
	}
	return out, nil
}

// SetMusicOnlineLyrics keeps what a look-up found for a song ("" = nothing found) and
// when it was made. identity is the song the row was when it was asked about: a look-up
// walks a list read once, at a song every second or so, and a scan may have put the row's
// file right as another song meanwhile. The answer is then the old song's, and is dropped
// (it was kept, under a fresh date, and the row never asked about again).
func (s *Store) SetMusicOnlineLyrics(ctx context.Context, id, identity, text string, at int64) error {
	_, err := execSQL(ctx, s.db, `UPDATE music_tracks SET lyrics_online = ?, lyrics_online_at = ? WHERE id = ? AND identity = ?`, text, at, id, identity)
	return err
}

// MarkMusicMissing hides tracks whose files are gone. The rows stay: a file that comes
// back (a drive mounted again, a folder moved back) is the same song, played as often
// and still a favourite.
func (s *Store) MarkMusicMissing(ctx context.Context, ids []string) error {
	now := Now()
	for _, id := range ids {
		if _, err := execSQL(ctx, s.db, `UPDATE music_tracks SET missing_since = ? WHERE id = ? AND missing_since IS NULL`, now, id); err != nil {
			return err
		}
	}
	return nil
}

// PurgeMusicMissing removes the rows of files gone since before `before`, with what
// profiles noted about them, and returns how many went.
func (s *Store) PurgeMusicMissing(ctx context.Context, folderID int64, before time.Time) (int, error) {
	ctx, tx, err := s.begin(ctx)
	if err != nil {
		return 0, err
	}
	defer tx.Rollback()
	cut := before.UTC().Format(TimeFormat)
	if _, err := execSQL(ctx, tx, `DELETE FROM music_user_data WHERE kind = 'track' AND ref_id IN
		(SELECT id FROM music_tracks WHERE folder_id = ? AND missing_since IS NOT NULL AND missing_since < ?)`, folderID, cut); err != nil {
		return 0, err
	}
	res, err := execSQL(ctx, tx, `DELETE FROM music_tracks WHERE folder_id = ? AND missing_since IS NOT NULL AND missing_since < ?`, folderID, cut)
	if err != nil {
		return 0, err
	}
	n, _ := res.RowsAffected()
	return int(n), tx.Commit()
}

// MoveMusicUserData gives what profiles noted about one track to another (the file was
// replaced by another file of the same song while both were there): plays are added,
// a favourite stays a favourite. The first track's notes are removed.
func (s *Store) MoveMusicUserData(ctx context.Context, fromID, toID string) error {
	ctx, tx, err := s.begin(ctx)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if _, err := execSQL(ctx, tx, `INSERT INTO music_user_data (scope_id, kind, ref_id, play_count, last_played_at, is_favorite, favorited_at)
		SELECT scope_id, 'track', ?, play_count, last_played_at, is_favorite, favorited_at FROM music_user_data WHERE kind = 'track' AND ref_id = ?
		ON CONFLICT(scope_id, kind, ref_id) DO UPDATE SET
			play_count = music_user_data.play_count + excluded.play_count,
			last_played_at = CASE WHEN excluded.last_played_at IS NULL OR music_user_data.last_played_at > excluded.last_played_at
				THEN music_user_data.last_played_at ELSE excluded.last_played_at END,
			is_favorite = MAX(music_user_data.is_favorite, excluded.is_favorite),
			favorited_at = COALESCE(music_user_data.favorited_at, excluded.favorited_at)`, toID, fromID); err != nil {
		return err
	}
	if _, err := execSQL(ctx, tx, `DELETE FROM music_user_data WHERE kind = 'track' AND ref_id = ?`, fromID); err != nil {
		return err
	}
	// Playlists that hold the song go on holding it, and its listens are the heir's.
	if err := movePlaylistEntries(ctx, tx, fromID, toID); err != nil {
		return err
	}
	if _, err := execSQL(ctx, tx, `UPDATE OR IGNORE music_plays SET track_id = ? WHERE track_id = ?`, toID, fromID); err != nil {
		return err
	}
	return tx.Commit()
}

// DeleteMusicTrack removes one track row (its notes were moved or are not wanted).
func (s *Store) DeleteMusicTrack(ctx context.Context, id string) error {
	_, err := execSQL(ctx, s.db, `DELETE FROM music_tracks WHERE id = ?`, id)
	return err
}

// RenameMusicArtist sets the spelling an artist is shown with (the artist folder's).
// RenameMusicArtist spells an artist as their folder is spelled. keep is every spelling
// that is as good (the names of all the folders that are this artist's): an artist spelled
// as one of them is left so. With two folders for one artist ("Beyonce" and "Beyoncé", or
// one in each of two music folders) the artist was respelled to each in turn at every
// pass, and the library's counter moved with nothing changed.
func (s *Store) RenameMusicArtist(ctx context.Context, id, name, sortName string, keep ...string) error {
	q := SQL(`UPDATE music_artists SET name = ?, sort_name = ? WHERE id = ? AND (name <> ? OR sort_name <> ?)`)
	args := []any{name, sortName, id, name, sortName}
	if len(keep) > 0 {
		q += ` AND (name = ? OR name NOT IN (` + placeholders(len(keep)) + `))`
		args = append(append(args, name), anys(keep)...)
	}
	_, err := execSQL(ctx, s.db, q, args...)
	return err
}

// RefreshMusicCatalog brings albums and artists in line with the tracks after the scan of
// one folder: counts, lengths and pictures are those of the files that are there, and
// albums and artists that no track names any more are removed. albumArt and artistArt are
// the pictures found in that folder's own folders (album id / artist id to hash): they
// come before a song's own picture.
func (s *Store) RefreshMusicCatalog(ctx context.Context, folderID int64, albumArt, artistArt map[string]string) error {
	// In short pieces, each a write of its own. As one transaction this held the database
	// for writing for as long as every album and every artist took (0.8 s at 100,000
	// songs), and whatever else wanted to write waited behind it: a player's report of
	// where it is, a favourite, the scan itself. Nothing is lost by the pieces: what they
	// write is worked out from the songs each time, so a refresh that stops half-way is
	// finished by the next one (the scanner counts the catalog as in line only when this
	// returns nil).
	changes, err := folderArtChanges(ctx, s.db, folderID, albumArt, artistArt)
	if err != nil {
		return err
	}
	if len(changes) > 0 {
		if err := s.write(ctx, func(ctx context.Context, tx *sql.Tx) error { return applyFolderArt(ctx, tx, changes) }); err != nil {
			return err
		}
	}
	for _, piece := range []struct {
		gone, figures, ids SQL
	}{
		{musicAlbumsGone, musicAlbumFigures, `SELECT id FROM music_albums ORDER BY id`},
		{musicArtistsGone, musicArtistFigures, `SELECT id FROM music_artists ORDER BY id`},
	} {
		if _, err := execSQL(ctx, s.db, piece.gone); err != nil {
			return err
		}
		ids, err := all(ctx, s.db, value[string], piece.ids)
		if err != nil {
			return err
		}
		for start := 0; start < len(ids); start += musicCatalogAtOnce {
			part := ids[start:min(len(ids), start+musicCatalogAtOnce)]
			if _, err := execSQL(ctx, s.db, piece.figures+` WHERE id IN (`+placeholders(len(part))+`)`, anys(part)...); err != nil {
				return err
			}
		}
	}
	return nil
}

// ResortMusic makes every artist's, album's and song's sort name anew from its name by
// sortName (the rule changed: music.SortName), where it differs, and says how many it
// changed. Read first, then written in pieces of musicCatalogAtOnce rows, each a write of
// its own (see RefreshMusicCatalog): one that stops half-way is finished by the next.
func (s *Store) ResortMusic(ctx context.Context, sortName func(string) string) (int, error) {
	type change struct{ id, sort string }
	changed := 0
	for _, t := range []struct{ read, write SQL }{
		{`SELECT id, name, sort_name FROM music_artists`, `UPDATE music_artists SET sort_name = ? WHERE id = ?`},
		{`SELECT id, title, sort_title FROM music_albums`, `UPDATE music_albums SET sort_title = ? WHERE id = ?`},
		{`SELECT id, title, sort_title FROM music_tracks`, `UPDATE music_tracks SET sort_title = ? WHERE id = ?`},
	} {
		var changes []change
		if err := each(ctx, s.db, func(rows row) error {
			var id, name, sorted string
			if err := rows.Scan(&id, &name, &sorted); err != nil {
				return err
			}
			if want := sortName(name); want != sorted {
				changes = append(changes, change{id, want})
			}
			return nil
		}, t.read); err != nil {
			return changed, err
		}
		for start := 0; start < len(changes); start += musicCatalogAtOnce {
			part := changes[start:min(len(changes), start+musicCatalogAtOnce)]
			if err := s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
				for _, c := range part {
					if _, err := execSQL(ctx, tx, t.write, c.sort, c.id); err != nil {
						return err
					}
				}
				return nil
			}); err != nil {
				return changed, err
			}
			changed += len(part)
		}
	}
	return changed, nil
}

// MusicArtAsItIs, in place of a picture, says that the folder could not be looked into:
// what the album or artist shows is left as it is.
const MusicArtAsItIs = "?"

// setFolderArt writes down the pictures one folder's scan found in its folders, for the
// albums and artists that have songs in that folder, and takes away the ones it no longer
// found (the cover file was removed). Albums and artists of other folders are not its
// business; each row is written only when it differs.
//
// An album (or an artist) with songs in several music folders can have a cover file in
// each. The picture is the one of the music folder added first that has one, and a folder
// takes away only what it gave (folder_art_from): each folder wrote its own over the
// other's, and the cover, with the library's counter, changed at every pass.
// folderArtChange is one album's or artist's folder picture to be written.
type folderArtChange struct {
	table   SQL
	id, art string
	from    int64
}

// folderArtChanges works out, by reading alone, what setting the pictures found in a
// folder's own folders would change. (The reading is the slow part, 0.2 s at 100,000
// songs: it is done before the write begins, so the database is not held for it. One
// scan of a folder runs at a time, so nothing it read changes before it writes.)
func folderArtChanges(ctx context.Context, r runner, folderID int64, albumArt, artistArt map[string]string) ([]folderArtChange, error) {
	var changes []folderArtChange
	for _, kind := range []struct {
		table, own, elsewhere SQL
		found                 map[string]string
	}{
		{"music_albums", `SELECT DISTINCT album_id FROM music_tracks WHERE folder_id = ?1 AND album_id IS NOT NULL`,
			`SELECT 1 FROM music_tracks t WHERE t.album_id = x.id AND t.folder_id <> ?1`, albumArt},
		{"music_artists", `SELECT artist_id FROM music_tracks WHERE folder_id = ?1
			UNION SELECT ta.artist_id FROM music_track_artists ta JOIN music_tracks t ON t.id = ta.track_id WHERE t.folder_id = ?1`,
			`SELECT 1 FROM music_tracks t WHERE t.artist_id = x.id AND t.folder_id <> ?1`, artistArt},
	} {
		// (A folder that is no longer a music folder gave nothing: 0.)
		if err := each(ctx, r, func(rows row) error {
			var id, has string
			var from int64
			var elsewhere bool
			if err := rows.Scan(&id, &has, &from, &elsewhere); err != nil {
				return err
			}
			want := kind.found[id]
			switch {
			case want == MusicArtAsItIs:
			case want != "":
				// A music folder added earlier gave one: it stays.
				if from != 0 && from < folderID {
					return nil
				}
				if want != has || from != folderID {
					changes = append(changes, folderArtChange{kind.table, id, want, folderID})
				}
			case from == folderID:
				changes = append(changes, folderArtChange{kind.table, id, "", 0}) // what this folder gave is gone from it
			case from == 0 && has != "" && !elsewhere:
				// (Written before it was kept where a picture came from: it can only have
				// come from here, where the songs are. One with songs in another folder
				// too may have it from there: this folder having none says nothing.)
				changes = append(changes, folderArtChange{kind.table, id, "", 0})
			}
			return nil
		}, `SELECT x.id, x.folder_art,
			CASE WHEN x.folder_art_from IN (SELECT id FROM music_folders WHERE removed_at IS NULL) THEN x.folder_art_from ELSE 0 END,
			EXISTS (`+kind.elsewhere+`) FROM `+kind.table+` x WHERE x.id IN (`+kind.own+`)`, folderID); err != nil {
			return nil, err
		}
	}
	return changes, nil
}

// applyFolderArt writes what folderArtChanges found.
func applyFolderArt(ctx context.Context, tx *sql.Tx, changes []folderArtChange) error {
	for _, c := range changes {
		if _, err := execSQL(ctx, tx, `UPDATE `+c.table+` SET folder_art = ?, folder_art_from = NULLIF(?, 0) WHERE id = ?`, c.art, c.from, c.id); err != nil {
			return err
		}
	}
	return nil
}

// refreshMusicCatalog removes the albums and artists nothing names and sets each one's
// figures and its picture: the folder's own when it has one, else the songs'. One write a
// row, and a row that is as it should be is not changed by it (the library's counter goes
// by changes: see migration 0056).
// musicCatalogAtOnce is how many albums (or artists) one write of RefreshMusicCatalog
// brings in line: a few milliseconds of the database held for writing at 100,000 songs.
// A variable for the tests' sake only.
var musicCatalogAtOnce = 200

const musicPresent = `t.missing_since IS NULL`

// What brings the catalog in line with the songs. The two "figures" statements set every
// row when they stand alone, and the rows named when ` WHERE id IN (…)` follows them.
const (
	musicAlbumsGone SQL = `DELETE FROM music_albums WHERE NOT EXISTS (SELECT 1 FROM music_tracks t WHERE t.album_id = music_albums.id)`

	musicAlbumFigures SQL = `UPDATE music_albums SET
			track_count = (SELECT COUNT(*) FROM music_tracks t WHERE t.album_id = music_albums.id AND ` + musicPresent + `),
			duration_ms = (SELECT COALESCE(SUM(t.duration_ms), 0) FROM music_tracks t WHERE t.album_id = music_albums.id AND ` + musicPresent + `),
			year = (SELECT COALESCE(MAX(t.year), 0) FROM music_tracks t WHERE t.album_id = music_albums.id AND ` + musicPresent + `),
			added_at = COALESCE((SELECT MAX(t.added_at) FROM music_tracks t WHERE t.album_id = music_albums.id AND ` + musicPresent + `), added_at),
			art = CASE WHEN folder_art <> '' THEN folder_art ELSE COALESCE((SELECT t.art FROM music_tracks t WHERE t.album_id = music_albums.id AND ` + musicPresent + ` AND t.art <> ''
				GROUP BY t.art ORDER BY COUNT(*) DESC, MIN(t.disc), MIN(t.track) LIMIT 1), '') END`

	musicArtistsGone SQL = `DELETE FROM music_artists WHERE
			NOT EXISTS (SELECT 1 FROM music_tracks t WHERE t.artist_id = music_artists.id)
			AND NOT EXISTS (SELECT 1 FROM music_track_artists ta WHERE ta.artist_id = music_artists.id)
			AND NOT EXISTS (SELECT 1 FROM music_albums al WHERE al.artist_id = music_artists.id)`

	// An artist is pictured by their folder's picture, else by the newest song they lead
	// that has a picture, else by the newest they are a guest on.
	musicArtistFigures SQL = `UPDATE music_artists SET art = CASE WHEN folder_art <> '' THEN folder_art ELSE COALESCE(
			(SELECT CASE WHEN t.art <> '' THEN t.art ELSE al.art END FROM music_tracks t LEFT JOIN music_albums al ON al.id = t.album_id
				WHERE t.artist_id = music_artists.id AND ` + musicPresent + ` AND (t.art <> '' OR COALESCE(al.art, '') <> '')
				ORDER BY t.added_at DESC, t.id LIMIT 1),
			(SELECT CASE WHEN t.art <> '' THEN t.art ELSE al.art END FROM music_track_artists ta JOIN music_tracks t ON t.id = ta.track_id
				LEFT JOIN music_albums al ON al.id = t.album_id
				WHERE ta.artist_id = music_artists.id AND ` + musicPresent + ` AND (t.art <> '' OR COALESCE(al.art, '') <> '')
				ORDER BY t.added_at DESC, t.id LIMIT 1),
			'') END`
)

// refreshMusicCatalog brings the whole catalog in line inside one transaction that is
// open: for a change that must be all or nothing with it (a music folder removed).
// RefreshMusicCatalog is the form a scan uses, in short pieces.
func refreshMusicCatalog(ctx context.Context, tx *sql.Tx) error {
	for _, q := range []SQL{musicAlbumsGone, musicAlbumFigures, musicArtistsGone, musicArtistFigures} {
		if _, err := execSQL(ctx, tx, q); err != nil {
			return err
		}
	}
	return nil
}

// MusicArtInUse lists the hashes of every picture a track, album or artist shows. The songs
// of a folder taken out of the library show none: they are read again if they come back.
func (s *Store) MusicArtInUse(ctx context.Context) (map[string]bool, error) {
	out := map[string]bool{}
	if err := each(ctx, s.db, func(rows row) error {
		var h string
		if err := rows.Scan(&h); err != nil {
			return err
		}
		out[h] = true
		return nil
	}, `SELECT art FROM music_tracks WHERE art <> '' AND folder_id IN (SELECT id FROM music_folders WHERE removed_at IS NULL)
		UNION SELECT art FROM music_albums WHERE art <> '' UNION SELECT art FROM music_artists WHERE art <> ''`); err != nil {
		return nil, err
	}
	return out, nil
}

// ---- what the clients read ----

// MusicCounts is how much music there is (files that are there).
type MusicCounts struct {
	Tracks  int `json:"tracks"`
	Albums  int `json:"albums"`
	Artists int `json:"artists"`
}

// albumMinTracks: a song that names an album is not by itself an album. A library of
// single songs would otherwise show hundreds of one-song "albums"; an album is listed
// once two of its songs are there.
const albumMinTracks = 2

func (s *Store) MusicCounts(ctx context.Context) (MusicCounts, error) {
	var c MusicCounts
	err := queryRowSQL(ctx, s.db, `SELECT
		(SELECT COUNT(*) FROM music_tracks WHERE missing_since IS NULL),
		(SELECT COUNT(*) FROM music_albums WHERE track_count >= ?),
		(SELECT COUNT(*) FROM music_artists a WHERE EXISTS (SELECT 1 FROM music_tracks t WHERE t.artist_id = a.id AND t.missing_since IS NULL))`, albumMinTracks).
		Scan(&c.Tracks, &c.Albums, &c.Artists)
	return c, err
}

// MusicTrackQuery chooses and orders tracks.
type MusicTrackQuery struct {
	IDs      []string // these tracks, in this order (the other filters still apply)
	ArtistID string   // everything the artist is credited on
	AlbumID  string
	Favorite bool
	Played   bool   // only tracks the profile has played
	Search   string // folded words, all of which must be found
	Genre    string // only songs of this genre (any spelling of its name: see GenreKey)
	// YearFrom, YearTo: only songs of these years (0: no bound). A song with no year is
	// in no range.
	YearFrom, YearTo int
	// Sort: "title" (default), "artist", "album" (by album, then disc and track), "added",
	// "plays", "recent" (last played), "favorited", "duration", "year", "random".
	Sort string
	// Dir turns a sort around: "asc" or "desc". Empty is the sort's own way (titles from
	// A, the newest, the most played and the latest first).
	Dir string
	// Seed makes "random" one order that can be paged through: the same seed, the same order.
	Seed   int64
	Limit  int
	Offset int
}

// musicOrder is one way to sort: what it goes by, which way round that is by itself,
// and what settles the order among equals (always the same way round, and ending in an
// id, so that a list read in pages has every row once).
type musicOrder struct {
	keys []SQL
	desc bool
	ties SQL
}

// sql writes the ORDER BY. dir ("asc", "desc" or "") turns the keys around; where a key
// can be unknown (no year, never played) [last] names the unknown ones, which come last
// whichever way round the rest is.
func (o musicOrder) sql(dir string, last ...SQL) SQL {
	desc := o.desc
	switch dir {
	case "asc":
		desc = false
	case "desc":
		desc = true
	}
	var parts []SQL
	for _, l := range last {
		parts = append(parts, `CASE WHEN `+l+` THEN 1 ELSE 0 END`)
	}
	for _, k := range o.keys {
		if desc {
			k += ` DESC`
		}
		parts = append(parts, k)
	}
	return joinSQL(append(parts, o.ties), `, `)
}

// randomOrder is "random" for one seed: an order with no meaning that is the same every
// time it is asked for with that seed, so it can be read in pages. Ids are made of
// random letters (a song's) or of a hash (an album's, an artist's); two stretches of an
// id, taken from where the seed says, sort rows in a way that has nothing to do with
// their names.
func randomOrder(idCol SQL, seed int64) SQL {
	if seed < 0 {
		seed = -seed
	}
	// One letter from each of eight places the seed picks: every letter has its part.
	// (It was two stretches of seven: the first decided every order, so there were 23
	// "random" orders in all, and a seed of 0 was the order of the ids.)
	x := uint64(seed)*0x9E3779B97F4A7C15 + 0x632BE59BD9B4E019
	parts := make([]SQL, 0, 9)
	for i := 0; i < 8; i++ {
		x ^= x >> 31
		x *= 0xBF58476D1CE4E5B9
		x ^= x >> 29
		parts = append(parts, `substr(`+idCol+`, `+sqlInt(int64(1+x%32))+`, 1)`)
	}
	return joinSQL(parts, ` || `) + `, ` + idCol
}

var musicTrackOrders = map[string]musicOrder{
	"title":     {[]SQL{`t.sort_title`}, false, `ar.sort_name, t.id`},
	"artist":    {[]SQL{`ar.sort_name`}, false, `COALESCE(al.sort_title, ''), t.disc, t.track, t.sort_title, t.id`},
	"album":     {[]SQL{`COALESCE(al.sort_title, '')`}, false, `COALESCE(t.album_id, ''), t.disc, t.track, t.sort_title, t.id`},
	"added":     {[]SQL{`t.added_at`}, true, `COALESCE(al.sort_title, ''), t.disc, t.track, t.id`},
	"plays":     {[]SQL{`COALESCE(u.play_count, 0)`, `u.last_played_at`}, true, `t.sort_title, t.id`},
	"recent":    {[]SQL{`u.last_played_at`}, true, `t.id`},
	"favorited": {[]SQL{`u.favorited_at`}, true, `t.sort_title, t.id`},
	"duration":  {[]SQL{`t.duration_ms`}, false, `t.sort_title, t.id`},
	"year":      {[]SQL{`t.year`}, true, `COALESCE(al.sort_title, ''), t.disc, t.track, t.sort_title, t.id`},
}

const musicTrackCols = `t.id, t.title, t.artist, t.artist_id, COALESCE(t.album_id, ''), t.album, t.album_artist, t.disc, t.track, t.year,
	t.duration_ms, t.container, t.codec, t.bitrate, t.sample_rate, t.bit_depth, t.channels, t.size,
	CASE WHEN t.art <> '' THEN t.art ELSE COALESCE(al.art, '') END,
	CASE WHEN t.lyrics <> '' THEN t.lyrics WHEN t.lyrics_online <> '' THEN 'online' ELSE '' END, t.gain_track, t.gain_album, t.peak_track, t.peak_album, t.added_at, t.path, t.mtime, t.genres,
	-- A file replaced since it was measured keeps its loudness until it is measured again
	-- (the same song from another file: the old figure is a far better guess than none).
	-- Its length it does not keep: a length is taken on trust for what is loaded into
	-- memory, and what was measured was another file.
	t.loudness, t.true_peak, al.loudness, al.true_peak, CASE WHEN t.loudness_mtime = t.mtime THEN t.measured_ms END,
	COALESCE(u.is_favorite, 0), COALESCE(u.play_count, 0), u.last_played_at`

const musicTrackFrom = ` FROM music_tracks t
	LEFT JOIN music_albums al ON al.id = t.album_id
	LEFT JOIN music_artists ar ON ar.id = t.artist_id
	LEFT JOIN music_user_data u ON u.scope_id = ? AND u.kind = 'track' AND u.ref_id = t.id`

// musicTrackCountFrom is what the songs of a list are counted over: the songs alone, and
// the profile's marks only when the list is chosen by them (liked, played). A list's
// columns come from four tables, and its count was made over all four: the database
// looked up an album, an artist and a mark for every song only to say how many songs
// there were (a quarter of a second in a library of a hundred thousand, at every list).
func musicTrackCountFrom(marks bool) SQL {
	if marks {
		return ` FROM music_tracks t LEFT JOIN music_user_data u ON u.scope_id = ? AND u.kind = 'track' AND u.ref_id = t.id`
	}
	return ` FROM music_tracks t`
}

func scanMusicTrack(rows interface{ Scan(...any) error }) (model.MusicTrack, error) {
	var t model.MusicTrack
	var gt, ga, gtPeak, gaPeak, loud, peak, albumLoud, albumPeak sql.NullFloat64
	var measured sql.NullInt64
	var added, genres string
	var last sql.NullString
	var fav int
	if err := rows.Scan(&t.ID, &t.Title, &t.Artist, &t.ArtistID, &t.AlbumID, &t.Album, &t.AlbumArtist, &t.Disc, &t.Track, &t.Year,
		&t.DurationMs, &t.Container, &t.Codec, &t.Bitrate, &t.SampleRate, &t.BitDepth, &t.Channels, &t.Size,
		&t.Art, &t.Lyrics, &gt, &ga, &gtPeak, &gaPeak, &added, &t.Path, &t.Mtime, &genres, &loud, &peak, &albumLoud, &albumPeak, &measured, &fav, &t.PlayCount, &last); err != nil {
		return t, err
	}
	t.Rev = model.FileRev(t.Size, t.Mtime)
	if genres != "" {
		_ = json.Unmarshal([]byte(genres), &t.Genres) // as the scan wrote it; a list that cannot be read is no genres
	}
	if measured.Valid && measured.Int64 > 0 {
		t.MeasuredMs = &measured.Int64
	}
	if loud.Valid {
		t.Loudness = &loud.Float64
	}
	if peak.Valid {
		t.Peak = &peak.Float64
	}
	if albumLoud.Valid {
		t.AlbumLoudness = &albumLoud.Float64
	}
	if albumPeak.Valid {
		t.AlbumPeak = &albumPeak.Float64
	}
	if gt.Valid {
		t.GainTrack = &gt.Float64
	}
	if ga.Valid {
		t.GainAlbum = &ga.Float64
	}
	t.GainTrackPeak, t.GainAlbumPeak = peakDBFS(gtPeak), peakDBFS(gaPeak)
	t.AddedAt = ParseTime(added)
	if last.Valid && last.String != "" {
		lt := ParseTime(last.String)
		t.LastPlayedAt = &lt
	}
	t.Favorite = fav == 1
	t.Lossless = model.LosslessCodec(t.Codec)
	return t, nil
}

// peakDBFS is a ReplayGain peak (linear, 1 = full scale) in dBFS; nil for none, and for a
// peak of silence (no level to hold a gain under).
func peakDBFS(p sql.NullFloat64) *float64 {
	if !p.Valid || p.Float64 <= 0 || math.IsInf(p.Float64, 0) || math.IsNaN(p.Float64) {
		return nil
	}
	db := math.Round(20*math.Log10(p.Float64)*100) / 100
	return &db
}

// musicTrackList is the two questions a list of songs asks: how many songs the query
// chooses in all, and which are on its page (their ids, in its order).
func musicTrackList(scope string, q MusicTrackQuery) (count SQL, countArgs []any, page SQL, pageArgs []any) {
	where := []SQL{`t.missing_since IS NULL`}
	args := []any{scope}
	if len(q.IDs) > 0 {
		where = append(where, `t.id IN (`+placeholders(len(q.IDs))+`)`)
		for _, id := range q.IDs {
			args = append(args, id)
		}
	}
	if q.ArtistID != "" {
		where = append(where, `t.id IN (SELECT track_id FROM music_track_artists WHERE artist_id = ?)`)
		args = append(args, q.ArtistID)
	}
	if q.AlbumID != "" {
		where = append(where, `t.album_id = ?`)
		args = append(args, q.AlbumID)
	}
	if q.Favorite {
		where = append(where, `u.is_favorite = 1`)
	}
	if q.Played || q.Sort == "recent" {
		where = append(where, `u.last_played_at IS NOT NULL`)
	}
	for _, word := range strings.Fields(q.Search) {
		where = append(where, `t.search LIKE ? ESCAPE '\'`)
		args = append(args, "%"+likeEscape(word)+"%")
	}
	if key := GenreKey(q.Genre); q.Genre != "" { // (a name that folds to nothing, "-", is a genre nothing has: not "no filter")
		where = append(where, `t.id IN (SELECT track_id FROM music_track_genres WHERE genre_key = ?)`)
		args = append(args, key)
	}
	if q.YearFrom > 0 {
		where = append(where, `t.year >= ?`)
		args = append(args, q.YearFrom)
	}
	if q.YearTo > 0 {
		where = append(where, `t.year BETWEEN 1 AND ?`)
		args = append(args, q.YearTo)
	}
	cond := ` WHERE ` + joinSQL(where, ` AND `)

	countFrom, countArgs := musicTrackCountFrom(q.Favorite || q.Played || q.Sort == "recent"), args
	if !(q.Favorite || q.Played || q.Sort == "recent") {
		countArgs = args[1:] // (the first is the profile, for the marks that are not asked about)
	}
	count = `SELECT COUNT(*)` + countFrom + cond
	var order SQL
	switch o, known := musicTrackOrders[q.Sort]; {
	case q.Sort == "random":
		order = randomOrder(`t.id`, q.Seed)
	case q.Sort == "album":
		order = o.sql(q.Dir, `t.album_id IS NULL`) // songs on no album last, both ways
	case q.Sort == "year":
		order = o.sql(q.Dir, `t.year = 0`)
	case q.Sort == "favorited":
		order = o.sql(q.Dir, `u.favorited_at IS NULL`)
	case known:
		order = o.sql(q.Dir)
	default:
		order = musicTrackOrders["title"].sql(q.Dir)
	}
	// (Songs asked for by their ids, in no sort, are put in the order asked by the caller,
	// and the page is cut from that order.)
	page = `SELECT t.id` + musicTrackFrom + cond
	if byIDs := len(q.IDs) > 0 && q.Sort == ""; !byIDs {
		page += ` ORDER BY ` + order
		if q.Limit > 0 {
			page += ` LIMIT ? OFFSET ?`
			args = append(args, q.Limit, q.Offset)
		}
	}
	return count, countArgs, page, args
}

// ListMusicTracks lists the tracks a query chooses, for one profile, and how many there
// are in all (before Limit and Offset).
func (s *Store) ListMusicTracks(ctx context.Context, scope string, q MusicTrackQuery) ([]model.MusicTrack, int, error) {
	count, countArgs, page, pageArgs := musicTrackList(scope, q)
	var total int
	if err := queryRowSQL(ctx, s.db, count, countArgs...).Scan(&total); err != nil {
		return nil, 0, err
	}
	// The ids of the page first, then the page's rows. Whole rows were sorted: a song's
	// thirty-odd columns, with its album, its artist and the profile's mark looked up for
	// every song of the library, and for a page far down the list the sorter held every
	// row before it (a page from the middle of a hundred thousand songs took three times
	// as long as the first).
	ids, err := s.musicIDs(ctx, page, pageArgs...)
	if err != nil {
		return nil, 0, err
	}
	// Songs asked for by their ids, in no sort: in the order asked, and the page cut from
	// that order (it was cut in title order, and only then put in the order asked).
	if byIDs := len(q.IDs) > 0 && q.Sort == ""; byIDs {
		found := make(map[string]bool, len(ids))
		for _, id := range ids {
			found[id] = true
		}
		ids = ids[:0]
		for _, id := range q.IDs {
			if found[id] {
				ids = append(ids, id)
				delete(found, id)
			}
		}
		if q.Limit > 0 {
			from := min(q.Offset, len(ids))
			ids = ids[from:min(from+q.Limit, len(ids))]
		}
	}
	out, err := s.musicTracksByID(ctx, scope, ids)
	if err != nil {
		return nil, 0, err
	}
	if err := s.fillMusicCredits(ctx, out); err != nil {
		return nil, 0, err
	}
	return out, total, nil
}

// musicIDs runs a question whose answer is ids, in its order.
func (s *Store) musicIDs(ctx context.Context, query SQL, args ...any) ([]string, error) {
	var ids []string
	if err := each(ctx, s.db, func(rows row) error {
		var id string
		if err := rows.Scan(&id); err != nil {
			return err
		}
		ids = append(ids, id)
		return nil
	}, query, args...); err != nil {
		return nil, err
	}
	return ids, nil
}

// musicRowsAtOnce is how many rows are asked for by their ids in one statement.
const musicRowsAtOnce = 500

// musicTrackRowsSQL asks for n songs by their ids, whole.
func musicTrackRowsSQL(n int) SQL {
	return `SELECT ` + musicTrackCols + musicTrackFrom + ` WHERE t.id IN (` + placeholders(n) + `)`
}

// musicTracksByID reads the songs named, for a profile, in the order they are named.
func (s *Store) musicTracksByID(ctx context.Context, scope string, ids []string) ([]model.MusicTrack, error) {
	byID := make(map[string]model.MusicTrack, len(ids))
	for start := 0; start < len(ids); start += musicRowsAtOnce {
		part := ids[start:min(len(ids), start+musicRowsAtOnce)]

		if err := each(ctx, s.db, func(rows row) error {
			t, err := scanMusicTrack(rows)
			if err != nil {
				return err
			}
			byID[t.ID] = t
			return nil
		}, musicTrackRowsSQL(len(part)), append([]any{scope}, anys(part)...)...); err != nil {
			return nil, err
		}
	}
	out := make([]model.MusicTrack, 0, len(ids))
	for _, id := range ids {
		if t, ok := byID[id]; ok {
			out = append(out, t)
		}
	}
	return out, nil
}

// fillMusicCredits sets each track's Artists (everyone credited, in order).
func (s *Store) fillMusicCredits(ctx context.Context, tracks []model.MusicTrack) error {
	if len(tracks) == 0 {
		return nil
	}
	at := make(map[string]int, len(tracks))
	for i := range tracks {
		at[tracks[i].ID] = i
	}
	// In chunks: SQLite takes a limited number of values in one statement.
	ids := make([]string, 0, len(tracks))
	for id := range at {
		ids = append(ids, id)
	}
	for start := 0; start < len(ids); start += 500 {
		chunk := ids[start:min(len(ids), start+500)]
		args := make([]any, len(chunk))
		for i, id := range chunk {
			args[i] = id
		}

		if err := each(ctx, s.db, func(rows row) error {
			var trackID string
			var ref model.ArtistRef
			if err := rows.Scan(&trackID, &ref.ID, &ref.Name); err != nil {
				return err
			}
			i := at[trackID]
			tracks[i].Artists = append(tracks[i].Artists, ref)
			return nil
		}, `SELECT ta.track_id, a.id, a.name FROM music_track_artists ta JOIN music_artists a ON a.id = ta.artist_id
			WHERE ta.track_id IN (`+placeholders(len(chunk))+`) ORDER BY ta.track_id, ta.position`, args...); err != nil {
			return err
		}
	}
	return nil
}

// GetMusicTrack is one track for a profile (nil when there is none, or its file is gone),
// with the lyrics the file carries.
func (s *Store) GetMusicTrack(ctx context.Context, scope, id string) (*model.MusicTrack, error) {
	row := queryRowSQL(ctx, s.db, `SELECT `+musicTrackCols+musicTrackFrom+` WHERE t.id = ? AND t.missing_since IS NULL`, scope, id)
	t, err := scanMusicTrack(row)
	if errors.Is(err, sql.ErrNoRows) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	if err := queryRowSQL(ctx, s.db, `SELECT lyrics_text, lyrics_online FROM music_tracks WHERE id = ?`, id).Scan(&t.LyricsText, &t.LyricsOnline); err != nil {
		return nil, err
	}
	one := []model.MusicTrack{t}
	if err := s.fillMusicCredits(ctx, one); err != nil {
		return nil, err
	}
	return &one[0], nil
}

// MusicArtistQuery chooses artists.
type MusicArtistQuery struct {
	Search string
	// Guests: also the artists who only appear on other artists' songs. Without it the
	// list is of the artists who lead at least one song.
	Guests   bool
	Favorite bool
	Genre    string // only artists credited on a song of this genre
	// Sort: "name" (default), "plays", "recent" (last played), "tracks", "albums",
	// "favorited", "random". Dir and Seed as for tracks.
	Sort   string
	Dir    string
	Seed   int64
	Limit  int
	Offset int
}

const musicArtistTracks = `(SELECT COUNT(*) FROM music_track_artists ta JOIN music_tracks t ON t.id = ta.track_id WHERE ta.artist_id = a.id AND t.missing_since IS NULL)`

var musicArtistAlbums = `(SELECT COUNT(*) FROM music_albums al WHERE al.artist_id = a.id AND al.track_count >= ` + sqlInt(albumMinTracks) + `)`

var musicArtistCols = `a.id, a.name, a.art, ` + musicArtistTracks + `, ` + musicArtistAlbums + `,
	COALESCE(u.is_favorite, 0), COALESCE(ap.plays, 0), ap.last`

// An artist's listens are those of every song they are credited on, by this profile.
//
// They were added up over all the songs the profile has played, for every question about
// artists: one artist's page waited for the whole of it (a quarter of a second for a
// profile that has played fifty thousand songs, nothing for one that has played none),
// and a list of artists paid for it twice, once only to be counted. Now a list finds its
// page first (the ids, in order: musicArtistPlays is part of that only when the order is
// by listens), and the page's rows have the listens of those artists' songs alone
// (musicArtistRowsSQL).
const musicArtistPlays = ` LEFT JOIN (SELECT ta.artist_id AS aid, SUM(pu.play_count) AS plays, MAX(pu.last_played_at) AS last
		FROM music_user_data pu JOIN music_track_artists ta ON ta.track_id = pu.ref_id
		JOIN music_tracks pt ON pt.id = pu.ref_id AND pt.missing_since IS NULL
		WHERE pu.scope_id = ? AND pu.kind = 'track' AND pu.play_count > 0 GROUP BY ta.artist_id) ap ON ap.aid = a.id`

const musicArtistMark = ` LEFT JOIN music_user_data u ON u.scope_id = ? AND u.kind = 'artist' AND u.ref_id = a.id`

// musicArtistRowsSQL asks for n artists by their ids, whole. Its values: the profile,
// the ids, the profile, the ids. (CROSS JOIN is the order to go in: from the artists'
// songs to the profile's marks on them, never from all the marks.)
func musicArtistRowsSQL(n int) SQL {
	in := placeholders(n)
	return `SELECT ` + musicArtistCols + ` FROM music_artists a
	LEFT JOIN (SELECT ta.artist_id AS aid, SUM(pu.play_count) AS plays, MAX(pu.last_played_at) AS last
		FROM music_track_artists ta CROSS JOIN music_user_data pu ON pu.scope_id = ? AND pu.kind = 'track' AND pu.ref_id = ta.track_id
		CROSS JOIN music_tracks pt ON pt.id = ta.track_id
		WHERE ta.artist_id IN (` + in + `) AND pu.play_count > 0 AND pt.missing_since IS NULL GROUP BY ta.artist_id) ap ON ap.aid = a.id` +
		musicArtistMark + ` WHERE a.id IN (` + in + `)`
}

// musicArtistsByID reads the artists named, for a profile, in the order they are named.
func (s *Store) musicArtistsByID(ctx context.Context, scope string, ids []string) ([]model.MusicArtist, error) {
	byID := make(map[string]model.MusicArtist, len(ids))
	for start := 0; start < len(ids); start += musicRowsAtOnce {
		part := anys(ids[start:min(len(ids), start+musicRowsAtOnce)])
		args := append(append(append([]any{scope}, part...), scope), part...)

		if err := each(ctx, s.db, func(rows row) error {
			a, err := scanMusicArtist(rows)
			if err != nil {
				return err
			}
			byID[a.ID] = a
			return nil
		}, musicArtistRowsSQL(len(part)), args...); err != nil {
			return nil, err
		}
	}
	out := make([]model.MusicArtist, 0, len(ids))
	for _, id := range ids {
		if a, ok := byID[id]; ok {
			out = append(out, a)
		}
	}
	return out, nil
}

func scanMusicArtist(rows interface{ Scan(...any) error }) (model.MusicArtist, error) {
	var a model.MusicArtist
	var fav int
	var last sql.NullString
	err := rows.Scan(&a.ID, &a.Name, &a.Art, &a.TrackCount, &a.AlbumCount, &fav, &a.PlayCount, &last)
	a.Favorite = fav == 1
	if last.Valid && last.String != "" {
		lt := ParseTime(last.String)
		a.LastPlayedAt = &lt
	}
	return a, err
}

var musicArtistOrders = map[string]musicOrder{
	"name":      {[]SQL{`a.sort_name`}, false, `a.id`},
	"plays":     {[]SQL{`COALESCE(ap.plays, 0)`, `ap.last`}, true, `a.sort_name, a.id`},
	"recent":    {[]SQL{`ap.last`}, true, `a.sort_name, a.id`},
	"tracks":    {[]SQL{musicArtistTracks}, true, `a.sort_name, a.id`},
	"albums":    {[]SQL{musicArtistAlbums}, true, `a.sort_name, a.id`},
	"favorited": {[]SQL{`u.favorited_at`}, true, `a.sort_name, a.id`},
}

// musicArtistList is the two questions a list of artists asks: how many the query
// chooses in all, and which are on its page (their ids, in its order).
func musicArtistList(scope string, q MusicArtistQuery) (count SQL, countArgs []any, page SQL, pageArgs []any) {
	where := []SQL{}
	var args []any // of the conditions
	if q.Favorite {
		// Whoever can be liked (MusicPresent): one who leads a song, is credited on one,
		// or only is an album's artist.
		where = append(where, `(EXISTS (SELECT 1 FROM music_track_artists ta JOIN music_tracks t ON t.id = ta.track_id WHERE ta.artist_id = a.id AND t.missing_since IS NULL)
			OR EXISTS (SELECT 1 FROM music_albums al JOIN music_tracks t ON t.album_id = al.id WHERE al.artist_id = a.id AND t.missing_since IS NULL))`)
	} else if q.Guests {
		where = append(where, `EXISTS (SELECT 1 FROM music_track_artists ta JOIN music_tracks t ON t.id = ta.track_id WHERE ta.artist_id = a.id AND t.missing_since IS NULL)`)
	} else {
		where = append(where, `EXISTS (SELECT 1 FROM music_tracks t WHERE t.artist_id = a.id AND t.missing_since IS NULL)`)
	}
	if q.Favorite {
		where = append(where, `u.is_favorite = 1`)
	}
	for _, word := range strings.Fields(q.Search) {
		where = append(where, `a.name_key LIKE ? ESCAPE '\'`)
		args = append(args, "%"+likeEscape(word)+"%")
	}
	if key := GenreKey(q.Genre); q.Genre != "" { // (a name that folds to nothing, "-", is a genre nothing has: not "no filter")
		where = append(where, `EXISTS (SELECT 1 FROM music_track_artists ta JOIN music_track_genres g ON g.track_id = ta.track_id
			JOIN music_tracks t ON t.id = ta.track_id WHERE ta.artist_id = a.id AND g.genre_key = ? AND t.missing_since IS NULL)`)
		args = append(args, key)
	}
	cond := ` WHERE ` + joinSQL(where, ` AND `)
	// Counted over the artists alone, with the profile's marks only where the list is
	// chosen by them.
	countFrom, countArgs := SQL(` FROM music_artists a`), args
	if q.Favorite {
		countFrom, countArgs = countFrom+musicArtistMark, append([]any{scope}, args...)
	}
	count = `SELECT COUNT(*)` + countFrom + cond
	var order SQL
	switch o, known := musicArtistOrders[q.Sort]; {
	case q.Sort == "random":
		order = randomOrder(`a.id`, q.Seed)
	case q.Sort == "recent":
		order = o.sql(q.Dir, `ap.last IS NULL`)
	case q.Sort == "favorited":
		order = o.sql(q.Dir, `u.favorited_at IS NULL`)
	case known:
		order = o.sql(q.Dir)
	default:
		order = musicArtistOrders["name"].sql(q.Dir)
	}
	from, fromArgs := SQL(` FROM music_artists a`), []any{}
	if q.Sort == "plays" || q.Sort == "recent" {
		from, fromArgs = from+musicArtistPlays, append(fromArgs, scope)
	}
	from, fromArgs = from+musicArtistMark, append(fromArgs, scope)
	page, pageArgs = `SELECT a.id`+from+cond+` ORDER BY `+order, append(fromArgs, args...)
	if q.Limit > 0 {
		page += ` LIMIT ? OFFSET ?`
		pageArgs = append(pageArgs, q.Limit, q.Offset)
	}
	return count, countArgs, page, pageArgs
}

// ListMusicArtists lists artists by name, and how many the query chooses in all.
func (s *Store) ListMusicArtists(ctx context.Context, scope string, q MusicArtistQuery) ([]model.MusicArtist, int, error) {
	count, countArgs, page, pageArgs := musicArtistList(scope, q)
	var total int
	if err := queryRowSQL(ctx, s.db, count, countArgs...).Scan(&total); err != nil {
		return nil, 0, err
	}
	ids, err := s.musicIDs(ctx, page, pageArgs...)
	if err != nil {
		return nil, 0, err
	}
	out, err := s.musicArtistsByID(ctx, scope, ids)
	return out, total, err
}

// GetMusicArtist is one artist (nil when there is none).
func (s *Store) GetMusicArtist(ctx context.Context, scope, id string) (*model.MusicArtist, error) {
	list, err := s.musicArtistsByID(ctx, scope, []string{id})
	if err != nil || len(list) == 0 {
		return nil, err
	}
	return &list[0], nil
}

// MusicAlbumQuery chooses and orders albums.
type MusicAlbumQuery struct {
	IDs      []string // only these albums
	ArtistID string
	Search   string
	Favorite bool
	// Singles: also the albums only one song of which is there (see albumMinTracks).
	Singles bool
	Genre   string // only albums with a song of this genre
	// YearFrom, YearTo: only albums of these years (0: no bound).
	YearFrom, YearTo int
	// Sort: "title" (default), "added", "year", "artist", "plays", "recent" (last played),
	// "duration", "tracks", "favorited", "random". Dir and Seed as for tracks.
	Sort   string
	Dir    string
	Seed   int64
	Limit  int
	Offset int
}

const musicAlbumCols = `al.id, al.title, al.artist_id, COALESCE(ar.name, al.artist), al.year, al.art, al.track_count, al.duration_ms, al.added_at,
	COALESCE(u.is_favorite, 0), COALESCE(ap.plays, 0), ap.last`

// An album's listens are those of its songs, by this profile. As for artists (see
// musicArtistPlays): added up over everything the profile has played only for a list in
// the order of listens, and for a page's rows over those albums' songs alone.
const musicAlbumPlays = ` LEFT JOIN (SELECT pt.album_id AS aid, SUM(pu.play_count) AS plays, MAX(pu.last_played_at) AS last
		FROM music_user_data pu JOIN music_tracks pt ON pt.id = pu.ref_id AND pt.missing_since IS NULL
		WHERE pu.scope_id = ? AND pu.kind = 'track' AND pu.play_count > 0 AND pt.album_id IS NOT NULL GROUP BY pt.album_id) ap ON ap.aid = al.id`

const musicAlbumMark = ` LEFT JOIN music_user_data u ON u.scope_id = ? AND u.kind = 'album' AND u.ref_id = al.id`

// musicAlbumRowsSQL asks for n albums by their ids, whole. Its values: the profile, the
// ids, the profile, the ids.
func musicAlbumRowsSQL(n int) SQL {
	in := placeholders(n)
	return `SELECT ` + musicAlbumCols + ` FROM music_albums al LEFT JOIN music_artists ar ON ar.id = al.artist_id
	LEFT JOIN (SELECT pt.album_id AS aid, SUM(pu.play_count) AS plays, MAX(pu.last_played_at) AS last
		FROM music_tracks pt CROSS JOIN music_user_data pu ON pu.scope_id = ? AND pu.kind = 'track' AND pu.ref_id = pt.id
		WHERE pt.album_id IN (` + in + `) AND pt.missing_since IS NULL AND pu.play_count > 0 GROUP BY pt.album_id) ap ON ap.aid = al.id` +
		musicAlbumMark + ` WHERE al.id IN (` + in + `)`
}

// musicAlbumsByID reads the albums named, for a profile, in the order they are named,
// with their genres.
func (s *Store) musicAlbumsByID(ctx context.Context, scope string, ids []string) ([]model.MusicAlbum, error) {
	byID := make(map[string]model.MusicAlbum, len(ids))
	for start := 0; start < len(ids); start += musicRowsAtOnce {
		part := anys(ids[start:min(len(ids), start+musicRowsAtOnce)])
		args := append(append(append([]any{scope}, part...), scope), part...)

		if err := each(ctx, s.db, func(rows row) error {
			a, err := scanMusicAlbum(rows)
			if err != nil {
				return err
			}
			byID[a.ID] = a
			return nil
		}, musicAlbumRowsSQL(len(part)), args...); err != nil {
			return nil, err
		}
	}
	out := make([]model.MusicAlbum, 0, len(ids))
	for _, id := range ids {
		if a, ok := byID[id]; ok {
			out = append(out, a)
		}
	}
	return out, s.fillAlbumGenres(ctx, out)
}

func scanMusicAlbum(rows interface{ Scan(...any) error }) (model.MusicAlbum, error) {
	var a model.MusicAlbum
	var added string
	var fav int
	var last sql.NullString
	err := rows.Scan(&a.ID, &a.Title, &a.ArtistID, &a.Artist, &a.Year, &a.Art, &a.TrackCount, &a.DurationMs, &added, &fav, &a.PlayCount, &last)
	a.AddedAt = ParseTime(added)
	a.Favorite = fav == 1
	if last.Valid && last.String != "" {
		lt := ParseTime(last.String)
		a.LastPlayedAt = &lt
	}
	return a, err
}

var musicAlbumOrders = map[string]musicOrder{
	"title":     {[]SQL{`al.sort_title`}, false, `al.id`},
	"added":     {[]SQL{`al.added_at`}, true, `al.id`},
	"year":      {[]SQL{`al.year`}, true, `al.sort_title, al.id`},
	"artist":    {[]SQL{`COALESCE(ar.sort_name, '')`}, false, `al.year, al.sort_title, al.id`},
	"plays":     {[]SQL{`COALESCE(ap.plays, 0)`, `ap.last`}, true, `al.sort_title, al.id`},
	"recent":    {[]SQL{`ap.last`}, true, `al.sort_title, al.id`},
	"duration":  {[]SQL{`al.duration_ms`}, false, `al.sort_title, al.id`},
	"tracks":    {[]SQL{`al.track_count`}, true, `al.sort_title, al.id`},
	"favorited": {[]SQL{`u.favorited_at`}, true, `al.sort_title, al.id`},
}

// fillAlbumGenres sets each album's Genres: those of its songs, the one most of them
// have first.
func (s *Store) fillAlbumGenres(ctx context.Context, albums []model.MusicAlbum) error {
	at := make(map[string]int, len(albums))
	for i := range albums {
		at[albums[i].ID] = i
	}
	ids := make([]string, 0, len(at))
	for id := range at {
		ids = append(ids, id)
	}
	for len(ids) > 0 {
		n := min(len(ids), 500)

		if err := each(ctx, s.db, func(rows row) error {
			var album, key string
			if err := rows.Scan(&album, &key); err != nil {
				return err
			}
			if i, ok := at[album]; ok {
				albums[i].Genres = append(albums[i].Genres, key)
			}
			return nil
		}, `SELECT t.album_id, g.genre_key FROM music_track_genres g
			JOIN music_tracks t ON t.id = g.track_id AND t.missing_since IS NULL
			WHERE t.album_id IN (`+placeholders(n)+`) GROUP BY t.album_id, g.genre_key ORDER BY COUNT(*) DESC, g.genre_key`, anys(ids[:n])...); err != nil {
			return err
		}

		ids = ids[n:]
	}
	// By name, as the list of genres names them (the spelling most songs of the whole
	// library use): the album's own songs' spelling made an album say "Hip Hop" beside a
	// list that says "Hip-Hop".
	keys := map[string]bool{}
	for i := range albums {
		for _, k := range albums[i].Genres {
			keys[k] = true
		}
	}
	names, err := s.musicGenreNames(ctx, keys)
	if err != nil {
		return err
	}
	for i := range albums {
		for j, k := range albums[i].Genres {
			albums[i].Genres[j] = names[k]
		}
	}
	return nil
}

// musicGenreNames says what each of these genres is called: the spelling most of the
// songs that are there use, the one that sorts first among equals (ListMusicGenres' rule).
func (s *Store) musicGenreNames(ctx context.Context, keys map[string]bool) (map[string]string, error) {
	g, err := s.musicGenres(ctx)
	if err != nil {
		return nil, err
	}
	names := make(map[string]string, len(keys))
	for k := range keys {
		if name, ok := g.names[k]; ok {
			names[k] = name
		}
	}
	return names, nil
}

// musicAlbumList is the two questions a list of albums asks: how many the query chooses
// in all, and which are on its page (their ids, in its order).
func musicAlbumList(scope string, q MusicAlbumQuery) (count SQL, countArgs []any, page SQL, pageArgs []any) {
	minTracks := albumMinTracks
	// An album of one song can be liked from its page; the list of liked albums then
	// has it (it was liked and never seen again).
	if q.Singles || q.Favorite {
		minTracks = 1
	}
	where := []SQL{`al.track_count >= ?`}
	args := []any{minTracks} // of the conditions
	if len(q.IDs) > 0 {
		where = append(where, `al.id IN (`+placeholders(len(q.IDs))+`)`)
		args = append(args, anys(q.IDs)...)
	}
	if q.ArtistID != "" {
		where = append(where, `al.artist_id = ?`)
		args = append(args, q.ArtistID)
	}
	if q.Favorite {
		where = append(where, `u.is_favorite = 1`)
	}
	for _, word := range strings.Fields(q.Search) {
		where = append(where, `(al.album_key LIKE ? ESCAPE '\')`)
		args = append(args, "%"+likeEscape(word)+"%")
	}
	if key := GenreKey(q.Genre); q.Genre != "" { // (a name that folds to nothing, "-", is a genre nothing has: not "no filter")
		where = append(where, `al.id IN (SELECT t.album_id FROM music_track_genres g JOIN music_tracks t ON t.id = g.track_id
			WHERE g.genre_key = ? AND t.missing_since IS NULL AND t.album_id IS NOT NULL)`)
		args = append(args, key)
	}
	if q.YearFrom > 0 {
		where = append(where, `al.year >= ?`)
		args = append(args, q.YearFrom)
	}
	if q.YearTo > 0 {
		where = append(where, `al.year BETWEEN 1 AND ?`)
		args = append(args, q.YearTo)
	}
	cond := ` WHERE ` + joinSQL(where, ` AND `)
	countFrom, countArgs := SQL(` FROM music_albums al`), args
	if q.Favorite {
		countFrom, countArgs = countFrom+musicAlbumMark, append([]any{scope}, args...)
	}
	count = `SELECT COUNT(*)` + countFrom + cond
	var order SQL
	switch o, known := musicAlbumOrders[q.Sort]; {
	case q.Sort == "random":
		order = randomOrder(`al.id`, q.Seed)
	case q.Sort == "year":
		order = o.sql(q.Dir, `al.year = 0`)
	case q.Sort == "recent":
		order = o.sql(q.Dir, `ap.last IS NULL`)
	case q.Sort == "favorited":
		order = o.sql(q.Dir, `u.favorited_at IS NULL`)
	case known:
		order = o.sql(q.Dir)
	default:
		order = musicAlbumOrders["title"].sql(q.Dir)
	}
	from, fromArgs := SQL(` FROM music_albums al LEFT JOIN music_artists ar ON ar.id = al.artist_id`), []any{}
	if q.Sort == "plays" || q.Sort == "recent" {
		from, fromArgs = from+musicAlbumPlays, append(fromArgs, scope)
	}
	from, fromArgs = from+musicAlbumMark, append(fromArgs, scope)
	page, pageArgs = `SELECT al.id`+from+cond+` ORDER BY `+order, append(fromArgs, args...)
	if q.Limit > 0 {
		page += ` LIMIT ? OFFSET ?`
		pageArgs = append(pageArgs, q.Limit, q.Offset)
	}
	return count, countArgs, page, pageArgs
}

// ListMusicAlbums lists albums, and how many the query chooses in all.
func (s *Store) ListMusicAlbums(ctx context.Context, scope string, q MusicAlbumQuery) ([]model.MusicAlbum, int, error) {
	count, countArgs, page, pageArgs := musicAlbumList(scope, q)
	var total int
	if err := queryRowSQL(ctx, s.db, count, countArgs...).Scan(&total); err != nil {
		return nil, 0, err
	}
	ids, err := s.musicIDs(ctx, page, pageArgs...)
	if err != nil {
		return nil, 0, err
	}
	out, err := s.musicAlbumsByID(ctx, scope, ids)
	return out, total, err
}

// GetMusicAlbum is one album (nil when there is none or none of its songs is there).
func (s *Store) GetMusicAlbum(ctx context.Context, scope, id string) (*model.MusicAlbum, error) {
	list, err := s.musicAlbumsByID(ctx, scope, []string{id})
	if err != nil || len(list) == 0 || list[0].TrackCount < 1 {
		return nil, err
	}
	return &list[0], nil
}

// ListMusicGenres lists the genres the songs that are there name, by name: how many
// songs each has, and how many listed albums (see albumMinTracks) have a song of it. A
// genre's name is the spelling most of its songs use ("Hip-Hop" when a hundred files say
// that and twenty say "Hip Hop"); among equals, the one that sorts first.
func (s *Store) ListMusicGenres(ctx context.Context) ([]model.MusicGenre, error) {
	list, _, _, err := s.ListMusicGenresAt(ctx)
	return list, err
}

// ListMusicGenresAt is ListMusicGenres with the state of the library the list is of
// (MusicVersions): while the library keeps changing, the list can be a little behind it
// (see musicGenres), and a client that keeps what it read must be told which state it has.
func (s *Store) ListMusicGenresAt(ctx context.Context) (list []model.MusicGenre, version, shape int64, err error) {
	g, err := s.musicGenres(ctx)
	if err != nil {
		return nil, 0, 0, err
	}
	return append([]model.MusicGenre{}, g.list...), g.version, g.shape, nil
}

// MusicScanning is told by the music's scanner when its passes begin (on) and when they
// are over (off): only while a scan saves songs is a list of the genres that was slow to
// work out used for a library that has changed since (musicGenresGoodFor).
func (s *Store) MusicScanning(on bool) {
	if on {
		s.scanned.Add(1)
	} else {
		s.scanned.Add(-1)
	}
}

// MusicBeingScanned reports whether the scanner said its passes are under way.
func (s *Store) MusicBeingScanned() bool { return s.scanned.Load() > 0 }

// musicGenreList is the library's genres as they were at one count of its changes.
type musicGenreList struct {
	version, shape int64
	at             time.Time     // when they were worked out,
	took           time.Duration // and how long that took
	list           []model.MusicGenre
	names          map[string]string // a genre's key to its name
}

// musicGenresGoodFor is how long a working-out of the genres that took this long is used
// while the library goes on changing. Worked out for each state of the library, they
// were worked out at every look for as long as a scan or a measuring pass ran (each song
// saved is another state): every album's page, which names its genres from this, took the
// third of a second the whole working-out takes in a library of a hundred thousand, all
// through a scan. Where it is quick (a library of thousands: a few milliseconds) it is
// done at every look, as it was; where it is slow, at most a hundredth of the time goes
// into it, and the list is that far behind a library that is still changing. (A variable
// for the tests.)
var musicGenresGoodFor = func(took time.Duration) time.Duration {
	if took < 20*time.Millisecond {
		return 0
	}
	return 100 * took
}

// musicGenres is the genres of the library as it is, worked out once for each state of
// it (MusicVersion counts every change to a song, and to an album's count of songs).
// They were worked out at every look at the list of genres, and the names again at every
// album's page and every page of a list of albums: a walk over every song of the album's
// genres, a quarter of a second in a library of a hundred thousand.
func (s *Store) musicGenres(ctx context.Context) (*musicGenreList, error) {
	version, shape, err := s.MusicVersions(ctx)
	if err != nil {
		return nil, err
	}
	s.genreMu.Lock()
	had := s.genres
	s.genreMu.Unlock()
	switch {
	case had == nil:
	case had.shape == shape:
		// The genres are made of what the shape counts (which songs there are, their
		// genres, their albums): a pass measuring the library moves the version alone,
		// and the list is the library's as it is.
		if had.version == version {
			return had, nil
		}
		now := *had
		now.version = version
		s.genreMu.Lock()
		if s.genres == had {
			s.genres = &now
		}
		s.genreMu.Unlock()
		return &now, nil
	case s.MusicBeingScanned() && time.Since(had.at) < musicGenresGoodFor(had.took):
		// A scan is saving songs: each is another state, and a slow working-out is not
		// done again at every look. Once the scan is over, the next look has the library
		// as it is (the list was once that far behind a library that had stopped changing).
		return had, nil
	}
	began := time.Now()
	// One walk over the songs' genres, added up by genre, spelling and album, and put
	// together here. (The database did it in three: the songs joined to their albums and
	// counted twice over, each time apart, and then a walk of each genre's songs again to
	// find its name.)

	type genre struct {
		key      string
		songs    int
		spelled  map[string]int  // how many songs spell it so
		onAlbums map[string]bool // the albums that have a song of it
		covers   map[string]int  // its songs' pictures, and how many songs have each
	}
	byKey := map[string]*genre{}
	if err := each(ctx, s.db, func(rows row) error {
		var key, name, album, art string
		var n int
		if err := rows.Scan(&key, &name, &album, &art, &n); err != nil {
			return err
		}
		g := byKey[key]
		if g == nil {
			g = &genre{key: key, spelled: map[string]int{}, onAlbums: map[string]bool{}, covers: map[string]int{}}
			byKey[key] = g
		}
		g.songs += n
		g.spelled[name] += n
		if album != "" {
			g.onAlbums[album] = true
		}
		// (One picture an album: its songs mostly have the same one.)
		if art != "" {
			g.covers[art] += n
		}
		return nil
	}, `SELECT g.genre_key, g.genre, COALESCE(t.album_id, ''), COALESCE(NULLIF(MAX(t.art), ''), MAX(al.art), ''), COUNT(*)
		FROM music_tracks t CROSS JOIN music_track_genres g ON g.track_id = t.id
		LEFT JOIN music_albums al ON al.id = t.album_id
		WHERE t.missing_since IS NULL GROUP BY g.genre_key, g.genre, t.album_id`); err != nil {
		return nil, err
	}

	// The albums that are listed as albums.
	listed := map[string]bool{}
	ids, err := s.musicIDs(ctx, `SELECT id FROM music_albums WHERE track_count >= ?`, albumMinTracks)
	if err != nil {
		return nil, err
	}
	for _, id := range ids {
		listed[id] = true
	}
	type named struct {
		model.MusicGenre
		key string
	}
	all := make([]named, 0, len(byKey))
	for _, g := range byKey {
		n := named{key: g.key}
		n.TrackCount = g.songs
		most := -1
		for name, songs := range g.spelled {
			if songs > most || (songs == most && name < n.Name) {
				n.Name, most = name, songs
			}
		}
		for album := range g.onAlbums {
			if listed[album] {
				n.AlbumCount++
			}
		}
		n.Art = mostOf(g.covers, genreCovers)
		all = append(all, n)
	}
	sort.Slice(all, func(i, j int) bool {
		if a, b := asciiLower(all[i].Name), asciiLower(all[j].Name); a != b {
			return a < b
		}
		return all[i].key < all[j].key
	})
	now := &musicGenreList{version: version, shape: shape, at: time.Now(), took: time.Since(began), list: make([]model.MusicGenre, len(all)), names: make(map[string]string, len(all))}
	for i, n := range all {
		now.list[i] = n.MusicGenre
		now.names[n.key] = n.Name
	}
	s.genreMu.Lock()
	s.genres = now
	s.genreMu.Unlock()
	return now, nil
}

// genreCovers is how many pictures a genre names.
const genreCovers = 4

// mostOf is the n names with the highest counts, the highest first (equals by name).
func mostOf(counts map[string]int, n int) []string {
	names := make([]string, 0, len(counts))
	for name := range counts {
		names = append(names, name)
	}
	sort.Slice(names, func(i, j int) bool {
		if counts[names[i]] != counts[names[j]] {
			return counts[names[i]] > counts[names[j]]
		}
		return names[i] < names[j]
	})
	return names[:min(n, len(names))]
}

// asciiLower is a name as the database's NOCASE order reads it: A to Z as a to z, every
// other character as it is.
func asciiLower(s string) string {
	b := []byte(s)
	for i, c := range b {
		if c >= 'A' && c <= 'Z' {
			b[i] = c + 'a' - 'A'
		}
	}
	return string(b)
}

// ---- what a profile does ----

// SetMusicFavorite marks (or unmarks) a track, album or artist as a profile's favourite.
func (s *Store) SetMusicFavorite(ctx context.Context, scope, kind, id string, on bool) error {
	var at sql.NullString
	if on {
		at = sql.NullString{String: Now(), Valid: true}
	}
	// Taken back: only a mark that is there is changed (one never made made a row, and moved
	// the profile's counter). Made again: the time it was first made is kept (it moved to
	// the head of "recently liked" at every repeat of the request).
	if !on {
		_, err := execSQL(ctx, s.db, `UPDATE music_user_data SET is_favorite = 0, favorited_at = NULL
			WHERE scope_id = ? AND kind = ? AND ref_id = ? AND is_favorite = 1`, scope, kind, id)
		return err
	}
	_, err := execSQL(ctx, s.db, `INSERT INTO music_user_data (scope_id, kind, ref_id, is_favorite, favorited_at) VALUES (?, ?, ?, 1, ?)
		ON CONFLICT(scope_id, kind, ref_id) DO UPDATE SET is_favorite = 1, favorited_at = excluded.favorited_at
		WHERE music_user_data.is_favorite = 0`,
		scope, kind, id, at)
	return err
}

// RecordMusicPlay counts one listen of a track by a profile, kept as listened to at `at`.
// `reported` is the time the player itself gave for the listen (Unix ms): a report with
// the same one is the same listen sent again (a retry), and is not counted twice;
// counted says whether this report was new. 0 means the player gave no time: every such
// report is a listen of its own.
// MaxMusicPlaysKept is how many listens of one profile the log keeps (the newest; a
// song's count of plays is kept apart and is not touched). A report with a time of its
// own is a new line each time, so a client could add lines without end.
const MaxMusicPlaysKept = 100000

// TrimMusicPlays removes each profile's listens past the newest keep, and says how many went.
func (s *Store) TrimMusicPlays(ctx context.Context, keep int) (int64, error) {
	var scopes []string
	if err := each(ctx, s.db, func(rows row) error {
		var id string
		if err := rows.Scan(&id); err != nil {
			return err
		}
		scopes = append(scopes, id)
		return nil
	}, `SELECT scope_id FROM music_plays GROUP BY scope_id HAVING COUNT(*) > ?`, keep); err != nil {
		return 0, err
	}
	var removed int64
	for _, scope := range scopes {
		res, err := execSQL(ctx, s.db, `DELETE FROM music_plays WHERE scope_id = ? AND rowid IN (
			SELECT rowid FROM music_plays WHERE scope_id = ? ORDER BY played_at DESC, reported DESC LIMIT -1 OFFSET ?)`, scope, scope, keep)
		if err != nil {
			return removed, err
		}
		n, _ := res.RowsAffected()
		removed += n
	}
	return removed, nil
}

func (s *Store) RecordMusicPlay(ctx context.Context, scope, trackID string, at time.Time, reported int64) (counted bool, err error) {
	stamp := at.UTC().Format(TimeFormat)
	ctx, tx, err := s.begin(ctx)
	if err != nil {
		return false, err
	}
	defer tx.Rollback()
	own := reported > 0
	if !own {
		reported = at.UnixMilli()
	}
	for tries := 0; ; tries++ {
		res, err := execSQL(ctx, tx, `INSERT OR IGNORE INTO music_plays (scope_id, track_id, reported, played_at) VALUES (?, ?, ?, ?)`, scope, trackID, reported, stamp)
		if err != nil {
			return false, err
		}
		if n, _ := res.RowsAffected(); n > 0 {
			break
		}
		// A report that names its time is the one already counted. One that names none
		// only met another of the same millisecond: it takes the next free one.
		if own || tries > 1000 {
			return false, nil
		}
		reported++
	}
	if _, err := execSQL(ctx, tx, `INSERT INTO music_user_data (scope_id, kind, ref_id, play_count, last_played_at) VALUES (?, 'track', ?, 1, ?)
		ON CONFLICT(scope_id, kind, ref_id) DO UPDATE SET play_count = music_user_data.play_count + 1,
			last_played_at = CASE WHEN music_user_data.last_played_at IS NULL OR music_user_data.last_played_at < excluded.last_played_at
				THEN excluded.last_played_at ELSE music_user_data.last_played_at END`, scope, trackID, stamp); err != nil {
		return false, err
	}
	return true, tx.Commit()
}

// MusicPlayCount is how often a profile has listened to a track.
func (s *Store) MusicPlayCount(ctx context.Context, scope, trackID string) (int, error) {
	var n int
	err := queryRowSQL(ctx, s.db, `SELECT COUNT(*) FROM music_plays WHERE scope_id = ? AND track_id = ?`, scope, trackID).Scan(&n)
	return n, err
}

// ---- loudness ----

// MusicUnmeasured is a track whose loudness is not measured for the file as it is now.
type MusicUnmeasured struct {
	ID      string
	Path    string
	Mtime   int64
	AlbumID string // "" when the song names no album
}

// MusicLoudnessMaxTries is how many failed measurements a file gets before it is left alone.
const MusicLoudnessMaxTries = 3

// musicToMeasure: files that are there, not measured as they are now (or measured before
// their blocks were kept), and not given up on.
const musicToMeasure = `missing_since IS NULL AND (loudness_mtime <> mtime OR loudness_blocks IS NULL OR measured_ms IS NULL) AND loudness_tries < ?`

// MusicTracksToMeasure lists the tracks whose loudness has to be measured, the ones that
// came in last first. All of them at once: a pass goes down the list one time, however
// many there are and however many fail on the way.
func (s *Store) MusicTracksToMeasure(ctx context.Context) ([]MusicUnmeasured, error) {
	var out []MusicUnmeasured
	if err := each(ctx, s.db, func(rows row) error {
		var u MusicUnmeasured
		if err := rows.Scan(&u.ID, &u.Path, &u.Mtime, &u.AlbumID); err != nil {
			return err
		}
		out = append(out, u)
		return nil
	}, `SELECT id, path, mtime, COALESCE(album_id, '') FROM music_tracks WHERE `+musicToMeasure+` ORDER BY added_at DESC, id`, MusicLoudnessMaxTries); err != nil {
		return nil, err
	}
	return out, nil
}

// SetMusicLoudness records a measurement for the file as it was at mtime: its loudness,
// its true peak and how loud its blocks are (music.Blocks, packed). A file that changed
// meanwhile keeps being listed for measuring.
// measuredMs is how long the sound that was measured is (music.Loudness.Milliseconds):
// the file's real length, which its header only states.
func (s *Store) SetMusicLoudness(ctx context.Context, id string, mtime int64, lufs, peak float64, blocks []byte, measuredMs int64) error {
	if blocks == nil {
		blocks = []byte{} // measured, with no blocks (shorter than one): not "never measured"
	}
	_, err := execSQL(ctx, s.db, `UPDATE music_tracks SET loudness = ?, true_peak = ?, loudness_blocks = ?, measured_ms = ?, loudness_mtime = ?, loudness_tries = 0 WHERE id = ?`, lufs, peak, blocks, measuredMs, mtime, id)
	return err
}

// MusicLoudnessFailed notes a measurement that failed.
func (s *Store) MusicLoudnessFailed(ctx context.Context, id string) error {
	_, err := execSQL(ctx, s.db, `UPDATE music_tracks SET loudness_tries = loudness_tries + 1 WHERE id = ?`, id)
	return err
}

// MusicLoudnessUnreadable drops a song's kept blocks that cannot be read back, so that the
// song is measured again (the list of what to measure goes by blocks that are not there).
func (s *Store) MusicLoudnessUnreadable(ctx context.Context, id string) error {
	_, err := execSQL(ctx, s.db, `UPDATE music_tracks SET loudness_blocks = NULL WHERE id = ?`, id)
	return err
}

// MusicLoudnessForgiven takes back one failed try of each song: they failed because
// nothing could be measured at all (ffmpeg could not run), not because of the file.
func (s *Store) MusicLoudnessForgiven(ctx context.Context, ids []string) error {
	for _, id := range ids {
		if _, err := execSQL(ctx, s.db, `UPDATE music_tracks SET loudness_tries = MAX(loudness_tries - 1, 0) WHERE id = ?`, id); err != nil {
			return err
		}
	}
	return nil
}

// MusicLoudnessTries is how many measurements of a track have failed (for tests).
func (s *Store) MusicLoudnessTries(ctx context.Context, id string) (int, error) {
	var n int
	err := queryRowSQL(ctx, s.db, `SELECT loudness_tries FROM music_tracks WHERE id = ?`, id).Scan(&n)
	return n, err
}

// MusicLoudnessCounts says how many songs are measured as they are now, of how many there are.
func (s *Store) MusicLoudnessCounts(ctx context.Context) (measured, total int, err error) {
	err = queryRowSQL(ctx, s.db, `SELECT COALESCE(SUM(loudness IS NOT NULL AND loudness_mtime = mtime AND loudness_blocks IS NOT NULL), 0), COUNT(*) FROM music_tracks WHERE missing_since IS NULL`).Scan(&measured, &total)
	return
}

// MusicAlbumTrackLoudness is one song's part in its album's loudness.
type MusicAlbumTrackLoudness struct {
	ID       string
	AlbumID  string
	Measured bool    // measured as its file is now
	GivenUp  bool    // not measured, and not going to be until the file changes
	Peak     float64 // true peak, when measured
	Blocks   []byte  // how loud its blocks are, packed, when measured
}

// MusicAlbumLoudnessInputs hands over, album by album, the songs that are there of the
// albums named (of every album when none are named), with what was measured of each.
func (s *Store) MusicAlbumLoudnessInputs(ctx context.Context, albumIDs []string, hand func(MusicAlbumTrackLoudness) error) error {
	const cols = `SELECT id, album_id, loudness IS NOT NULL AND loudness_mtime = mtime AND loudness_blocks IS NOT NULL, loudness_tries >= ?, COALESCE(true_peak, 0), loudness_blocks FROM music_tracks WHERE album_id IS NOT NULL AND missing_since IS NULL`
	read := func(query SQL, args ...any) error {
		if err := each(ctx, s.db, func(rows row) error {
			var t MusicAlbumTrackLoudness
			if err := rows.Scan(&t.ID, &t.AlbumID, &t.Measured, &t.GivenUp, &t.Peak, &t.Blocks); err != nil {
				return err
			}
			if err := hand(t); err != nil {
				return err
			}
			return nil
		}, query, args...); err != nil {
			return err
		}
		return nil
	}
	if len(albumIDs) == 0 {
		return read(cols+` ORDER BY album_id`, MusicLoudnessMaxTries)
	}
	// In parts: a database takes only so many values in one question.
	for len(albumIDs) > 0 {
		part := albumIDs[:min(len(albumIDs), 400)]
		albumIDs = albumIDs[len(part):]
		args := []any{MusicLoudnessMaxTries}
		for _, id := range part {
			args = append(args, id)
		}
		if err := read(cols+` AND album_id IN (`+placeholders(len(part))+`) ORDER BY album_id`, args...); err != nil {
			return err
		}
	}
	return nil
}

// MusicAlbumLevel is an album's loudness and true peak (nil: it has none yet).
type MusicAlbumLevel struct {
	Loudness *float64
	Peak     *float64
}

// SetMusicAlbumLoudness sets the albums named. With others set, every other album loses
// its figures (they were worked out for all, and those not named have none).
func (s *Store) SetMusicAlbumLoudness(ctx context.Context, byAlbum map[string]MusicAlbumLevel, others bool) error {
	ctx, tx, err := s.begin(ctx)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if others {
		// Only the albums that have a figure and are given none here lose it. All of them
		// were cleared first and written again, which left every figure as it was and was
		// two changes an album all the same (the library's counter moved with every start).

		var clear []string
		if err := each(ctx, tx, func(rows row) error {
			var id string
			if err := rows.Scan(&id); err != nil {
				return err
			}
			if l, ok := byAlbum[id]; !ok || l.Loudness == nil {
				clear = append(clear, id)
			}
			return nil
		}, `SELECT id FROM music_albums WHERE loudness IS NOT NULL OR true_peak IS NOT NULL`); err != nil {
			return err
		}

		for _, id := range clear {
			if _, err := execSQL(ctx, tx, `UPDATE music_albums SET loudness = NULL, true_peak = NULL WHERE id = ?`, id); err != nil {
				return err
			}
		}
	}
	for id, l := range byAlbum {
		if others && l.Loudness == nil {
			continue
		}
		if _, err := execSQL(ctx, tx, `UPDATE music_albums SET loudness = ?, true_peak = ? WHERE id = ?`, l.Loudness, l.Peak, id); err != nil {
			return err
		}
	}
	return tx.Commit()
}

// likeEscape makes a search word safe inside a LIKE pattern (ESCAPE '\').
func likeEscape(s string) string {
	return strings.NewReplacer(`\`, `\\`, `%`, `\%`, `_`, `\_`).Replace(s)
}

// MusicReleaseGroupSong is a song tagged with a MusicBrainz release group: the album it is
// on (its key), the group, and where its file is.
type MusicReleaseGroupSong struct {
	AlbumKey     string
	ReleaseGroup string
	Path         string
}

// MusicReleaseGroupSongs lists every song that is there and tagged with a release group.
func (s *Store) MusicReleaseGroupSongs(ctx context.Context) ([]MusicReleaseGroupSong, error) {
	return all(ctx, s.db, func(r row) (MusicReleaseGroupSong, error) {
		var g MusicReleaseGroupSong
		err := r.Scan(&g.AlbumKey, &g.ReleaseGroup, &g.Path)
		return g, err
	}, `SELECT a.album_key, t.mb_release_group, t.path FROM music_tracks t JOIN music_albums a ON a.id = t.album_id
		WHERE t.mb_release_group <> '' AND t.missing_since IS NULL`)
}

// MusicAlbumSong is one song of an album, as the album's songs are put on the album
// their release group makes theirs.
type MusicAlbumSong struct {
	ID           string
	Path         string
	ReleaseGroup string
}

// MusicAlbumSongs lists the songs on an album (those that are there).
func (s *Store) MusicAlbumSongs(ctx context.Context, albumID string) ([]MusicAlbumSong, error) {
	return all(ctx, s.db, func(r row) (MusicAlbumSong, error) {
		var m MusicAlbumSong
		err := r.Scan(&m.ID, &m.Path, &m.ReleaseGroup)
		return m, err
	}, `SELECT id, path, mb_release_group FROM music_tracks WHERE album_id = ? AND missing_since IS NULL ORDER BY id`, albumID)
}

// MoveMusicTracksToAlbum puts songs of the album from on the album with key and id to:
// one of the same title and artist (made as a copy of from's when there is none yet),
// kept apart from it by its MusicBrainz release group. Each move is noted as a song's
// is when it is read as another album's (see CarryPendingMusicMarks). In pieces.
func (s *Store) MoveMusicTracksToAlbum(ctx context.Context, from, toKey, toID string, trackIDs []string) error {
	for len(trackIDs) > 0 {
		n := min(len(trackIDs), musicCatalogAtOnce)
		ids := trackIDs[:n]
		trackIDs = trackIDs[n:]
		err := s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
			now := Now()
			if _, err := execSQL(ctx, tx, `INSERT INTO music_albums (id, album_key, title, sort_title, artist_id, artist, added_at, created_at)
				SELECT ?, ?, title, sort_title, artist_id, artist, added_at, ? FROM music_albums WHERE id = ?
				ON CONFLICT(id) DO NOTHING`, toID, toKey, now, from); err != nil {
				return err
			}
			if _, err := execSQL(ctx, tx, `INSERT INTO music_pending_moves (kind, from_id, to_id, noted_at) VALUES ('album', ?, ?, ?)
				ON CONFLICT(kind, from_id, to_id) DO NOTHING`, from, toID, now); err != nil {
				return err
			}
			args := append([]any{toID, now, from}, anys(ids)...)
			_, err := execSQL(ctx, tx, `UPDATE music_tracks SET album_id = ?, updated_at = ? WHERE album_id = ? AND id IN (`+placeholders(len(ids))+`)`, args...)
			return err
		})
		if err != nil {
			return err
		}
	}
	return nil
}
