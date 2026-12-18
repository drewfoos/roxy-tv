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
