package store

import (
	"context"
	"database/sql"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// copyFiles copies a database's file and the files beside it (its log and the log's
// index) as the disk holds them this moment into dir: what a kill leaves of a server
// that had it open.
func copyFiles(t *testing.T, path, dir string, ends ...string) string {
	t.Helper()
	to := filepath.Join(dir, filepath.Base(path))
	for _, end := range ends {
		body, err := os.ReadFile(path + end)
		if err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(to+end, body, 0o600); err != nil {
			t.Fatal(err)
		}
	}
	return to
}

// settingIn reads a setting from a database's file alone, as SQLite would at an open:
// with whatever log lies beside it.
func settingIn(t *testing.T, path, key string) (string, bool) {
	t.Helper()
	db, err := sql.Open("sqlite", "file:"+path+"?mode=ro")
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	var v string
	if err := db.QueryRow(`SELECT value FROM settings WHERE key = ?`, key).Scan(&v); err != nil {
		if errors.Is(err, sql.ErrNoRows) {
			return "", false
		}
		t.Fatal(err)
	}
	return v, true
}

// What a log beside a database is: whole frames counted, and one that cannot be the
// file's said to be not its own (pages of another size; written before the file last
// changed). A log that is the file's own is not called another's.
func TestTheLogBesideADatabaseIsRead(t *testing.T) {
	ctx := context.Background()
	live := filepath.Join(t.TempDir(), "roxy.db")
	st := newDatabase(t, live)
	if err := st.SetSetting(ctx, "first", "in the log"); err != nil {
		t.Fatal(err)
	}
	early := copyFiles(t, live, t.TempDir(), "", "-wal")
	look, err := LogBeside(early)
	if err != nil || look.Frames == 0 || look.Bytes == 0 || look.NotItsOwn != "" {
		t.Fatalf("a server's own log, left by a kill: %+v %v", look, err)
	}
	// The database goes on: the server stops (its log into the file), starts again and
	// changes the file past what the early log holds. (SQLite counts the file's changes
	// from what it read at its open: a log of one run is told from a later run's file.)
	if err := st.Close(); err != nil {
		t.Fatal(err)
	}
	st, err = Open(live)
	if err != nil {
		t.Fatal(err)
	}
	if err := st.SetSetting(ctx, "big", strings.Repeat("x", 200_000)); err != nil {
		t.Fatal(err)
	}
	if err := st.Close(); err != nil {
		t.Fatal(err)
	}
	newer := copyFiles(t, live, t.TempDir(), "")
	if err := os.WriteFile(newer+"-wal", mustRead(t, early+"-wal"), 0o600); err != nil {
		t.Fatal(err)
	}
	if look, err := LogBeside(newer); err != nil || !strings.Contains(look.NotItsOwn, "written before the database's file last changed") {
		t.Fatalf("an older log beside a newer file: %+v %v", look, err)
	}
	// Pages of another size.
	other := filepath.Join(t.TempDir(), "roxy.db")
	db, err := sql.Open("sqlite", other)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := db.Exec(`PRAGMA page_size = 8192; CREATE TABLE t (x); INSERT INTO t VALUES (1)`); err != nil {
		t.Fatal(err)
	}
	db.Close()
	if err := os.WriteFile(other+"-wal", mustRead(t, early+"-wal"), 0o600); err != nil {
		t.Fatal(err)
	}
	if look, err := LogBeside(other); err != nil || !strings.Contains(look.NotItsOwn, "pages are of 4096 bytes and the database's of 8192") {
		t.Fatalf("a log of other pages: %+v %v", look, err)
	}
	// No log, an empty one, one cut inside its header: nothing laid over the file.
	for _, body := range [][]byte{nil, {}, []byte("short")} {
		path := copyFiles(t, live, t.TempDir(), "")
		if body != nil {
			if err := os.WriteFile(path+"-wal", body, 0o600); err != nil {
				t.Fatal(err)
			}
		}
		if look, err := LogBeside(path); err != nil || look.Frames != 0 || look.NotItsOwn != "" {
			t.Fatalf("log %q: %+v %v", body, look, err)
		}
	}
}

func mustRead(t *testing.T, path string) []byte {
	t.Helper()
	body, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	return body
}

// A backup put back by hand with the replaced database's log beside it was undone at the
// next open (every write after the backup was back), or damaged. PutInPlace folds the old
// log into the old file, keeps that file aside whole, and puts the backup in its place
// with no log beside it; while anything has the database open it changes nothing.
func TestPutInPlaceDoesNotLeaveTheOldLogOverTheBackup(t *testing.T) {
	ctx := context.Background()
	live := filepath.Join(t.TempDir(), "roxy.db")
	st := newDatabase(t, live)
	if err := st.SetSetting(ctx, "r1", "before the backup"); err != nil {
		t.Fatal(err)
	}
	dir := t.TempDir()
	backup := filepath.Join(dir, "roxy.db.incoming")
	if _, err := st.db.ExecContext(ctx, `VACUUM INTO '`+backup+`'`); err != nil {
		t.Fatal(err)
	}
	if err := st.SetSetting(ctx, "r2", "after the backup"); err != nil {
		t.Fatal(err)
	}
	// The server killed: its file, its log and the log's index, as the disk holds them.
	path := copyFiles(t, live, dir, "", "-wal", "-shm")
	st.Close()
	if _, ok := settingIn(t, path, "r2"); !ok {
		t.Fatal("the write after the backup is not in the killed server's database: the test would prove nothing")
	}

	// Refused while something has the database open.
	other, err := sql.Open("sqlite", "file:"+path+"?_pragma=journal_mode(WAL)")
	if err != nil {
		t.Fatal(err)
	}
	held, err := other.Conn(ctx)
	if err != nil {
		t.Fatal(err)
	}
	var n int
	if err := held.QueryRowContext(ctx, `SELECT COUNT(*) FROM settings`).Scan(&n); err != nil {
		t.Fatal(err)
	}
	if _, err := PutInPlace(path, backup); err == nil || !strings.Contains(err.Error(), "nothing was changed") || !strings.Contains(err.Error(), "something else has the database open") {
		t.Fatalf("with the database open elsewhere: %v", err)
	}
	if !exists(backup) || !exists(path+"-wal") {
		t.Fatal("a refused restore changed the files")
	}
	held.Close()
	other.Close()

	done, err := PutInPlace(path, backup)
	if err != nil {
		t.Fatal(err)
	}
	if exists(path+"-wal") || exists(path+"-shm") || exists(backup) {
		t.Fatalf("beside the database put back: %v", beside(t, path))
	}
	if v, ok := settingIn(t, path, "r1"); !ok || !strings.Contains(v, "before the backup") {
		t.Fatalf("the backup's write: %q %v", v, ok)
	}
	if _, ok := settingIn(t, path, "r2"); ok {
		t.Fatal("the write after the backup is back: the old log was laid over the backup")
	}
	// The database it replaced is kept whole, its log in it.
	if done.Replaced == "" || done.LogBeside || !strings.HasPrefix(filepath.Base(done.Replaced), "roxy.db.replaced-") {
		t.Fatalf("what was done: %+v", done)
	}
	if exists(done.Replaced+"-wal") || exists(done.Replaced+"-shm") {
		t.Fatalf("the replaced database is not whole by itself: %v", beside(t, path))
	}
	if v, ok := settingIn(t, done.Replaced, "r2"); !ok || !strings.Contains(v, "after the backup") {
		t.Fatalf("the replaced database lost what was in its log: %q %v", v, ok)
	}
	reopened, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	if problems, err := reopened.CheckIntegrity(ctx); err != nil || len(problems) != 0 {
		t.Fatalf("the database put back: %v %v", problems, err)
	}
	reopened.Close()

	// A log beside no database is not laid over the one put back either, and the
	// server's notes of the database replaced go.
	dir = t.TempDir()
	path = filepath.Join(dir, "roxy.db")
	if err := os.WriteFile(path+"-wal", mustRead(t, done.Replaced), 0o600); err != nil {
		t.Fatal(err)
	}
	for _, note := range []string{".upgrading", ".refused"} {
		if err := os.WriteFile(path+note, []byte("{}"), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	incoming := filepath.Join(dir, "roxy.db.incoming")
	if err := copyFileSynced(done.Replaced, incoming); err != nil {
		t.Fatal(err)
	}
	again, err := PutInPlace(path, incoming)
	if err != nil {
		t.Fatal(err)
	}
	if again.Replaced != "" || again.LogAlone == "" || len(again.Notes) != 2 || exists(path+"-wal") || exists(path+".upgrading") || exists(path+".refused") {
		t.Fatalf("a log beside no database: %+v, beside: %v", again, beside(t, path))
	}
	// What is not a whole database standing alone in the folder is not put in place.
	if err := os.WriteFile(filepath.Join(dir, "x-wal"), []byte("a log"), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, "x"), []byte("a file"), 0o600); err != nil {
		t.Fatal(err)
	}
	if _, err := PutInPlace(path, filepath.Join(dir, "x")); err == nil {
		t.Fatal("a file with a log beside it was put in place")
	}
	if _, err := PutInPlace(path, filepath.Join(t.TempDir(), "elsewhere")); err == nil {
		t.Fatal("a file from another folder was put in place")
	}
}
