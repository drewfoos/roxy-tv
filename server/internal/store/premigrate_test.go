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
	"syscall"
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
	if got := beside(t, path); len(got) != 2 || got[0] != "roxy.db.before-0059" || got[1] != "roxy.db.refused" {
		t.Fatalf("beside the database after the failed start: %v (want the copy and the note of the refusal alone: no log, nothing half written)", got)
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
	if got := beside(t, path); len(got) != 2 || got[0] != "roxy.db.before-0059" || got[1] != "roxy.db.refused" {
		t.Fatalf("beside the database after the second failed start: %v", got)
	}

	// With the migration put right the upgrade goes through.
	migrations = real
	st, err = Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	if _, err := os.Stat(path + ".refused"); !os.IsNotExist(err) {
		t.Fatalf("once the upgrade went through the note of the refusal is still there: %v", beside(t, path))
	}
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

// A start that cannot make its copy does not migrate: what keeps a copy from being made
// (no room, a disk that answers with errors) is what makes a migration fail half-way.
// The database is left as it was, and the refusal says what to do. The owner can say to
// go on without a copy.
func TestAStartThatCannotCopyDoesNotMigrate(t *testing.T) {
	for name, broken := range map[string]func(t *testing.T){
		"no room for the copy": func(t *testing.T) {
			during(t, &copyWhole, func(from, to string) error { return errors.New("no room on the disk") })
		},
		"a folder the disk will not make safe": func(t *testing.T) {
			during(t, &syncFolder, func(dir string) error { return errors.New("input/output error") })
		},
	} {
		t.Run(name, func(t *testing.T) {
			path := olderDatabase(t, "0058_music_audit.sql")
			was := sumOf(t, path)
			broken(t)
			st, err := Open(path)
			if err == nil {
				st.Close()
				t.Fatal("a start that could not copy the database migrated it")
			}
			for _, want := range []string{"was not migrated", "no copy of it could be made first", "ROXY_MIGRATE_WITHOUT_COPY=1"} {
				if !strings.Contains(err.Error(), want) {
					t.Errorf("the refusal does not say %q: %v", want, err)
				}
			}
			if got := appliedIn(t, path); got[len(got)-1] != "0058_music_audit.sql" {
				t.Fatalf("the database was migrated up to %s", got[len(got)-1])
			}
			if got := sumOf(t, path); got != was && name == "no room for the copy" {
				t.Fatal("the database's file was changed by a start that was refused")
			}
			for _, left := range beside(t, path) {
				if strings.HasSuffix(left, ".upgrading") || strings.HasSuffix(left, ".part") {
					t.Fatalf("a start that was refused left %s", left)
				}
			}

			// The owner says to go on: it migrates, and the log says there is no copy.
			var said bytes.Buffer
			old := slog.Default()
			slog.SetDefault(slog.New(slog.NewTextHandler(&said, nil)))
			defer slog.SetDefault(old)
			t.Setenv("ROXY_MIGRATE_WITHOUT_COPY", "1")
			st, err = Open(path)
			if err != nil {
				t.Fatalf("with the owner's word to go on without a copy: %v", err)
			}
			defer st.Close()
			var last string
			if err := st.db.QueryRow(`SELECT MAX(version) FROM schema_migrations`).Scan(&last); err != nil || last != newestMigration(t) {
				t.Fatalf("migrated up to %s, %v", last, err)
			}
			if !strings.Contains(said.String(), "migrating without one") {
				t.Fatalf("the log does not say that it migrated without a copy:\n%s", said.String())
			}
		})
	}
}

// What a file system that has no folders to sync answers is not an error; what a disk
// that fails answers is.
func TestAFolderThatCannotBeSyncedAtAllIsNotAnError(t *testing.T) {
	for _, err := range []error{syscall.EINVAL, syscall.ENOTSUP, &os.PathError{Op: "sync", Path: "/x", Err: syscall.EINVAL}, errors.ErrUnsupported} {
		if !noSuchThing(err) {
			t.Errorf("%v is taken for a failing disk", err)
		}
	}
	for _, err := range []error{syscall.EIO, syscall.ENOSPC, syscall.EROFS, &os.PathError{Op: "sync", Path: "/x", Err: syscall.EIO}, errors.New("anything else")} {
		if noSuchThing(err) {
			t.Errorf("%v is taken for a file system with nothing to sync", err)
		}
	}
	if err := syncDir(t.TempDir()); err != nil {
		t.Errorf("a folder that is there: %v", err)
	}
	if err := syncDir(filepath.Join(t.TempDir(), "not-there")); err == nil {
		t.Error("a folder that is not there was called made safe")
	}
}

// Nothing is put back while something else has the database open: its file would be
// changed under that other program. Nothing is touched then, and the refusal says where
// the copy is.
func TestNoCopyIsPutBackWhileSomethingElseHasTheDatabaseOpen(t *testing.T) {
	path := olderDatabase(t, "0058_music_audit.sql")
	real := migrations
	migrations = migrationsWith(t, map[string]string{"0060_music_shape.sql": "INSERT INTO no_such_table VALUES (1);\n"})
	t.Cleanup(func() { migrations = real })
	// Another program has it open (and asks it nothing).
	other, err := sql.Open("sqlite", "file:"+path+"?_pragma=journal_mode(WAL)")
	if err != nil {
		t.Fatal(err)
	}
	defer other.Close()
	held, err := other.Conn(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	defer held.Close()
	var n int
	if err := held.QueryRowContext(context.Background(), `SELECT COUNT(*) FROM settings`).Scan(&n); err != nil {
		t.Fatal(err)
	}

	st, err := Open(path)
	if err == nil {
		st.Close()
		t.Fatal("the start went through")
	}
	for _, want := range []string{"0060_music_shape.sql", "could NOT be put back", "something else has the database open", path + ".before-0059"} {
		if !strings.Contains(err.Error(), want) {
			t.Errorf("the refusal does not say %q: %v", want, err)
		}
	}
	// What the start did is still there (0059 went through): nothing was laid over it,
	// and the other program reads on.
	if err := held.QueryRowContext(context.Background(), `SELECT COUNT(*) FROM schema_migrations WHERE version = '0059_music_moves_and_folder_art.sql'`).Scan(&n); err != nil || n != 1 {
		t.Fatalf("the other program, after the start that was refused: %d, %v", n, err)
	}
	// And the copy is the database as it was.
	if got := appliedIn(t, path+".before-0059"); got[len(got)-1] != "0058_music_audit.sql" {
		t.Fatalf("the copy holds a database at %s", got[len(got)-1])
	}
	// The upgrade is still under way, by its note. The next start goes on with it as
	// with one that was stopped: it leaves the database where it finds it (it cannot
	// know what the other program did meanwhile) and says where the first copy is.
	held.Close()
	other.Close()
	if _, there := noteOf(path); !there {
		t.Fatalf("after a start that could not put the database back there is no note of the upgrade: %v", beside(t, path))
	}
	st, err = Open(path)
	if err == nil {
		st.Close()
		t.Fatal("the second start went through with the migration that fails")
	}
	// (Its first migration fails: nothing of it went in, and nothing is put back.)
	for _, want := range []string{"the database is as this start found it", path + ".before-0059"} {
		if !strings.Contains(err.Error(), want) {
			t.Errorf("the second refusal does not say %q: %v", want, err)
		}
	}
	if got := appliedIn(t, path); got[len(got)-1] != "0059_music_moves_and_folder_art.sql" {
		t.Fatalf("after the second start the database is at %s, want where that start found it", got[len(got)-1])
	}
	if got := appliedIn(t, path+".before-0059"); got[len(got)-1] != "0058_music_audit.sql" {
		t.Fatalf("the first copy holds a database at %s", got[len(got)-1])
	}
	// With the migration put right, the upgrade is finished.
	migrations = real
	if st, err = Open(path); err != nil {
		t.Fatal(err)
	}
	st.Close()
	if got := beside(t, path); len(got) != 1 || got[0] != "roxy.db.before-0059" {
		t.Fatalf("beside the database once the upgrade is done: %v", got)
	}
}

// snapshot is every file of a database's folder as the disk holds it this moment, in a
// folder of its own: what is found when the machine comes back after the power went.
func snapshot(t *testing.T, path string) string {
	t.Helper()
	to := t.TempDir()
	entries, err := os.ReadDir(filepath.Dir(path))
	if err != nil {
		t.Fatal(err)
	}
	for _, e := range entries {
		if strings.HasSuffix(e.Name(), "-shm") { // (made anew by whoever opens the database next)
			continue
		}
		body, err := os.ReadFile(filepath.Join(filepath.Dir(path), e.Name()))
		if err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(filepath.Join(to, e.Name()), body, 0o600); err != nil {
			t.Fatal(err)
		}
	}
	return filepath.Join(to, filepath.Base(path))
}

// stoppedAfter upgrades the database at path and answers the disk as it was right after
// the migration named went through: an upgrade stopped there, with no error at all.
func stoppedAfter(t *testing.T, path, migration string) string {
	t.Helper()
	at := ""
	was := afterMigration
	afterMigration = func(name string) {
		if name == migration && at == "" {
			at = snapshot(t, path)
		}
	}
	st, err := Open(path)
	afterMigration = was
	if err != nil {
		t.Fatal(err)
	}
	st.Close()
	if at == "" {
		t.Fatalf("%s was never applied", migration)
	}
	return at
}

// An upgrade that is stopped with no error (the power goes, the process is killed) has
// its first migrations in. The next start goes on with it, and the copy from before the
// upgrade is still there when it is done, whichever way it ends and however often it is
// stopped: it is the one that matters, the database the older build ran on.
func TestAnUpgradeStoppedHalfWayKeepsTheCopyFromBeforeIt(t *testing.T) {
	path := olderDatabase(t, "0057_music_folder_art.sql")
	was := sumOf(t, path)
	stopped := stoppedAfter(t, path, "0058_music_audit.sql")
	original := stopped + ".before-0058"
	if got := sumOf(t, original); got != was {
		t.Fatal("the copy made before the upgrade is not the database as it was")
	}
	if note, there := noteOf(stopped); !there || note.Copy != "roxy.db.before-0058" || note.From != "0057_music_folder_art.sql" || note.Started == "" {
		t.Fatalf("the note of the upgrade under way: %+v, %v", note, there)
	}

	// Stopped a second time, one migration further on.
	again := stoppedAfter(t, stopped, "0059_music_moves_and_folder_art.sql")
	if got := sumOf(t, again+".before-0058"); got != was {
		t.Fatal("after a second start the copy from before the upgrade is not what it was")
	}
	left := beside(t, again)
	for _, name := range left {
		if strings.Contains(name, ".before-") && name != "roxy.db.before-0058" {
			t.Fatalf("a start that went on with an upgrade kept a copy of the half-upgraded database as one to go back to: %v", left)
		}
	}
	if _, there := noteOf(again); !there {
		t.Fatalf("stopped a second time, the note of the upgrade is gone: %v", left)
	}

	// The third start finishes it: the note is gone, and the copy from before is there.
	var said bytes.Buffer
	old := slog.Default()
	slog.SetDefault(slog.New(slog.NewTextHandler(&said, nil)))
	st, err := Open(again)
	slog.SetDefault(old)
	if err != nil {
		t.Fatal(err)
	}
	var mine string
	if ok, err := st.GetSetting(context.Background(), "mine", &mine); err != nil || !ok || mine != "what the owner had" {
		t.Fatalf("after the upgrade, what the owner had: %q, %v, %v", mine, ok, err)
	}
	st.Close()
	if !strings.Contains(said.String(), "stopped in the middle of an upgrade") || !strings.Contains(said.String(), again+".before-0058") {
		t.Fatalf("the log does not say that an upgrade was gone on with, and where the copy from before it is:\n%s", said.String())
	}
	if got := beside(t, again); len(got) != 1 || got[0] != "roxy.db.before-0058" {
		t.Fatalf("beside the database once the upgrade is done: %v (want the copy from before it alone)", got)
	}
	if got := sumOf(t, again+".before-0058"); got != was {
		t.Fatal("once the upgrade is done the copy from before it is not the database as it was")
	}
	if got := appliedIn(t, again); got[len(got)-1] != newestMigration(t) {
		t.Fatalf("the upgrade ended at %s", got[len(got)-1])
	}
}

// A start that goes on with an upgrade and then has a migration fail puts the database
// back as IT found it (it cannot know that nothing was written since the copy from
// before the upgrade was made), keeps that first copy, and says where it is.
func TestAResumedUpgradeThatFailsGoesBackToWhereItWasFound(t *testing.T) {
	path := olderDatabase(t, "0057_music_folder_art.sql")
	was := sumOf(t, path)
	stopped := stoppedAfter(t, path, "0058_music_audit.sql")
	real := migrations
	migrations = migrationsWith(t, map[string]string{"0060_music_shape.sql": "INSERT INTO no_such_table VALUES (1);\n"})
	t.Cleanup(func() { migrations = real })
	st, err := Open(stopped)
	if err == nil {
		st.Close()
		t.Fatal("the start went through")
	}
	for _, want := range []string{"0060_music_shape.sql", "put back as it was when this start began", "stopped in the middle of this upgrade", stopped + ".before-0058"} {
		if !strings.Contains(err.Error(), want) {
			t.Errorf("the refusal does not say %q: %v", want, err)
		}
	}
	if got := appliedIn(t, stopped); got[len(got)-1] != "0058_music_audit.sql" {
		t.Fatalf("the database was put back at %s, want where the start found it (0058)", got[len(got)-1])
	}
	if got := sumOf(t, stopped+".before-0058"); got != was {
		t.Fatal("the copy from before the upgrade is not what it was")
	}
	if got := beside(t, stopped); len(got) != 3 || got[0] != "roxy.db.before-0058" || got[1] != "roxy.db.refused" || got[2] != "roxy.db.upgrading" {
		t.Fatalf("beside the database: %v (want the copy from before the upgrade, the note of it and the note of the refusal)", got)
	}
	// Put right, the upgrade is gone on with and finished.
	migrations = real
	st, err = Open(stopped)
	if err != nil {
		t.Fatal(err)
	}
	st.Close()
	if got := beside(t, stopped); len(got) != 1 || got[0] != "roxy.db.before-0058" {
		t.Fatalf("beside the database once the upgrade is done: %v", got)
	}
}

// An upgrade stopped after its last migration is done: the next start has nothing to
// apply and takes the note away. And a note whose copy is gone is no note.
func TestANoteOfAnUpgradeThatIsOverIsTakenAway(t *testing.T) {
	path := olderDatabase(t, "0058_music_audit.sql")
	stopped := stoppedAfter(t, path, "0060_music_shape.sql")
	if _, there := noteOf(stopped); !there {
		t.Fatal("stopped after the last migration, there is no note: the test would prove nothing")
	}
	st, err := Open(stopped)
	if err != nil {
		t.Fatal(err)
	}
	st.Close()
	if got := beside(t, stopped); len(got) != 1 || got[0] != "roxy.db.before-0059" {
		t.Fatalf("beside the database: %v", got)
	}

	// The copy a note names is gone: the start begins as any upgrade does, with a copy
	// of its own and a note that names it.
	path = olderDatabase(t, "0057_music_folder_art.sql")
	stopped = stoppedAfter(t, path, "0058_music_audit.sql")
	if err := os.Remove(stopped + ".before-0058"); err != nil {
		t.Fatal(err)
	}
	if _, there := noteOf(stopped); there {
		t.Fatal("a note whose copy is gone is still taken for one")
	}
	st, err = Open(stopped)
	if err != nil {
		t.Fatal(err)
	}
	st.Close()
	if got := beside(t, stopped); len(got) != 1 || got[0] != "roxy.db.before-0059" {
		t.Fatalf("beside the database: %v (want the copy this start made, of the database at 0058)", got)
	}
	// A note that is not one (cut short, or naming a file elsewhere, which is there) is
	// none: a copy is a file beside the database, by its name alone.
	elsewhere := filepath.Join(filepath.Dir(filepath.Dir(stopped)), "elsewhere")
	if err := os.MkdirAll(elsewhere, 0o700); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { os.RemoveAll(elsewhere) })
	if err := os.WriteFile(filepath.Join(elsewhere, "roxy.db"), []byte("a file that is there"), 0o600); err != nil {
		t.Fatal(err)
	}
	for _, body := range []string{``, `{"copy":`, `{"copy":""}`, `{"copy":"../elsewhere/roxy.db"}`, `{"copy":"/etc/passwd"}`, `{"copy":"../` + filepath.Base(filepath.Dir(stopped)) + `/roxy.db"}`} {
		if err := os.WriteFile(stopped+".upgrading", []byte(body), 0o600); err != nil {
			t.Fatal(err)
		}
		if note, there := noteOf(stopped); there {
			t.Errorf("the note %q is taken for one: %+v", body, note)
		}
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

// newestMigration is the name of the last migration the server has (the one a database
// that went through all of them was migrated up to).
func newestMigration(t *testing.T) string {
	t.Helper()
	names, err := fs.Glob(migrationFS, "migrations/*.sql")
	if err != nil || len(names) == 0 {
		t.Fatalf("the migrations: %v, %v", names, err)
	}
	sort.Strings(names)
	return filepath.Base(names[len(names)-1])
}

// migrationCount is how many migrations the server has.
func migrationCount(t *testing.T) int {
	t.Helper()
	names, err := fs.Glob(migrationFS, "migrations/*.sql")
	if err != nil {
		t.Fatal(err)
	}
	return len(names)
}

// fillsTheDisk is a migration body that fails as a full disk makes a migration fail:
// SQLite's own "database or disk is full", the database held to the pages it has.
const fillsTheDisk = "PRAGMA max_page_count = 1;\nINSERT INTO settings (key, value, updated_at) VALUES ('big', zeroblob(4000000), 'x');\n"

// A full disk during a migration. The put-back copied the copy back through a file of
// its own beside the database: a second database's worth of room, which a full disk
// does not have. It failed, and every later start was refused, also when nothing of
// the failed start had gone in. And a full disk was named "disk I/O error".
func TestAMigrationThatFailsOnAFullDiskLeavesTheDatabaseAsItWas(t *testing.T) {
	copies := 0
	full := func(t *testing.T) {
		copies = 0
		during(t, &freeSpace, func(string) (int64, bool) { return 5 << 20, true })
		during(t, &copyWhole, func(from, to string) error {
			copies++
			if copies > 1 {
				return &os.PathError{Op: "write", Path: to + ".part", Err: syscall.ENOSPC}
			}
			return copyFileSynced(from, to)
		})
	}
	retired := 0
	countRetired := func(t *testing.T) {
		retired = 0
		real := retireLog
		during(t, &retireLog, func(path string) error { retired++; return real(path) })
	}

	t.Run("the first migration of the start fails", func(t *testing.T) {
		path := olderDatabase(t, "0058_music_audit.sql")
		was := sumOf(t, path)
		during(t, &migrations, migrationsWith(t, map[string]string{"0059_music_moves_and_folder_art.sql": fillsTheDisk}))
		full(t)
		countRetired(t)
		st, err := Open(path)
		if err == nil {
			st.Close()
			t.Fatal("the start went through")
		}
		for _, want := range []string{"0059_music_moves_and_folder_art.sql", "database or disk is full", "the data disk is full (5 MB free", "nothing of this start was applied"} {
			if !strings.Contains(err.Error(), want) {
				t.Errorf("the refusal does not say %q: %v", want, err)
			}
		}
		if !errors.Is(err, ErrDiskFull) {
			t.Errorf("the refusal is not one of a full disk: %v", err)
		}
		if strings.Contains(err.Error(), "could NOT be put back") {
			t.Errorf("a put-back was tried: %v", err)
		}
		if copies != 1 || retired != 0 {
			t.Errorf("%d copies made and %d logs retired: nothing should have been put back", copies, retired)
		}
		if got := sumOf(t, path); got != was {
			t.Fatal("the database is not what it was")
		}
		// No note, and not the copy: it was the database itself, and on a full disk it
		// is the room the next start needs.
		if got := beside(t, path); len(got) != 0 {
			t.Fatalf("beside the database: %v", got)
		}
	})

	t.Run("a migration went in and the next fails", func(t *testing.T) {
		path := olderDatabase(t, "0058_music_audit.sql")
		was := sumOf(t, path)
		during(t, &migrations, migrationsWith(t, map[string]string{"0060_music_shape.sql": fillsTheDisk}))
		full(t)
		st, err := Open(path)
		if err == nil {
			st.Close()
			t.Fatal("the start went through")
		}
		for _, want := range []string{"0060_music_shape.sql", "the data disk is full (5 MB free", "put back as it was before this start", "no copy of it could be kept", "the only copy of itself"} {
			if !strings.Contains(err.Error(), want) {
				t.Errorf("the refusal does not say %q: %v", want, err)
			}
		}
		if strings.Contains(err.Error(), "could NOT be put back") {
			t.Errorf("the put-back failed: %v", err)
		}
		if got := sumOf(t, path); got != was {
			t.Fatal("the database was not put back as it was")
		}
		if got := appliedIn(t, path); got[len(got)-1] != "0058_music_audit.sql" {
			t.Fatalf("the database put back is at %s", got[len(got)-1])
		}
		if got := beside(t, path); len(got) != 0 {
			t.Fatalf("beside the database: %v (no copy had room, no note, nothing half written)", got)
		}
		// With room again and the migration put right, the upgrade goes through.
		copies = -100
		during(t, &migrations, fs.FS(migrationFS))
		st, err = Open(path)
		if err != nil {
			t.Fatal(err)
		}
		st.Close()
		if got := appliedIn(t, path); got[len(got)-1] != newestMigration(t) {
			t.Fatalf("upgraded to %s", got[len(got)-1])
		}
	})

	t.Run("there is no room for the copy at all", func(t *testing.T) {
		path := olderDatabase(t, "0058_music_audit.sql")
		was := sumOf(t, path)
		during(t, &freeSpace, func(string) (int64, bool) { return 4096, true })
		made := 0
		during(t, &copyWhole, func(from, to string) error { made++; return copyFileSynced(from, to) })
		st, err := Open(path)
		if err == nil {
			st.Close()
			t.Fatal("the start went through")
		}
		for _, want := range []string{"was not migrated", "the data disk is full", "no room for a copy of it (0 MB free"} {
			if !strings.Contains(err.Error(), want) {
				t.Errorf("the refusal does not say %q: %v", want, err)
			}
		}
		if made != 0 {
			t.Errorf("a copy was begun that could not fit: %d", made)
		}
		if got := sumOf(t, path); got != was {
			t.Fatal("the database is not what it was")
		}
		if got := beside(t, path); len(got) != 0 {
			t.Fatalf("beside the database: %v", got)
		}
	})
}

// A full disk is named where the error is the disk's and the disk has next to no room;
// another error, or the same with room to spare, is left as it is.
func TestAFullDiskIsNamed(t *testing.T) {
	path := filepath.Join(t.TempDir(), "roxy.db")
	noRoom := &os.PathError{Op: "write", Path: path + "-shm", Err: syscall.ENOSPC}
	during(t, &freeSpace, func(string) (int64, bool) { return 3 << 20, true })
	if err := diskTrouble(path, noRoom); !errors.Is(err, ErrDiskFull) || !strings.Contains(err.Error(), "the data disk is full (3 MB free in "+filepath.Dir(path)) || !errors.Is(err, syscall.ENOSPC) {
		t.Errorf("no room: %v", err)
	}
	other := errors.New("no such table: x")
	if err := diskTrouble(path, other); err != other {
		t.Errorf("another error: %v", err)
	}
	during(t, &freeSpace, func(string) (int64, bool) { return 10 << 30, true })
	if err := diskTrouble(path, noRoom); errors.Is(err, ErrDiskFull) {
		t.Errorf("with room to spare: %v", err)
	}
}

// An older build run on a database a newer one was stopped in the middle of upgrading (a
// rollback, a container restarted on the old image) applied nothing, or only what it
// knew of, called the newer build's upgrade "complete" and took its note away; the
// newer build's next start then copied the half-upgraded database, with the older
// build's writes in it, as the one "from before the upgrade". The note now names the
// newest migration of the build that began the upgrade, and only a start whose
// database has it closes it.
func TestAnOlderBuildLeavesANewerUpgradesNote(t *testing.T) {
	path := olderDatabase(t, "0057_music_folder_art.sql")
	was := sumOf(t, path)
	stopped := stoppedAfter(t, path, "0058_music_audit.sql")
	if note, there := noteOf(stopped); !there || note.To != newestMigration(t) {
		t.Fatalf("the note of the newer build's upgrade: %+v %v (want it to name %s)", note, there, newestMigration(t))
	}
	var said bytes.Buffer
	old := slog.Default()
	slog.SetDefault(slog.New(slog.NewTextHandler(&said, nil)))
	t.Cleanup(func() { slog.SetDefault(old) })

	// An older build that knows nothing past what the database has: nothing to apply.
	st, err := openUpTo(stopped, "0058_music_audit.sql")
	if err != nil {
		t.Fatal(err)
	}
	st.Close()
	if _, there := noteOf(stopped); !there {
		t.Fatalf("an older build with nothing to apply took the newer build's note away: %v", beside(t, stopped))
	}
	if strings.Contains(said.String(), "is complete") || !strings.Contains(said.String(), "a newer build began") {
		t.Fatalf("the older build's log:\n%s", said.String())
	}
	// An older build that knows one more: it applies it, and the upgrade is still not done.
	said.Reset()
	st, err = openUpTo(stopped, "0059_music_moves_and_folder_art.sql")
	if err != nil {
		t.Fatal(err)
	}
	st.Close()
	if got := beside(t, stopped); len(got) != 2 || got[0] != "roxy.db.before-0058" || got[1] != "roxy.db.upgrading" {
		t.Fatalf("beside the database after the older build applied what it knew: %v (want the first copy and the note alone)", got)
	}
	if note, _ := noteOf(stopped); note.To != newestMigration(t) || note.Copy != "roxy.db.before-0058" {
		t.Fatalf("the note after the older build: %+v", note)
	}
	// The newer build goes on with its upgrade, and the copy kept is the one from before it.
	st, err = Open(stopped)
	if err != nil {
		t.Fatal(err)
	}
	st.Close()
	if got := beside(t, stopped); len(got) != 1 || got[0] != "roxy.db.before-0058" {
		t.Fatalf("beside the database once the upgrade is done: %v", got)
	}
	if got := sumOf(t, stopped+".before-0058"); got != was {
		t.Fatal("the copy kept is not the database from before the upgrade")
	}
	if got := appliedIn(t, stopped); got[len(got)-1] != newestMigration(t) {
		t.Fatalf("the upgrade ended at %s", got[len(got)-1])
	}
}

// A start refused for a migration that fails on the database's data: under a restart
// policy the same build started again, copied the database again, failed the same way
// and put the copy back again, about 300 MB written a start for as long as nobody
// looked. The refusal is remembered: the same build on the same database is refused
// at once, with the reason, and copies and writes nothing. Another build, a changed
// database, or the note removed is tried again.
func TestARefusedUpgradeIsNotCopiedAgainByTheSameBuild(t *testing.T) {
	path := olderDatabase(t, "0058_music_audit.sql")
	failing := migrationsWith(t, map[string]string{"0060_music_shape.sql": "INSERT INTO no_such_table VALUES (1);\n"})
	during(t, &migrations, failing)
	copies := 0
	during(t, &copyWhole, func(from, to string) error { copies++; return copyFileSynced(from, to) })
	first := func() error {
		t.Helper()
		st, err := Open(path)
		if err == nil {
			st.Close()
			t.Fatal("a start with a migration that fails went through")
		}
		return err
	}
	err := first()
	if !errors.Is(err, ErrMigration) || errors.Is(err, ErrRefusedBefore) || copies != 2 {
		t.Fatalf("the first start: %d copies (the one before and the one put back), %v", copies, err)
	}
	info, _ := os.Stat(path)
	was, wasAt := sumOf(t, path), info.ModTime()

	for i := 0; i < 3; i++ {
		copies = 0
		err := first()
		for _, want := range []string{"refused before", "0060_music_shape.sql", "no such table: no_such_table", "neither the build nor the database has changed", path + ".refused"} {
			if !strings.Contains(err.Error(), want) {
				t.Errorf("a later start's refusal does not say %q: %v", want, err)
			}
		}
		if !errors.Is(err, ErrRefusedBefore) || !errors.Is(err, ErrMigration) {
			t.Errorf("a later start's refusal is not one remembered: %v", err)
		}
		if copies != 0 {
			t.Errorf("a later start copied %d times", copies)
		}
	}
	info, _ = os.Stat(path)
	if sumOf(t, path) != was || !info.ModTime().Equal(wasAt) {
		t.Fatal("the database was written by a start that was refused from the note")
	}
	if got := beside(t, path); len(got) != 2 || got[1] != "roxy.db.refused" {
		t.Fatalf("beside the database: %v", got)
	}

	// Another build (its migration written otherwise, and still failing): tried again.
	copies = 0
	during(t, &migrations, migrationsWith(t, map[string]string{"0060_music_shape.sql": "INSERT INTO no_such_table_either VALUES (1);\n"}))
	if err := first(); errors.Is(err, ErrRefusedBefore) || copies == 0 || !strings.Contains(err.Error(), "no_such_table_either") {
		t.Fatalf("another build: %d copies, %v", copies, err)
	}
	// The database changed (the older build ran on it and wrote): tried again.
	old, err := openUpTo(path, "0058_music_audit.sql")
	if err != nil {
		t.Fatalf("the older build on the database: %v", err)
	}
	if err := old.SetSetting(context.Background(), "after", "the older build wrote"); err != nil {
		t.Fatal(err)
	}
	old.Close()
	copies = 0
	if err := first(); errors.Is(err, ErrRefusedBefore) || copies == 0 {
		t.Fatalf("a changed database: %d copies, %v", copies, err)
	}
	// The note removed: tried again.
	if err := os.Remove(path + ".refused"); err != nil {
		t.Fatal(err)
	}
	copies = 0
	if err := first(); errors.Is(err, ErrRefusedBefore) || copies == 0 {
		t.Fatalf("the note removed: %d copies, %v", copies, err)
	}
	// A refusal that is the disk's, not the migration's, is not remembered.
	if err := os.Remove(path + ".refused"); err != nil {
		t.Fatal(err)
	}
	during(t, &migrations, migrationsWith(t, map[string]string{"0060_music_shape.sql": fillsTheDisk}))
	if err := first(); errors.Is(err, ErrRefusedBefore) {
		t.Fatal(err)
	}
	if _, err := os.Stat(path + ".refused"); !os.IsNotExist(err) {
		t.Fatalf("a full disk's refusal was remembered: %v", beside(t, path))
	}
}
