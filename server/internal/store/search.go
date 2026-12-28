package store

import (
	"context"
	"database/sql"
	"encoding/json"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

// What a search looks through (internal/search): every title, episode, song, album and
// artist with the words that name and describe it. Read whole, a few times a day at most
// (after the library changed), and never on a list's or a player's path.

// SearchTitle is a series or a film as a search knows it.
type SearchTitle struct {
	ID         string
	Title      string
	OtherNames []string
	Year       int
	Genres     []string
	Studio     string
	Overview   string
	Tagline    string
	People     []string // actors and directors, in the order of the cast
	Roles      []string // who they play
}

// SearchEpisode is an episode that is in the library.
type SearchEpisode struct {
	ID, Title       string
	SeriesID        string
	Season, Episode int // -1: it has none
}

// SearchSong is a song that is in the library. Artists are all it credits.
type SearchSong struct {
	ID, Title, Artist, Album, AlbumArtist string
	Artists                               []string
	Genres                                []string
	Year                                  int
}

// SearchAlbum and SearchArtist are what a list of albums and of artists has.
type (
	SearchAlbum struct {
		ID, Title, Artist string
		Year              int
	}
	SearchArtist struct{ ID, Name string }
)

// SearchTitles reads every series and film.
func (s *Store) SearchTitles(ctx context.Context) ([]SearchTitle, error) {
	var out []SearchTitle
	err := s.view(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var err error
		out, err = all(ctx, tx, func(r row) (t SearchTitle, err error) {
			err = r.Scan(&t.ID, &t.Title, list(&t.OtherNames), &t.Year, list(&t.Genres), text(&t.Studio), text(&t.Overview), text(&t.Tagline))
			return t, err
		}, `SELECT i.id, i.title, n.names, COALESCE(i.year, 0), i.genres, i.studio, i.overview, i.tagline
			FROM items i LEFT JOIN item_other_names n ON n.item_id = i.id
			WHERE i.type IN ('series', 'movie') ORDER BY i.date_created DESC, i.id`)
		if err != nil {
			return err
		}
		at := make(map[string]int, len(out))
		for i, t := range out {
			at[t.ID] = i
		}
		// The leads of an anime are known by its characters (AniList's), before its cast is.
		if err := each(ctx, tx, func(r row) error {
			var id, name string
			if err := r.Scan(&id, &name); err != nil {
				return err
			}
			if i, ok := at[id]; ok {
				out[i].Roles = append(out[i].Roles, CleanCharacterName(name))
			}
			return nil
		}, `SELECT series_id, name FROM series_characters ORDER BY series_id, pos`); err != nil {
			return err
		}
		return each(ctx, tx, func(r row) error {
			var id, name, role string
			if err := r.Scan(&id, &name, &role); err != nil {
				return err
			}
			if i, ok := at[id]; ok {
				out[i].People = append(out[i].People, name)
				if role = CleanCharacterName(role); role != "" {
					out[i].Roles = append(out[i].Roles, role)
				}
			}
			return nil
		}, `SELECT p.item_id, p.name, p.role FROM item_people p JOIN items i ON i.id = p.item_id
			WHERE i.type IN ('series', 'movie') AND p.kind IN ('actor', 'director') ORDER BY p.item_id, p.kind, p.sort`)
	})
	return out, err
}

// SearchEpisodes reads every episode there is a file of.
func (s *Store) SearchEpisodes(ctx context.Context) ([]SearchEpisode, error) {
	return all(ctx, s.db, func(r row) (e SearchEpisode, err error) {
		err = r.Scan(&e.ID, &e.Title, &e.SeriesID, &e.Season, &e.Episode)
		return e, err
	}, `SELECT e.id, e.title, p.parent_id, COALESCE(e.season_aired, p.index_aired, -1), COALESCE(e.index_aired, -1)
		FROM items e JOIN items p ON p.id = e.parent_id
		WHERE e.type = 'episode' AND e.is_virtual = 0 AND p.type = 'season' AND p.parent_id IS NOT NULL
		ORDER BY p.parent_id, 4, 5, e.id`)
}

// SearchMusic reads every song, album and artist that is in the library.
func (s *Store) SearchMusic(ctx context.Context) (songs []SearchSong, albums []SearchAlbum, artists []SearchArtist, err error) {
	err = s.view(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var err error
		songs, err = all(ctx, tx, func(r row) (t SearchSong, err error) {
			err = r.Scan(&t.ID, &t.Title, &t.Artist, &t.Album, &t.AlbumArtist, &t.Year, list(&t.Genres))
			return t, err
		}, `SELECT t.id, t.title, t.artist, t.album, t.album_artist, t.year, t.genres FROM music_tracks t
			WHERE t.missing_since IS NULL ORDER BY t.added_at DESC, t.id`)
		if err != nil {
			return err
		}
		at := make(map[string]int, len(songs))
		for i, t := range songs {
			at[t.ID] = i
		}
		if err := each(ctx, tx, func(r row) error {
			var id, name string
			if err := r.Scan(&id, &name); err != nil {
				return err
			}
			if i, ok := at[id]; ok {
				songs[i].Artists = append(songs[i].Artists, name)
			}
			return nil
		}, `SELECT ta.track_id, a.name FROM music_track_artists ta JOIN music_artists a ON a.id = ta.artist_id ORDER BY ta.track_id, ta.position`); err != nil {
			return err
		}
		albums, err = all(ctx, tx, func(r row) (a SearchAlbum, err error) {
			err = r.Scan(&a.ID, &a.Title, &a.Artist, &a.Year)
			return a, err
		}, `SELECT al.id, al.title, al.artist, al.year FROM music_albums al WHERE al.track_count > 0 ORDER BY al.added_at DESC, al.id`)
		if err != nil {
			return err
		}
		artists, err = all(ctx, tx, func(r row) (a SearchArtist, err error) {
			err = r.Scan(&a.ID, &a.Name)
			return a, err
		}, `SELECT a.id, a.name FROM music_artists a
			WHERE EXISTS (SELECT 1 FROM music_track_artists ta JOIN music_tracks t ON t.id = ta.track_id WHERE ta.artist_id = a.id AND t.missing_since IS NULL)
			ORDER BY a.sort_name, a.id`)
		return err
	})
	return songs, albums, artists, err
}

