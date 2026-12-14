package main

import (
	"archive/tar"
	"bytes"
	"compress/gzip"
	"context"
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
		for _, want := range []string{path + "\n", "fine   The database's pages", "fine   Migrations", "all ", "fine   The schema", "Nothing is wrong (looked at in "} {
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
