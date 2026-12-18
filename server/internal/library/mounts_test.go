package library

import (
	"context"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// driveInside makes the folder dir of a library a drive of its own (device 2, the rest
// device 1) while *mounted is true, the way the system reports one mounted there.
func driveInside(t *testing.T, dir string, mounted *bool) {
	t.Helper()
	old := deviceOf
	deviceOf = func(path string) (uint64, bool) {
		if _, err := os.Stat(path); err != nil {
			return 0, false
		}
		if *mounted && (path == dir || inside(path, dir)) {
			return 2, true
		}
		return 1, true
	}
	t.Cleanup(func() { deviceOf = old })
}

// A drive mounted on a folder inside a video library ("TV/Archive"), away: an empty folder
// is left in its place, with no error. Its titles were removed without a word (the music
// scan kept its songs: music/mounts.go). Now its files are kept as they are and the scan
// says why, while a file really deleted elsewhere still goes.
func TestADriveMountedInsideALibraryThatIsAway(t *testing.T) {
	ctx := context.Background()
	l, st, lib, root, scope := moveFixture(t, model.KindSeries)
	archive := filepath.Join(root, "Archive")
	mounted := true
	driveInside(t, archive, &mounted)
	var onDrive []string
	fill := func() {
		onDrive = nil
		for e := 1; e <= 2; e++ {
			p := filepath.Join(archive, "Old Show", "Season 01", fmt.Sprintf("Old Show - S01E%02d.mkv", e))
			writeSized(t, p, 300+e)
			onDrive = append(onDrive, p)
		}
	}
	fill()
	here := filepath.Join(root, "Show", "Season 01", "Show - S01E01.mkv")
	writeSized(t, here, 100)
	tidied := filepath.Join(root, "Tidied", "Season 01", "Tidied - S01E01.mkv")
	writeSized(t, tidied, 200)
	if err := l.Scan(ctx, lib); err != nil {
		t.Fatal(err)
	}
	old := itemAt(t, st, onDrive[0])
	if err := st.SetProgress(ctx, scope, old.GUID, 60_000, nil, nil); err != nil {
		t.Fatal(err)
	}

	// The drive goes away: an empty folder on the library's own drive is what is left.
	// Another show is deleted by hand meanwhile.
	if err := os.RemoveAll(archive); err != nil {
		t.Fatal(err)
	}
	if err := os.Mkdir(archive, 0o755); err != nil {
		t.Fatal(err)
	}
	mounted = false
	if err := os.Remove(tidied); err != nil {
		t.Fatal(err)
	}
	for pass := 1; pass <= 2; pass++ {
		err := l.Scan(ctx, lib)
		if err == nil || !strings.Contains(err.Error(), "Archive is empty where a drive was mounted") {
			t.Fatalf("pass %d with the drive away: %v", pass, err)
		}
		paths, _ := st.ListPartPaths(ctx, lib.ID)
		for _, p := range onDrive {
			if _, ok := paths[p]; !ok {
				t.Errorf("pass %d: %s, on the drive that is away, was removed", pass, filepath.Base(p))
			}
		}
		if _, ok := paths[tidied]; ok {
			t.Errorf("pass %d: the episode deleted by hand was kept", pass)
		}
		if it := itemAt(t, st, onDrive[0]); it.ID != old.ID {
			t.Errorf("pass %d: the episode on the drive is another item", pass)
		}
	}

	// The drive is back: nothing happened to its titles.
	mounted = true
	fill()
	if err := l.Scan(ctx, lib); err != nil {
		t.Fatalf("the drive back: %v", err)
	}
	if it := itemAt(t, st, onDrive[0]); it.ID != old.ID {
		t.Error("the drive back: the episode is another item")
	}
	if d, _ := st.GetUserItemData(ctx, scope, old.GUID); d == nil || d.PositionMs != 60_000 {
		t.Errorf("the drive back: watch history %+v", d)
	}

	// The folder becomes an ordinary one (other files, on the library's own drive): what
	// was on the drive goes like anything else.
	mounted = false
	if err := os.RemoveAll(filepath.Join(archive, "Old Show")); err != nil {
		t.Fatal(err)
	}
	writeSized(t, filepath.Join(archive, "New Show", "Season 01", "New Show - S01E01.mkv"), 400)
	if err := l.Scan(ctx, lib); err != nil {
		t.Fatalf("an ordinary folder: %v", err)
	}
	paths, _ := st.ListPartPaths(ctx, lib.ID)
	for _, p := range onDrive {
		if _, ok := paths[p]; ok {
			t.Errorf("an ordinary folder now: %s kept", filepath.Base(p))
		}
	}
}

// A library whose own folder holds nothing but the folder a drive is mounted on: with the
// drive away the walk finds no media in the very directory scanned before, which read as
// "really emptied", and everything was removed without asking.
func TestALibraryHoldingOnlyAMountedDriveThatIsAway(t *testing.T) {
	ctx := context.Background()
	l, st, lib, root, _ := moveFixture(t, model.KindMovies)
	archive := filepath.Join(root, "Archive")
	mounted := true
	driveInside(t, archive, &mounted)
	film := filepath.Join(archive, "Film (2001)", "Film (2001).mkv")
	writeSized(t, film, 500)
	if err := l.Scan(ctx, lib); err != nil {
		t.Fatal(err)
	}
	if err := os.RemoveAll(archive); err != nil {
		t.Fatal(err)
	}
	if err := os.Mkdir(archive, 0o755); err != nil {
		t.Fatal(err)
	}
	mounted = false
	if err := l.Scan(ctx, lib); err == nil || !strings.Contains(err.Error(), "where a drive was mounted") {
		t.Fatalf("scan: %v", err)
	}
	if paths, _ := st.ListPartPaths(ctx, lib.ID); len(paths) != 1 {
		t.Errorf("%d files recorded, want the film on the drive that is away", len(paths))
	}
}
