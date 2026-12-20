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

// A .plexignore leaves out what it names, as Plex reads it: a pattern a line, relative to
// its folder and for everything below, "#" comments; an empty one leaves out nothing
// (where an empty .ignore leaves out its whole folder). Plex's users excluded files with
// them, and Roxy scanned those files.
func TestAPlexIgnoreFileLeavesOutWhatItNames(t *testing.T) {
	ctx := context.Background()
	l, st, lib, root, _ := moveFixture(t, model.KindMovies)
	files := []string{
		"Plexignored (2000)/Plexignored (2000).mkv",
		"Kept (2001)/Kept (2001).mkv",
		"Kept (2001)/Kept (2001) - sample clip.mkv",
		"Kept (2001)/Specials/Bonus.mkv",
		"Other (2002)/Pet Week 2007.avi",
		"Empty (2003)/Empty (2003).mkv",
		"Bang (2004)/!Bang (2004).mkv",
	}
	for _, rel := range files {
		writeSized(t, filepath.Join(root, filepath.FromSlash(rel)), 10+len(rel))
	}
	write := func(rel, body string) {
		if err := os.WriteFile(filepath.Join(root, filepath.FromSlash(rel)), []byte(body), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	write(".plexignore", "# Plex: leave this film out\nPlexignored (2000)/*\r\nPet Week 2007.avi\n\n")
	write("Kept (2001)/.plexignore", "*sample*\nSpecials/*\n")
	write("Empty (2003)/.plexignore", "")
	write("Bang (2004)/.plexignore", "!Bang (2004).mkv\n") // no negation in Plex's: a name
	if err := l.Scan(ctx, lib); err != nil {
		t.Fatal(err)
	}
	m, err := st.ListPartPaths(ctx, lib.ID)
	if err != nil {
		t.Fatal(err)
	}
	var got []string
	for p := range m {
		r, _ := filepath.Rel(root, p)
		got = append(got, filepath.ToSlash(r))
	}
	sort.Strings(got)
	if want := "Empty (2003)/Empty (2003).mkv,Kept (2001)/Kept (2001).mkv"; strings.Join(got, ",") != want {
		t.Fatalf("scanned %v, want %s", got, want)
	}
	// An empty .plexignore is no reason to skip a folder in the folder browser either.
	if r := SkipDirReason(filepath.Join(root, "Empty (2003)")); r != "" {
		t.Errorf("the empty .plexignore's folder is skipped: %s", r)
	}
}

// The folder watcher looks at a .plexignore as at an .ignore: a change to one rescans.
func TestAPlexIgnoreFileIsWatched(t *testing.T) {
	for _, name := range []string{"/m/Show/.plexignore", "/m/.PlexIgnore"} {
		if !watchRelevant(name) || !isIgnoreFile(name) {
			t.Errorf("%s: relevant %v, an ignore file %v", name, watchRelevant(name), isIgnoreFile(name))
		}
	}
}
