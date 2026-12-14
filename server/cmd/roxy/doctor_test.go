package main

import (
	"archive/tar"
	"bytes"
	"compress/gzip"
	"context"
	"database/sql"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/store"
)

func init() { store.NewDatabasesStartAsCopies() }

// aDatabase makes a database with something in it, closed, and says where it is.
func aDatabase(t *testing.T) string {
	t.Helper()
	path := filepath.Join(t.TempDir(), "roxy.db")
	st, err := store.Open(path)
	if err != nil {
		t.Fatal(err)
	}
	if err := st.SetSetting(context.Background(), "mine", "kept"); err != nil {
		t.Fatal(err)
	}
	if err := st.Close(); err != nil {
		t.Fatal(err)
	}
	return path
}

func archiveOf(t *testing.T, files map[string][]byte) string {
	t.Helper()
	path := filepath.Join(t.TempDir(), "roxy-backup.tar.gz")
	f, err := os.Create(path)
	if err != nil {
		t.Fatal(err)
	}
	gz := gzip.NewWriter(f)
	tw := tar.NewWriter(gz)
	for name, body := range files {
		if err := tw.WriteHeader(&tar.Header{Name: name, Mode: 0o600, Size: int64(len(body)), Typeflag: tar.TypeReg}); err != nil {
			t.Fatal(err)
		}
		if _, err := tw.Write(body); err != nil {
			t.Fatal(err)
		}
	}
	if err := tw.Close(); err != nil {
		t.Fatal(err)
	}
	if err := gz.Close(); err != nil {
		t.Fatal(err)
	}
	if err := f.Close(); err != nil {
		t.Fatal(err)
	}
	return path
}

