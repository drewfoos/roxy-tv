package store

import (
	"context"
	"database/sql"
	"errors"
	"strings"

	"github.com/google/uuid"
	"github.com/roxy-media/roxy/server/internal/model"
)

// Playlists: a profile's lists of songs. Every function takes the profile (scope) and
// touches only that profile's lists: a list id from another profile is "not found".

// MaxPlaylistName is the longest name a playlist can have.
const MaxPlaylistName = 120

// MaxPlaylistEntries is the most entries one playlist holds.
const MaxPlaylistEntries = 10000

// ErrPlaylistFull: adding these songs would take a playlist past MaxPlaylistEntries.
var ErrPlaylistFull = errors.New("the playlist is full")

// MaxPlaylists is the most playlists one profile has. Nothing limited them: an account
// could make them without end, each of ten thousand songs, and the database grew with
// every one.
const MaxPlaylists = 500

// ErrTooManyPlaylists: the profile has MaxPlaylists already.
var ErrTooManyPlaylists = errors.New("too many playlists")

// MaxPlaylistEntriesInAll is the most entries all of one profile's playlists hold
// together. The two limits above allow five million: the list of a profile's playlists
// says of each how many songs it has and how long it plays, which is a look at every
// entry, and with that many it held the one database connection for a minute (any
// account could make it so). (A variable for the tests, which make it small.)
var MaxPlaylistEntriesInAll = 100000

// ErrTooManyPlaylistEntries: adding these songs would take the profile's playlists past
// MaxPlaylistEntriesInAll.
var ErrTooManyPlaylistEntries = errors.New("the profile's playlists are full")

const playlistCols = `p.id, p.name, p.created_at, p.updated_at`

func scanPlaylist(row interface{ Scan(...any) error }) (model.MusicPlaylist, error) {
	var p model.MusicPlaylist
	var created, updated string
	err := row.Scan(&p.ID, &p.Name, &created, &updated)
	p.CreatedAt, p.UpdatedAt = ParseTime(created), ParseTime(updated)
	p.Art = []string{}
	return p, err
}

// playlistFigures fills in how many songs each playlist has and how long it plays (the
// songs whose files are there): one walk over the entries for all of them. (Each list
// was walked twice, once for each figure, and once more for its cover.) lists are all of
// one profile's playlists, or one of them.
func (s *Store) playlistFigures(ctx context.Context, scope string, lists []model.MusicPlaylist) error {
	if len(lists) == 0 {
		return nil
	}
	query, arg := `SELECT e.playlist_id, COUNT(*), COALESCE(SUM(t.duration_ms), 0)
		FROM music_playlists p CROSS JOIN music_playlist_tracks e ON e.playlist_id = p.id CROSS JOIN music_tracks t ON t.id = e.track_id
		WHERE p.scope_id = ? AND t.missing_since IS NULL GROUP BY e.playlist_id`, scope
	if len(lists) == 1 {
		query, arg = `SELECT e.playlist_id, COUNT(*), COALESCE(SUM(t.duration_ms), 0)
			FROM music_playlist_tracks e CROSS JOIN music_tracks t ON t.id = e.track_id
			WHERE e.playlist_id = ? AND t.missing_since IS NULL GROUP BY e.playlist_id`, lists[0].ID
	}
	at := make(map[string]int, len(lists))
	for i := range lists {
		at[lists[i].ID] = i
	}
	rows, err := s.db.QueryContext(ctx, query, arg)
	if err != nil {
		return err
	}
	for rows.Next() {
		var id string
		var songs int
		var ms int64
		if err := rows.Scan(&id, &songs, &ms); err != nil {
			rows.Close()
			return err
		}
		if i, ok := at[id]; ok {
			lists[i].TrackCount, lists[i].DurationMs = songs, ms
		}
	}
	return endRows(rows)
}

