package main

import (
	"bytes"
	"crypto/sha256"
	"database/sql"
	"fmt"
	"errors"
	"log/slog"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/store"
)

// unrecord makes a database look as if a migration was never applied to it: the next
// start applies it again.
func unrecord(t *testing.T, path, migration string) {
	t.Helper()
	db, err := sql.Open("sqlite", path)
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	if res, err := db.Exec(`DELETE FROM schema_migrations WHERE version = ?`, migration); err != nil {
		t.Fatal(err)
	} else if n, _ := res.RowsAffected(); n != 1 {
		t.Fatalf("%s was not recorded", migration)
	}
}

// The deploy rehearsed nothing: a migration that failed on the real data was met at the
// new server's start, with the old one already gone. `roxy migrate` applies the
// migrations to ROXY_DATA_DIR's database (a copy, for the rehearsal) and nothing else,
// ends 0 when they went in and 1 with the reason when not.
func TestRoxyMigrateIsTheDeploysRehearsal(t *testing.T) {
	was := slog.Default()
	t.Cleanup(func() { slog.SetDefault(was) })
	path := aDatabase(t)
	dir := filepath.Dir(path)
	t.Setenv("ROXY_DATA_DIR", dir)
	t.Setenv("ROXY_FFMPEG_PATH", filepath.Join(t.TempDir(), "no-ffmpeg-here")) // (none is needed)
	cfg, err := config.Load()
	if err != nil {
		t.Fatal(err)
	}

	// A database one migration behind: applied, and said.
	unrecord(t, path, "0047_empty_probe_json.sql")
	var out bytes.Buffer
	if err := migrate(cfg, &out); err != nil {
		t.Fatalf("a database one migration behind: %v", err)
	}
	if !strings.Contains(out.String(), "1 applied (0047_empty_probe_json.sql)") {
		t.Fatalf("roxy migrate says:\n%s", out.String())
	}
	out.Reset()
	if err := run([]string{"migrate"}); err != nil {
		t.Fatalf("a database with nothing to apply: %v", err)
	}
	if err := migrate(cfg, &out); err != nil || !strings.Contains(out.String(), "nothing to apply") {
		t.Fatalf("a database with nothing to apply: %v\n%s", err, out.String())
	}

	// A migration that fails on the data (applied twice, it adds a column that is there):
	// refused with the migration's name, and the database is as it was.
	unrecord(t, path, "0066_stream_field_order.sql")
	before := sumOf(t, path)
	err = migrate(cfg, &out)
	if !errors.Is(err, store.ErrMigration) || !strings.Contains(err.Error(), "0066_stream_field_order.sql") || !strings.Contains(err.Error(), "duplicate column") {
		t.Fatalf("a migration that fails: %v", err)
	}
	if sumOf(t, path) != before {
		t.Fatal("a failed rehearsal left the database changed")
	}

	// No database Roxy made: nothing is made or migrated.
	empty := t.TempDir()
	t.Setenv("ROXY_DATA_DIR", empty)
	if err := run([]string{"migrate"}); err == nil || !strings.Contains(err.Error(), "cannot be migrated") {
		t.Fatalf("no database: %v", err)
	}
	if _, err := os.Stat(filepath.Join(empty, "roxy.db")); !os.IsNotExist(err) {
		t.Fatalf("a rehearsal with no database made one: %v", err)
	}
	// And not beside a running server.
	t.Setenv("ROXY_DATA_DIR", dir)
	release, err := store.HoldDatabase(path, "roxy serve")
	if err != nil {
		t.Fatal(err)
	}
	defer release()
	if err := run([]string{"migrate"}); !errors.Is(err, store.ErrHeld) {
		t.Fatalf("beside a running server: %v", err)
	}
}

func sumOf(t *testing.T, path string) string {
	t.Helper()
	body, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	return fmt.Sprintf("%x", sha256.Sum256(body))
}