// ItemsNamed reads the items with these ids, with what a card shows of them, in the
// order of the ids; one that is gone is left out.
func (s *Store) ItemsNamed(ctx context.Context, ids []string) ([]model.Item, error) {
	if len(ids) == 0 {
		return nil, nil
	}
	byID, err := s.itemsByID(ctx, ids)
	if err != nil {
		return nil, err
	}
	out := make([]model.Item, 0, len(ids))
	for _, id := range ids {
		if it, ok := byID[id]; ok {
			out = append(out, it)
		}
	}
	return out, nil
}

// MusicTracksNamed, MusicAlbumsNamed and MusicArtistsNamed read the songs, albums and
// artists with these ids for a profile, in the order of the ids.
func (s *Store) MusicTracksNamed(ctx context.Context, scope string, ids []string) ([]model.MusicTrack, error) {
	return s.musicTracksByID(ctx, scope, ids)
}

func (s *Store) MusicAlbumsNamed(ctx context.Context, scope string, ids []string) ([]model.MusicAlbum, error) {
	return s.musicAlbumsByID(ctx, scope, ids)
}

func (s *Store) MusicArtistsNamed(ctx context.Context, scope string, ids []string) ([]model.MusicArtist, error) {
	return s.musicArtistsByID(ctx, scope, ids)
}

// SearchVersion changes when something SearchTitles or SearchEpisodes reads did: the
// titles and episodes (items_version), the other names found for them and their characters.
func (s *Store) SearchVersion(ctx context.Context) (string, error) {
	v, _, err := one(ctx, s.db, value[string], `SELECT (SELECT n FROM items_version WHERE id = 1) || '/' ||
		(SELECT COUNT(*) || '/' || COALESCE(MAX(asked_at), '') FROM item_other_names) || '/' ||
		(SELECT COUNT(*) || '/' || COALESCE(MAX(fetched_at), '') FROM series_characters_state)`)
	return v, err
}

// TitlesWithoutOtherNames lists series and films TMDB can be asked the other names of and
// was not since askedBefore (or failed to answer for since failedBefore), newest first.
func (s *Store) TitlesWithoutOtherNames(ctx context.Context, limit int, askedBefore, failedBefore time.Time) ([]TitleToName, error) {
	return all(ctx, s.db, func(r row) (t TitleToName, err error) {
		err = r.Scan(&t.ID, &t.TMDB, flag(&t.Movie))
		return t, err
	}, `SELECT i.id, p.value, i.type = 'movie' FROM items i
		JOIN item_provider_ids p ON p.item_id = i.id AND p.provider = 'tmdb'
		LEFT JOIN item_other_names n ON n.item_id = i.id
		WHERE i.type IN ('series', 'movie') AND (n.item_id IS NULL OR n.asked_at < CASE n.failed WHEN 1 THEN ? ELSE ? END)
		ORDER BY i.date_created DESC, i.id LIMIT ?`,
		failedBefore.UTC().Format(TimeFormat), askedBefore.UTC().Format(TimeFormat), limit)
}

// TitlesOnTMDB lists every series and film with a TMDB id, newest first.
func (s *Store) TitlesOnTMDB(ctx context.Context) ([]TitleToName, error) {
	return all(ctx, s.db, func(r row) (t TitleToName, err error) {
		err = r.Scan(&t.ID, &t.TMDB, flag(&t.Movie))
		return t, err
	}, `SELECT i.id, p.value, i.type = 'movie' FROM items i
		JOIN item_provider_ids p ON p.item_id = i.id AND p.provider = 'tmdb'
		WHERE i.type IN ('series', 'movie') ORDER BY i.date_created DESC, i.id`)
}

// TitleToName is a title whose other names are to be asked for, by its TMDB id.
type TitleToName struct {
	ID, TMDB string
	Movie    bool
}

// SaveOtherNames keeps what was answered; failed keeps the names there were and notes the try.
func (s *Store) SaveOtherNames(ctx context.Context, itemID string, names []string, failed bool) error {
	if names == nil {
		names = []string{}
	}
	b, err := json.Marshal(names)
	if err != nil {
		return err
	}
	// (Only for a title that is still there: it may have left while TMDB was asked.)
	_, err = execSQL(ctx, s.db, `INSERT INTO item_other_names (item_id, names, asked_at, failed)
		SELECT id, ?, ?, ? FROM items WHERE id = ?
		ON CONFLICT(item_id) DO UPDATE SET asked_at = excluded.asked_at, failed = excluded.failed,
			names = CASE excluded.failed WHEN 1 THEN item_other_names.names ELSE excluded.names END`,
		string(b), Now(), boolInt(failed), itemID)
	return err
}
