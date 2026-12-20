package library

import (
	"path/filepath"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// Season folders that carry the show's name, a group or release tags: only names that
// begin with the keyword were seasons, so "Show Season 2" was none, and its "- 05" landed
// in season 1 as absolute 5, the same item as season 1's episode 5 (two "versions").
// Jellyfin's cases (SeasonPathParserTests, #15404 "duplicate entries for newly added
// seasons") and the batch folder shape of anime groups.
func TestSeasonFoldersNamedAfterTheShow(t *testing.T) {
	for _, c := range []struct {
		dir, show string
		want      int
	}{
		{"Stargate SG-1 Season 1", "Stargate SG-1", 1},
		{"The Wonder Years Season 01 1080p", "The Wonder Years", 1},
		{"[The.Wonder.Years.S04.1080p.PDTV.x264-JCH]", "The Wonder Years", 4},
		{"Show Season 2", "Show", 2},
		{"Show - Season 2", "Show (2019)", 2},
		{"[Judas] Show (Season 2) [1080p][HEVC x265 10bit][Multi-Subs]", "Show", 2},
		{"[Judas] Other Name (Season 3) [1080p]", "Show", 3},
		{"Show.Season.2.1080p.BluRay.x264-GRP", "Show", 2},
		{"The_Show_Season_1", "The Show", 1},
		{"Show 2nd Season", "Show", 2},
		{"Mob Psycho 100 II (Season 2)", "Mob Psycho 100", 2},
		{"3. Staffel", "Show", 3},
		{"3.Staffel", "Show", 3},
		{"Show Staffel 4 German DL 1080p", "Show", 4},
		{"Running Man Season 2017", "Running Man", 2017},
		// The rest of Jellyfin's keywords.
		{"Seasong 1", "Show", 1}, {"Sezonul 2", "Show", 2}, {"Série 3", "Show", 3}, {"Serie 4", "Show", 4},
		{"Seria 5", "Show", 5}, {"Séria 6", "Show", 6},
		// As before.
		{"Season 02", "Show", 2}, {"S2", "Show", 2}, {"Specials", "Show", 0}, {"2", "Show", 2},
	} {
		if n, ok := seasonDirIn(c.dir, c.show); !ok || n != c.want {
			t.Errorf("%q in %q: %d %v, want %d", c.dir, c.show, n, ok, c.want)
		}
	}
	for _, c := range []struct{ dir, show string }{
		{"Episode 1 Season 2", "Show"},   // an episode's own folder
		{"Show Season 3 - 12v2", "Show"}, // so is this ("S3 - 12")
		{"Season (8)", "Show"},           // Jellyfin's too
		{"s06e05", "Show"},
		{"The.Legend.of.Condor.Heroes.2017.V2.web-dl.1080p.h264.aac-hdctv", "The Legend of Condor Heroes"},
		{"2024-01-24 4070 Ti SUPER in under 7 minutes", "Devyn Johnston"},
		{"202401244070", "Show"},
		{"300 (2006)", "300 Collection"},
		{"300 Disc 1", "300 Collection"},
		{"28 Years Later 2025", "28 Years Later Collection"},
		{"[One Pace][442-489] Thriller Bark", "One Pace"},
		{"Seasoned Veterans 2", "Show"},
		{"Extras", "Show"},
	} {
		if n, ok := seasonDirIn(c.dir, c.show); ok {
			t.Errorf("%q in %q read as season %d", c.dir, c.show, n)
		}
	}
	// A folder at the library's root is a show, whatever it is called (Jellyfin's
	// "/Drive/Seinfeld Season 2").
	if n, ok := ParseSeasonDir("Seinfeld Season 2"); ok {
		t.Errorf("a show's own folder read as season %d", n)
	}
}

// What it was about: season 2 in a folder named after the show stays season 2, apart from
// season 1, and a show inside a grouping folder is still found below it.
func TestSeasonTwoNamedAfterTheShowIsNotSeasonOne(t *testing.T) {
	l, _, lib, ctx := testLibrary(t)
	resolve := func(rel string) *model.Item {
		t.Helper()
		it, err := l.resolveItem(ctx, lib, filepath.Join(lib.Root, filepath.FromSlash(rel)))
		if err != nil {
			t.Fatal(err)
		}
		return it
	}
	one := resolve("Show/Season 1/[Grp] Show - 05 [1080p].mkv")
	two := resolve("Show/Show Season 2/[Grp] Show - 05 [1080p].mkv")
	batch := resolve("Show/[Judas] Show (Season 3) [1080p][HEVC]/[Judas] Show - 05 [1080p].mkv")
	if one.GUID == two.GUID || two.GUID == batch.GUID {
		t.Fatalf("seasons merged: %s / %s / %s", one.GUID, two.GUID, batch.GUID)
	}
	for it, want := range map[*model.Item]int{one: 1, two: 2, batch: 3} {
		if it.SeasonAired == nil || *it.SeasonAired != want {
			t.Errorf("%s: season %v, want %d", it.GUID, deref(it.SeasonAired), want)
		}
	}
	if got := SeriesFolderIndex([]string{"Kids", "Show", "Show Season 2", "x.mkv"}); got != 1 {
		t.Errorf("show inside a grouping folder: index %d, want 1", got)
	}
	if got := SeriesFolderIndex([]string{"Show", "Show Season 2", "Extras", "x.mkv"}); got != 0 {
		t.Errorf("a season named after the show: index %d, want 0", got)
	}
}

// A show's folder named as a release is searched for by the show's name: it went to the
// metadata search whole ("Bunker.S03.1080p.PULSAR.WEB-DL.DDP5.1.Atmos.H.264-showWEB"),
// which finds nothing. Jellyfin's cases (SeriesResolverTests, "Improve series name
// matching") and anime batch folders; a name already plain is left as it is.
func TestShowFolderNamedAsARelease(t *testing.T) {
	for in, want := range map[string]string{
		"The.Show.S01":                    "The Show",
		"The.Show.S01.COMPLETE":           "The Show",
		"S.H.O.W.S01":                     "S.H.O.W",
		"The.Show.P.I.S01":                "The Show P.I",
		"The_Show_Season_1":               "The Show",
		"The Show Season 10":              "The Show",
		"The Show S01E01":                 "The Show",
		"Marvel's.Agents.of.S.H.I.E.L.D.": "Marvel's Agents of S.H.I.E.L.D.",
		"The.Show.S.H.O.W":                "The Show S.H.O.W",
		"Bunker.S03.1080p.PULSAR.WEB-DL.DDP5.1.Atmos.H.264-showWEB":         "Bunker",
		"Outer.Colony.S01.1080p.NOVA.WEB-DL.DDP5.1.H.264.HUN.ENG-QUASAR":    "Outer Colony",
		"[Judas] Show Name (Season 1) [1080p][HEVC x265 10bit][Multi-Subs]": "Show Name",
		"[SubsPlease] Frieren (2023)":                                       "Frieren",
		"Love.Death.and.Robots.1080p.NF.WEB-DL.DDP5.1.x264-NTG":             "Love Death and Robots",
		"Show Name 2nd Season [1080p]":                                      "Show Name",
		// A BD batch's tags in round brackets (as in square ones), with or without a group.
		"[Grp] Show B (BD 1080p)":                 "Show B",
		"[Grp] Show (BD 1080p HEVC x265 10bit)":   "Show",
		"Show (2019) (BD 1080p)":                  "Show",
		"Show (BD Remux)":                         "Show",
		"Show (1080p)":                            "Show",
		"Show (Dual Audio)":                       "Show",
		"Show (Dual-Audio) (BD 1080p)":            "Show",
		"[Grp] Show (Season 2) (BD 1080p)":        "Show",
		"Show (US) (BD 1080p)":                    "Show (US)",
		"Show [BD 1080p]":                         "Show",
		"The Office (US) (2005) {tvdb-73244}":     "The Office (US)",
		"Cowboy Bebop (1998) (Remastered) [BD]":   "Cowboy Bebop",
		"Hunter x Hunter (2011)":                  "Hunter x Hunter",
		"Black Clover (Multi) [1080p]":            "Black Clover",
		"Spy x Family (Code White)":               "Spy x Family (Code White)",
		"Mushoku Tensei (Jobless Reincarnation)":  "Mushoku Tensei (Jobless Reincarnation)",
		"Show (Uncensored)":                       "Show (Uncensored)",
		"Fate (Unlimited Blade Works) (BD 1080p)": "Fate (Unlimited Blade Works)",
		// Plain names stay as they are.
		"1923 (2022)":                                     "1923",
		"Marvel's Agents of S.H.I.E.L.D. (2013)":          "Marvel's Agents of S.H.I.E.L.D.",
		"S.W.A.T. (2017)":                                 "S.W.A.T.",
		"Dawson's Creek":                                  "Dawson's Creek",
		"The Office (US)":                                 "The Office (US)",
		"Extended Family (2023)":                          "Extended Family",
		"Dr. STONE (2019) [tvdbid-353712]":                "Dr. STONE",
		"Mob Psycho 100":                                  "Mob Psycho 100",
		"[Oshi no Ko]":                                    "[Oshi no Ko]",
		"Steins;Gate (2011)":                              "Steins;Gate",
		"Re:ZERO -Starting Life in Another World- (2016)": "Re:ZERO -Starting Life in Another World-",
	} {
		if got, _, _ := ParseSeriesDir(in); got != want {
			t.Errorf("%q: %q, want %q", in, got, want)
		}
	}
	if _, year, ids := ParseSeriesDir("[Grp] Show (2019) [tvdbid-5] (Season 2) [1080p]"); year == nil || *year != 2019 || ids["tvdb"] != "5" {
		t.Errorf("year %v, ids %v", year, ids)
	}
}

// In a series library, a show folder named "Title (Year)" (Sonarr's own default) holding
// loosely numbered files: the year made every one of them a film. An explicit episode
// mark ("ep07", "E07", a number in its own brackets after the group's) now wins over the
// folder's year, and "E07" over a year in the name itself (Jellyfin's "The.Legend.of.
// Condor.Heroes.2017.E07", an Emby test); a film named by a bare number stays a film.
func TestYearNamedShowWithLooseNumbers(t *testing.T) {
	l, _, lib, ctx := testLibrary(t)
	for rel, want := range map[string]int{
		"Show (2017)/Show ep07.mkv":                7,
		"Show (2017)/[Group] Show [08][1080p].mkv": 8,
		"Show (2017)/Show E09 1080p.mkv":           9,
		"Show (2017)/Show.E10.WEB.x264.mkv":        10,
		"The.Legend.of.Condor.Heroes.2017.V2.web-dl.1080p.h264.aac-hdctv/The.Legend.of.Condor.Heroes.2017.E07.V2.web-dl.1080p.h264.aac-hdctv.mkv": 7,
	} {
		touch(t, lib.Root, rel) // a film's folder is listed to tell its versions
		it, err := l.resolveItem(ctx, lib, filepath.Join(lib.Root, filepath.FromSlash(rel)))
		if err != nil {
			t.Fatal(err)
		}
		if it.Type != model.TypeEpisode || it.IndexAired == nil || *it.IndexAired != want {
			t.Errorf("%s: %s %v, want episode %d", rel, it.Type, deref(it.IndexAired), want)
		}
	}
	for _, rel := range []string{
		"300 (2006)/300.mkv",
		"Film (2017)/Film (2017).mkv",
		"Other Film (2018)/Other.Film.2018.1080p.BluRay.x264-GRP.mkv",
		"Third Film (2019)/[Group] Third Film (2019) [1080p].mkv",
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

// A special named so in a season's folder ("Season 01/Show - S00E01 - Special.mkv") was
// put in that season by its folder, as S01E01: the pilot's identity, so the special became
// a "version" of the pilot. A name that says season 0 now wins over the folder (Jellyfin
// takes a file name's season over its folder's); any other season stays the folder's.
func TestSpecialInASeasonFolder(t *testing.T) {
	l, _, lib, ctx := testLibrary(t)
	resolve := func(rel string) *model.Item {
		t.Helper()
		it, err := l.resolveItem(ctx, lib, filepath.Join(lib.Root, filepath.FromSlash(rel)))
		if err != nil {
			t.Fatal(err)
		}
		return it
	}
	pilot := resolve("Show/Season 01/Show - S01E01 - Pilot.mkv")
	special := resolve("Show/Season 01/Show - S00E01 - Special.mkv")
	if pilot.GUID == special.GUID {
		t.Fatalf("the special is the pilot: %s", pilot.GUID)
	}
	if special.SeasonAired == nil || *special.SeasonAired != 0 {
		t.Errorf("special in season %v", deref(special.SeasonAired))
	}
	if it := resolve("Show/Season 02/Show - S01E05.mkv"); it.SeasonAired == nil || *it.SeasonAired != 2 {
		t.Errorf("another season's number in a season's folder: season %v, want the folder's 2", deref(it.SeasonAired))
	}
	if it := resolve("Show/Specials/Show - S00E02.mkv"); it.SeasonAired == nil || *it.SeasonAired != 0 {
		t.Errorf("special in Specials: season %v", deref(it.SeasonAired))
	}
}