// playlistArt fills in each playlist's cover pictures: those of its first songs, one of
// each, four at most. The list is read from its start only as far as that takes, and no
// further than its first playlistArtFrom songs (every entry of every list was grouped by
// its picture to find the first four).
func (s *Store) playlistArt(ctx context.Context, lists []model.MusicPlaylist) error {
	for i := range lists {
		seen := map[string]bool{}
		for offset, n := 0, 40; len(lists[i].Art) < 4 && offset < playlistArtFrom; offset, n = offset+n, playlistArtFrom-offset-n {
			rows, err := s.db.QueryContext(ctx, `SELECT CASE WHEN t.art <> '' THEN t.art ELSE COALESCE(al.art, '') END
				FROM music_playlist_tracks e CROSS JOIN music_tracks t ON t.id = e.track_id LEFT JOIN music_albums al ON al.id = t.album_id
				WHERE e.playlist_id = ? AND t.missing_since IS NULL ORDER BY e.position, e.id LIMIT ? OFFSET ?`, lists[i].ID, n, offset)
			if err != nil {
				return err
			}
			read := 0
			for rows.Next() {
				var h string
				if err := rows.Scan(&h); err != nil {
					rows.Close()
					return err
				}
				read++
				if h != "" && !seen[h] && len(lists[i].Art) < 4 {
					seen[h] = true
					lists[i].Art = append(lists[i].Art, h)
				}
			}
			if err := endRows(rows); err != nil {
				return err
			}
			if read < n {
				break // the end of the list
			}
		}
	}
	return nil
}

// playlistArtFrom is how many of a playlist's first songs its cover is made from.
const playlistArtFrom = 400

// ListMusicPlaylists lists a profile's playlists, the one changed last first.
func (s *Store) ListMusicPlaylists(ctx context.Context, scope string) ([]model.MusicPlaylist, error) {
	rows, err := s.db.QueryContext(ctx, `SELECT `+playlistCols+` FROM music_playlists p WHERE p.scope_id = ? ORDER BY p.updated_at DESC, p.id`, scope)
	if err != nil {
		return nil, err
	}
	out := []model.MusicPlaylist{}
	for rows.Next() {
		p, err := scanPlaylist(rows)
		if err != nil {
			rows.Close()
			return nil, err
		}
		out = append(out, p)
	}
	if err := endRows(rows); err != nil {
		return nil, err
	}
	if err := s.playlistFigures(ctx, scope, out); err != nil {
		return nil, err
	}
	return out, s.playlistArt(ctx, out)
}

// GetMusicPlaylist is one of a profile's playlists (nil when it has none with this id).
func (s *Store) GetMusicPlaylist(ctx context.Context, scope, id string) (*model.MusicPlaylist, error) {
	p, err := scanPlaylist(s.db.QueryRowContext(ctx, `SELECT `+playlistCols+` FROM music_playlists p WHERE p.id = ? AND p.scope_id = ?`, id, scope))
	if errors.Is(err, sql.ErrNoRows) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	one := []model.MusicPlaylist{p}
	if err := s.playlistFigures(ctx, scope, one); err != nil {
		return nil, err
	}
	if err := s.playlistArt(ctx, one); err != nil {
		return nil, err
	}
	return &one[0], nil
}

// CleanPlaylistName trims a name and cuts it to MaxPlaylistName; "" when nothing is left.
func CleanPlaylistName(name string) string {
	name = strings.Join(strings.Fields(name), " ")
	if r := []rune(name); len(r) > MaxPlaylistName {
		name = strings.TrimSpace(string(r[:MaxPlaylistName]))
	}
	return name
}

// CreateMusicPlaylist makes a playlist for a profile, holding trackIDs in that order
// (ids that are not songs are left out).
func (s *Store) CreateMusicPlaylist(ctx context.Context, scope, name string, trackIDs []string) (*model.MusicPlaylist, error) {
	id := uuid.NewString()
	now := Now()
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return nil, err
	}
	defer tx.Rollback()
	var have int
	if err := tx.QueryRowContext(ctx, `SELECT COUNT(*) FROM music_playlists WHERE scope_id = ?`, scope).Scan(&have); err != nil {
		return nil, err
	}
	if have >= MaxPlaylists {
		return nil, ErrTooManyPlaylists
	}
	if _, err := tx.ExecContext(ctx, `INSERT INTO music_playlists (id, scope_id, name, created_at, updated_at) VALUES (?, ?, ?, ?, ?)`, id, scope, name, now, now); err != nil {
		return nil, err
	}
	if _, _, err := appendPlaylistTracks(ctx, tx, id, trackIDs, now); err != nil {
		return nil, err
	}
	if err := tx.Commit(); err != nil {
		return nil, err
	}
	return s.GetMusicPlaylist(ctx, scope, id)
}

