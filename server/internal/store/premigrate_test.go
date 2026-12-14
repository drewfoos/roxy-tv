package store

import (
	"bytes"
	"context"
	"crypto/sha256"
	"database/sql"
	"errors"
	"fmt"
	"io/fs"
	"log/slog"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"testing"
	"testing/fstest"
	"time"
)

// migrationsWith is the program's own migrations with some of them written anew.
func migrationsWith(t *testing.T, changed map[string]string) fs.FS {
	t.Helper()
	out := fstest.MapFS{}
	entries, err := fs.ReadDir(migrationFS, "migrations")
	if err != nil {
		t.Fatal(err)
	}
	for _, e := range entries {
		body, err := fs.ReadFile(migrationFS, "migrations/"+e.Name())
		if err != nil {
			t.Fatal(err)
		}
		out["migrations/"+e.Name()] = &fstest.MapFile{Data: body}
	}
	for name, body := range changed {
		if _, ok := out["migrations/"+name]; !ok && !strings.HasPrefix(name, "9") {
			t.Fatalf("%s is not one of the migrations", name)
		}
		out["migrations/"+name] = &fstest.MapFile{Data: []byte(body)}
	}
	return out
}

func sumOf(t *testing.T, path string) string {
	t.Helper()
	body, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	return fmt.Sprintf("%x", sha256.Sum256(body))
}

// beside is the names of the files in a database's folder that are not the database.
func beside(t *testing.T, path string) []string {
	t.Helper()
	entries, err := os.ReadDir(filepath.Dir(path))
	if err != nil {
		t.Fatal(err)
	}
	var names []string
	for _, e := range entries {
		if e.Name() != filepath.Base(path) {
			names = append(names, e.Name())
		}
	}
	sort.Strings(names)
	return names
}

// appliedIn is the migrations a database's file says were applied to it.
func appliedIn(t *testing.T, path string) []string {
	t.Helper()
	// (immutable: looked at without a log of its own being made beside it.)
	db, err := sql.Open("sqlite", "file:"+path+"?mode=ro&immutable=1")
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	rows, err := db.Query(`SELECT version FROM schema_migrations ORDER BY version`)
	if err != nil {
		t.Fatal(err)
	}
	defer rows.Close()
	var out []string
	for rows.Next() {
		var v string
		if err := rows.Scan(&v); err != nil {
			t.Fatal(err)
		}
		out = append(out, v)
	}
	return out
}

// olderDatabase makes a database as the build before migration after left it, with
// something of the owner's in it.
func olderDatabase(t *testing.T, upTo string) string {
	t.Helper()
	path := filepath.Join(t.TempDir(), "roxy.db")
	old, err := openUpTo(path, upTo)
	if err != nil {
		t.Fatal(err)
	}
	ctx := context.Background()
	if err := old.SetSetting(ctx, "mine", "what the owner had"); err != nil {
		t.Fatal(err)
	}
	if _, err := old.db.ExecContext(ctx, `INSERT INTO users (id, name, created_at) VALUES ('u1', 'drew', 'x')`); err != nil {
		t.Fatal(err)
	}
	if err := old.Close(); err != nil {
		t.Fatal(err)
	}
	return path
}

