package store

import (
	"context"
	"log/slog"
	"sync"
	"time"
)

// The planner's statistics: what SQLite chooses its indexes by. Without them it guesses
// from the schema alone, and a guess that suits a small library can be the slow plan for
// a large one ("continue watching" took 569 ms without them and 12 ms with, at 100,000
// songs and 2,500 items).
//
// They are gathered by a FULL look (ANALYZE with no limit), a table at a time. The store
// used PRAGMA optimize with a limit of 400 rows an index until 2026-12-14. That look
// stops early and writes "401" for every index whose first column has few distinct
// values: a profile's marks (401 for a column that matched 50,000 rows), the genres, the
// items by library and type. Navidrome met the same and found a list ninety times slower
// for it (its #5740); here one list was a third slower. A full look of that library took
// a fifth of a second.
//
// When: at start, if they were never gathered, a migration ran, or they are a day old;
// and after a scan that changed the library, an hour apart at the least. Never during a
// scan (the scanners ask when they are done), never when the store closes (PRAGMA
// optimize ran there and would write its short look over the full one). A table at a
// time, so no other write waits behind the whole of it: each table is a write of its own.

const (
	// statisticsKept is how old the statistics may be at a start before they are gathered
	// again whether or not anything is known to have changed.
	statisticsKept = 24 * time.Hour
	// statisticsApart is the least time between two gatherings after scans.
	statisticsApart = time.Hour
	// statisticsAtOpen is how long a start waits for them. What is not done by then is
	// done after the next scan: a server with a very large library on a slow disk starts
	// without them rather than late.
	statisticsAtOpen = 10 * time.Second
	statisticsKey    = "db.statistics"
)

// statisticsNote is what is written down of the last full gathering.
type statisticsNote struct {
	At     string `json:"at"`
	Tables int    `json:"tables"`
	TookMs int64  `json:"tookMs"`
}

type statistics struct {
	mu    sync.Mutex // one gathering at a time
	state sync.Mutex // guards the fields below
	at    time.Time  // when the last full gathering ended; zero for never (in this database)
	stale bool       // the library changed since
}

// StatisticsAt is when the planner's statistics were last gathered in full; the zero
// time for never.
func (s *Store) StatisticsAt() time.Time {
	s.stats.state.Lock()
	defer s.stats.state.Unlock()
	return s.stats.at
}

// StatisticsStale says that the library changed enough to look again (a scan added,
// changed or removed things). The next MaintainStatistics does, if it is time.
func (s *Store) StatisticsStale() {
	s.stats.state.Lock()
	s.stats.stale = true
	s.stats.state.Unlock()
}

// MaintainStatistics gathers the statistics again when the library changed since they
// were gathered and the last gathering is an hour old. The scanners call it when a pass
// is over, never in one.
func (s *Store) MaintainStatistics(ctx context.Context) (bool, error) {
	s.stats.state.Lock()
	due := s.stats.stale && (s.stats.at.IsZero() || time.Since(s.stats.at) >= statisticsApart)
	s.stats.state.Unlock()
	if !due {
		return false, nil
	}
	return true, s.Analyze(ctx)
}

// Analyze gathers the planner's statistics in full, a table at a time, and writes down
// when. A cancelled or timed-out ctx stops it between two tables: what was gathered
// stays, and the gathering does not count as done.
func (s *Store) Analyze(ctx context.Context) error {
	s.stats.mu.Lock()
	defer s.stats.mu.Unlock()
	start := time.Now()
	// The tables that hold rows of the library (SQLite's own and the search index's
	// shadow tables are looked at with the table they belong to, or not at all).
	rows, err := s.db.QueryContext(ctx, `SELECT name FROM sqlite_schema WHERE type = 'table'
		AND name NOT LIKE 'sqlite\_%' ESCAPE '\' AND name NOT LIKE 'items\_fts%' ESCAPE '\' ORDER BY name`)
	if err != nil {
		return err
	}
	var tables []string
	for rows.Next() {
		var name string
		if err := rows.Scan(&name); err != nil {
			rows.Close()
			return err
		}
		tables = append(tables, name)
	}
	if err := endRows(rows); err != nil {
		return err
	}
	// No limit on how much of an index is read: the limited look is what wrote wrong
	// figures. (The setting is the connection's, and the store has one connection.)
	if _, err := s.db.ExecContext(ctx, `PRAGMA analysis_limit = 0`); err != nil {
		return err
	}
	for _, name := range tables {
		if err := ctx.Err(); err != nil {
			return err
		}
		// A table's name cannot be bound; these come from the schema itself, quoted.
		if _, err := s.db.ExecContext(ctx, `ANALYZE "`+quoteName(name)+`"`); err != nil {
			return err
		}
	}
	took := time.Since(start)
	now := time.Now().UTC().Truncate(time.Millisecond) // (as it is written down and read back)
	s.stats.state.Lock()
	s.stats.at, s.stats.stale = now, false
	s.stats.state.Unlock()
	if took > time.Second {
		slog.Info("store: planner statistics gathered", "tables", len(tables), "took", took.Round(time.Millisecond).String())
	}
	return s.SetSetting(ctx, statisticsKey, statisticsNote{At: now.Format(TimeFormat), Tables: len(tables), TookMs: took.Milliseconds()})
}

// quoteName is an identifier for use between double quotes.
func quoteName(name string) string {
	out := make([]byte, 0, len(name))
	for i := 0; i < len(name); i++ {
		if name[i] == '"' {
			out = append(out, '"')
		}
		out = append(out, name[i])
	}
	return string(out)
}

// statisticsAtStart reads when the statistics were last gathered and gathers them now if
// that is due: never, a migration just ran (migrated), or a day ago. A failure is logged
// and nothing else: the planner goes on with what it has.
func (s *Store) statisticsAtStart(migrated bool) {
	ctx, cancel := context.WithTimeout(context.Background(), statisticsAtOpen)
	defer cancel()
	var note statisticsNote
	if ok, err := s.GetSetting(ctx, statisticsKey, &note); err == nil && ok {
		s.stats.state.Lock()
		s.stats.at = ParseTime(note.At)
		s.stats.state.Unlock()
	}
	at := s.StatisticsAt()
	if !migrated && !at.IsZero() && time.Since(at) < statisticsKept {
		return
	}
	if err := s.Analyze(ctx); err != nil {
		// Not done (a very large library on a slow disk, most likely): after the next scan.
		s.StatisticsStale()
		slog.Warn("store: gathering planner statistics", "err", err)
	}
}
