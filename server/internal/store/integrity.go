package store

import (
	"context"
	"fmt"
	"strings"
)

// CheckIntegrity looks for anything wrong in the database a scan, a move or a migration
// could leave behind, and describes each problem found (none: an empty list). Used by the
// integration tests after every step and by the backup/restore drills.
//
//   - SQLite's own integrity and foreign-key checks;
//   - a film, episode or extra with no file (scans prune these), or an extra with no
//     title above it;
//   - a file recorded twice, or a source with no file;
//   - two items with one identity (GUID);
//   - watch data for an identity no item has (history no item shows). Moves carry it to
//     the new item, so in a test library this is history a move failed to carry; in a
//     real one it is also the history of files deleted for good, kept in case the same
//     file comes back, so a real library is not expected to pass this one;
//   - a redirect that leads to no item, followed hop by hop as clients are (a chain that
//     ends nowhere, or a cycle).
func (s *Store) CheckIntegrity(ctx context.Context) ([]string, error) {
	var problems []string
	add := func(format string, a ...any) { problems = append(problems, fmt.Sprintf(format, a...)) }

	var ic string
	if err := queryRowSQL(ctx, s.db, `PRAGMA integrity_check`).Scan(&ic); err != nil {
		return nil, err
	}
	if ic != "ok" {
		add("integrity_check: %s", ic)
	}

	n := 0
	if err := each(ctx, s.db, func(rows row) error {
		n++
		return nil
	}, `PRAGMA foreign_key_check`); err != nil {
		return nil, err
	}
	if n > 0 {
		add("foreign_key_check: %d rows point at nothing", n)
	}
	for _, q := range libraryChecks {
		var c int
		if err := queryRowSQL(ctx, s.db, q.sql).Scan(&c); err != nil {
			return nil, fmt.Errorf("%s: %w", q.what, err)
		}
		if c > 0 {
			add("%d %s", c, q.what)
		}
	}
	return problems, nil
}

// libraryChecks is what the rows of a library must not hold: each a count that is 0 in a
// library that is whole. kept: a real library has some of it and is whole all the same
// (the history of files deleted for good is kept in case the same file comes back), so
// only tests and drills hold a library to it.
var libraryChecks = []struct {
	what string
	sql  SQL
	kept bool
}{
	{"films, episodes or extras with no file", `SELECT COUNT(*) FROM items WHERE type IN ('movie','episode','extra') AND is_virtual = 0
			AND NOT EXISTS (SELECT 1 FROM media_sources ms WHERE ms.item_id = items.id)`, false},
	{"extras with no title above them", `SELECT COUNT(*) FROM items WHERE type = 'extra' AND (parent_id IS NULL OR parent_id NOT IN (SELECT id FROM items))`, false},
	{"files recorded twice", `SELECT COUNT(*) FROM (SELECT path FROM media_parts GROUP BY path HAVING COUNT(*) > 1)`, false},
	{"sources with no file", `SELECT COUNT(*) FROM media_sources WHERE NOT EXISTS (SELECT 1 FROM media_parts mp WHERE mp.source_id = media_sources.id)`, false},
	{"identities held by two items", `SELECT COUNT(*) FROM (SELECT guid FROM items GROUP BY guid HAVING COUNT(*) > 1)`, false},
	{"pieces of watch history no item shows (history lost)", `SELECT COUNT(*) FROM user_item_data u
			WHERE (u.position_ms > 0 OR u.played = 1 OR u.is_favorite = 1)
			AND NOT EXISTS (SELECT 1 FROM items i WHERE i.guid = u.item_guid)`, true},
	// Followed as GetItemOrMoved does (up to 8 hops): a chain that reaches no item, a
	// cycle among them, used to pass when each hop pointed at another redirect.
	{"redirects that lead to no item", `WITH RECURSIVE walk(start, cur, depth) AS (
				SELECT old_id, new_id, 1 FROM item_redirects
				UNION ALL
				SELECT w.start, r.new_id, w.depth + 1 FROM walk w JOIN item_redirects r ON r.old_id = w.cur
				WHERE w.depth < 8 AND NOT EXISTS (SELECT 1 FROM items i WHERE i.id = w.cur))
			SELECT COUNT(*) FROM item_redirects ro WHERE NOT EXISTS (
				SELECT 1 FROM walk w JOIN items i ON i.id = w.cur WHERE w.start = ro.old_id)`, false},
}

// LostWatchData lists the identities whose watch data no item holds (see CheckIntegrity),
// for a test or drill to say which.
func (s *Store) LostWatchData(ctx context.Context) (string, error) {
	var out []string
	if err := each(ctx, s.db, func(rows row) error {
		var g string
		if err := rows.Scan(&g); err != nil {
			return err
		}
		out = append(out, g)
		return nil
	}, `SELECT DISTINCT item_guid FROM user_item_data u
		WHERE (u.position_ms > 0 OR u.played = 1 OR u.is_favorite = 1)
		AND NOT EXISTS (SELECT 1 FROM items i WHERE i.guid = u.item_guid) LIMIT 20`); err != nil {
		return "", err
	}
	return strings.Join(out, ", "), nil
}