// An upgrade of two migrations whose second fails: the first went through and is in the
// database, which is then neither the old build's nor the new one's. The start puts the
// database back, byte for byte, as it was before it, says so, and is refused. The old
// build runs on it as it did; the new one, once its migration is put right, upgrades it.
func TestAFailedMigrationPutsTheDatabaseBack(t *testing.T) {
	path := olderDatabase(t, "0058_music_audit.sql")
	was := sumOf(t, path)
	if got := beside(t, path); len(got) != 0 {
		t.Fatalf("beside a database that was closed: %v", got)
	}

	real := migrations
	migrations = migrationsWith(t, map[string]string{
		"0060_music_shape.sql": "CREATE TABLE made_by_the_one_that_fails (x);\nINSERT INTO no_such_table VALUES (1);\n",
	})
	t.Cleanup(func() { migrations = real })
	st, err := Open(path)
	if err == nil {
		st.Close()
		t.Fatal("a start whose migration fails went through")
	}
	for _, want := range []string{"0060_music_shape.sql", "put back as it was before this start", path + ".before-0059"} {
		if !strings.Contains(err.Error(), want) {
			t.Errorf("the refusal does not say %q: %v", want, err)
		}
	}
	if got := sumOf(t, path); got != was {
		t.Fatal("after a failed migration the database's file is not what it was before the start")
	}
	if got := beside(t, path); len(got) != 1 || got[0] != "roxy.db.before-0059" {
		t.Fatalf("beside the database after the failed start: %v (want the copy alone: no log, nothing half written)", got)
	}
	if got := sumOf(t, path+".before-0059"); got != was {
		t.Fatal("the copy kept is not the database as it was")
	}
	if got := appliedIn(t, path); len(got) == 0 || got[len(got)-1] != "0058_music_audit.sql" {
		t.Fatalf("the database put back says its last migration is %v", got[max(0, len(got)-1):])
	}

	// The build it came from runs on it as before, and what the owner had is there.
	old, err := openUpTo(path, "0058_music_audit.sql")
	if err != nil {
		t.Fatalf("the older build on the database that was put back: %v", err)
	}
	var mine string
	if ok, err := old.GetSetting(context.Background(), "mine", &mine); err != nil || !ok || mine != "what the owner had" {
		t.Fatalf("what the owner had: %q, %v, %v", mine, ok, err)
	}
	if problems, err := old.CheckIntegrity(context.Background()); err != nil || len(problems) != 0 {
		t.Fatalf("the database that was put back: %v, %v", problems, err)
	}
	old.Close()

	// The same start again fails the same way and leaves the same database: nothing
	// builds up, and the copy is not written over with anything else.
	if st, err := Open(path); err == nil {
		st.Close()
		t.Fatal("the second start with the failing migration went through")
	}
	if got := sumOf(t, path); got != was {
		t.Fatal("after a second failed start the database is not what it was")
	}
	if got := beside(t, path); len(got) != 1 || got[0] != "roxy.db.before-0059" {
		t.Fatalf("beside the database after the second failed start: %v", got)
	}

	// With the migration put right the upgrade goes through.
	migrations = real
	st, err = Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	if ok, err := st.GetSetting(context.Background(), "mine", &mine); err != nil || !ok || mine != "what the owner had" {
		t.Fatalf("after the upgrade, what the owner had: %q, %v, %v", mine, ok, err)
	}
	var n int
	if err := st.db.QueryRow(`SELECT COUNT(*) FROM schema_migrations WHERE version IN ('0059_music_moves_and_folder_art.sql', '0060_music_shape.sql')`).Scan(&n); err != nil || n != 2 {
		t.Fatalf("after the upgrade %d of the two migrations are noted, %v", n, err)
	}
}

