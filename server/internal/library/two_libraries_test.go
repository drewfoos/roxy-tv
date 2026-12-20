package library

import (
	"context"
	"os"
	"path/filepath"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

// libraryPair is a store with two libraries of one kind (a film or a show kept twice,
// as a "4K" library beside the usual one is kept), and a Library whose scan ingests with
// the real item resolution and no prober. ingests counts the files it ingested.
func libraryPair(t *testing.T, kind model.LibraryKind, names ...string) (*Library, *store.Store, []model.Library, *int) {
	t.Helper()
	ctx := context.Background()
	st, err := store.Open(filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
	var libs []model.Library
	for _, name := range names {
		lib := &model.Library{Name: name, Kind: kind, Root: filepath.Join(t.TempDir(), name)}
		if err := os.MkdirAll(lib.Root, 0o755); err != nil {
			t.Fatal(err)
		}
		if err := st.CreateLibrary(ctx, lib); err != nil {
			t.Fatal(err)
		}
		libs = append(libs, *lib)
	}
	l := New(st, nil, nil)
	ingests := new(int)
	l.ingestOne = func(ctx context.Context, lib model.Library, path string) error {
		*ingests++
		prior, err := st.GetPartByPath(ctx, path)
		if err != nil {
			return err
		}
		it, err := l.resolveForIngest(ctx, lib, path, nil)
		if err != nil {
			return err
		}
		fi, err := os.Stat(path)
		if err != nil {
			return err
		}
		if err := st.ReplaceSource(ctx, &model.MediaSource{ID: stableID("source", path), ItemID: it.ID, IsPrimary: true, Size: fi.Size(),
			Parts: []model.MediaPart{{ID: stableID("part", path), Path: path, Size: fi.Size(), ModTime: fi.ModTime().UTC()}}}, "{}"); err != nil {
			return err
		}
		if prior == nil {
			l.settleDepartures(ctx)
		}
		return nil
	}
	return l, st, libs, ingests
}

// owned checks that every path is recorded for its library's scan and filed under an item
// of that library.
func owned(t *testing.T, st *store.Store, lib model.Library, paths ...string) {
	t.Helper()
	ctx := context.Background()
	known, err := st.ListPartPaths(ctx, lib.ID)
	if err != nil {
		t.Fatal(err)
	}
	for _, p := range paths {
		if _, ok := known[p]; !ok {
			t.Errorf("%s: %s is not recorded for it", lib.Name, p)
			continue
		}
		it := itemAt(t, st, p)
		for it.ParentID != nil {
			parent, err := st.GetItem(ctx, *it.ParentID)
			if err != nil || parent == nil {
				t.Fatalf("parent of %s: %v", it.Title, err)
			}
			if parent.LibraryID != lib.ID {
				t.Errorf("%s: %s is filed under %q of another library (%d)", lib.Name, p, parent.Title, parent.LibraryID)
			}
			it = parent
		}
		if it.LibraryID != lib.ID {
			t.Errorf("%s: %s belongs to %q of library %d", lib.Name, p, it.Title, it.LibraryID)
		}
	}
}

// The same film, named with the same id (Radarr's {imdb-…} folder token, as Plex and
// TRaSH name them), in a library and in a "4K" one: a title in each, both files recorded
// whatever is scanned and in which order, a rescan that changes nothing ingests nothing,
// and removing one library leaves the other's title and extras as they were. It was ONE
// item that moved to whichever library saved it last: a scan of that library alone took
// the other's file for removed, every full scan re-ingested both files, and removing a
// library took the other's file with it.
func TestATitleTaggedInTwoLibrariesKeepsBothFiles(t *testing.T) {
	ctx := context.Background()
	l, st, libs, ingests := libraryPair(t, model.KindMovies, "Movies", "Movies 4K")
	movies, uhd := libs[0], libs[1]
	name := "Batman Begins (2005) {imdb-tt0372784}"
	pm := filepath.Join(movies.Root, name, name+".mkv")
	pu := filepath.Join(uhd.Root, name, name+".mkv")
	extra := filepath.Join(movies.Root, name, "Behind The Scenes", "Making Batman.mkv")
	writeSized(t, pm, 100)
	writeSized(t, pu, 400)
	writeSized(t, extra, 10)
	if err := l.scanAll(ctx, false); err != nil {
		t.Fatal(err)
	}
	owned(t, st, movies, pm, extra)
	owned(t, st, uhd, pu)
	a, b := itemAt(t, st, pm), itemAt(t, st, pu)
	if a.ID == b.ID {
		t.Fatalf("one item %q for both libraries' files", a.GUID)
	}
	// A library that has the id alone keeps the identity the id gives, as it always had.
	if a.GUID != "imdb:movie:tt0372784" {
		t.Errorf("the first library's film is %q", a.GUID)
	}
	if x := itemAt(t, st, extra); x.ParentID == nil || *x.ParentID != a.ID {
		t.Errorf("the extra is not the Movies film's: %+v", x.ParentID)
	}

	// Each library alone, in both orders: nothing of the other's is removed.
	for _, lib := range []model.Library{uhd, movies, uhd} {
		if err := l.Scan(ctx, lib); err != nil {
			t.Fatal(err)
		}
		owned(t, st, movies, pm, extra)
		owned(t, st, uhd, pu)
	}
	*ingests = 0
	if err := l.scanAll(ctx, false); err != nil {
		t.Fatal(err)
	}
	if *ingests != 0 {
		t.Errorf("a full scan of unchanged files ingested %d of them again", *ingests)
	}
	if a2, b2 := itemAt(t, st, pm), itemAt(t, st, pu); a2.ID != a.ID || b2.ID != b.ID {
		t.Errorf("the titles changed: %s %s -> %s %s", a.GUID, b.GUID, a2.GUID, b2.GUID)
	}

	if err := st.DeleteLibrary(ctx, uhd.ID); err != nil {
		t.Fatal(err)
	}
	owned(t, st, movies, pm, extra)
	if p, _ := st.GetPartByPath(ctx, pu); p != nil {
		t.Errorf("the removed library's file is still recorded")
	}
}

// The same show, tagged with its TVDB id, with season 1 in one library and season 2 in a
// second one: each library has its own show holding its own season.
func TestAShowTaggedInTwoLibrariesKeepsItsSeasons(t *testing.T) {
	ctx := context.Background()
	l, st, libs, _ := libraryPair(t, model.KindSeries, "TV", "TV Disk 2")
	tv, disk2 := libs[0], libs[1]
	show := "The Office (US) (2005) {tvdb-73244}"
	s1 := filepath.Join(tv.Root, show, "Season 01", "The Office (US) (2005) - s01e01.mkv")
	s2 := filepath.Join(disk2.Root, show, "Season 02", "The Office (US) (2005) - s02e01.mkv")
	writeSized(t, s1, 100)
	writeSized(t, s2, 100)
	for i := 0; i < 2; i++ {
		if err := l.scanAll(ctx, false); err != nil {
			t.Fatal(err)
		}
		for _, lib := range libs {
			if err := l.Scan(ctx, lib); err != nil {
				t.Fatal(err)
			}
		}
		owned(t, st, tv, s1)
		owned(t, st, disk2, s2)
	}
	if e := itemAt(t, st, s1); e.GUID != "tvdb:series:73244:s01e0001" {
		t.Errorf("the first library's episode is %q", e.GUID)
	}
}

// A film an older release had made one item of in two libraries (the item in the 4K one,
// holding both files): a scan of either library, in either order, leaves both files
// recorded and gives each library its own title; the history stays with the item.
func TestATitleMergedAcrossLibrariesByAnOlderReleaseIsParted(t *testing.T) {
	ctx := context.Background()
	for _, first := range []int{0, 1} {
		l, st, libs, _ := libraryPair(t, model.KindMovies, "Movies", "Movies 4K")
		movies, uhd := libs[0], libs[1]
		name := "Avatar (2009) {tmdb-19995}"
		pm := filepath.Join(movies.Root, name, name+".mkv")
		pu := filepath.Join(uhd.Root, name, name+".mkv")
		writeSized(t, pm, 100)
		writeSized(t, pu, 400)
		// As an older release left them: one item, of the library that saved it last.
		merged := &model.Item{ID: "merged", GUID: "tmdb:movie:19995", LibraryID: uhd.ID, Type: model.TypeMovie, Title: "Avatar"}
		if err := st.UpsertItem(ctx, merged); err != nil {
			t.Fatal(err)
		}
		for _, p := range []string{pm, pu} {
			fi, _ := os.Stat(p)
			if err := st.ReplaceSource(ctx, &model.MediaSource{ID: stableID("source", p), ItemID: merged.ID, IsPrimary: true, Size: fi.Size(),
				Parts: []model.MediaPart{{ID: stableID("part", p), Path: p, Size: fi.Size(), ModTime: fi.ModTime().UTC()}}}, "{}"); err != nil {
				t.Fatal(err)
			}
		}
		if err := l.Scan(ctx, libs[first]); err != nil {
			t.Fatal(err)
		}
		for _, p := range []string{pm, pu} {
			if part, _ := st.GetPartByPath(ctx, p); part == nil {
				t.Fatalf("scanning %s first: %s is no longer recorded", libs[first].Name, p)
			}
		}
		if err := l.Scan(ctx, libs[1-first]); err != nil {
			t.Fatal(err)
		}
		owned(t, st, movies, pm)
		owned(t, st, uhd, pu)
		if it := itemAt(t, st, pu); it.ID != merged.ID {
			t.Errorf("the item's own library's file left it for %q", it.GUID)
		}
	}
}

// Removing a library whose item an older release had made the other library's title too
// (one item, of the removed library, holding both files): the other library's file stays
// recorded, under a title of its own library.
func TestRemovingALibraryKeepsAnotherLibrarysFile(t *testing.T) {
	ctx := context.Background()
	_, st, libs, _ := libraryPair(t, model.KindMovies, "Movies", "Movies 4K")
	movies, uhd := libs[0], libs[1]
	name := "Avatar (2009) {tmdb-19995}"
	pm := filepath.Join(movies.Root, name, name+".mkv")
	pu := filepath.Join(uhd.Root, name, name+".mkv")
	writeSized(t, pm, 100)
	writeSized(t, pu, 400)
	merged := &model.Item{ID: "merged", GUID: "tmdb:movie:19995", LibraryID: uhd.ID, Type: model.TypeMovie, Title: "Avatar"}
	if err := st.UpsertItem(ctx, merged); err != nil {
		t.Fatal(err)
	}
	trailer := &model.Item{ID: "trailer", GUID: "extra:t", LibraryID: uhd.ID, Type: model.TypeExtra, ParentID: &merged.ID, Title: "Trailer"}
	if err := st.UpsertItem(ctx, trailer); err != nil {
		t.Fatal(err)
	}
	pt := filepath.Join(uhd.Root, name, "trailer.mkv")
	writeSized(t, pt, 5)
	for p, id := range map[string]string{pm: merged.ID, pu: merged.ID, pt: trailer.ID} {
		fi, _ := os.Stat(p)
		if err := st.ReplaceSource(ctx, &model.MediaSource{ID: stableID("source", p), ItemID: id, IsPrimary: true, Size: fi.Size(),
			Parts: []model.MediaPart{{ID: stableID("part", p), Path: p, Size: fi.Size(), ModTime: fi.ModTime().UTC()}}}, "{}"); err != nil {
			t.Fatal(err)
		}
	}
	if err := st.DeleteLibrary(ctx, uhd.ID); err != nil {
		t.Fatal(err)
	}
	owned(t, st, movies, pm)
	for _, p := range []string{pu, pt} {
		if part, _ := st.GetPartByPath(ctx, p); part != nil {
			t.Errorf("the removed library's %s is still recorded", filepath.Base(p))
		}
	}
	if it, _ := st.GetItem(ctx, trailer.ID); it != nil {
		t.Errorf("the removed library's extra is still there")
	}
}