// appendPlaylistTracks adds songs at the end of a playlist and says how many went in, and
// from which place on.
func appendPlaylistTracks(ctx context.Context, tx *sql.Tx, playlistID string, trackIDs []string, now string) (from, added int, err error) {
	if len(trackIDs) == 0 {
		return 0, 0, nil
	}
	fail := func(err error) (int, int, error) { return 0, 0, err }
	var next, have int
	if err := tx.QueryRowContext(ctx, `SELECT COALESCE(MAX(position), -1) + 1, COUNT(*) FROM music_playlist_tracks WHERE playlist_id = ?`, playlistID).Scan(&next, &have); err != nil {
		return fail(err)
	}
	first := next
	// A few statements for the whole list, not two for each song: the database has one
	// connection, and ten thousand songs added one at a time held it for a fifth of a
	// second while every other request waited.
	const chunk = 400
	songs := map[string]bool{}
	for start := 0; start < len(trackIDs); start += chunk {
		part := trackIDs[start:min(start+chunk, len(trackIDs))]
		args := make([]any, len(part))
		for i, id := range part {
			args[i] = id
		}
		// (Songs that are there: one whose file went could be added and then neither seen
		// nor taken out until the file came back.)
		rows, err := tx.QueryContext(ctx, `SELECT id FROM music_tracks WHERE missing_since IS NULL AND id IN (?`+strings.Repeat(",?", len(part)-1)+`)`, args...)
		if err != nil {
			return fail(err)
		}
		for rows.Next() {
			var id string
			if err := rows.Scan(&id); err != nil {
				rows.Close()
				return fail(err)
			}
			songs[id] = true
		}
		if err := rows.Err(); err != nil {
			rows.Close()
			return fail(err)
		}
		rows.Close()
	}
	var add []string
	for _, id := range trackIDs {
		if songs[id] {
			add = append(add, id)
		}
	}
	if have+len(add) > MaxPlaylistEntries {
		return fail(ErrPlaylistFull)
	}
	// ... and the profile's playlists together only so many.
	if len(add) > 0 {
		var inAll int
		if err := tx.QueryRowContext(ctx, `SELECT COUNT(*) FROM music_playlists p CROSS JOIN music_playlist_tracks e ON e.playlist_id = p.id
			WHERE p.scope_id = (SELECT scope_id FROM music_playlists WHERE id = ?)`, playlistID).Scan(&inAll); err != nil {
			return fail(err)
		}
		if inAll+len(add) > MaxPlaylistEntriesInAll {
			return fail(ErrTooManyPlaylistEntries)
		}
	}
	const rowsAtOnce = 200
	for start := 0; start < len(add); start += rowsAtOnce {
		part := add[start:min(start+rowsAtOnce, len(add))]
		args := make([]any, 0, 4*len(part))
		for _, id := range part {
			args = append(args, playlistID, id, next, now)
			next++
		}
		if _, err := tx.ExecContext(ctx, `INSERT INTO music_playlist_tracks (playlist_id, track_id, position, added_at) VALUES (?, ?, ?, ?)`+strings.Repeat(", (?, ?, ?, ?)", len(part)-1), args...); err != nil {
			return fail(err)
		}
	}
	return first, len(add), nil
}

// ownPlaylist begins a change to a profile's playlist: a transaction, once the playlist
// is known to be that profile's (ok is false when it is not).
func (s *Store) ownPlaylist(ctx context.Context, scope, id string) (tx *sql.Tx, ok bool, err error) {
	tx, err = s.db.BeginTx(ctx, nil)
	if err != nil {
		return nil, false, err
	}
	var n int
	if err := tx.QueryRowContext(ctx, `SELECT COUNT(*) FROM music_playlists WHERE id = ? AND scope_id = ?`, id, scope).Scan(&n); err != nil {
		tx.Rollback()
		return nil, false, err
	}
	if n == 0 {
		tx.Rollback()
		return nil, false, nil
	}
	return tx, true, nil
}

