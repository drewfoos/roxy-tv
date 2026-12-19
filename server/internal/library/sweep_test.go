package library

import (
	"context"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// After a full scan, the titles of the libraries whose scan went on are handed to the
// metadata pass; a library whose scan was refused (its drive away, an empty stand-in in
// its place) is not. Its titles were: their lookups read "no .nfo" in a folder that was
// not there, and a title described by its .nfo was looked up online by its name.
func TestScanAllSweepsNoLibraryItRefused(t *testing.T) {
	ctx := context.Background()
	l, st, _, root, _ := moveFixture(t, model.KindMovies)
	other := &model.Library{Name: "Other", Kind: model.KindMovies, Root: t.TempDir()}
	if err := st.CreateLibrary(ctx, other); err != nil {
		t.Fatal(err)
	}
	writeSized(t, filepath.Join(root, "One (2001)", "One (2001).mkv"), 50)
	writeSized(t, filepath.Join(root, "Two (2002)", "Two (2002).mkv"), 60)
	three := filepath.Join(other.Root, "Three (2003)", "Three (2003).mkv")
	writeSized(t, three, 70)
	var mu sync.Mutex
	var swept []string
	l.OnItemIngested = func(id string) {
		mu.Lock()
		swept = append(swept, id)
		mu.Unlock()
	}
	if err := l.ScanAll(ctx, false); err != nil {
		t.Fatal(err)
	}
	if len(swept) != 3 {
		t.Fatalf("first scan swept %d titles, want 3", len(swept))
	}
	it, err := st.ItemForPath(ctx, three)
	if err != nil || it == nil {
		t.Fatal(it, err)
	}

	// The first library's drive goes; Docker leaves an empty folder in its place. The
	// other library's scan goes on with a problem of its own (an extra with no title to
	// belong to): its titles are still swept.
	writeSized(t, filepath.Join(other.Root, "Zed (2004)", "Trailers", "Zed.mkv"), 80)
	if err := os.Rename(root, root+".away"); err != nil {
		t.Fatal(err)
	}
	if err := os.MkdirAll(root, 0o755); err != nil {
		t.Fatal(err)
	}
	swept = nil
	err = l.ScanAll(ctx, false)
	if err == nil || !strings.Contains(err.Error(), "nothing was removed") || !strings.Contains(err.Error(), "extra(s) could not be added") {
		t.Fatalf("the scans said %v; want the stand-in refused and the other library's extra not added", err)
	}
	if !slices.Equal(swept, []string{it.ID}) {
		t.Errorf("swept %v after a refused scan, want only the other library's title %s", swept, it.ID)
	}
}
