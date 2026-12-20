package library

import (
	"path/filepath"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// An episode split over two files, as Plex ("s01e01 - pt1", "- pt2") and Jellyfin
// ("S02E03 Part 1", "S02E04-part-1") name them: every part is an item of its own, part 1
// with the episode's identity and the later ones after it, so each can be played. Both
// files had one identity and were versions of one item: one played, the other only from
// the version picker, and the episode was titled "pt2". Real stacking (one item playing
// its parts in turn) is not built.
func TestSplitEpisodePartsAreItemsOfTheirOwn(t *testing.T) {
	l, st, lib, ctx := testLibrary(t)
	for _, pair := range [][2]string{
		{"Grey's Anatomy (2005)/Season 01/Grey's Anatomy (2005) - s01e01 - pt1.avi", "Grey's Anatomy (2005)/Season 01/Grey's Anatomy (2005) - s01e01 - pt2.avi"},
		{"Series Name A (2010)/Season 02/Series Name A S02E03 Part 1.mkv", "Series Name A (2010)/Season 02/Series Name A S02E03 Part 2.mkv"},
		{"Series Name A (2010)/Season 02/Series Name A (2010) S02E04-part-1.mkv", "Series Name A (2010)/Season 02/Series Name A (2010) S02E04-part-2.mkv"},
		{"Show/Season 01/Show - S01E05 - Title - cd1 [1080p].mkv", "Show/Season 01/Show - S01E05 - Title - cd2 [1080p].mkv"},
	} {
		touch(t, lib.Root, pair[0], pair[1])
		one, err := l.resolveItem(ctx, lib, filepath.Join(lib.Root, filepath.FromSlash(pair[0])))
		if err != nil {
			t.Fatal(err)
		}
		two, err := l.resolveItem(ctx, lib, filepath.Join(lib.Root, filepath.FromSlash(pair[1])))
		if err != nil {
			t.Fatal(err)
		}
		if one.ID == two.ID {
			t.Errorf("%s: both parts are one item %s", pair[1], one.GUID)
			continue
		}
		if !strings.HasSuffix(two.GUID, strings.TrimPrefix(one.GUID, one.GUID[:strings.LastIndex(one.GUID, ":")])+"p2") {
			t.Errorf("%s: part 2 is %s beside %s", pair[1], two.GUID, one.GUID)
		}
		if num(one.IndexAired) != num(two.IndexAired) || num(one.SeasonAired) != num(two.SeasonAired) {
			t.Errorf("%s: the parts are not of one episode: S%v E%v, S%v E%v", pair[1], deref(one.SeasonAired), deref(one.IndexAired), deref(two.SeasonAired), deref(two.IndexAired))
		}
		if !strings.HasSuffix(two.Title, "(Part 2)") || strings.Contains(strings.ToLower(two.Title), "pt2") {
			t.Errorf("%s: titled %q", pair[1], two.Title)
		}
		eps, err := st.Children(ctx, *one.ParentID, model.TypeEpisode)
		if err != nil {
			t.Fatal(err)
		}
		at := map[string]int{}
		for i, e := range eps {
			at[e.ID] = i
		}
		if at[one.ID] > at[two.ID] {
			t.Errorf("%s: part 2 is listed before part 1", pair[1])
		}
	}
}

// Episodes whose titles say "Part 1" and "Part 2" under their own numbers (a two-part
// story, as Sonarr names it) stay as they are: a part only splits one episode's files.
func TestPartTitlesWithTheirOwnNumbersStay(t *testing.T) {
	l, _, lib, ctx := testLibrary(t)
	rels := []string{
		"Avatar (2005)/Season 01/Avatar - S01E07 - The Spirit World, Part 1.mp4",
		"Avatar (2005)/Season 01/Avatar - S01E08 - Avatar Roku, Part 2.mp4",
		"Show/Season 02/Show - S02E10 - The Finale (Part 2) [1080p].mkv",
		// Two versions of a title that ends in "Part 2": versions still, not parts.
		"Show/Season 03/Show - S03E05 - The Siege, Part 2 [1080p].mkv",
		"Show/Season 03/Show - S03E05 - The Siege, Part 2 [720p].mkv",
	}
	touch(t, lib.Root, rels...)
	for i, rel := range rels {
		it, err := l.resolveItem(ctx, lib, filepath.Join(lib.Root, filepath.FromSlash(rel)))
		if err != nil {
			t.Fatal(err)
		}
		want := []string{":s01e0007", ":s01e0008", ":s02e0010", ":s03e0005", ":s03e0005"}[i]
		if !strings.HasSuffix(it.GUID, want) {
			t.Errorf("%s: %s, want …%s", rel, it.GUID, want)
		}
	}
}

// A film parted by letter ("part a", "part b", as Jellyfin names them): part a is the
// film, part b an item of its own, as numbered parts are. They were versions of one film.
func TestFilmPartsByLetter(t *testing.T) {
	root := t.TempDir()
	touch(t, root, "Letters Film (2011)/Letters Film (2011) - part a.mkv", "Letters Film (2011)/Letters Film (2011) - part b.mkv",
		"Other Film (2012)/Other Film (2012) - pt.b.mkv")
	a, b := identity(t, root, "Letters Film (2011)/Letters Film (2011) - part a.mkv"), identity(t, root, "Letters Film (2011)/Letters Film (2011) - part b.mkv")
	if a.guid == b.guid || b.title != "Letters Film (Part 2)" || a.title != "Letters Film" {
		t.Errorf("part a %s %q, part b %s %q", a.guid, a.title, b.guid, b.title)
	}
	// A "part b" with no "part a" beside it is no part.
	if o := identity(t, root, "Other Film (2012)/Other Film (2012) - pt.b.mkv"); o.title != "Other Film" {
		t.Errorf("a lone part b: %q", o.title)
	}
}