// A copy is made when a database that holds something is about to be migrated, and at
// no other start; the last two are kept, each the database as it was before its upgrade.
func TestACopyIsMadeBeforeMigratingAndTheLastTwoAreKept(t *testing.T) {
	// A new database: there is nothing to copy.
	fresh := filepath.Join(t.TempDir(), "roxy.db")
	st := newDatabase(t, fresh)
	st.Close()
	if got := beside(t, fresh); len(got) != 0 {
		t.Fatalf("beside a database that was just made: %v", got)
	}
	// Opened again with nothing to apply: none either.
	st, err := Open(fresh)
	if err != nil {
		t.Fatal(err)
	}
	st.Close()
	if got := beside(t, fresh); len(got) != 0 {
		t.Fatalf("beside a database opened with nothing to migrate: %v", got)
	}

	path := olderDatabase(t, "0056_music_version.sql")
	upgrade := func(upTo string) {
		t.Helper()
		st, err := openUpTo(path, upTo)
		if err != nil {
			t.Fatal(err)
		}
		if err := st.Close(); err != nil {
			t.Fatal(err)
		}
	}
	upgrade("0057_music_folder_art.sql")
	if got := beside(t, path); len(got) != 1 || got[0] != "roxy.db.before-0057" {
		t.Fatalf("after one upgrade: %v", got)
	}
	if got := appliedIn(t, path+".before-0057"); got[len(got)-1] != "0056_music_version.sql" {
		t.Fatalf("the copy made before 0057 holds a database at %s", got[len(got)-1])
	}
	// Two migrations in one start: one copy, made before the first of them.
	upgrade("0059_music_moves_and_folder_art.sql")
	if got := beside(t, path); len(got) != 2 || got[1] != "roxy.db.before-0058" {
		t.Fatalf("after an upgrade of two migrations: %v", got)
	}
	upgrade("")
	if got := beside(t, path); len(got) != 2 || got[0] != "roxy.db.before-0058" || got[1] != "roxy.db.before-0060" {
		t.Fatalf("after a third upgrade the last two copies are kept: %v", got)
	}
	if got := appliedIn(t, path+".before-0060"); got[len(got)-1] != "0059_music_moves_and_folder_art.sql" {
		t.Fatalf("the copy made before 0060 holds a database at %s", got[len(got)-1])
	}
	// A copy is a database: it opens, whole, with what the owner had.
	db, err := sql.Open("sqlite", "file:"+path+".before-0060?mode=ro&immutable=1")
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	var check, mine string
	if err := db.QueryRow(`PRAGMA integrity_check`).Scan(&check); err != nil || check != "ok" {
		t.Fatalf("the copy's integrity: %q, %v", check, err)
	}
	if err := db.QueryRow(`SELECT value FROM settings WHERE key = 'mine'`).Scan(&mine); err != nil || !strings.Contains(mine, "what the owner had") {
		t.Fatalf("in the copy, what the owner had: %q, %v", mine, err)
	}
}

// A server that was stopped hard leaves its last writes in the write-ahead log, not in
// the database's file. The copy made at the next start holds them: the log is emptied
// into the file before the file is copied.
func TestTheCopyHoldsWhatWasStillInTheLog(t *testing.T) {
	ctx := context.Background()
	from := filepath.Join(t.TempDir(), "roxy.db")
	old, err := openUpTo(from, "0058_music_audit.sql")
	if err != nil {
		t.Fatal(err)
	}
	if err := old.SetSetting(ctx, "last", "written a moment before the power went"); err != nil {
		t.Fatal(err)
	}
	// As the disk held it at that moment: the file and its log, the server still running.
	path := filepath.Join(t.TempDir(), "roxy.db")
	for _, end := range []string{"", "-wal"} {
		body, err := os.ReadFile(from + end)
		if err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(path+end, body, 0o600); err != nil {
			t.Fatal(err)
		}
	}
	old.Close()
	inFile := func(file string) bool {
		t.Helper()
		db, err := sql.Open("sqlite", "file:"+file+"?mode=ro&immutable=1") // (the file alone, no log read)
		if err != nil {
			t.Fatal(err)
		}
		defer db.Close()
		var n int
		// (A file whose tables are all still in its log has no such table: not in it.)
		if err := db.QueryRow(`SELECT COUNT(*) FROM settings WHERE key = 'last'`).Scan(&n); err != nil {
			return false
		}
		return n == 1
	}
	if inFile(path) || sizeOfFile(path+"-wal") == 0 {
		t.Fatal("the last write is in the file already, or there is no log: the test would prove nothing")
	}
	st, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	if got := sizeOfFile(path + ".before-0059"); got == 0 {
		t.Fatalf("no copy was made of a database that had a log: %v", beside(t, path))
	}
	if !inFile(path + ".before-0059") {
		t.Fatal("the copy made before migrating lacks what was still in the log")
	}
	var last string
	if ok, err := st.GetSetting(ctx, "last", &last); err != nil || !ok || !strings.Contains(last, "a moment before") {
		t.Fatalf("after the upgrade the last write is %q, %v, %v", last, ok, err)
	}
}

