package store

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"io/fs"
	"log/slog"
	"os"
	"sort"
	"strings"
	"time"

	"modernc.org/sqlite"
)

// A look at the database's health (docs/DATABASE.md, stage 9): on request only, from
// the admin's Database page or the doctor command (cmd/roxy), never by itself at a
// start. SQLite's own check reads every page of the database.

// Check is one thing that was looked at.
type Check struct {
	Name    string
	OK      bool
	Skipped bool   // it could not be asked of this database, and Detail says why (OK then)
	Detail  string // what was found, or what is wrong
	Took    time.Duration
}

// Examination is what a look at the database found.
type Examination struct {
	Checks []Check
	Took   time.Duration
	// Build says whose database this is by its migrations: "" for this build's, "older"
	// for one this build would bring up to date (a backup is one), "newer" for one a
	// later build has migrated. Neither is something wrong with the database; it is
	// what the program asked can and cannot say about it (the schema is then not
	// compared).
	Build string
}

// OK: nothing is wrong.
func (e Examination) OK() bool {
	for _, c := range e.Checks {
		if !c.OK {
			return false
		}
	}
	return true
}

// notAsked begins what a check says when it could not be asked of this database.
const notAsked = "not looked at"

// betweenChecks is for the tests' sake only: called after each of the checks that read.
var betweenChecks func(after string)

// shownOfAKind is how many problems of one kind are spelled out.
const shownOfAKind = 5

// OpenToExamine opens a database to be looked at and nothing else: for reading only,
// nothing migrated, nothing written. A database with a write-ahead log beside it (a
// server has it open, or was stopped hard) is read with that log; one that stands alone
// (a copy, a backup) is read as it is, and nothing is made beside it.
func OpenToExamine(path string) (*Store, error) {
	if sizeOfFile(path) == 0 {
		return nil, fmt.Errorf("%s: there is no database there", path)
	}
	dsn := fmt.Sprintf("file:%s?mode=ro&_pragma=query_only(ON)&_pragma=busy_timeout(5000)", path)
	// "Nothing will change this file while it is read" (immutable: no locks taken, no
	// log read, nothing made beside it) is only said of a file that stands alone. A log
	// or its index beside it, even an empty one, means a server has it open or was
	// stopped hard: that one is read as any reader reads it. (It went by the log being
	// empty, which it also is right after a running server has emptied it: the look
	// then read a file the server went on changing, without the locks that make that
	// safe to do.)
	if standsAlone(path) {
		dsn += "&immutable=1"
	}
	connector, err := sqlite.NewConnector(dsn)
	if err != nil {
		return nil, err
	}
	watch := newWatch()
	db := sql.OpenDB(watch.Connector(connector))
	db.SetMaxOpenConns(1)
	if err := db.Ping(); err != nil {
		db.Close()
		return nil, err
	}
	return &Store{db: db, path: path, watch: watch, onlyRead: true}, nil
}

// standsAlone: no write-ahead log and no index of one is beside the database's file.
func standsAlone(path string) bool {
	for _, name := range []string{path + "-wal", path + "-shm"} {
		if _, err := os.Stat(name); err == nil || !errors.Is(err, fs.ErrNotExist) {
			return false
		}
	}
	return true
}

