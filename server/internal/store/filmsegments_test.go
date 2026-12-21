package store

import (
	"context"
	"path/filepath"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// The upgrade takes away a film's skip segments (migration 0075: the scan had taken
// films' chapters of an episode's shape for an OP and an ED) and leaves an episode's;
// what the chapter recheck reads says which kind of item a file is of.
func TestAFilmsSegmentsGoAtTheUpgrade(t *testing.T) {
	path := filepath.Join(t.TempDir(), "roxy.db")
	old, err := openUpTo(path, "0074_ended_sign_ins.sql")
	if err != nil {
		t.Fatal(err)
	}
	ctx := context.Background()
	for _, q := range []string{
		`PRAGMA foreign_keys = OFF`,
		`INSERT INTO libraries (id, name, kind, root, created_at) VALUES (1, 'Films', 'movies', '/m', 'x'), (2, 'Anime', 'series', '/a', 'x')`,
		`INSERT INTO items (id, guid, library_id, type, title, date_created, date_modified) VALUES
			('f', 'g:f', 1, 'movie', 'A Film', 'x', 'x'), ('e', 'g:e', 2, 'episode', 'An Episode', 'x', 'x')`,
		`INSERT INTO media_sources (id, item_id, is_primary, duration_ms) VALUES ('sf', 'f', 1, 7100000), ('se', 'e', 1, 1520000)`,
		`INSERT INTO media_parts (id, source_id, part_index, path, mtime) VALUES ('pf', 'sf', 0, '/m/film.mkv', 'x'), ('pe', 'se', 0, '/a/ep.mkv', 'x')`,
		`INSERT INTO media_segments (source_id, type, start_ms, end_ms, origin) VALUES
			('sf', 'intro', 18018, 108483, 'chapters'), ('sf', 'outro', 7000000, 7095000, 'chapters'),
			('se', 'intro', 18018, 108483, 'chapters'), ('se', 'outro', 1415497, 1510509, 'chapters')`,
	} {
		if _, err := old.db.ExecContext(ctx, q); err != nil {
			t.Fatalf("%s: %v", q, err)
		}
	}
	if err := old.Close(); err != nil {
		t.Fatal(err)
	}
	s, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { s.Close() })
	srcs, err := s.SourcesWithSegments(ctx)
	if err != nil {
		t.Fatal(err)
	}
	got := map[string]SegmentSource{}
	for _, src := range srcs {
		got[src.SourceID] = src
	}
	if f := got["sf"]; f.ItemType != model.TypeMovie || len(f.Segments) != 0 {
		t.Errorf("the film: %+v", f)
	}
	if e := got["se"]; e.ItemType != model.TypeEpisode || len(e.Segments) != 2 {
		t.Errorf("the episode keeps its two: %+v", e)
	}
}
