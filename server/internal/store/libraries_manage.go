package store

import (
	"context"
	"database/sql"
	"errors"

	"github.com/roxy-media/roxy/server/internal/model"
)

// LibraryInfo is a library with how much is in it, for the Media folders screen.
type LibraryInfo struct {
	model.Library
	Series int `json:"series"`
	Movies int `json:"movies"`
	Files  int `json:"files"`
}

// LibraryInfos lists every library with its title and file counts.
func (s *Store) LibraryInfos(ctx context.Context) ([]LibraryInfo, error) {
	libs, err := s.ListLibraries(ctx)
	if err != nil {
		return nil, err
	}
	out := make([]LibraryInfo, 0, len(libs))
	for _, l := range libs {
		li := LibraryInfo{Library: l}
		// (A count that could not be read used to be shown as 0: a library that looked empty.)
		if err := queryRowSQL(ctx, s.db, `SELECT
			COALESCE(SUM(type = 'series'), 0), COALESCE(SUM(type = 'movie' AND is_virtual = 0), 0)
			FROM items WHERE library_id = ?`, l.ID).Scan(&li.Series, &li.Movies); err != nil {
			return nil, err
		}
		if err := queryRowSQL(ctx, s.db, `SELECT COUNT(*) FROM media_parts mp JOIN media_sources ms ON ms.id = mp.source_id
			JOIN items i ON i.id = ms.item_id WHERE i.library_id = ?`, l.ID).Scan(&li.Files); err != nil {
			return nil, err
		}
		out = append(out, li)
	}
	return out, nil
}

// GetLibrary returns one library, or nil.
func (s *Store) GetLibrary(ctx context.Context, id int64) (*model.Library, error) {
	var l model.Library
	var anime int
	err := queryRowSQL(ctx, s.db, `SELECT id, name, kind, root, anime_mode FROM libraries WHERE id = ?`, id).
		Scan(&l.ID, &l.Name, &l.Kind, &l.Root, &anime)
	if errors.Is(err, sql.ErrNoRows) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	l.AnimeMode = anime == 1
	return &l, nil
}

// UpdateLibrary changes a library's name, type and anime mode (not its folder).
func (s *Store) UpdateLibrary(ctx context.Context, l *model.Library) error {
	_, err := execSQL(ctx, s.db, `UPDATE libraries SET name = ?, kind = ?, anime_mode = ? WHERE id = ?`,
		l.Name, l.Kind, boolInt(l.AnimeMode), l.ID)
	return err
}

// LibraryRootIdentity is the library folder's identity as the last scan that found files
// in it recorded it (empty if none has).
func (s *Store) LibraryRootIdentity(ctx context.Context, id int64) (string, error) {
	var v string
	err := queryRowSQL(ctx, s.db, `SELECT root_identity FROM libraries WHERE id = ?`, id).Scan(&v)
	if errors.Is(err, sql.ErrNoRows) {
		return "", nil
	}
	return v, err
}

// SetLibraryRootIdentity records the library folder's identity.
func (s *Store) SetLibraryRootIdentity(ctx context.Context, id int64, v string) error {
	_, err := execSQL(ctx, s.db, `UPDATE libraries SET root_identity = ? WHERE id = ?`, v, id)
	return err
}

// MoveLibraryRoot gives a library another folder: the directory it was scanned at, now at
// another path (library.EnsureLibraries). Its records keep their paths until its next
// scan finds the files at the new one, and their watch history follows them there.
func (s *Store) MoveLibraryRoot(ctx context.Context, id int64, root string) error {
	_, err := execSQL(ctx, s.db, `UPDATE libraries SET root = ? WHERE id = ?`, root, id)
	return err
}

