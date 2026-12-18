package library

import "testing"

// episodeShape is what a file name says: season, episode, last episode, absolute number
// ("-" for none), as fmtP writes them.
type episodeShape struct{ season, ep, end, abs string }

func shapeOf(name string) episodeShape {
	p := ParseEpisodeFile(name)
	return episodeShape{fmtP(p.Season), fmtP(p.Episode), fmtP(p.EpisodeEnd), fmtP(p.Absolute)}
}

func checkShapes(t *testing.T, cases map[string]episodeShape) {
	t.Helper()
	for name, want := range cases {
		if got := shapeOf(name); got != want {
			t.Errorf("%q: S%s E%s end %s abs %s, want S%s E%s end %s abs %s", name, got.season, got.ep, got.end, got.abs, want.season, want.ep, want.end, want.abs)
		}
	}
}

// An underscore beside SxxExx: "_" is a letter to a regexp's \b, so the main parser saw no
// SxxExx in "Show_S01E02_720p" and "MOONLIGHTING_s01e01-e04" came out as episode 4 (the
// loose "-e04"). Jellyfin's own cases (Emby's tests) and the batch shape Roxy already reads
// with "_-_".
func TestEpisodeNumbersBesideUnderscores(t *testing.T) {
	checkShapes(t, map[string]episodeShape{
		"anything_s01e02.mp4":                                   {"1", "2", "-", "-"},
		"anything_s1e2.mp4":                                     {"1", "2", "-", "-"},
		"the_simpsons-s02e01_18536.mp4":                         {"2", "1", "-", "-"},
		"LA X, Pt. 1_s06e32.mp4":                                {"6", "32", "-", "-"},
		"MOONLIGHTING_s01e01-e04.mkv":                           {"1", "1", "4", "-"},
		"Show_S01E02_720p.mkv":                                  {"1", "2", "-", "-"},
		"show_s01e02.mkv":                                       {"1", "2", "-", "-"},
		"Show.S01E02_v2.mkv":                                    {"1", "2", "-", "-"},
		"Show S01E03_1080p.mkv":                                 {"1", "3", "-", "-"},
		"Show - S01E05v2_[1080p].mkv":                           {"1", "5", "-", "-"},
		"Show - S01E01-E02_[1080p].mkv":                         {"1", "1", "2", "-"},
		"番組S01E04.mkv":                                          {"1", "4", "-", "-"}, // as before: a letter of another script is no word to \b either
		"[DB]Show_-_S01E03_(Dual Audio_10bit_BD1080p_x265).mkv": {"1", "3", "-", "-"},
		// Still not an episode: SxxExx glued inside a word.
		"ShowS01E02.mkv":   {"-", "-", "-", "-"},
		"Show.S01E02x.mkv": {"-", "-", "-", "-"},
	})
	if got := ParseEpisodeFile("the_simpsons-s02e01_18536.mp4").CleanTitle; got != "the_simpsons" {
		t.Errorf("clean title %q", got)
	}
	// The token ends before the guard after it, so " - 001 - " after it is still the absolute number.
	if p := ParseEpisodeFile("Show (2020) - S01E01 - 001 - Pilot [x].mkv"); p.Absolute == nil || *p.Absolute != 1 {
		t.Errorf("absolute after SxxExx: %+v", p)
	}
}

// SxxExx written with a space, a dot or an x between its parts: "S3 E9" read nothing (or
// only E09 through the loose "E01" rule, its season left to the folder), "S01x02" and
// "S01xE02" nothing. Jellyfin reads them all (Kodi's rule and #9341).
func TestSeasonAndEpisodeApart(t *testing.T) {
	checkShapes(t, map[string]episodeShape{
		"The Series S3 E9 - The title.avi": {"3", "9", "-", "-"},
		"S003 E009.avi":                    {"3", "9", "-", "-"},
		"Show S03 E09 1080p.mkv":           {"3", "9", "-", "-"},
		"S01x02 blah.avi":                  {"1", "2", "-", "-"},
		"S01xE02 blah.avi":                 {"1", "2", "-", "-"},
		"seriesname S01xE02 blah.avi":      {"1", "2", "-", "-"},
		"anything_s01.e02.mp4":             {"1", "2", "-", "-"},
		"Show.S01.E05.1080p.WEB.mkv":       {"1", "5", "-", "-"},
		"Show - S01 - E05 - Title.mkv":     {"1", "5", "-", "-"},
		"Show S01 E01-E02.mkv":             {"1", "1", "2", "-"},
		// Not these: a season before a dash and a bare number, or words after the season.
		"[SubsPlease] Mob Psycho 100 S2 - 01 (1080p).mkv": {"2", "1", "-", "-"}, // the "S2 - 01" rule, as before
		"Show S02 Extras.mkv":                             {"-", "-", "-", "-"},
		"Show S2 Episode 5.mkv":                           {"-", "5", "-", "-"}, // "Episode 5", as before
		"Show S01 Ep 3 Part.mkv":                          {"-", "-", "-", "-"},
	})
}

