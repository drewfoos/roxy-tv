package main

import (
	"bytes"
	"database/sql"
	"log/slog"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// A start with no database made a new, empty one in its place, also where one stood: a
// restore done half-way, a database misnamed or deleted, and the server came up with no
// accounts, setup open again, and its next backups of nothing. Where the server's own copy
// from before an upgrade shows a database stood, the start is refused with the way out.
func TestAServerDoesNotStartAnewWhereItsDatabaseWent(t *testing.T) {
	dir := t.TempDir()
	if err := os.WriteFile(filepath.Join(dir, "roxy.db.before-0061"), []byte("a database's copy"), 0o600); err != nil {
		t.Fatal(err)
	}
	t.Setenv("ROXY_DATA_DIR", dir)
	t.Setenv("ROXY_FFMPEG_PATH", filepath.Join(t.TempDir(), "no-ffmpeg-here"))
	was := slog.Default()
	t.Cleanup(func() { slog.SetDefault(was) })
	for _, cmd := range []string{"serve", "scan"} {
		err := run([]string{cmd})
		if err == nil || !strings.Contains(err.Error(), "roxy.db.before-0061") || !strings.Contains(err.Error(), "Put the database back") {
			t.Errorf("roxy %s with its database gone: %v", cmd, err)
		}
	}
	if _, err := os.Stat(filepath.Join(dir, "roxy.db")); !os.IsNotExist(err) {
		t.Errorf("a new database was made in the lost one's place: %v", err)
	}
	// A new server, a server with its database, and one whose copies were moved away on
	// purpose are not held back.
	if err := databaseNotLost(filepath.Join(t.TempDir(), "roxy.db")); err != nil {
		t.Errorf("a new server: %v", err)
	}
	if err := databaseNotLost(filepath.Join(t.TempDir(), "not-made-yet", "roxy.db")); err != nil {
		t.Errorf("a new server whose folder is not made yet: %v", err)
	}
	whole, err := os.ReadFile(aDatabase(t))
	if err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, "roxy.db"), whole, 0o600); err != nil {
		t.Fatal(err)
	}
	if err := databaseNotLost(filepath.Join(dir, "roxy.db")); err != nil {
		t.Errorf("a server with its database: %v", err)
	}
	other := t.TempDir()
	for _, f := range []string{"tmdb.key", "roxy.db.bak-pre-0058", "roxy.db-wal"} {
		if err := os.WriteFile(filepath.Join(other, f), nil, 0o600); err != nil {
			t.Fatal(err)
		}
	}
	if err := databaseNotLost(filepath.Join(other, "roxy.db")); err != nil {
		t.Errorf("a folder without the server's own copies: %v", err)
	}
}

// A file that is there and holds no database Roxy made is as good as missing: one of 0
// bytes (a copy onto a full disk, "> roxy.db", a restore cut short) was taken by SQLite
// for a new database, and the server started anew in the lost one's place, every
// migration from the first, setup open again. And one SQLite cannot read was refused
// with "database disk image is malformed" alone: the refusal now names the copies and
// what to look at it with.
func TestAServerDoesNotStartAnewOverAnEmptyDatabase(t *testing.T) {
	whole, err := os.ReadFile(aDatabase(t))
	if err != nil {
		t.Fatal(err)
	}
	notRoxys := filepath.Join(t.TempDir(), "other.db")
	other, err := sql.Open("sqlite", notRoxys)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := other.Exec(`CREATE TABLE notes (x); INSERT INTO notes VALUES (1)`); err != nil {
		t.Fatal(err)
	}
	other.Close()
	noHistory, err := os.ReadFile(notRoxys)
	if err != nil {
		t.Fatal(err)
	}
	for name, c := range map[string]struct {
		body []byte
		want []string
	}{
		"empty":                   {nil, []string{"is empty (0 bytes)", "roxy.db.before-0061", "Put the database back", "roxy restore"}},
		"no record of migrations": {noHistory, []string{"holds no database Roxy made", "roxy.db.before-0061", "Put the database back"}},
		"cut short":               {whole[:4096], []string{"cannot be read as a database", "roxy.db.before-0061", "roxy doctor", "roxy restore"}},
		"not a database":          {bytes.Repeat([]byte("not a database "), 400), []string{"cannot be read as a database", "roxy.db.before-0061", "roxy doctor"}},
	} {
		t.Run(name, func(t *testing.T) {
			dir := t.TempDir()
			if err := os.WriteFile(filepath.Join(dir, "roxy.db.before-0061"), whole, 0o600); err != nil {
				t.Fatal(err)
			}
			path := filepath.Join(dir, "roxy.db")
			if err := os.WriteFile(path, c.body, 0o600); err != nil {
				t.Fatal(err)
			}
			t.Setenv("ROXY_DATA_DIR", dir)
			t.Setenv("ROXY_FFMPEG_PATH", filepath.Join(t.TempDir(), "no-ffmpeg-here"))
			was := slog.Default()
			t.Cleanup(func() { slog.SetDefault(was) })
			err := run([]string{"serve"})
			for _, want := range c.want {
				if err == nil || !strings.Contains(err.Error(), want) {
					t.Errorf("the refusal does not say %q: %v", want, err)
				}
			}
			if got, err := os.ReadFile(path); err != nil || !bytes.Equal(got, c.body) {
				t.Errorf("the file in the database's place was changed (%v)", err)
			}
			// With no copy beside it, it is a new server's (an empty file), or the
			// opening's to refuse.
			if err := os.Remove(filepath.Join(dir, "roxy.db.before-0061")); err != nil {
				t.Fatal(err)
			}
			if err := databaseNotLost(path); err != nil {
				t.Errorf("with no copy beside it: %v", err)
			}
		})
	}
}
