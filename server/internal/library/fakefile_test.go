package library

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/fakefile"
	"github.com/roxy-media/roxy/server/internal/store"
)

// aProgram is the start of a Windows program: "MZ", its own header's place at 0x3C, and
// that header ("PE") at 0x40.
var aProgram = "MZ\x90\x00" + strings.Repeat("\x00", 0x3c-4) + "\x40\x00\x00\x00" +
	"PE\x00\x00\x4c\x01 This program cannot be run in DOS mode."

// A program given a film's name (a fake download) is never a film, even when a prober
// would have taken it for one; the scan names it among its problems and adds the rest.
func TestAFakeNamedAsVideoIsNeverAFilm(t *testing.T) {
	if len(aProgram) < 0x44 || aProgram[0x40:0x44] != "PE\x00\x00" {
		t.Fatal("the stand-in program is not shaped as one")
	}
	ctx := context.Background()
	l, st, lib, root, _ := fakeProbeLib(t)
	fake := filepath.Join(root, "Fake (2026)", "Fake (2026).mkv")
	if err := os.MkdirAll(filepath.Dir(fake), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(fake, []byte(aProgram), 0o644); err != nil {
		t.Fatal(err)
	}
	writeProbe(t, fake, fakeStream{"video", "h264", ""})

	err := l.AddFile(ctx, lib, fake)
	if !errors.Is(err, fakefile.ErrNotMedia) {
		t.Fatalf("added a program named as a film: %v", err)
	}
	if part, _ := st.GetPartByPath(ctx, fake); part != nil {
		t.Fatalf("the program has a record: %+v", part)
	}

	err = l.Scan(ctx, lib)
	if err == nil || !strings.Contains(err.Error(), "Fake (2026).mkv (not media: it is a Windows program)") {
		t.Fatalf("the scan's problems: %v", err)
	}
	if part, _ := st.GetPartByPath(ctx, fake); part != nil {
		t.Fatal("the scan added the program")
	}
	other := filepath.Join(root, "Other (2001)", "Other (2001).mkv")
	if part, _ := st.GetPartByPath(ctx, other); part == nil {
		t.Fatal("the real film beside it was not added")
	}
}

// replaceWith writes content over the file at path, an hour later than it was.
func replaceWith(t *testing.T, path, content string) {
	t.Helper()
	fi, err := os.Stat(path)
	if err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, []byte(content), 0o644); err != nil {
		t.Fatal(err)
	}
	later := fi.ModTime().Add(time.Hour)
	if err := os.Chtimes(path, later, later); err != nil {
		t.Fatal(err)
	}
}

func departuresOf(t *testing.T, st *store.Store, path string) int {
	t.Helper()
	var n int
	if err := st.DB().QueryRowContext(context.Background(), `SELECT count(*) FROM departures WHERE path = ?`, path).Scan(&n); err != nil {
		t.Fatal(err)
	}
	return n
}

// A film the library has, whose file is replaced by a program under the same name, leaves
// the library at the next scan (as a deleted file does, its departure noted so that a real
// copy coming back takes its history), and comes back with a real file. Before, the scan
// failed to read it again and kept the old record: the film stayed, and played the program.
func TestAFilmReplacedByAFakeLeavesTheLibrary(t *testing.T) {
	ctx := context.Background()
	l, st, lib, root, _ := fakeProbeLib(t)
	film := filepath.Join(root, "Film (2001)", "Film (2001).mkv")
	if err := os.MkdirAll(filepath.Dir(film), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(film, []byte("\x1a\x45\xdf\xa3 a film"), 0o644); err != nil {
		t.Fatal(err)
	}
	writeProbe(t, film, fakeStream{"video", "h264", ""})
	if err := l.Scan(ctx, lib); err != nil {
		t.Fatal(err)
	}
	item, _ := st.ItemForPath(ctx, film)
	if item == nil {
		t.Fatal("the film was not added")
	}

	replaceWith(t, film, aProgram)
	err := l.Scan(ctx, lib)
	if err == nil || !strings.Contains(err.Error(), "Film (2001).mkv (not media: it is a Windows program)") {
		t.Fatalf("the scan's problems: %v", err)
	}
	if part, _ := st.GetPartByPath(ctx, film); part != nil {
		t.Fatal("the film's record stayed with a program in its place")
	}
	if left, _ := st.GetItem(ctx, item.ID); left != nil {
		t.Fatalf("the film stayed: %+v", left)
	}
	if departuresOf(t, st, film) != 1 {
		t.Error("its departure was not noted")
	}

	replaceWith(t, film, "\x1a\x45\xdf\xa3 the film again")
	if err := l.Scan(ctx, lib); err != nil {
		t.Fatal(err)
	}
	if item, _ := st.ItemForPath(ctx, film); item == nil {
		t.Fatal("the film did not come back with a real file")
	}
}

// The same through an import's webhook (a file added by its path, outside a scan): the
// record goes and the item with it.
func TestAFilmReplacedByAFakeLeavesTheLibraryOnImport(t *testing.T) {
	ctx := context.Background()
	l, st, lib, root, _ := fakeProbeLib(t)
	film := filepath.Join(root, "Film (2001)", "Film (2001).mkv")
	if err := os.MkdirAll(filepath.Dir(film), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(film, []byte("\x1a\x45\xdf\xa3 a film"), 0o644); err != nil {
		t.Fatal(err)
	}
	writeProbe(t, film, fakeStream{"video", "h264", ""})
	if err := l.AddFile(ctx, lib, film); err != nil {
		t.Fatal(err)
	}
	item, _ := st.ItemForPath(ctx, film)
	if item == nil {
		t.Fatal("the film was not added")
	}
	replaceWith(t, film, aProgram)
	if err := l.AddFile(ctx, lib, film); !errors.Is(err, fakefile.ErrNotMedia) {
		t.Fatalf("a program in the film's place: %v", err)
	}
	if part, _ := st.GetPartByPath(ctx, film); part != nil {
		t.Fatal("the film's record stayed with a program in its place")
	}
	if left, _ := st.GetItem(ctx, item.ID); left != nil {
		t.Fatalf("the film stayed: %+v", left)
	}
}