func touchPlaylist(ctx context.Context, tx *sql.Tx, id string) error {
	_, err := tx.ExecContext(ctx, `UPDATE music_playlists SET updated_at = ? WHERE id = ?`, Now(), id)
	return err
}

// RenameMusicPlaylist renames a profile's playlist; false when it has none with this id.
func (s *Store) RenameMusicPlaylist(ctx context.Context, scope, id, name string) (bool, error) {
	// The same name again changes nothing (it moved the list to the head of "changed last").
	if _, err := s.db.ExecContext(ctx, `UPDATE music_playlists SET name = ?, updated_at = ? WHERE id = ? AND scope_id = ? AND name <> ?`, name, Now(), id, scope, name); err != nil {
		return false, err
	}
	var n int
	err := s.db.QueryRowContext(ctx, `SELECT COUNT(*) FROM music_playlists WHERE id = ? AND scope_id = ?`, id, scope).Scan(&n)
	return n > 0, err
}

// DeleteMusicPlaylist removes a profile's playlist; false when it has none with this id.
func (s *Store) DeleteMusicPlaylist(ctx context.Context, scope, id string) (bool, error) {
	res, err := s.db.ExecContext(ctx, `DELETE FROM music_playlists WHERE id = ? AND scope_id = ?`, id, scope)
	if err != nil {
		return false, err
	}
	n, _ := res.RowsAffected()
	return n > 0, nil
}

// AddToMusicPlaylist adds songs at the end of a profile's playlist and says how many
// went in (ids that are not songs are left out). ok is false when the profile has no
// playlist with this id.
func (s *Store) AddToMusicPlaylist(ctx context.Context, scope, id string, trackIDs []string) (added int, ok bool, err error) {
	places, ok, err := s.AddToMusicPlaylistPlaces(ctx, scope, id, trackIDs)
	return len(places), ok, err
}

// AddToMusicPlaylistPlaces is AddToMusicPlaylist that says where each song went: the new
// entries, in order. (A client learned its new entries' ids only by reading the whole
// playlist again, and adding songs none of which was there was a silent success.)
func (s *Store) AddToMusicPlaylistPlaces(ctx context.Context, scope, id string, trackIDs []string) (places []model.PlaylistPlace, ok bool, err error) {
	tx, ok, err := s.ownPlaylist(ctx, scope, id)
	if err != nil || !ok {
		return nil, ok, err
	}
	defer tx.Rollback()
	from, added, err := appendPlaylistTracks(ctx, tx, id, trackIDs, Now())
	if err != nil {
		return nil, true, err
	}
	places = []model.PlaylistPlace{}
	if added > 0 {
		if err := touchPlaylist(ctx, tx, id); err != nil {
			return nil, true, err
		}
		rows, err := tx.QueryContext(ctx, `SELECT id, track_id FROM music_playlist_tracks WHERE playlist_id = ? AND position >= ? ORDER BY position, id`, id, from)
		if err != nil {
			return nil, true, err
		}
		for rows.Next() {
			var p model.PlaylistPlace
			if err := rows.Scan(&p.EntryID, &p.TrackID); err != nil {
				rows.Close()
				return nil, true, err
			}
			places = append(places, p)
		}
		if err := endRows(rows); err != nil {
			return nil, true, err
		}
	}
	return places, true, tx.Commit()
}

