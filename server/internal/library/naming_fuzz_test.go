package library

import (
	"testing"
	"time"
	"unicode/utf8"
)

// A file's or folder's name (it comes with a download) is read whatever it holds: no
// panic, and the numbers taken from it are what the name can say (a season of three
// digits or a year, an episode of four, a range that ends after it begins).
func FuzzParseNames(f *testing.F) {
	for _, s := range []string{"Show - S01E01-E03 - Title [Group].mkv", "Show 2x05x06.mkv", "[Group] Show - 012 [1080p].mkv", "Show (2019)", "Season 02", "Film (2020) {tmdb-123}.mkv",
		"Show - S01E01a - Help Wanted.mkv", "Show.1x03b.mkv", "foo.S02E01S02E03.mkv", "Show.S01E05-2019.mkv", "The.Daily.Show.04.05.2024.Guest.mkv", "foo.Part.XIV.mkv",
		"[Grp] Show B (BD 1080p)", "Show (US) (Dual-Audio) (BD Remux)", "[Grp] Show - 01-02 [1080p].mkv", "[Grp] Show - 01 - 02 (BD).mkv",
		"[Grp] Show - OVA2 [1080p].mkv", "[Grp] Show - 12.5 [1080p].mkv", "[Grp] Show - NCED 2 [1080p].mkv", "Blade Runner (1982) {edition-Final Cut}.mkv",
		"Grey's Anatomy (2005) - s01e01 - pt2.avi", "Letters Film (2011) - part b.mkv", "Series Name S01E01 - Extended.mkv",
		"【Grp】Show - ０１ 【1080p】.mkv", "Show 第02話.mkv", "第十二期", "Ｓｅａｓｏｎ １"} {
		f.Add(s)
	}
	f.Fuzz(func(t *testing.T, name string) {
		p := ParseEpisodeFile(name)
		if p.Season != nil && (*p.Season < 0 || *p.Season > 999 && (*p.Season < 1900 || *p.Season > 2099)) {
			t.Fatalf("%q: season %d", name, *p.Season)
		}
		for _, n := range []*int{p.Episode, p.EpisodeEnd, p.Absolute} {
			if n != nil && (*n < 0 || *n > 9999) {
				t.Fatalf("%q: an episode number %d", name, *n)
			}
		}
		first := p.Episode // a range runs from the episode, or from an absolute number
		if first == nil {
			first = p.Absolute
		}
		if p.EpisodeEnd != nil && (first == nil || *p.EpisodeEnd <= *first || *p.EpisodeEnd-*first > MaxEpisodeRange) {
			t.Fatalf("%q: a range to %d from %v", name, *p.EpisodeEnd, first)
		}
		if p.SubEpisode != "" && (len(p.SubEpisode) != 1 || p.SubEpisode[0] < 'a' || p.SubEpisode[0] > 'i' || p.Episode == nil) {
			t.Fatalf("%q: a part %q of episode %v", name, p.SubEpisode, p.Episode)
		}
		for _, d := range AirDateReadings(name) {
			if _, err := time.Parse("2006-01-02", d); err != nil {
				t.Fatalf("%q: a date %q", name, d)
			}
		}
		if n, ok := partNumber(name); ok && (n < 1 || n > 99) {
			t.Fatalf("%q: part %d", name, n)
		}
		ParseMovieName(name)
		ParseSeriesDir(name)
		ParseSeasonDir(name)
		ParseWeakEpisode(name)
		looseSpecial(name)
		looseExtra(name)
		withoutEdition(name)
		episodeVersion(name)
		if n := cjkNumber(name); n < 0 || n > 20 {
			t.Fatalf("%q: a numeral of %d", name, n)
		}
		if folded := foldWidth(name); utf8.ValidString(name) && !utf8.ValidString(folded) {
			t.Fatalf("%q: folded into invalid text", name)
		}
		if partIndex(name) < 0 {
			t.Fatalf("%q: a part below 0", name)
		}
		if m := rePart.FindStringSubmatch(name); m != nil && (partIndex(m[2]) < 0 || partIndex(m[2]) > 99) {
			t.Fatalf("%q: part %d", name, partIndex(m[2]))
		}
	})
}