// Seasons numbered by their year, as TVDB and Sonarr number some variety, talk and
// wrestling shows: "S2017E368" gave nothing, and "S2009E23-E24-E26" episode 24 of season
// 1 (the loose "-E24"). A four-digit season is a year from 1900 to 2099, so a resolution
// or a code is still not one. Jellyfin's cases (Emby's tests and #7741).
func TestSeasonsNumberedByYear(t *testing.T) {
	checkShapes(t, map[string]episodeShape{
		"Running Man S2017E368.mkv":                      {"2017", "368", "-", "-"},
		"S2009E23-E24-E26 - The Woman.mp4":               {"2009", "23", "26", "-"},
		"Elementary - S2009E23-E24-E26 - The Woman.mp4":  {"2009", "23", "26", "-"},
		"seriesname S2009E02 blah.avi":                   {"2009", "2", "-", "-"},
		"S2009xE02 blah.avi":                             {"2009", "2", "-", "-"},
		"WWE Raw - S2024E10 - Episode Title [1080p].mkv": {"2024", "10", "-", "-"},
		"Show - Season 2009 Episode 4.mkv":               {"2009", "4", "-", "-"},
		// Not a season: four digits that are no year.
		"Show S2160E01.mkv": {"-", "-", "-", "-"},
		"Show S1234E12.mkv": {"-", "-", "-", "-"},
	})
	// The loose rules never take the second episode of an SxxExx they could not read.
	for _, stem := range []string{"Show S1234E12-E13", "Show S2160E01-E02", "Show.S999E1000.E05"} {
		if n, ok := ParseWeakEpisode(stem); ok {
			t.Errorf("%q read as episode %d", stem, n)
		}
	}
	for dir, want := range map[string]int{"Season 2009": 2009, "Staffel 2010": 2010, "Season 2009 (Spring)": 2009} {
		if n, ok := ParseSeasonDir(dir); !ok || n != want {
			t.Errorf("%q: %d %v, want %d", dir, n, ok, want)
		}
	}
	for _, dir := range []string{"2009", "Season 2160", "Season 1080"} {
		if n, ok := ParseSeasonDir(dir); ok {
			t.Errorf("%q read as season %d", dir, n)
		}
	}
}

// More episodes after an NxM, with spaces or bare numbers ("02x03 - 02x04 - 02x15",
// "02x03-04-15", "02x03-E15", "02x03 - x04 - x15"), and Sonarr's "Duplicate" style
// ("S01E01.S01E02"): the file is one item from its first episode to its last. Only
// "02x03x04x15" and "02x03-02x04" were read. Jellyfin's cases (Emby's tests).
func TestMoreEpisodesInOneFile(t *testing.T) {
	checkShapes(t, map[string]episodeShape{
		"Elementary - 02x03 - 02x04 - 02x15 - Ep Name.mp4":  {"2", "3", "15", "-"},
		"02x03 - 02x04 - 02x15 - Ep Name.mp4":               {"2", "3", "15", "-"},
		"02x03-04-15 - Ep Name.mp4":                         {"2", "3", "15", "-"},
		"Elementary - 02x03-04-15 - Ep Name.mp4":            {"2", "3", "15", "-"},
		"02x03-E15 - Ep Name.mp4":                           {"2", "3", "15", "-"},
		"Elementary - 02x03-E15 - Ep Name.mp4":              {"2", "3", "15", "-"},
		"02x03 - x04 - x15 - Ep Name.mp4":                   {"2", "3", "15", "-"},
		"Elementary - 02x03 - x04 - x15 - Ep Name.mp4":      {"2", "3", "15", "-"},
		"Elementary - 02x03x04x15 - Ep Name.mp4":            {"2", "3", "15", "-"}, // as before
		"Show.S01E01.S01E02.720p.WEB.mkv":                   {"1", "1", "2", "-"},
		"Show (2020) - S01E01 - S01E02 - Pilot [x].mkv":     {"1", "1", "2", "-"},
		"Show - S01E01 - S01E02 - S01E03 - 001 - Title.mkv": {"1", "1", "3", "1"},
		// Not more episodes: a title's number, a resolution, another season, an end before
		// the start.
		"Show 1x07 - 12 Angry Men.mkv":   {"1", "7", "-", "-"},
		"Show 1x01-1080p.mkv":            {"1", "1", "-", "-"},
		"Show 1x05-720p.mkv":             {"1", "5", "-", "-"},
		"Show - S01E01 - S02E01 - X.mkv": {"1", "1", "-", "-"},
		"Show - S01E05 - S01E03 - X.mkv": {"1", "5", "-", "-"},
		"Show - 2x05 - x03 - Title.mkv":  {"2", "5", "-", "-"},
	})
}