// RemoveFromMusicPlaylist takes entries out of a profile's playlist (entries that are
// not in it are ignored) and closes the gaps they leave.
func (s *Store) RemoveFromMusicPlaylist(ctx context.Context, scope, id string, entryIDs []int64) (ok bool, err error) {
	tx, ok, err := s.ownPlaylist(ctx, scope, id)
	if err != nil || !ok {
		return ok, err
	}
	defer tx.Rollback()
	removed := false
	for _, e := range entryIDs {
		res, err := tx.ExecContext(ctx, `DELETE FROM music_playlist_tracks WHERE id = ? AND playlist_id = ?`, e, id)
		if err != nil {
			return true, err
		}
		if n, _ := res.RowsAffected(); n > 0 {
			removed = true
		}
	}
	// Nothing that was in it: nothing changed (it was "changed" all the same).
	if !removed {
		return true, nil
	}
	if _, err := renumberPlaylist(ctx, tx, id, nil); err != nil {
		return true, err
	}
	if err := touchPlaylist(ctx, tx, id); err != nil {
		return true, err
	}
	return true, tx.Commit()
}

// OrderMusicPlaylist puts a profile's playlist in the order given (entry ids). Entries
// the order does not name keep their order after the ones it does; ids that are not the
// playlist's are ignored. So a client that orders the songs it shows cannot lose the
// ones it does not (a song whose file is gone for now).
func (s *Store) OrderMusicPlaylist(ctx context.Context, scope, id string, entryIDs []int64) (ok bool, err error) {
	tx, ok, err := s.ownPlaylist(ctx, scope, id)
	if err != nil || !ok {
		return ok, err
	}
	defer tx.Rollback()
	moved, err := renumberPlaylist(ctx, tx, id, entryIDs)
	if err != nil {
		return true, err
	}
	if !moved {
		return true, nil // the order it had already
	}
	if err := touchPlaylist(ctx, tx, id); err != nil {
		return true, err
	}
	return true, tx.Commit()
}

// renumberPlaylist gives a playlist's entries the positions 0, 1, 2 ...: first the ones
// `first` names, in that order, then the rest in the order they had. moved says whether any
// entry's place changed.
func renumberPlaylist(ctx context.Context, tx *sql.Tx, id string, first []int64) (moved bool, err error) {
	rows, err := tx.QueryContext(ctx, `SELECT e.id, e.position, t.missing_since IS NOT NULL FROM music_playlist_tracks e
		JOIN music_tracks t ON t.id = e.track_id WHERE e.playlist_id = ? ORDER BY e.position, e.id`, id)
	if err != nil {
		return false, err
	}
	// An entry whose song is hidden (its file is gone, for now) is in no list a client
	// was given, so no order names it. It keeps its place: behind the entry it followed.
	// Counted among "the rest", it went to the end at any change of order, and was there
	// when its file came back.
	var shown []int64
	in := map[int64]bool{}
	was := map[int64]int{}
	behind := map[int64][]int64{} // hidden entries, by the shown entry they follow (0: none, the front)
	var last int64
	n := 0
	for rows.Next() {
		var e int64
		var pos int
		var hidden bool
		if err := rows.Scan(&e, &pos, &hidden); err != nil {
			rows.Close()
			return false, err
		}
		was[e] = pos
		n++
		if hidden {
			behind[last] = append(behind[last], e)
			continue
		}
		shown = append(shown, e)
		in[e] = true
		last = e
	}
	if err := rows.Err(); err != nil {
		rows.Close()
		return false, err
	}
	rows.Close()
	order := append(make([]int64, 0, n), behind[0]...)
	placed := map[int64]bool{}
	put := func(e int64) {
		placed[e] = true
		order = append(order, e)
		order = append(order, behind[e]...)
	}
	for _, e := range first {
		if in[e] && !placed[e] {
			put(e)
		}
	}
	for _, e := range shown {
		if !placed[e] {
			put(e)
		}
	}
	// Only the entries whose place changes are written (one moved a few places changes a
	// few, not the whole of a long list).
	for pos, e := range order {
		if was[e] == pos {
			continue
		}
		if _, err := tx.ExecContext(ctx, `UPDATE music_playlist_tracks SET position = ? WHERE id = ?`, pos, e); err != nil {
			return false, err
		}
		moved = true
	}
	return moved, nil
}

