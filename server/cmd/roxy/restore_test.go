package main

import (
	"bytes"
	"context"
	"database/sql"
	"errors"
	"log/slog"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/store"
)

// aKilledServer leaves in dir what a server killed after a backup leaves: its database's
// file, its log holding r2 (written after the backup) and the log's index. It answers
// the backup archive, which holds r1 and not r2.
func aKilledServer(t *testing.T, dir string) (backup string) {
	t.Helper()
	ctx := context.Background()
	live := filepath.Join(t.TempDir(), "roxy.db")
	st, err := store.Open(live)
	if err != nil {
		t.Fatal(err)
	}
	if err := st.SetSetting(ctx, "r1", "before the backup"); err != nil {
		t.Fatal(err)
	}
	copied := filepath.Join(t.TempDir(), "roxy.db")
	if _, err := st.DB().ExecContext(ctx, `VACUUM INTO '`+copied+`'`); err != nil {
		t.Fatal(err)
	}
	body, err := os.ReadFile(copied)
	if err != nil {
		t.Fatal(err)
	}
	backup = archiveOf(t, map[string][]byte{"./roxy.db": body, "./env": []byte("A_KEY=x\n")})
	if err := st.SetSetting(ctx, "r2", "after the backup"); err != nil {
		t.Fatal(err)
	}
	for _, end := range []string{"", "-wal", "-shm"} {
		b, err := os.ReadFile(live + end)
		if err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(filepath.Join(dir, "roxy.db"+end), b, 0o600); err != nil {
			t.Fatal(err)
		}
	}
	st.Close()
	return backup
}

// has says whether the database at path, opened as the next start opens it (with any
// log beside it), holds the setting.
func has(t *testing.T, path, key string) bool {
	t.Helper()
	db, err := sql.Open("sqlite", "file:"+path+"?mode=ro")
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	var n int
	if err := db.QueryRow(`SELECT COUNT(*) FROM settings WHERE key = ?`, key).Scan(&n); err != nil {
		t.Fatal(err)
	}
	return n > 0
}

