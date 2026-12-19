package library

import (
	"path/filepath"
	"slices"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// The shapes of names Kodi reads and Roxy did not, or read wrongly (the Kodi audit of
// 2026-12-18, library findings 2, 3, 6 and 8).

// num is a number that may be missing, 0 when it is.
func num(p *int) int {
	if p == nil {
		return 0
	}
	return *p
}

// An episode range in a name is bounded as Kodi bounds it: a chain that runs further than
// MaxEpisodeRange past its first episode, or a year after a dash, is no range. Read as
// ranges, "S01E05-2019" covered episodes 5 to 2019, hiding every placeholder between them
// and counting the season as 2019 episodes long.
func TestEpisodeRangesAreBounded(t *testing.T) {
	cases := []struct {
		name          string
		episode, last int // last 0: no range
	}{
		{"Show.S01E05-2019.mkv", 5, 0},
		{"Show S02E10-1999 Special.mkv", 10, 0},
		{"Show.S01E01-E2019.mkv", 1, 0},
		{"Show.S01E01-E9999.mkv", 1, 0},
		{"Show.S01E01-E100.mkv", 1, 0},
		{"Show.S01E01-E1080.mkv", 1, 0},
		{"Show S01E01-03-2019.mkv", 1, 3}, // the range before the year stands
		{"Show.S01E01-E51.mkv", 1, 51},    // 50 past the first: still one file's
		{"Show 2x01-2x99.mkv", 1, 0},
		// Real ranges keep their end.
		{"foo.S01E03E04E05.mkv", 3, 5},
		{"foo.S05E03-05.mkv", 3, 5},
		{"The Legend of Korra - S01E01-02 - Welcome to Republic City.mkv", 1, 2},
		{"foo.S02E01-S02E02-S02E03.mkv", 1, 3},
		{"foo 2x01-2x02.mkv", 1, 2},
		{"Show S01E01-E03-1080p.mkv", 1, 3},
	}
	for _, c := range cases {
		p := ParseEpisodeFile(c.name)
		if p.Episode == nil || *p.Episode != c.episode {
			t.Errorf("%s: episode %v, want %d", c.name, deref(p.Episode), c.episode)
			continue
		}
		switch {
		case c.last == 0 && p.EpisodeEnd != nil:
			t.Errorf("%s: a range to %d, want none", c.name, *p.EpisodeEnd)
		case c.last != 0 && (p.EpisodeEnd == nil || *p.EpisodeEnd != c.last):
			t.Errorf("%s: range to %v, want %d", c.name, deref(p.EpisodeEnd), c.last)
		}
	}

	// What is stored is bounded too, whatever brought the numbers: an arr app's hint for
	// a file of 60 episodes is its first one alone.
	l, _, lib, ctx := testLibrary(t)
	path := filepath.Join(lib.Root, "Show", "Season 01", "Show.S01E05-2019.mkv")
	touch(t, lib.Root, "Show/Season 01/Show.S01E05-2019.mkv")
	it, err := l.resolveItem(ctx, lib, path)
	if err != nil {
		t.Fatal(err)
	}
	if it.IndexAiredEnd != nil || num(it.IndexAired) != 5 {
		t.Errorf("stored as episode %v to %v, want 5 alone", deref(it.IndexAired), deref(it.IndexAiredEnd))
	}
	var wide [][2]int
	for e := 1; e <= 60; e++ {
		wide = append(wide, [2]int{1, e})
	}
	touch(t, lib.Root, "Show/Season 01/Show - Compilation.mkv")
	it, err = l.resolveItemHinted(ctx, lib, filepath.Join(lib.Root, "Show", "Season 01", "Show - Compilation.mkv"), NewEpisodeHint(wide))
	if err != nil {
		t.Fatal(err)
	}
	if it.IndexAiredEnd != nil || num(it.IndexAired) != 1 {
		t.Errorf("a hint of 60 episodes stored as %v to %v, want 1 alone", deref(it.IndexAired), deref(it.IndexAiredEnd))
	}
}

// Dates written month first (the US order, Kodi's mm.dd.yyyy) are read, and day-first
// ones still are: "03.15.2024" was no date at all (the file a film called "The Daily Show
// 03 15"). A date that reads both ways gives both readings, the day-first one first.
func TestDatesWrittenMonthFirst(t *testing.T) {
	for name, want := range map[string][]string{
		"The.Daily.Show.03.15.2024.Guest":     {"2024-03-15"},
		"The.Daily.Show.15.03.2024.Guest":     {"2024-03-15"},
		"The Daily Show - 03-19-2024 - Guest": {"2024-03-19"},
		"The.Daily.Show.04.05.2024.Guest":     {"2024-05-04", "2024-04-05"},
		"The.Daily.Show.05.05.2024.Guest":     {"2024-05-05"},
		"The.Daily.Show.2024.05.04.Guest":     {"2024-05-04"},
		"The.Daily.Show.13.13.2024.Guest":     nil,
		"The.Daily.Show.02.30.2024.Guest":     nil,
	} {
		if got := AirDateReadings(name); !slices.Equal(got, want) {
			t.Errorf("%s: %v, want %v", name, got, want)
		}
	}

	l, _, lib, ctx := testLibrary(t)
	for rel, guid := range map[string]string{
		"The Daily Show/The.Daily.Show.03.15.2024.Guest.mkv":                 ":date:2024-03-15",
		"The Daily Show/Season 2024/The Daily Show - 03-19-2024 - Guest.mkv": ":date:2024-03-19",
		"The Daily Show/The.Daily.Show.15.03.2024.Guest.mkv":                 ":date:2024-03-15",
		"The Daily Show/The.Daily.Show.04.05.2024.Guest.mkv":                 ":date:2024-05-04",
	} {
		touch(t, lib.Root, rel)
		it, err := l.resolveItem(ctx, lib, filepath.Join(lib.Root, filepath.FromSlash(rel)))
		if err != nil {
			t.Fatal(err)
		}
		if it.Type != model.TypeEpisode || !strings.HasSuffix(it.GUID, guid) {
			t.Errorf("%s: %s %s, want an episode %s", rel, it.Type, it.GUID, guid)
		}
	}
}

// A file with a year in its name and no number, inside one of its show's season folders
// (or Specials), is the show's: it was a film named after the folder ("Specials", "Season
// 01"), and the special was missing from its show. A film beside the show's folders, or
// in a folder of its own, is still a film.
func TestAYearInASeasonFolderIsNoFilm(t *testing.T) {
	l, _, lib, ctx := testLibrary(t)
	for rel, season := range map[string]int{
		"Doctor Who (2005)/Specials/Doctor Who - The Christmas Invasion (2005).mkv": 0,
		"Show/Season 01/Show - Christmas Special 2019.mkv":                          1,
		"Show/Season 02/Show.2019.Holiday.Special.1080p.mkv":                        2,
		"Planet Earth/Season 1/Planet.Earth.Part.III.2006.mkv":                      1,
	} {
		touch(t, lib.Root, rel)
		it, err := l.resolveItem(ctx, lib, filepath.Join(lib.Root, filepath.FromSlash(rel)))
		if err != nil {
			t.Fatal(err)
		}
		if it.Type != model.TypeEpisode || num(it.SeasonAired) != season {
			t.Errorf("%s: %s %q in season %v, want an episode of season %d", rel, it.Type, it.Title, deref(it.SeasonAired), season)
		}
	}
	for _, rel := range []string{
		"Show/Film (2019).mkv",
		"Kids/Film (2019)/Film (2019).mkv",
		"Loose Film (2018).mkv",
	} {
		touch(t, lib.Root, rel)
		it, err := l.resolveItem(ctx, lib, filepath.Join(lib.Root, filepath.FromSlash(rel)))
		if err != nil {
			t.Fatal(err)
		}
		if it.Type != model.TypeMovie {
			t.Errorf("%s: %s, want a film", rel, it.Type)
		}
	}
}

// An episode told in parts ("S01E01a", "1x03b": Kodi's sub-episodes), a mini-series' parts
// ("Part III") and glued multi-episode tokens ("S02E01S02E03") get their numbers: they had
// none (each part a bare file name). The parts of one episode are items of their own, in
// their letters' order.
func TestSubEpisodesAndParts(t *testing.T) {
	for name, want := range map[string]struct {
		season, episode, last int
		sub                   string
	}{
		"SpongeBob SquarePants - S01E01a - Help Wanted.mkv": {1, 1, 0, "a"},
		"SpongeBob SquarePants - S01E01b - Reef Blower.mkv": {1, 1, 0, "b"},
		"SpongeBob.1x03b.mkv":                               {1, 3, 0, "b"},
		"foo.S02E01S02E03.mkv":                              {2, 1, 3, ""},
		"foo.S01E01E02S02E01.mkv":                           {1, 1, 2, ""},
		"foo.S01E01E02.mkv":                                 {1, 1, 2, ""}, // E is no part letter
		"foo.S01E01-E03E05.mkv":                             {1, 1, 5, ""},
	} {
		p := ParseEpisodeFile(name)
		if num(p.Season) != want.season || num(p.Episode) != want.episode || num(p.EpisodeEnd) != want.last || p.SubEpisode != want.sub {
			t.Errorf("%s: S%v E%v-%v %q, want S%d E%d-%d %q", name, deref(p.Season), deref(p.Episode), deref(p.EpisodeEnd), p.SubEpisode, want.season, want.episode, want.last, want.sub)
		}
	}
	for stem, want := range map[string]int{
		"foo.Part.III": 3, "foo.pt_IV": 4, "foo.Part.3": 3, "Show Part 12 - Ending": 12, "foo.Pt.XIV": 14,
		"foo.Part.IIII": 0, "Partners": 0, "foo.Party.2": 0, "Apartment 3": 0,
	} {
		if n, ok := partNumber(stem); n != want || ok != (want > 0) {
			t.Errorf("partNumber(%q) = %d %v, want %d", stem, n, ok, want)
		}
	}

	l, st, lib, ctx := testLibrary(t)
	resolve := func(rel string) *model.Item {
		t.Helper()
		touch(t, lib.Root, rel)
		it, err := l.resolveItem(ctx, lib, filepath.Join(lib.Root, filepath.FromSlash(rel)))
		if err != nil {
			t.Fatal(err)
		}
		return it
	}
	b := resolve("SpongeBob/Season 01/SpongeBob SquarePants - S01E01b - Reef Blower.mkv")
	a := resolve("SpongeBob/Season 01/SpongeBob SquarePants - S01E01a - Help Wanted.mkv")
	if a.ID == b.ID || num(a.IndexAired) != 1 || num(b.IndexAired) != 1 || !strings.HasSuffix(a.GUID, ":s01e0001a") || !strings.HasSuffix(b.GUID, ":s01e0001b") {
		t.Errorf("the parts: %s %s E%v and %s %s E%v, want two items of episode 1 ending a and b", a.ID, a.GUID, deref(a.IndexAired), b.ID, b.GUID, deref(b.IndexAired))
	}
	eps, err := st.Children(ctx, *a.ParentID, model.TypeEpisode)
	if err != nil {
		t.Fatal(err)
	}
	if len(eps) != 2 || eps[0].ID != a.ID || eps[1].ID != b.ID {
		var got []string
		for _, e := range eps {
			got = append(got, e.Title)
		}
		t.Errorf("the season lists %v, want Help Wanted then Reef Blower", got)
	}
	for rel, n := range map[string]int{
		"Planet Earth/Season 1/Planet.Earth.Part.III.mkv": 3,
		"Planet Earth/Season 1/Planet.Earth.pt_IV.mkv":    4,
	} {
		if it := resolve(rel); it.Type != model.TypeEpisode || num(it.IndexAired) != n {
			t.Errorf("%s: %s episode %v, want %d", rel, it.Type, deref(it.IndexAired), n)
		}
	}
	// A part's number elsewhere than a season's folder is not an episode's.
	if it := resolve("Some Show/Some Show Part 2 Recap.mkv"); it.IndexAired != nil {
		t.Errorf("a part beside the seasons became episode %d", *it.IndexAired)
	}
	glued := resolve("Show/Season 02/foo.S02E01S02E03.mkv")
	if num(glued.IndexAired) != 1 || num(glued.IndexAiredEnd) != 3 {
		t.Errorf("glued tokens: episode %v to %v, want 1 to 3", deref(glued.IndexAired), deref(glued.IndexAiredEnd))
	}
}
