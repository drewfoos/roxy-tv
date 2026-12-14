// Package store is Roxy's SQLite persistence layer: schema migrations and typed queries.
package store

import (
	"context"
	"database/sql"
	"embed"
	"fmt"
	"io/fs"
	"log/slog"
	"regexp"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"modernc.org/sqlite"

	"github.com/roxy-media/roxy/server/internal/dbwatch"
)

//go:embed migrations/*.sql
var migrationFS embed.FS

type Store struct {
	db    *sql.DB
	path  string         // the database's file
	watch *dbwatch.Watch // times every statement and transaction (watch.go)

	signIns atomic.Uint64 // changes to users, devices, profiles and API keys (signins.go)

	genreMu sync.Mutex
	genres  *musicGenreList // the music's genres as last worked out (music.go: musicGenres)
}

func Open(path string) (*Store, error) { return openUpTo(path, "") }

// openUpTo is Open applying only the migrations up to and including last ("" for all):
// tests build a database as an older version of Roxy left it, then upgrade it.
func openUpTo(path, last string) (*Store, error) {
	dsn := fmt.Sprintf("file:%s?_pragma=journal_mode(WAL)&_pragma=foreign_keys(ON)&_pragma=busy_timeout(5000)&_pragma=synchronous(NORMAL)", path)
	// The driver is reached through a connector of its own so that every connection is
	// one the watch sees (watch.go): the statements are timed where they pass, and no
	// place that makes one had to change.
	connector, err := sqlite.NewConnector(dsn)
	if err != nil {
		return nil, err
	}
	watch := newWatch()
	db := sql.OpenDB(watch.Connector(connector))
	// SQLite is happiest with one writer; the pool just serialises for us.
	db.SetMaxOpenConns(1)
	s := &Store{db: db, path: path, watch: watch}
	if err := s.migrate(context.Background(), last); err != nil {
		db.Close()
		return nil, err
	}
	s.optimize(true)
	// The counting starts here: the migrations' files are not what the running server does.
	watch.Reset()
	return s, nil
}

// Close closes the database. Before that SQLite looks once more at the tables this run
// read (see optimize): what it learns is there for the next start.
func (s *Store) Close() error {
	s.optimize(false)
	return s.db.Close()
}

// optimize lets SQLite gather the statistics its query planner chooses indexes by
// (PRAGMA optimize). Without them it guesses from the schema alone, and a guess that
// suits a small library can be the slow plan for a large one. atOpen looks at every table
// (a database that never had statistics gets them at its first start); at close only the
// tables that were read are looked at. Each look reads a bounded part of an index
// (analysis_limit), and a table whose statistics still fit is skipped, so this costs
// milliseconds. A failure is logged and nothing else: the planner goes on guessing.
func (s *Store) optimize(atOpen bool) {
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	q := `PRAGMA optimize`
	if atOpen {
		q = `PRAGMA optimize = 0x10002`
	}
	for _, stmt := range []string{`PRAGMA analysis_limit = 400`, q} {
		if _, err := s.db.ExecContext(ctx, stmt); err != nil {
			slog.Warn("store: gathering planner statistics", "stmt", stmt, "err", err)
			return
		}
	}
}

func (s *Store) DB() *sql.DB { return s.db }

func (s *Store) migrate(ctx context.Context, last string) error {
	if _, err := s.db.ExecContext(ctx, `CREATE TABLE IF NOT EXISTS schema_migrations (version TEXT PRIMARY KEY, applied_at TEXT NOT NULL)`); err != nil {
		return err
	}
	applied := map[string]bool{}
	rows, err := s.db.QueryContext(ctx, `SELECT version FROM schema_migrations`)
	if err != nil {
		return err
	}
	for rows.Next() {
		var v string
		if err := rows.Scan(&v); err != nil {
			rows.Close()
			return err
		}
		applied[v] = true
	}
	if err := endRows(rows); err != nil {
		return err
	}

	entries, err := fs.ReadDir(migrationFS, "migrations")
	if err != nil {
		return fmt.Errorf("reading embedded migrations: %w", err)
	}
	names := make([]string, 0, len(entries))
	for _, e := range entries {
		if !e.IsDir() && strings.HasSuffix(e.Name(), ".sql") {
			names = append(names, e.Name())
		}
	}
	sort.Strings(names)
	vacuum := false
	for _, name := range names {
		if last != "" && name > last {
			break
		}
		if applied[name] {
			continue
		}
		body, err := fs.ReadFile(migrationFS, "migrations/"+name)
		if err != nil {
			return err
		}
		tx, err := s.db.BeginTx(ctx, nil)
		if err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx, string(body)); err != nil {
			tx.Rollback()
			return fmt.Errorf("migration %s: %w", name, err)
		}
		// A migration that edits sqlite_master directly (writable_schema) must bump the
		// schema cookie, or connections keep using the schema they parsed before it.
		if strings.Contains(string(body), "writable_schema") {
			var v int
			if err := tx.QueryRowContext(ctx, `PRAGMA schema_version`).Scan(&v); err != nil {
				tx.Rollback()
				return fmt.Errorf("migration %s: %w", name, err)
			}
			if _, err := tx.ExecContext(ctx, fmt.Sprintf(`PRAGMA schema_version = %d`, v+1)); err != nil {
				tx.Rollback()
				return fmt.Errorf("migration %s: %w", name, err)
			}
		}
		if _, err := tx.ExecContext(ctx, `INSERT INTO schema_migrations (version, applied_at) VALUES (?, ?)`, name, Now()); err != nil {
			tx.Rollback()
			return err
		}
		if err := tx.Commit(); err != nil {
			return err
		}
		slog.Info("applied migration", "name", name)
		vacuum = vacuum || strings.Contains(string(body), vacuumMark)
	}
	// A migration that emptied a large part of the database: its pages are free but the
	// file is as large as before until it is rebuilt. VACUUM cannot run in a transaction,
	// so it runs here, once, after the migration is recorded. If it fails (no room for the
	// copy it makes) the data is whole and only the space is not given back.
	if vacuum {
		if _, err := s.db.ExecContext(ctx, `VACUUM`); err != nil {
			slog.Warn("store: the database was not made smaller after a migration", "err", err)
		} else {
			slog.Info("store: database rebuilt to give back freed space")
		}
	}
	if last == "" || last >= "0034_extras.sql" {
		if err := s.ensureExtraType(ctx); err != nil {
			return err
		}
	}
	return nil
}