// MusicPlaylistProfile is the profile a playlist belongs to, when that profile is one of
// userID's ("" when the playlist is not theirs, or is not there). For what is asked for
// without a profile being named: a download is the browser going to an address, and it
// goes there with the login's cookie and no header.
func (s *Store) MusicPlaylistProfile(ctx context.Context, userID, id string) (string, error) {
	var scope string
	err := s.db.QueryRowContext(ctx, `SELECT p.scope_id FROM music_playlists p JOIN profiles pr ON pr.id = p.scope_id
		WHERE p.id = ? AND pr.user_id = ?`, id, userID).Scan(&scope)
	if errors.Is(err, sql.ErrNoRows) {
		return "", nil
	}
	return scope, err
}

// MusicPlaylistEntries lists a profile's playlist in its order: the songs whose files
// are there, each with its entry id. Nil when the profile has no playlist with this id.
func (s *Store) MusicPlaylistEntries(ctx context.Context, scope, id string) ([]model.PlaylistEntry, error) {
	return s.MusicPlaylistPage(ctx, scope, id, 0, 0)
}

// MusicPlaylistPage is MusicPlaylistEntries a page at a time: limit entries from offset
// (limit 0: all of them).
func (s *Store) MusicPlaylistPage(ctx context.Context, scope, id string, limit, offset int) ([]model.PlaylistEntry, error) {
	// (Is it this profile's: asked as such. The whole playlist was read for it, its songs
	// counted, their lengths added up and its cover found, to be thrown away.)
	var there int
	if err := s.db.QueryRowContext(ctx, `SELECT COUNT(*) FROM music_playlists WHERE id = ? AND scope_id = ?`, id, scope).Scan(&there); err != nil || there == 0 {
		return nil, err
	}
	query, args := `SELECT e.id, `+musicTrackCols+musicTrackFrom+`
		JOIN music_playlist_tracks e ON e.track_id = t.id
		WHERE e.playlist_id = ? AND t.missing_since IS NULL ORDER BY e.position, e.id`, []any{scope, id}
	if limit > 0 {
		query, args = query+` LIMIT ? OFFSET ?`, append(args, limit, max(offset, 0))
	}
	rows, err := s.db.QueryContext(ctx, query, args...)
	if err != nil {
		return nil, err
	}
	out := []model.PlaylistEntry{}
	var tracks []model.MusicTrack
	for rows.Next() {
		var entry int64
		t, err := scanMusicTrack(prefixed{rows: rows, first: &entry})
		if err != nil {
			rows.Close()
			return nil, err
		}
		out = append(out, model.PlaylistEntry{EntryID: entry})
		tracks = append(tracks, t)
	}
	if err := rows.Err(); err != nil {
		rows.Close()
		return nil, err
	}
	rows.Close()
	// A song that is in the list twice is filled in once per place.
	if err := s.fillMusicCreditsEach(ctx, tracks); err != nil {
		return nil, err
	}
	for i := range out {
		out[i].MusicTrack = tracks[i]
	}
	return out, nil
}

// prefixed scans one more column in front of the ones a row scanner asks for.
type prefixed struct {
	rows  *sql.Rows
	first any
}

func (p prefixed) Scan(dest ...any) error {
	return p.rows.Scan(append([]any{p.first}, dest...)...)
}

// fillMusicCreditsEach is fillMusicCredits for a list in which a track may appear more
// than once.
func (s *Store) fillMusicCreditsEach(ctx context.Context, tracks []model.MusicTrack) error {
	seen := map[string]int{}
	var unique []model.MusicTrack
	for _, t := range tracks {
		if _, ok := seen[t.ID]; !ok {
			seen[t.ID] = len(unique)
			unique = append(unique, t)
		}
	}
	if err := s.fillMusicCredits(ctx, unique); err != nil {
		return err
	}
	for i := range tracks {
		tracks[i].Artists = unique[seen[tracks[i].ID]].Artists
	}
	return nil
}

// MovePlaylistEntries points every playlist entry of one track at another (the first
// track's row is about to go: another file of the same song stays).
func movePlaylistEntries(ctx context.Context, tx *sql.Tx, fromID, toID string) error {
	_, err := tx.ExecContext(ctx, `UPDATE music_playlist_tracks SET track_id = ? WHERE track_id = ?`, toID, fromID)
	return err
}