// DeleteLibrary forgets a library and everything Roxy knew about its titles (the rows
// cascade). Files on disk are not touched; watch state is keyed by GUID and comes back
// if the folder is added again.
//
// A title of it that also holds a file in another library's folder (an older release
// made one item of the same id tag in two libraries) goes to that library with that
// file, and only this library's files leave it: the cascade took the other library's
// file and extras with it, missing there until that library's next scan.
func (s *Store) DeleteLibrary(ctx context.Context, id int64) error {
	defer s.mediaChanged()
	return s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		roots, err := libraryRoots(ctx, tx)
		if err != nil {
			return err
		}
		type kept struct {
			item  string
			owner int64
		}
		var keep []kept
		if err := each(ctx, tx, func(rows row) error {
			var p, item string
			if err := rows.Scan(&p, &item); err != nil {
				return err
			}
			if owner := ownerOf(p, roots); owner != 0 && owner != id {
				keep = append(keep, kept{item, owner})
			}
			return nil
		}, `SELECT mp.path, ms.item_id FROM media_parts mp JOIN media_sources ms ON ms.id = mp.source_id
			JOIN items i ON i.id = ms.item_id WHERE i.library_id = ?`, id); err != nil {
			return err
		}
		for _, k := range keep {
			top := k.item // the title the file is under: its item's topmost parent
			for hops := 0; hops < 8; hops++ {
				var parent sql.NullString
				if err := queryRowSQL(ctx, tx, `SELECT parent_id FROM items WHERE id = ?`, top).Scan(&parent); err != nil {
					return err
				}
				if !parent.Valid {
					break
				}
				top = parent.String
			}
			if _, err := execSQL(ctx, tx, `UPDATE items SET library_id = ? WHERE library_id = ?
				AND (id = ? OR parent_id = ? OR parent_id IN (SELECT id FROM items WHERE parent_id = ?))`, k.owner, id, top, top, top); err != nil {
				return err
			}
		}
		if len(keep) > 0 {
			// This library's own files leave the titles that stay.
			var drop []string
			if err := each(ctx, tx, func(rows row) error {
				var p, source string
				if err := rows.Scan(&p, &source); err != nil {
					return err
				}
				if ownerOf(p, roots) == id {
					drop = append(drop, source)
				}
				return nil
			}, `SELECT mp.path, ms.id FROM media_parts mp JOIN media_sources ms ON ms.id = mp.source_id
				JOIN items i ON i.id = ms.item_id WHERE i.library_id <> ?`, id); err != nil {
				return err
			}
			for _, source := range drop {
				if _, err := execSQL(ctx, tx, `DELETE FROM media_sources WHERE id = ?`, source); err != nil {
					return err
				}
			}
		}
		if _, err := execSQL(ctx, tx, `DELETE FROM libraries WHERE id = ?`, id); err != nil {
			return err
		}
		if len(keep) == 0 {
			return nil
		}
		// What of the titles that stay held only this library's files (as PruneOrphans).
		for _, q := range []SQL{
			`DELETE FROM items WHERE type IN ('episode','movie','extra') AND is_virtual = 0 AND NOT EXISTS (SELECT 1 FROM media_sources ms WHERE ms.item_id = items.id)`,
			`DELETE FROM items WHERE type = 'season' AND NOT EXISTS (SELECT 1 FROM items c WHERE c.parent_id = items.id)`,
			`DELETE FROM items WHERE type = 'series' AND NOT EXISTS (SELECT 1 FROM items c WHERE c.parent_id = items.id)`,
		} {
			if _, err := execSQL(ctx, tx, q); err != nil {
				return err
			}
		}
		return nil
	})
}

// RemovedRoots are folders the admin removed in the app; ROXY_MEDIA_ROOTS does not bring
// them back on the next start.
func (s *Store) RemovedRoots(ctx context.Context) (map[string]bool, error) {
	var list []string
	if _, err := s.GetSetting(ctx, "removed_library_roots", &list); err != nil {
		return nil, err
	}
	out := map[string]bool{}
	for _, r := range list {
		out[r] = true
	}
	return out, nil
}

// SetRootRemoved records (or clears) a folder as removed by the admin.
func (s *Store) SetRootRemoved(ctx context.Context, root string, removed bool) error {
	cur, err := s.RemovedRoots(ctx)
	if err != nil {
		return err
	}
	if removed {
		cur[root] = true
	} else {
		delete(cur, root)
	}
	list := make([]string, 0, len(cur))
	for r := range cur {
		list = append(list, r)
	}
	return s.SetSetting(ctx, "removed_library_roots", list)
}
