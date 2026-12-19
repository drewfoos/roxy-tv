package library

import (
	"context"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// Folders inside a film's folder that are not films (the Kodi audit of 2026-12-18, library
// finding 4): a disc's bonus folders hold extras, CD1/CD2 and "Disc 1/Disc 2" folders hold
// the film's parts, and a release's Proof and Subs folders hold no media at all. Each was
// a film of its own, looked up as "Bonus Features", "CD1" or "Proof".
func TestFoldersInsideAFilmsFolder(t *testing.T) {
	ctx := context.Background()
	l, st, lib, root, _ := moveFixture(t, model.KindMovies)
	files := []string{
		"Film (2010)/Film (2010).mkv",
		"Film (2010)/Bonus Features/Making Of.mkv",
		"Film (2010)/Bonus Disc/Commentary.mkv",
		"Film (2010)/Bonus_Content/Gag Reel.mkv",
		"Avatar (2009)/CD1/Avatar.avi",
		"Avatar (2009)/CD2/Avatar.avi",
		"Disc3 (2010)/Disc 1/Disc3 (2010).mkv",
		"Disc3 (2010)/Disc 2/Disc3 (2010).mkv",
		"Prf (2013)/Prf (2013).mkv",
		"Prf (2013)/Proof/prf-proof.mkv",
		"Sub (2012)/Sub (2012).mkv",
		"Sub (2012)/Subs/Sub (2012).eng.mkv",
		"Proof/Proof.mkv", // a film called so, at the library's root
	}
	for i, rel := range files {
		writeSized(t, filepath.Join(root, filepath.FromSlash(rel)), 10+i)
	}
	if err := l.Scan(ctx, lib); err != nil {
		t.Fatal(err)
	}
	what := func(rel string) string {
		it, err := st.ItemForPath(ctx, filepath.Join(root, filepath.FromSlash(rel)))
		if err != nil {
			t.Fatal(err)
		}
		if it == nil {
			return "none"
		}
		if it.Type == model.TypeExtra {
			owner, _ := st.GetItem(ctx, *it.ParentID)
			return "extra of " + owner.Title
		}
		return string(it.Type) + " " + it.Title
	}
	for rel, want := range map[string]string{
		"Film (2010)/Bonus Features/Making Of.mkv": "extra of Film",
		"Film (2010)/Bonus Disc/Commentary.mkv":    "extra of Film",
		"Film (2010)/Bonus_Content/Gag Reel.mkv":   "extra of Film",
		"Avatar (2009)/CD1/Avatar.avi":             "movie Avatar",
		"Avatar (2009)/CD2/Avatar.avi":             "movie Avatar (Part 2)",
		"Disc3 (2010)/Disc 1/Disc3 (2010).mkv":     "movie Disc3",
		"Disc3 (2010)/Disc 2/Disc3 (2010).mkv":     "movie Disc3 (Part 2)",
		"Prf (2013)/Proof/prf-proof.mkv":           "none",
		"Sub (2012)/Subs/Sub (2012).eng.mkv":       "none",
		"Proof/Proof.mkv":                          "movie Proof",
	} {
		if got := what(rel); got != want {
			t.Errorf("%s: %s, want %s", rel, got, want)
		}
	}
	// The first part is the film of the folder above: the one its .nfo and pictures are in.
	cd1, _ := st.ItemForPath(ctx, filepath.Join(root, "Avatar (2009)", "CD1", "Avatar.avi"))
	if want := guidFor(nil, "movie", root, "Avatar (2009)"); cd1 == nil || cd1.GUID != want || cd1.Year == nil || *cd1.Year != 2009 {
		t.Errorf("CD1: %+v, want the identity of the folder above (%s) and its year", cd1, want)
	}
	if got := FilmFolderOf(root, filepath.Join(root, "Avatar (2009)", "CD1", "Avatar.avi")); got != filepath.Join(root, "Avatar (2009)") {
		t.Errorf("the film's folder of CD1/Avatar.avi is %s", got)
	}
	if got := FilmFolderOf(root, filepath.Join(root, "CD1", "Avatar.avi")); got != filepath.Join(root, "CD1") {
		t.Errorf("a part folder at the library's root is a film's own: %s", got)
	}

	// A part read before as a film of its own keeps its item (and its watch history), with
	// the film's name now.
	old := guidFor(nil, "movie", root, "Avatar (2009)/CD2")
	m, err := movieIdentity(root, filepath.Join(root, "Avatar (2009)", "CD2", "Avatar.avi"), "", old)
	if err != nil {
		t.Fatal(err)
	}
	if m.guid != old || m.title != "Avatar (Part 2)" {
		t.Errorf("a part already in the library: %s %q, want its item %s named Avatar (Part 2)", m.guid, m.title, old)
	}

	if r := SkipDirReasonUnder(root, filepath.Join(root, "Prf (2013)", "Proof")); r == "" {
		t.Error("a title's Proof folder is not skipped")
	}
	if r := SkipDirReasonUnder(root, filepath.Join(root, "Proof")); r != "" {
		t.Errorf("a title called Proof is skipped: %s", r)
	}
}

// A folder holding ".nomedia" is left out with everything in it (Kodi honours it in video
// folders; the music scan already did). It was scanned.
func TestNoMediaSkipsAVideoFolder(t *testing.T) {
	ctx := context.Background()
	l, st, lib, root, _ := moveFixture(t, model.KindSeries)
	for i, rel := range []string{"Show/Season 01/Show - S01E01.mkv", "Other/Season 01/Other - S01E01.mkv", "Third/Season 01/Third - S01E01.mkv"} {
		writeSized(t, filepath.Join(root, filepath.FromSlash(rel)), 10+i)
	}
	if err := os.WriteFile(filepath.Join(root, "Other", ".nomedia"), nil, 0o644); err != nil {
		t.Fatal(err)
	}
	// Whatever it holds: it is no list of patterns.
	if err := os.WriteFile(filepath.Join(root, "Third", "Season 01", ".nomedia"), []byte("*.txt\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := l.Scan(ctx, lib); err != nil {
		t.Fatal(err)
	}
	paths, err := st.ListPartPaths(ctx, lib.ID)
	if err != nil {
		t.Fatal(err)
	}
	var got []string
	for p := range paths {
		r, _ := filepath.Rel(root, p)
		got = append(got, filepath.ToSlash(r))
	}
	sort.Strings(got)
	if strings.Join(got, ",") != "Show/Season 01/Show - S01E01.mkv" {
		t.Fatalf("scanned: %v", got)
	}
	if r := SkipDirReason(filepath.Join(root, "Other")); r != "Ignored (.nomedia file)" {
		t.Errorf("the reason given: %q", r)
	}
}
