package main

import (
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
	if err := os.WriteFile(filepath.Join(dir, "roxy.db"), nil, 0o600); err != nil {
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
