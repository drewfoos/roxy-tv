// Package store is Roxy's SQLite persistence layer: schema migrations and typed queries.
package store

import (
	"context"
	"database/sql"
	"embed"
	"errors"
	"fmt"
	"io/fs"
	"log/slog"
	"os"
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

// migrations is where the migrations are read from: the files built into the program.
// (A variable for the tests' sake only: one of them has a migration fail.)
var migrations fs.FS = migrationFS

type Store struct {
	db    *sql.DB
	path  string         // the database's file
	watch *dbwatch.Watch // times every statement and transaction (watch.go)

	signIns atomic.Uint64 // changes to users, devices, profiles and API keys (signins.go)
	media   atomic.Uint64 // changes to media_sources and media_streams (titlefacts.go)
	facts   titleFacts    // titles' audio languages and episode counts, kept (titlefacts.go)
	stats   statistics    // when the planner's statistics were gathered (statistics.go)
	stmts   *statements   // the statements kept prepared (prepared.go)
	up      *upgrade      // the upgrade this start made, if it had migrations to apply (premigrate.go)

	migratedNow []string // the migrations applied when it was opened

	onlyRead bool     // opened to be looked at, for reading only (doctor.go: OpenToExamine)
	rd       *readers // the read-only connections, when ROXY_DB_READERS asked for some (readers.go)

	genreMu sync.Mutex
	genres  *musicGenreList // the music's genres as last worked out (music.go: musicGenres)
	scanned atomic.Int32    // scans of the music under way (music.go: MusicScanning)
}

// Open opens the database at path, making it if it is not there and bringing it up to
// date.
func Open(path string) (*Store, error) {
	if madeBefore != nil {
		startAsCopy(path)
	}
	return openUpTo(path, "")
}

// madeBefore is nil in the server: the bytes of a database that was made and brought up
// to date before (NewDatabasesStartAsCopies).
var madeBefore func() []byte

// NewDatabasesStartAsCopies is for test binaries, and the server never calls it. From
// then on a database that Open finds missing starts as a copy of one that was made the
// real way, once in the life of the program, instead of being brought through every
// migration again.
//
// Every test opens a database of its own, and making one is 40 ms, and more than a
// second under the race detector (SQLite is Go code here, and every row it touches is
// watched). The store's suite opens some 250: under the race detector that was five of
// its six minutes, and on CI's runner the suite went past the ten minutes go test gives
// a package (2026-12-14, with nothing hung). A copy lacks nothing but the making itself
// (the migrations run, the first statistics gathered); a test about that opens its
// database another way (the store's newDatabase).
//
// A package's tests call it from an init of their own (store_copy_test.go in each).
func NewDatabasesStartAsCopies() { madeBefore = sync.OnceValue(databaseMadeOnce) }

func databaseMadeOnce() []byte {
	dir, err := os.MkdirTemp("", "roxy-store-made-once")
	if err != nil {
		return nil
	}
	defer os.RemoveAll(dir)
	path := dir + "/made.db"
	st, err := openUpTo(path, "")
	if err != nil {
		slog.Warn("store: the tests' first database could not be made: each test makes its own", "err", err)
		return nil
	}
	if err := st.Close(); err != nil {
		return nil
	}
	body, err := os.ReadFile(path)
	if err != nil {
		return nil
	}
	return body
}

// startAsCopy writes the database made before to path, if nothing is there yet.
func startAsCopy(path string) {
	if _, err := os.Stat(path); !errors.Is(err, fs.ErrNotExist) {
		return
	}
	if body := madeBefore(); len(body) > 0 {
		// (If it cannot be written the database is made the ordinary way.)
		if err := os.WriteFile(path, body, 0o600); err != nil {
			os.Remove(path)
		}
	}
}

// openUpTo is Open applying only the migrations up to and including last ("" for all):
// tests build a database as an older version of Roxy left it, then upgrade it.
func openUpTo(path, last string) (*Store, error) {
	// An upgrade this build was refused on this database before is not tried again
	// (refused.go): nothing is opened, copied or written.
	if err := refusedBefore(path, last); err != nil {
		return nil, err
	}
	// _txlock=immediate: a transaction begins as a writing one, so it never has to turn
	// from reading to writing half-way (tx.go). A read-only one (view) begins plainly.
	// journal_size_limit: each time the write-ahead log starts over, its file is cut back
	// to that size. Without it SQLite never shrinks the file while the database is open: a
	// VACUUM or a large first scan left a log the size of the database on the disk until
	// the server stopped. (Set on the connection that writes, readers or not: it is the
	// one that starts the log over.)
	dsn := fmt.Sprintf("file:%s?_pragma=journal_mode(WAL)&_pragma=journal_size_limit(%d)&_pragma=foreign_keys(ON)&_pragma=busy_timeout(5000)&_pragma=synchronous(NORMAL)&_txlock=immediate", path, walEmptiedPast)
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
	migrated := 0
	if err := s.migrateCounting(context.Background(), last, &migrated); err != nil {
		applied := s.appliedThisStart()
		db.Close()
		// What this start did to the database is undone: the copy it made before its
		// first migration is put back (premigrate.go). A disk that is full is named, and
		// a refusal the same build would meet again is remembered (refused.go).
		err = diskTrouble(path, s.upgradeFailed(err, applied))
		s.rememberRefusal(err, last)
		return nil, err
	}
	s.upgradeDone()
	s.statisticsAtStart(migrated > 0)
	// From here on a statement that is run again is kept prepared (prepared.go): not
	// before, the migrations and the first statistics change what a plan would be made for.
	// ROXY_DB_PREPARED=0 turns it off: every statement is then handed over as text, as it
	// was before 2026-12-14 (the way back without another build, and the "before" of a
	// measurement).
	if os.Getenv("ROXY_DB_PREPARED") != "0" {
		s.stmts = newStatements(db)
		statementsOf.Store(db, s.stmts)
	}
	// Read-only connections beside the one that writes, when asked for (readers.go):
	// opened last, so the migrations and the first statistics are what they find.
	if n := readersWanted(); n > 0 {
		if err := s.openReaders(n); err != nil {
			s.Close()
			return nil, err
		}
	}
	// The counting starts here: the migrations' files are not what the running server does.
	watch.Reset()
	return s, nil
}

// Close closes the database. (It used to let SQLite look at the tables once more first,
// PRAGMA optimize: a short look that would now write over the full one. statistics.go.)
func (s *Store) Close() error {
	// The read-only side first: the connection that writes is then the last one, and
	// SQLite empties the write-ahead log when the last one closes.
	s.closeReaders()
	statementsOf.Delete(s.db)
	s.stmts.close()
	return s.db.Close()
}

func (s *Store) DB() *sql.DB { return s.db }

// MigratedAtOpen is the migrations applied to the database when it was opened.
func (s *Store) MigratedAtOpen() []string { return append([]string(nil), s.migratedNow...) }

// migrate applies the migrations not yet applied.
func (s *Store) migrate(ctx context.Context, last string) error {
	var ran int
	return s.migrateCounting(ctx, last, &ran)
}

// migrateCounting is migrate's work; *ran is how many migrations it applied.
func (s *Store) migrateCounting(ctx context.Context, last string, ran *int) error {
	if _, err := execSQL(ctx, s.db, `CREATE TABLE IF NOT EXISTS schema_migrations (version TEXT PRIMARY KEY, applied_at TEXT NOT NULL)`); err != nil {
		return err
	}
	applied := map[string]bool{}
	versions, err := all(ctx, s.db, value[string], `SELECT version FROM schema_migrations`)
	if err != nil {
		return err
	}
	for _, v := range versions {
		applied[v] = true
	}

	entries, err := fs.ReadDir(migrations, "migrations")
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
	// The newest migration this build applies: an upgrade begun here is done when the
	// database has it (premigrate.go).
	target := ""
	for _, name := range names {
		if last == "" || name <= last {
			target = name
		}
	}
	vacuum := false
	for _, name := range names {
		if last != "" && name > last {
			break
		}
		if applied[name] {
			continue
		}
		body, err := fs.ReadFile(migrations, "migrations/"+name)
		if err != nil {
			return err
		}
		// Before the first migration applied to a database that holds something: a copy
		// of it as it stands, and a note of the upgrade begun (premigrate.go). A start
		// that cannot make its copy does not migrate, unless the owner said to.
		if *ran == 0 && len(applied) > 0 && s.up == nil {
			if s.up, err = s.beginUpgrade(ctx, name, newest(applied), target, len(applied)); err != nil {
				if os.Getenv(withoutCopy) != "1" {
					return fmt.Errorf("the database was not migrated: no copy of it could be made first (%w). Make room beside it for a copy of its size, or set %s=1 to migrate without one", err, withoutCopy)
				}
				slog.Warn("store: no copy of the database could be made before migrating it; migrating without one, as "+withoutCopy+" says", "err", err)
				s.up = &upgrade{}
			}
		}
		_, tx, err := s.begin(ctx)
		if err != nil {
			return err
		}
		if _, err := execSQL(ctx, tx, migrationSQL(body)); err != nil {
			tx.Rollback()
			return &migrationError{name, err}
		}
		// A migration that edits sqlite_master directly (writable_schema) must bump the
		// schema cookie, or connections keep using the schema they parsed before it.
		if strings.Contains(string(body), "writable_schema") {
			var v int
			if err := queryRowSQL(ctx, tx, `PRAGMA schema_version`).Scan(&v); err != nil {
				tx.Rollback()
				return &migrationError{name, err}
			}
			if _, err := execSQL(ctx, tx, `PRAGMA schema_version = `+sqlInt(int64(v+1))); err != nil {
				tx.Rollback()
				return &migrationError{name, err}
			}
		}
		if _, err := execSQL(ctx, tx, `INSERT INTO schema_migrations (version, applied_at) VALUES (?, ?)`, name, Now()); err != nil {
			tx.Rollback()
			return err
		}
		if err := tx.Commit(); err != nil {
			return err
		}
		slog.Info("applied migration", "name", name)
		s.migratedNow = append(s.migratedNow, name)
		if afterMigration != nil {
			afterMigration(name)
		}
		*ran++
		vacuum = vacuum || strings.Contains(string(body), vacuumMark)
	}
	// A migration that emptied a large part of the database: its pages are free but the
	// file is as large as before until it is rebuilt. VACUUM cannot run in a transaction,
	// so it runs here, once, after the migration is recorded. If it fails (no room for the
	// copy it makes) the data is whole and only the space is not given back.
	if vacuum {
		if _, err := execSQL(ctx, s.db, `VACUUM`); err != nil {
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

// newest is the last of the migrations applied, by name.
func newest(applied map[string]bool) string {
	last := ""
	for name := range applied {
		if name > last {
			last = name
		}
	}
	return last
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
	if err := queryRowSQL(ctx, s.db, `SELECT sql FROM sqlite_master WHERE type = 'table' AND name = 'items'`).Scan(&sqlText); err != nil {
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
	_, tx, err := s.begin(ctx)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	var v int
	if err := queryRowSQL(ctx, tx, `PRAGMA schema_version`).Scan(&v); err != nil {
		return err
	}
	for _, q := range []SQL{`PRAGMA writable_schema = ON`} {
		if _, err := execSQL(ctx, tx, q); err != nil {
			return err
		}
	}
	if _, err := execSQL(ctx, tx, `UPDATE sqlite_master SET sql = ? WHERE type = 'table' AND name = 'items'`, fixed); err != nil {
		return err
	}
	if _, err := execSQL(ctx, tx, `PRAGMA writable_schema = OFF`); err != nil {
		return err
	}
	if _, err := execSQL(ctx, tx, `PRAGMA schema_version = `+sqlInt(int64(v+1))); err != nil {
		return err
	}
	if err := tx.Commit(); err != nil {
		return err
	}
	var ic string
	if err := queryRowSQL(ctx, s.db, `PRAGMA integrity_check`).Scan(&ic); err != nil || ic != "ok" {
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
