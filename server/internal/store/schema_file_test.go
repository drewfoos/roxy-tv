package store

import (
	"context"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// schema.sql (schema.go says what it is for) is written by this test and never by hand:
//
//	ROXY_WRITE_SCHEMA=1 go test ./internal/store -run TestTheSchemaFileIsWhatTheMigrationsMake

const schemaFile = "schema.sql"

func schemaText(t *testing.T, st *Store) string {
	t.Helper()
	text, err := st.SchemaText(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	return text
}

func TestTheSchemaFileIsWhatTheMigrationsMake(t *testing.T) {
	st := newDatabase(t, filepath.Join(t.TempDir(), "schema.db"))
	defer st.Close()
	got := schemaText(t, st)
	if os.Getenv("ROXY_WRITE_SCHEMA") != "" {
		if err := os.WriteFile(schemaFile, []byte(got), 0o644); err != nil {
			t.Fatal(err)
		}
		t.Logf("%s written: %d lines", schemaFile, strings.Count(got, "\n"))
		return
	}
	want, err := os.ReadFile(schemaFile)
	if err != nil {
		t.Fatalf("%v\nWrite it: ROXY_WRITE_SCHEMA=1 go test ./internal/store -run TestTheSchemaFileIsWhatTheMigrationsMake", err)
	}
	if got == string(want) {
		// (And the program carries the file as it is here.)
		if ExpectedSchema() != got {
			t.Fatal("the schema built into the program is not the file's")
		}
		return
	}
	gotLines, wantLines := strings.Split(got, "\n"), strings.Split(string(want), "\n")
	for i := 0; i < len(gotLines) || i < len(wantLines); i++ {
		g, w := "(the end)", "(the end)"
		if i < len(gotLines) {
			g = gotLines[i]
		}
		if i < len(wantLines) {
			w = wantLines[i]
		}
		if g != w {
			t.Fatalf("%s is not the schema the migrations make, first at line %d:\n the migrations: %s\n       the file: %s\nA migration changed the schema: write the file again and commit it with the migration:\n\tROXY_WRITE_SCHEMA=1 go test ./internal/store -run TestTheSchemaFileIsWhatTheMigrationsMake",
				schemaFile, i+1, g, w)
		}
	}
}

// A database that was upgraded from an old release has the schema of one made today:
// the file says what every database holds, not only a new one.
func TestAnUpgradedDatabaseHasTheSchemaOfTheFile(t *testing.T) {
	path := filepath.Join(t.TempDir(), "old.db")
	old, err := openUpTo(path, "0036_version_labels.sql")
	if err != nil {
		t.Fatal(err)
	}
	old.Close()
	st, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	made := newDatabase(t, filepath.Join(t.TempDir(), "new.db"))
	defer made.Close()
	if got, want := schemaText(t, st), schemaText(t, made); got != want {
		gotLines, wantLines := strings.Split(got, "\n"), strings.Split(want, "\n")
		for i := range wantLines {
			if i >= len(gotLines) || gotLines[i] != wantLines[i] {
				t.Fatalf("a database upgraded from 0036 differs from one made today, first at line %d:\n upgraded: %s\n    today: %s", i+1, at(gotLines, i), wantLines[i])
			}
		}
		t.Fatalf("a database upgraded from 0036 has %d lines of schema, one made today %d", len(gotLines), len(wantLines))
	}
}
