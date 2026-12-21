package store

import (
	"context"
	"database/sql"

	"github.com/roxy-media/roxy/server/internal/model"
)

// A file's chapters as the viewer is offered them (migration 0076): written with the
// source by ReplaceSource, or for a file read before they were kept by SetChapters, and
// read only for one item or one source (AddChapters), never for a list.

// insertChapters writes a source's chapters (its old ones already deleted), in order.
func insertChapters(ctx context.Context, tx *sql.Tx, sourceID string, chapters []model.Chapter) error {
	for i, c := range chapters {
		if _, err := execSQL(ctx, tx, `INSERT INTO media_chapters (source_id, chapter_index, start_ms, title) VALUES (?,?,?,?)`,
			sourceID, i, c.StartMs, c.Title); err != nil {
			return err
		}
	}
	return nil
}

// AddChapters fills in the chapters of the given sources (one statement for up to 500 of
// them), in place. A source whose chapters are not known (read before they were kept, or
// read again since by an older build, which kept none: chapters_at is not its probed_at)
// gets none until they are read again.
func (s *Store) AddChapters(ctx context.Context, srcs []model.MediaSource) error {
	if len(srcs) == 0 {
		return nil
	}
	at := map[string]int{}
	ids := make([]string, 0, len(srcs))
	for i := range srcs {
		srcs[i].Chapters = nil
		at[srcs[i].ID] = i
		ids = append(ids, srcs[i].ID)
	}
	for _, chunk := range chunks(ids) {
		if err := each(ctx, s.db, func(r row) error {
			var id string
			var c model.Chapter
			if err := r.Scan(&id, &c.StartMs, &c.Title); err != nil {
				return err
			}
			if i, ok := at[id]; ok {
				srcs[i].Chapters = append(srcs[i].Chapters, c)
			}
			return nil
		}, `SELECT c.source_id, c.start_ms, c.title FROM media_chapters c
			JOIN media_sources ms ON ms.id = c.source_id AND ms.chapters_at IS ms.probed_at
			WHERE c.source_id IN (`+placeholders(len(chunk))+`) ORDER BY c.source_id, c.chapter_index`, anys(chunk)...); err != nil {
			return err
		}
	}
	return nil
}

// ChapterSource is a file whose chapters are not known (see SourcesWithoutChapters).
type ChapterSource struct {
	SourceID   string
	Path       string
	DurationMs int64
	// ProbedAt is the read of the file the chapters are to go with (SetChapters).
	ProbedAt string
}

// withoutChapters is the condition on media_sources ms of a source whose chapters are not
// known: none kept by the read on record (chapters_at is that read's probed_at when they
// were).
const withoutChapters SQL = `ms.chapters_at IS NOT ms.probed_at`

// SourcesWithoutChapters is the next at most limit sources, after the source after (by
// id), whose chapters are not known, with the path of their file (one file each).
func (s *Store) SourcesWithoutChapters(ctx context.Context, after string, limit int) ([]ChapterSource, error) {
	return all(ctx, s.db, func(r row) (ChapterSource, error) {
		var c ChapterSource
		err := r.Scan(&c.SourceID, &c.Path, &c.DurationMs, &c.ProbedAt)
		return c, err
	}, `SELECT ms.id, mp.path, ms.duration_ms, COALESCE(ms.probed_at, '') FROM media_sources ms
		JOIN media_parts mp ON mp.source_id = ms.id AND mp.part_index = 0
		WHERE `+withoutChapters+` AND ms.id > ?
		ORDER BY ms.id LIMIT ?`, after, limit)
}

// CountSourcesWithoutChapters is how many sources have chapters not known.
func (s *Store) CountSourcesWithoutChapters(ctx context.Context) (int, error) {
	n, _, err := one(ctx, s.db, value[int], `SELECT COUNT(*) FROM media_sources ms WHERE `+withoutChapters)
	return n, err
}

// SetChapters keeps the chapters read from a source's file for the read of it on record
// (probedAt, from SourcesWithoutChapters). If the file has been read again since (a scan,
// an import: that read kept chapters of its own), nothing is written and ok is false.
func (s *Store) SetChapters(ctx context.Context, sourceID, probedAt string, chapters []model.Chapter) (ok bool, err error) {
	defer s.mediaChanged()
	err = s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		res, err := execSQL(ctx, tx, `UPDATE media_sources SET chapters_at = probed_at WHERE id = ? AND COALESCE(probed_at, '') = ?`, sourceID, probedAt)
		if err != nil {
			return err
		}
		if n, err := res.RowsAffected(); err != nil || n == 0 {
			return err
		}
		ok = true
		if _, err := execSQL(ctx, tx, `DELETE FROM media_chapters WHERE source_id = ?`, sourceID); err != nil {
			return err
		}
		return insertChapters(ctx, tx, sourceID, chapters)
	})
	if err != nil {
		ok = false
	}
	return ok, err
}