// Examine looks at the database's health. deep reads every page and every index against
// its table (SQLite's integrity_check); otherwise the quicker form, which leaves the
// indexes' contents out. It changes nothing.
//
// The checks that read see one moment of the database, the same for all of them (a
// view): a write that lands between two of them cannot make them disagree. With
// connections that only read it is asked of one of those, and holds no write back; with
// the one connection it holds that for as long as the look takes.
func (s *Store) Examine(ctx context.Context, deep bool) (Examination, error) {
	began := time.Now()
	var out Examination
	had := false // the moment was had: the checks ran in it
	err := s.view(ctx, func(ctx context.Context, tx *sql.Tx) error {
		had = true
		return s.examineReads(ctx, tx, deep, &out)
	})
	if ctx.Err() != nil {
		return out, ctx.Err()
	}
	if !had {
		// No moment to be had at all (the database cannot be asked anything): each check
		// is made on its own, and says why it could not be. (When the moment was had, how
		// it ended is not a finding: a database that is broken may not end it cleanly.)
		slog.Debug("store: the checks of the database are made without one moment for all of them", "err", err)
		out.Checks = nil
		if err := s.examineReads(ctx, s.forReading(), deep, &out); err != nil {
			return out, err
		}
	}

	// The search index of titles (items_fts) has been empty and unread since migration
	// 0044; only its own structure is looked at. (Compared with the titles it would
	// "fail" by design, and filling it again would fill what nothing reads.) It is a
	// statement that writes, so it is not part of the moment the others see.
	index := Check{Name: "The search index's structure"}
	start := time.Now()
	ok, detail, err := func() (bool, string, error) {
		if s.onlyRead {
			return true, notAsked + ": the database is opened for reading only, and this check is a statement that writes", nil
		}
		if _, err := execSQL(ctx, s.db, `INSERT INTO items_fts (items_fts) VALUES ('integrity-check')`); err != nil {
			return false, err.Error(), nil
		}
		return true, "nothing wrong", nil
	}()
	if err != nil {
		if ctx.Err() != nil {
			return out, ctx.Err()
		}
		ok, detail = false, "could not be looked at: "+err.Error()
	}
	index.OK, index.Skipped, index.Detail, index.Took = ok, ok && strings.HasPrefix(detail, notAsked), detail, time.Since(start)
	// (In its place: before the library's rows.)
	at := len(out.Checks)
	for i, c := range out.Checks {
		if c.Name == "The library's rows" {
			at = i
		}
	}
	out.Checks = append(out.Checks[:at], append([]Check{index}, out.Checks[at:]...)...)
	out.Took = time.Since(began)
	return out, nil
}