// vacuumMark in a migration asks for the database file to be rebuilt once it has run.
const vacuumMark = "-- roxy:vacuum"

// reTypeCheck finds the items table's CHECK on type, however it is spaced or quoted.
var reTypeCheck = regexp.MustCompile(`(?is)(CHECK\s*\(\s*"?type"?\s+IN\s*\()([^)]*)(\)\s*\))`)

// ensureExtraType makes sure the items table accepts extras. Migration 0034 widens the
// type CHECK by replacing its exact text: on a table whose text differs at all (spacing,
// quoting, a database rebuilt by hand) that replacement does nothing, yet the migration
// is recorded as applied, and every extra was refused from then on, with no way back.
// The CHECK is found here by pattern and widened the same way; if it cannot be found,
// opening the database fails rather than running without extras.
func (s *Store) ensureExtraType(ctx context.Context) error {
	var sqlText string
	if err := s.db.QueryRowContext(ctx, `SELECT sql FROM sqlite_master WHERE type = 'table' AND name = 'items'`).Scan(&sqlText); err != nil {
		return err
	}
	m := reTypeCheck.FindStringSubmatchIndex(sqlText)
	if m == nil {
		return fmt.Errorf("the items table has no type CHECK that extras can be added to; its definition: %s", sqlText)
	}
	if strings.Contains(strings.ToLower(sqlText[m[4]:m[5]]), "'extra'") {
		return nil
	}
	fixed := sqlText[:m[5]] + ", 'extra'" + sqlText[m[5]:]
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	var v int
	if err := tx.QueryRowContext(ctx, `PRAGMA schema_version`).Scan(&v); err != nil {
		return err
	}
	for _, q := range []string{`PRAGMA writable_schema = ON`} {
		if _, err := tx.ExecContext(ctx, q); err != nil {
			return err
		}
	}
	if _, err := tx.ExecContext(ctx, `UPDATE sqlite_master SET sql = ? WHERE type = 'table' AND name = 'items'`, fixed); err != nil {
		return err
	}
	if _, err := tx.ExecContext(ctx, `PRAGMA writable_schema = OFF`); err != nil {
		return err
	}
	if _, err := tx.ExecContext(ctx, fmt.Sprintf(`PRAGMA schema_version = %d`, v+1)); err != nil {
		return err
	}
	if err := tx.Commit(); err != nil {
		return err
	}
	var ic string
	if err := s.db.QueryRowContext(ctx, `PRAGMA integrity_check`).Scan(&ic); err != nil || ic != "ok" {
		return fmt.Errorf("after letting the items table accept extras: integrity_check %q %v", ic, err)
	}
	slog.Warn("the items table did not accept extras (migration 0034 found a different table text): fixed")
	return nil
}

// Now returns the canonical timestamp format stored in the database (RFC3339, UTC, ms).
func Now() string { return time.Now().UTC().Format(TimeFormat) }

const TimeFormat = "2006-01-02T15:04:05.000Z07:00"

func ParseTime(s string) time.Time {
	if s == "" {
		return time.Time{}
	}
	t, err := time.Parse(TimeFormat, s)
	if err != nil {
		t, _ = time.Parse(time.RFC3339, s)
	}
	return t
}

func boolInt(b bool) int {
	if b {
		return 1
	}
	return 0
}

func nullStr(s string) sql.NullString { return sql.NullString{String: s, Valid: s != ""} }
func nullInt(i int) sql.NullInt64     { return sql.NullInt64{Int64: int64(i), Valid: i != 0} }
func nullInt64(i int64) sql.NullInt64 { return sql.NullInt64{Int64: i, Valid: i != 0} }
func nullFloat(f float64) sql.NullFloat64 {
	return sql.NullFloat64{Float64: f, Valid: f != 0}
}
func ptrInt(n sql.NullInt64) *int {
	if !n.Valid {
		return nil
	}
	v := int(n.Int64)
	return &v
}
func ptrInt64(n sql.NullInt64) *int64 {
	if !n.Valid {
		return nil
	}
	v := n.Int64
	return &v
}
func ptrStr(n sql.NullString) *string {
	if !n.Valid {
		return nil
	}
	v := n.String
	return &v
}
func intPtrNull(p *int) sql.NullInt64 {
	if p == nil {
		return sql.NullInt64{}
	}
	return sql.NullInt64{Int64: int64(*p), Valid: true}
}
func int64PtrNull(p *int64) sql.NullInt64 {
	if p == nil {
		return sql.NullInt64{}
	}
	return sql.NullInt64{Int64: *p, Valid: true}
}
func strPtrNull(p *string) sql.NullString {
	if p == nil {
		return sql.NullString{}
	}
	return sql.NullString{String: *p, Valid: true}
}
