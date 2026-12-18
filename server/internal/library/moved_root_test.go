package library

import (
	"context"
	"fmt"
	"os"
	"path/filepath"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

// A library's folder moved to another path (the drive mounted elsewhere, ROXY_MEDIA_ROOTS
// changed with it): the directory at the new path is the one the library was scanned at,
// so it is that library, moved. A second library was made for it: every title twice, the
// new ones without history, until the old folder was removed by hand.
func TestALibraryFolderMovedToAnotherPathIsTheSameLibrary(t *testing.T) {
	ctx := context.Background()
	l, st, lib, root, scope := moveFixture(t, model.KindSeries)
	var eps []string
	for e := 1; e <= 3; e++ {
		p := filepath.Join(root, "Show", "Season 01", fmt.Sprintf("Show - S01E%02d.mkv", e))
		writeSized(t, p, 1000+e)
		eps = append(eps, p)
	}
	if err := l.Scan(ctx, lib); err != nil {
		t.Fatal(err)
	}
	if id, _ := st.LibraryRootIdentity(ctx, lib.ID); id == "" {
		t.Skip("this file system does not tell a directory's identity")
	}
	watched := itemAt(t, st, eps[1])
	if err := st.SetProgress(ctx, scope, watched.GUID, 90_000, nil, nil); err != nil {
		t.Fatal(err)
	}

	moved := root + "-mounted-elsewhere"
	if err := os.Rename(root, moved); err != nil {
		t.Fatal(err)
	}
	if err := l.EnsureLibraries(ctx, []string{moved}); err != nil {
		t.Fatal(err)
	}
	libs, err := st.ListLibraries(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if len(libs) != 1 || libs[0].ID != lib.ID || libs[0].Root != moved {
		t.Fatalf("libraries after the move: %+v", libs)
	}
	if err := l.Scan(ctx, libs[0]); err != nil {
		t.Fatalf("scan at the new path: %v", err)
	}
	if paths, _ := st.ListPartPaths(ctx, lib.ID); len(paths) != len(eps) {
		t.Errorf("%d files recorded, want %d (each once)", len(paths), len(eps))
	}
	if series, _, _ := st.ListItems(ctx, store.ItemQuery{Types: []model.ItemType{model.TypeSeries}}); len(series) != 1 {
		t.Errorf("%d series, want the one", len(series))
	}
	now := itemAt(t, st, filepath.Join(moved, "Show", "Season 01", "Show - S01E02.mkv"))
	if d, _ := st.GetUserItemData(ctx, scope, now.GUID); d == nil || d.PositionMs != 90_000 {
		t.Errorf("watch history at the new path: %+v", d)
	}
	if got, _ := st.GetItemOrMoved(ctx, watched.ID); got == nil || got.ID != now.ID {
		t.Errorf("the old id does not lead to the episode at its new path: %+v", got)
	}
}

// Not a move: the old path still leads to the same directory (mounted twice), or is still
// configured, or the directory is unknown. A library is made for the new path as before.
func TestAFolderThatIsNotAMovedLibraryGetsItsOwn(t *testing.T) {
	ctx := context.Background()
	l, st, lib, root, _ := moveFixture(t, model.KindMovies)
	writeSized(t, filepath.Join(root, "Film (2001)", "Film (2001).mkv"), 500)
	if err := l.Scan(ctx, lib); err != nil {
		t.Fatal(err)
	}
	if id, _ := st.LibraryRootIdentity(ctx, lib.ID); id == "" {
		t.Skip("this file system does not tell a directory's identity")
	}
	// The same directory through a second path (a link stands in for a second mount).
	twice := root + "-twice"
	if err := os.Symlink(root, twice); err != nil {
		t.Fatal(err)
	}
	if err := l.EnsureLibraries(ctx, []string{twice}); err != nil {
		t.Fatal(err)
	}
	libs, _ := st.ListLibraries(ctx)
	if len(libs) != 2 || libs[0].Root != root {
		t.Fatalf("a directory at two paths: %+v", libs)
	}
	// Its old path configured still: not moved either.
	if err := os.Remove(twice); err != nil {
		t.Fatal(err)
	}
	other := root + "-other"
	if err := os.Rename(root, other); err != nil {
		t.Fatal(err)
	}
	if err := l.EnsureLibraries(ctx, []string{root, other}); err != nil {
		t.Fatal(err)
	}
	if libs, _ = st.ListLibraries(ctx); len(libs) != 3 || libs[0].Root != root {
		t.Fatalf("the old path configured still: %+v", libs)
	}
}
