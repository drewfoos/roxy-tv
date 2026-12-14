package store

import (
	"fmt"
	"path/filepath"
	"testing"
)

// The store's own tests start their databases as copies too (NewDatabasesStartAsCopies
// says why).
func init() { NewDatabasesStartAsCopies() }

// newDatabase opens a database that is made here and now, through every migration: for
// a test about what happens when one is made.
func newDatabase(t testing.TB, path string) *Store {
	t.Helper()
	st, err := openUpTo(path, "")
	if err != nil {
		t.Fatal(err)
	}
	return st
}

// A database that starts as a copy is the database that is made the long way: the same
// schema, the same rows, every migration noted as applied.
func TestADatabaseStartedAsACopyIsTheOneMadeTheLongWay(t *testing.T) {
	made := newDatabase(t, filepath.Join(t.TempDir(), "made.db"))
	defer made.Close()
	copied, err := Open(filepath.Join(t.TempDir(), "copied.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer copied.Close()
	if len(madeBefore()) == 0 {
		t.Fatal("there is no database made before: every test makes its own")
	}
	ctx := t.Context()
	dump := func(st *Store) []string {
		t.Helper()
		// The schema as written, the migrations applied, and how many rows each table holds.
		lines, err := all(ctx, st.db, value[string], `SELECT type || ' ' || name || ': ' || COALESCE(sql, '') FROM sqlite_schema ORDER BY type, name`)
		if err != nil {
			t.Fatal(err)
		}
		applied, err := all(ctx, st.db, value[string], `SELECT 'applied ' || version FROM schema_migrations ORDER BY version`)
		if err != nil {
			t.Fatal(err)
		}
		tables, err := all(ctx, st.db, value[string], `SELECT name FROM sqlite_schema WHERE type = 'table' AND name NOT LIKE 'sqlite\_%' ESCAPE '\' ORDER BY name`)
		if err != nil {
			t.Fatal(err)
		}
		lines = append(lines, applied...)
		for _, name := range tables {
			n, _, err := one(ctx, st.db, value[int], `SELECT COUNT(*) FROM `+sqlName(name))
			if err != nil {
				t.Fatal(err)
			}
			lines = append(lines, fmt.Sprintf("%s: %d rows", name, n))
		}
		return lines
	}
	want, got := dump(made), dump(copied)
	if len(want) < 100 {
		t.Fatalf("the database made the long way has %d lines of schema: the test would prove nothing", len(want))
	}
	if len(got) != len(want) {
		t.Fatalf("the copy has %d lines of schema and rows, the one made the long way %d", len(got), len(want))
	}
	for i := range want {
		if got[i] != want[i] {
			t.Fatalf("the copy differs from the one made the long way:\n got %s\nwant %s", got[i], want[i])
		}
	}
	// A database that is there already is opened as it is, never written over.
	path := filepath.Join(t.TempDir(), "kept.db")
	first, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	if err := first.SetSetting(ctx, "mine", "kept"); err != nil {
		t.Fatal(err)
	}
	first.Close()
	again, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer again.Close()
	var v string
	if ok, err := again.GetSetting(ctx, "mine", &v); err != nil || !ok || v != "kept" {
		t.Fatalf("a database opened a second time lost what was written to it: %q, %v, %v", v, ok, err)
	}
}