// The doctor looks at the server's database, at a file it is given and at the database
// inside a backup archive; says what it looked at and what it found; ends well when
// nothing is wrong and badly when something is; and changes nothing.
func TestTheDoctorLooksAndChangesNothing(t *testing.T) {
	path := aDatabase(t)
	was, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	for name, args := range map[string][]string{"the server's own": nil, "a file named": {path}} {
		var out bytes.Buffer
		if err := doctor(path, args, &out); err != nil {
			t.Fatalf("%s: %v\n%s", name, err, out.String())
		}
		said := out.String()
		for _, want := range []string{path + "\n", "fine   The database's pages", "fine   Migrations", "all ", "fine   The schema", "Nothing is wrong in what was looked at (in ", "1 of 6 could not be looked at here"} {
			if !strings.Contains(said, want) {
				t.Errorf("%s: the doctor does not say %q:\n%s", name, want, said)
			}
		}
		if strings.Contains(said, "WRONG") {
			t.Errorf("%s: a whole database:\n%s", name, said)
		}
	}
	now, err := os.ReadFile(path)
	if err != nil || !bytes.Equal(now, was) {
		t.Fatalf("the doctor changed the database it looked at (%v)", err)
	}
	if entries, _ := os.ReadDir(filepath.Dir(path)); len(entries) != 1 {
		t.Fatalf("the doctor left %d files where there was the database alone", len(entries))
	}

	// The database inside a backup, and nothing else of the backup.
	backup := archiveOf(t, map[string][]byte{"./env": []byte("A_KEY=not to be read\n"), "./roxy.db": was, "./tmdb.key": []byte("nor this\n")})
	var out bytes.Buffer
	if err := doctor(path, []string{backup}, &out); err != nil {
		t.Fatalf("a backup: %v\n%s", err, out.String())
	}
	if said := out.String(); !strings.Contains(said, backup+" (the roxy.db inside it)") || !strings.Contains(said, "Nothing is wrong") || strings.Contains(said, "not to be read") {
		t.Errorf("a backup:\n%s", said)
	}
	// It says what it did not look at: the rest of the archive, and the one check that
	// cannot be made on a database opened for reading.
	for _, want := range []string{"Only the database in the archive was looked at, not the other files in it.", "  -    The search index's structure", "1 of 6 could not be looked at here"} {
		if !strings.Contains(out.String(), want) {
			t.Errorf("a backup: the doctor does not say %q:\n%s", want, out.String())
		}
	}
	if strings.Contains(out.String(), "Nothing is wrong (looked at") {
		t.Errorf("with a check it could not make, the doctor says nothing is wrong without saying so:\n%s", out.String())
	}

	// Something wrong: said, and the doctor ends badly.
	st, err := store.Open(path)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := st.DB().Exec(`CREATE INDEX made_by_hand ON items (title)`); err != nil {
		t.Fatal(err)
	}
	st.Close()
	out.Reset()
	if err := doctor(path, nil, &out); !errors.Is(err, errUnwell) {
		t.Fatalf("a database with an index made by hand: %v\n%s", err, out.String())
	}
	if said := out.String(); !strings.Contains(said, "WRONG  The schema") || !strings.Contains(said, "made_by_hand") || !strings.Contains(said, "1 of 6 wrong") {
		t.Errorf("what is wrong is not said:\n%s", said)
	}

	// An archive that says its database is larger than there is room to unpack it is
	// not unpacked.
	if free, known := roomIn(t.TempDir()); known {
		huge := filepath.Join(t.TempDir(), "huge.tar.gz")
		f, err := os.Create(huge)
		if err != nil {
			t.Fatal(err)
		}
		gz := gzip.NewWriter(f)
		tw := tar.NewWriter(gz)
		if err := tw.WriteHeader(&tar.Header{Name: "./roxy.db", Mode: 0o600, Size: free + 1<<30, Typeflag: tar.TypeReg}); err != nil {
			t.Fatal(err)
		}
		tw.Write([]byte("only the beginning of it"))
		gz.Close() // (cut short: the header alone says how large it is)
		f.Close()
		out.Reset()
		if err := doctor(path, []string{huge}, &out); !errors.Is(err, errUnwell) || !strings.Contains(out.String(), "has room for") {
			t.Errorf("an archive larger than the room there is: %v\n%s", err, out.String())
		}
	}

	// A database of an older build (what a backup made before an upgrade is) is said to
	// be one, and that is not something wrong with it.
	older := filepath.Join(t.TempDir(), "older.db")
	if err := os.WriteFile(older, was, 0o600); err != nil {
		t.Fatal(err)
	}
	db, err := sql.Open("sqlite", "file:"+older)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := db.Exec(`DELETE FROM schema_migrations WHERE version = (SELECT MAX(version) FROM schema_migrations)`); err != nil {
		t.Fatal(err)
	}
	db.Close()
	out.Reset()
	if err := doctor(path, []string{older}, &out); err != nil || !strings.Contains(out.String(), "of an older build than this program") {
		t.Errorf("a database of an older build: %v\n%s", err, out.String())
	}

	// What cannot be looked at at all is said as that, and ends badly too.
	for name, target := range map[string]string{
		"a file that is not there":             filepath.Join(t.TempDir(), "none.db"),
		"a file that is no database":           writeTo(t, "not.db", []byte(strings.Repeat("not a database\n", 500))),
		"an archive with no database":          archiveOf(t, map[string][]byte{"./env": []byte("x")}),
		"an archive that is no archive":        writeTo(t, "broken.tar.gz", []byte("this was never gzip")),
		"an archive whose database is not one": archiveOf(t, map[string][]byte{"./roxy.db": []byte(strings.Repeat("junk", 2000))}),
	} {
		out.Reset()
		if err := doctor(path, []string{target}, &out); !errors.Is(err, errUnwell) || !strings.Contains(out.String(), "WRONG") {
			t.Errorf("%s: %v\n%s", name, err, out.String())
		}
	}
	if err := doctor(path, []string{"one", "two"}, &out); err == nil || errors.Is(err, errUnwell) {
		t.Errorf("two things to look at: %v", err)
	}
}

func writeTo(t *testing.T, name string, body []byte) string {
	t.Helper()
	path := filepath.Join(t.TempDir(), name)
	if err := os.WriteFile(path, body, 0o600); err != nil {
		t.Fatal(err)
	}
	return path
}