// examineReads makes the checks that only read, on reading (the view's transaction).
func (s *Store) examineReads(ctx context.Context, reading runner, deep bool, out *Examination) error {
	look := func(name string, f func() (ok bool, detail string, err error)) error {
		start := time.Now()
		ok, detail, err := f()
		if err != nil {
			if ctx.Err() != nil {
				return ctx.Err()
			}
			// A check that could not be run is a finding of its own, not the end of the look.
			ok, detail = false, "could not be looked at: "+err.Error()
		}
		out.Checks = append(out.Checks, Check{Name: name, OK: ok, Skipped: ok && strings.HasPrefix(detail, notAsked), Detail: detail, Took: time.Since(start)})
		if betweenChecks != nil {
			betweenChecks(name)
		}
		return nil
	}

	pages := SQL(`PRAGMA quick_check`)
	if deep {
		pages = `PRAGMA integrity_check`
	}
	if err := look("The database's pages", func() (bool, string, error) {
		found, err := all(ctx, reading, value[string], pages)
		if err != nil {
			return false, "", err
		}
		if len(found) == 1 && found[0] == "ok" {
			if deep {
				return true, "every page and every index read, nothing wrong", nil
			}
			return true, "every page read, nothing wrong", nil
		}
		return false, some(found, "; "), nil
	}); err != nil {
		return err
	}

	if err := look("Rows that point at other rows", func() (bool, string, error) {
		by := map[string]int{}
		if err := each(ctx, reading, func(r row) error {
			var table, parent string
			var rowid, key any
			if err := r.Scan(&table, &rowid, &parent, &key); err != nil {
				return err
			}
			by[table+" (to "+parent+")"]++
			return nil
		}, `PRAGMA foreign_key_check`); err != nil {
			return false, "", err
		}
		if len(by) == 0 {
			return true, "none points at a row that is not there", nil
		}
		var kinds []string
		n := 0
		for kind, c := range by {
			kinds = append(kinds, fmt.Sprintf("%d in %s", c, kind))
			n += c
		}
		sort.Strings(kinds)
		return false, fmt.Sprintf("%d rows point at a row that is not there: %s", n, some(kinds, ", ")), nil
	}); err != nil {
		return err
	}

	if err := look("Migrations", func() (bool, string, error) {
		applied, known, err := s.migrationsHeld(ctx, reading)
		if err != nil {
			return false, "", err
		}
		var missing, unknown []string
		for name := range known {
			if !applied[name] {
				missing = append(missing, name)
			}
		}
		for name := range applied {
			if !known[name] {
				unknown = append(unknown, name)
			}
		}
		sort.Strings(missing)
		sort.Strings(unknown)
		switch {
		case len(unknown) > 0:
			out.Build = "newer"
			// (An older build runs on a newer database; it is said, not counted as wrong.)
			return true, fmt.Sprintf("%d applied, and %d this build does not know (a newer build made them): %s", len(applied)-len(unknown), len(unknown), some(unknown, ", ")), nil
		case len(missing) > 0:
			out.Build = "older"
			return true, fmt.Sprintf("%d of %d applied; the server applies the rest at its next start: %s", len(applied), len(known), some(missing, ", ")), nil
		}
		return true, fmt.Sprintf("all %d applied", len(known)), nil
	}); err != nil {
		return err
	}

	if err := look("The schema", func() (bool, string, error) {
		applied, known, err := s.migrationsHeld(ctx, reading)
		if err != nil {
			return false, "", err
		}
		if len(applied) != len(known) {
			return true, notAsked + ": the database is not at this build's migrations (see above)", nil
		}
		for name := range applied {
			if !known[name] {
				return true, notAsked + ": the database is not at this build's migrations (see above)", nil
			}
		}
		got, err := schemaTextOf(ctx, reading)
		if err != nil {
			return false, "", err
		}
		want := ExpectedSchema()
		if got == want {
			return true, "what the migrations make", nil
		}
		gotLines, wantLines := strings.Split(got, "\n"), strings.Split(want, "\n")
		for i := 0; i < len(gotLines) || i < len(wantLines); i++ {
			g, w := "(nothing)", "(nothing)"
			if i < len(gotLines) {
				g = gotLines[i]
			}
			if i < len(wantLines) {
				w = wantLines[i]
			}
			if g != w {
				return false, fmt.Sprintf("differs from what the migrations make, first at line %d: the database has %q where they make %q", i+1, OneLine(g, 160), OneLine(w, 160)), nil
			}
		}
		return false, "differs from what the migrations make", nil
	}); err != nil {
		return err
	}

	return look("The library's rows", func() (bool, string, error) {
		var wrong []string
		for _, q := range libraryChecks {
			if q.kept {
				continue
			}
			n, _, err := one(ctx, reading, value[int], q.sql)
			if err != nil {
				return false, "", fmt.Errorf("%s: %w", q.what, err)
			}
			if n > 0 {
				wrong = append(wrong, fmt.Sprintf("%d %s", n, q.what))
			}
		}
		if len(wrong) == 0 {
			return true, "every film and episode has its file, no file or identity is there twice", nil
		}
		return false, strings.Join(wrong, "; "), nil
	})
}

// some is the first few of many, with how many more there are.
func some(of []string, sep string) string {
	if len(of) <= shownOfAKind {
		return strings.Join(of, sep)
	}
	return strings.Join(of[:shownOfAKind], sep) + fmt.Sprintf("%sand %d more", sep, len(of)-shownOfAKind)
}

// migrationsHeld is the migrations a database says were applied to it, and the ones
// this build has.
func (s *Store) migrationsHeld(ctx context.Context, r runner) (applied, known map[string]bool, err error) {
	applied, known = map[string]bool{}, map[string]bool{}
	names, err := all(ctx, r, value[string], `SELECT version FROM schema_migrations`)
	if err != nil {
		return nil, nil, err
	}
	for _, name := range names {
		applied[name] = true
	}
	entries, err := fs.ReadDir(migrations, "migrations")
	if err != nil {
		return nil, nil, err
	}
	for _, e := range entries {
		if !e.IsDir() && strings.HasSuffix(e.Name(), ".sql") {
			known[e.Name()] = true
		}
	}
	return applied, known, nil
}