// A restore was a hand step: copy the backup's roxy.db over the database, delete the
// log, start. A log left beside it (the server stopped hard) undid the restore at the
// next open, every write after the backup back, or damaged the database; the doctor said
// "Nothing is wrong". `roxy restore` folds the old log into the old database, keeps that
// aside whole, puts the backup in its place with no log beside it, looks at it before
// and after, and refuses while anything has the database open.
func TestRestorePutsTheArchiveBackAndNotTheOldLog(t *testing.T) {
	was := slog.Default()
	t.Cleanup(func() { slog.SetDefault(was) })
	dir := t.TempDir()
	backup := aKilledServer(t, dir)
	path := filepath.Join(dir, "roxy.db")
	if !has(t, path, "r2") {
		t.Fatal("the killed server's database lacks its last write: the test would prove nothing")
	}
	t.Setenv("ROXY_DATA_DIR", dir)
	t.Setenv("ROXY_FFMPEG_PATH", filepath.Join(t.TempDir(), "no-ffmpeg-here")) // (none is needed)
	cfg, err := config.Load()
	if err != nil {
		t.Fatal(err)
	}
	unchanged := func(what string) {
		t.Helper()
		if !has(t, path, "r2") || !exists(path+"-wal") {
			t.Fatalf("%s: the database in place was changed", what)
		}
		if exists(path + ".restoring") {
			t.Fatalf("%s: the database to put back was left in the folder", what)
		}
	}

	// Refused while a server holds the folder.
	release, err := store.HoldDatabase(path, "roxy serve")
	if err != nil {
		t.Fatal(err)
	}
	var out bytes.Buffer
	if err := restore(cfg, []string{backup}, &out); !errors.Is(err, store.ErrHeld) || !strings.Contains(err.Error(), "nothing was put back") {
		t.Fatalf("beside a running server: %v", err)
	}
	release()
	unchanged("beside a running server")

	// Refused while anything else has the database open.
	other, err := sql.Open("sqlite", "file:"+path+"?_pragma=journal_mode(WAL)")
	if err != nil {
		t.Fatal(err)
	}
	held, err := other.Conn(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	var n int
	if err := held.QueryRowContext(context.Background(), `SELECT COUNT(*) FROM settings`).Scan(&n); err != nil {
		t.Fatal(err)
	}
	if err := restore(cfg, []string{backup}, &out); err == nil || !strings.Contains(err.Error(), "something else has the database open") {
		t.Fatalf("with the database open elsewhere: %v", err)
	}
	held.Close()
	other.Close()
	unchanged("with the database open elsewhere")

	// A backup the doctor finds wrong is not put back.
	junk := archiveOf(t, map[string][]byte{"./roxy.db": []byte(strings.Repeat("junk", 2000))})
	if err := restore(cfg, []string{junk}, &out); err == nil || !strings.Contains(err.Error(), "nothing was put back") {
		t.Fatalf("a damaged backup: %v", err)
	}
	unchanged("a damaged backup")

	// Put back.
	out.Reset()
	if err := run([]string{"restore", backup}); err != nil {
		t.Fatalf("the restore: %v", err)
	}
	if !has(t, path, "r1") || has(t, path, "r2") {
		t.Fatal("the database in place is not the backup: the old log was laid over it")
	}
	if exists(path+"-wal") || exists(path+"-shm") || exists(path+".restoring") {
		t.Fatal("a log, or the file brought in, lies beside the database put back")
	}
	replaced, _ := filepath.Glob(path + ".replaced-*")
	if len(replaced) != 1 || exists(replaced[0]+"-wal") || !has(t, replaced[0], "r2") {
		t.Fatalf("the database replaced, kept whole with what its log held: %v", replaced)
	}
	// What it said, and the doctor afterwards.
	out.Reset()
	if err := restore(cfg, []string{replaced[0]}, &out); err != nil {
		t.Fatalf("putting the replaced database back (a database file): %v\n%s", err, out.String())
	}
	for _, want := range []string{"The database to put back:", "fine   The database's pages", "Put back as " + path, "The database it replaced is kept at " + path + ".replaced-", "its write-ahead log folded into it", "The database in place now:", "Delete "} {
		if !strings.Contains(out.String(), want) {
			t.Errorf("the restore does not say %q:\n%s", want, out.String())
		}
	}
	if !has(t, path, "r2") {
		t.Fatal("a database file put back is not in place")
	}
	out.Reset()
	if err := doctor(path, nil, &out); err != nil || strings.Contains(out.String(), "write-ahead log") {
		t.Fatalf("the doctor after the restore: %v\n%s", err, out.String())
	}

	// A file with a log beside it is not all of its database: refused.
	lonely := filepath.Join(t.TempDir(), "copy.db")
	if err := os.WriteFile(lonely, mustRead(t, path), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(lonely+"-wal", []byte("a log"), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := restore(cfg, []string{lonely}, &out); err == nil || !strings.Contains(err.Error(), "the file alone is not all of that database") {
		t.Fatalf("a file with a log beside it: %v", err)
	}
	if err := restore(cfg, []string{path}, &out); err == nil || !strings.Contains(err.Error(), "the database in place itself") {
		t.Fatalf("the database itself: %v", err)
	}
	if err := restore(cfg, nil, &out); err == nil || !strings.Contains(err.Error(), "usage") {
		t.Fatalf("nothing to put back: %v", err)
	}
}

// The doctor said "Nothing is wrong" of a database with the replaced database's log
// beside it, which the next start would lay over it. It now says a log lies beside a
// database no Roxy has open, and what it means for a file just put back; and that one
// that cannot be the file's is not its own.
func TestTheDoctorSaysALogIsBesideTheDatabase(t *testing.T) {
	dir := t.TempDir()
	aKilledServer(t, dir)
	path := filepath.Join(dir, "roxy.db")
	var out bytes.Buffer
	if err := doctor(path, nil, &out); err != nil {
		t.Fatalf("%v\n%s", err, out.String())
	}
	for _, want := range []string{"A write-ahead log of ", "lies beside the database, and no Roxy has it open", "If the file was just put back from a backup", "roxy restore"} {
		if !strings.Contains(out.String(), want) {
			t.Errorf("the doctor does not say %q:\n%s", want, out.String())
		}
	}
	// While a server holds it, the log is that server's: nothing said.
	release, err := store.HoldDatabase(path, "roxy serve")
	if err != nil {
		t.Fatal(err)
	}
	out.Reset()
	if err := doctor(path, nil, &out); err != nil || strings.Contains(out.String(), "write-ahead log") {
		t.Errorf("beside a running server: %v\n%s", err, out.String())
	}
	release()

	// A log of other pages is not the file's own: wrong.
	other := filepath.Join(t.TempDir(), "roxy.db")
	db, err := sql.Open("sqlite", other)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := db.Exec(`PRAGMA page_size = 8192; CREATE TABLE t (x); INSERT INTO t VALUES (1)`); err != nil {
		t.Fatal(err)
	}
	db.Close()
	if err := os.WriteFile(other+"-wal", mustRead(t, path+"-wal"), 0o600); err != nil {
		t.Fatal(err)
	}
	out.Reset()
	if err := doctor(other, nil, &out); !errors.Is(err, errUnwell) || !strings.Contains(out.String(), "WRONG  The log beside it") || !strings.Contains(out.String(), "it is not this database's") {
		t.Errorf("a log that is not the file's: %v\n%s", err, out.String())
	}
}

func exists(name string) bool {
	_, err := os.Stat(name)
	return err == nil
}

func mustRead(t *testing.T, path string) []byte {
	t.Helper()
	body, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	return body
}
