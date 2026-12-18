package library

import (
	"context"
	"os"
	"path/filepath"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

// A title whose records went (the file away for a while) and that is found again is as
// old as its file, not "added" the minute of the scan that found it again.
func TestATitleFoundAgainKeepsWhenItCame(t *testing.T) {
	ctx := context.Background()
	l, st, lib, root, _ := moveFixture(t, model.KindMovies)
	film := filepath.Join(root, "Film (2001)", "Film (2001).mkv")
	writeSized(t, film, 500)
	writeSized(t, filepath.Join(root, "Other (2002)", "Other (2002).mkv"), 600)
	if err := l.Scan(ctx, lib); err != nil {
		t.Fatal(err)
	}
	first := itemAt(t, st, film).DateCreated
	// The file goes away (its record with it) and comes back, the same file.
	aside := filepath.Join(t.TempDir(), "aside.mkv")
	if err := os.Rename(film, aside); err != nil {
		t.Fatal(err)
	}
	if err := l.Scan(ctx, lib); err != nil {
		t.Fatal(err)
	}
	if p, _ := st.GetPartByPath(ctx, film); p != nil {
		t.Fatal("the record of the file that went is still there")
	}
	time.Sleep(50 * time.Millisecond)
	if err := os.Rename(aside, film); err != nil {
		t.Fatal(err)
	}
	if err := l.Scan(ctx, lib); err != nil {
		t.Fatal(err)
	}
	if again := itemAt(t, st, film).DateCreated; !again.Equal(first) {
		t.Errorf("found again: added %v, was %v", again, first)
	}
}

// A film replaced by a new file of it (re-encoded, fetched again) whose history is carried
// over keeps the date it came into the library: it is not a new title.
func TestACarriedTitleKeepsWhenItCame(t *testing.T) {
	ctx := context.Background()
	l, st, lib, root, _ := moveFixture(t, model.KindMovies)
	old := filepath.Join(root, "Film (2001)", "Film (2001).mkv")
	writeSized(t, old, 1234)
	if err := l.Scan(ctx, lib); err != nil {
		t.Fatal(err)
	}
	first := itemAt(t, st, old).DateCreated
	time.Sleep(50 * time.Millisecond)
	// A new file of the same size in a folder of another name, the old one gone.
	if err := os.RemoveAll(filepath.Dir(old)); err != nil {
		t.Fatal(err)
	}
	moved := filepath.Join(root, "The Film (2001)", "The Film (2001).mkv")
	writeSized(t, moved, 1234)
	if err := l.Scan(ctx, lib); err != nil {
		t.Fatal(err)
	}
	if got := itemAt(t, st, moved).DateCreated; !got.Equal(first) {
		t.Errorf("carried over: added %v, was %v", got, first)
	}
}