// A start that cannot make its copy migrates all the same, as every start did before
// there were copies, and says so.
func TestAStartThatCannotCopyMigratesAnyway(t *testing.T) {
	path := olderDatabase(t, "0058_music_audit.sql")
	var said bytes.Buffer
	old := slog.Default()
	slog.SetDefault(slog.New(slog.NewTextHandler(&said, nil)))
	t.Cleanup(func() { slog.SetDefault(old) })
	during(t, &copyWhole, func(from, to string) error { return errors.New("no room on the disk") })
	st, err := Open(path)
	if err != nil {
		t.Fatalf("a start that could not copy the database first: %v", err)
	}
	defer st.Close()
	var last string
	if err := st.db.QueryRow(`SELECT MAX(version) FROM schema_migrations`).Scan(&last); err != nil || last != "0060_music_shape.sql" {
		t.Fatalf("migrated up to %s, %v", last, err)
	}
	if !strings.Contains(said.String(), "no copy of the database could be made") || !strings.Contains(said.String(), "no room on the disk") {
		t.Fatalf("the log does not say that no copy was made, and why:\n%s", said.String())
	}
	for _, name := range beside(t, path) {
		if strings.Contains(name, ".before-") {
			t.Fatalf("a copy that could not be made is there: %s", name)
		}
	}
}

// A copy is never put back over a write-ahead log that could not be removed: SQLite
// would lay that log's pages over it. Nothing is touched then, and the refusal says
// where the copy is.
func TestNoCopyIsPutBackOverALogThatWouldNotGo(t *testing.T) {
	path := olderDatabase(t, "0058_music_audit.sql")
	real := migrations
	migrations = migrationsWith(t, map[string]string{"0060_music_shape.sql": "INSERT INTO no_such_table VALUES (1);\n"})
	t.Cleanup(func() { migrations = real })
	during(t, &removeFile, func(name string) error {
		if strings.HasSuffix(name, "-wal") {
			return errors.New("the log is held")
		}
		return os.Remove(name)
	})
	st, err := Open(path)
	if err == nil {
		st.Close()
		t.Fatal("the start went through")
	}
	for _, want := range []string{"0060_music_shape.sql", "could NOT be put back", "the log is held", path + ".before-0059"} {
		if !strings.Contains(err.Error(), want) {
			t.Errorf("the refusal does not say %q: %v", want, err)
		}
	}
	// What the start did is still there (0059 went through): nothing was laid over it.
	if got := appliedIn(t, path); got[len(got)-1] != "0059_music_moves_and_folder_art.sql" {
		t.Fatalf("the database was changed after the log would not go: its last migration is %s", got[len(got)-1])
	}
	// And the copy is the database as it was.
	if got := appliedIn(t, path+".before-0059"); got[len(got)-1] != "0058_music_audit.sql" {
		t.Fatalf("the copy holds a database at %s", got[len(got)-1])
	}
}

func testTime(i int) time.Time { return time.Unix(1_700_000_000+int64(i)*60, 0) }

// Only a copy's own name is counted as one, and only copies are ever removed.
func TestOnlyCopiesAreForgotten(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "roxy.db")
	for i, name := range []string{"roxy.db", "roxy.db.before-0041", "roxy.db.before-0042", "roxy.db.before-0043", "roxy.db.before-0044",
		"roxy.db.before-0043.part", "roxy.db.before-0044-wal", "roxy.db.before-0042-wal", "roxy.db.before-0042-shm", "roxy.db.bak-pre-0058-20261213", "roxy.db-wal", "other.db.before-0001", "notes.txt"} {
		if err := os.WriteFile(filepath.Join(dir, name), []byte(name), 0o600); err != nil {
			t.Fatal(err)
		}
		// (In the order written: the later the newer.)
		at := testTime(i)
		if err := os.Chtimes(filepath.Join(dir, name), at, at); err != nil {
			t.Fatal(err)
		}
	}
	forgetOldCopies(path)
	// (The two oldest copies went, and with 0042 the log a look at it had left beside it.)
	want := []string{"notes.txt", "other.db.before-0001", "roxy.db-wal", "roxy.db.bak-pre-0058-20261213", "roxy.db.before-0043", "roxy.db.before-0043.part", "roxy.db.before-0044", "roxy.db.before-0044-wal"}
	if got := beside(t, path); strings.Join(got, " ") != strings.Join(want, " ") {
		t.Fatalf("after forgetting the old copies:\n got %v\nwant %v", got, want)
	}
}