// "- 12 END": several fansub groups mark a show's last episode so, and the number was not
// read ("- 12 (END)" was). Only the words END and Final: a free title after the number
// ("- 100 Days") stays with the arr app's numbers. Jellyfin reads "blah - 01 blah"
// (Emby, 2014).
func TestLastEpisodeMarked(t *testing.T) {
	checkShapes(t, map[string]episodeShape{
		"[Group] Show - 12 END [1080p].mkv":    {"-", "-", "-", "12"},
		"Show - 12 Final [1080p].mkv":          {"-", "-", "-", "12"},
		"[Grp] Show - 24 FINAL (1080p).mkv":    {"-", "-", "-", "24"},
		"[Grp] Show - 12v2 END [1080p].mkv":    {"-", "-", "-", "12"},
		"Show - 12 END.mkv":                    {"-", "-", "-", "12"},
		"[Grp] Show - 12 (END) [1080p].mkv":    {"-", "-", "-", "12"}, // as before
		"Show - 100 Days [1080p].mkv":          {"-", "-", "-", "-"},
		"Show - 12 Endless Summer [1080p].mkv": {"-", "-", "-", "-"},
	})
	// Nor is the number with its version a title ("07v2" was one).
	for _, name := range []string{"[Group] Show - 12 END [1080p].mkv", "Show - 12 Final.mkv", "[Grp] Show - 07v2 [1080p].mkv"} {
		if got := FileEpisodeTitle(name); got != "" {
			t.Errorf("%q: title %q, want none", name, got)
		}
	}
}

// An IMDb id standing bare in a name, as Radarr's {ImdbId} writes it ("Film (2020)
// tt1234567"): only the bracketed forms were read, and the id stayed in the title.
// Jellyfin falls back to "tt" and 7 or 8 digits anywhere (PathExtensionsTests).
func TestBareImdbID(t *testing.T) {
	for name, want := range map[string]string{
		"Superman: Red Son - tt10985510":           "tt10985510",
		"Film (2020) tt1234567":                    "tt1234567",
		"Film.2020.tt1234567.1080p":                "tt1234567",
		"Film (2020) [imdbid-tt0000001] tt0000002": "tt0000001", // a bracketed id wins
		"Film att1234567":                          "",
		"Film tt123456":                            "",
		"Film tt123456789":                         "",
		"Film tt1234567b":                          "",
	} {
		if got := idTags(name)["imdb"]; got != want {
			t.Errorf("%q: imdb %q, want %q", name, got, want)
		}
	}
	for name, want := range map[string]string{
		"Superman: Red Son - tt10985510": "Superman: Red Son",
		"Film (2020) tt1234567":          "Film",
		"tt1234567 Film (2020)":          "Film",
	} {
		if got, _, ids := ParseMovieName(name); got != want || ids["imdb"] == "" {
			t.Errorf("%q: %q %v, want %q with its id", name, got, ids, want)
		}
	}
	if got, _, ids := ParseSeriesDir("Show (2019) tt7654321"); got != "Show" || ids["imdb"] != "tt7654321" {
		t.Errorf("show folder: %q %v", got, ids)
	}
}
