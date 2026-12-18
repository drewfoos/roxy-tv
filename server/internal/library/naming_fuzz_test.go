package library

import "testing"

// A file's or folder's name (it comes with a download) is read whatever it holds: no
// panic, and the numbers taken from it are what the name can say (a season of three
// digits or a year, an episode of four, a range that ends after it begins).
func FuzzParseNames(f *testing.F) {
	for _, s := range []string{"Show - S01E01-E03 - Title [Group].mkv", "Show 2x05x06.mkv", "[Group] Show - 012 [1080p].mkv", "Show (2019)", "Season 02", "Film (2020) {tmdb-123}.mkv"} {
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
		if p.EpisodeEnd != nil && (p.Episode == nil || *p.EpisodeEnd <= *p.Episode) {
			t.Fatalf("%q: a range to %d from %v", name, *p.EpisodeEnd, p.Episode)
		}
		ParseMovieName(name)
		ParseSeriesDir(name)
		ParseSeasonDir(name)
		ParseWeakEpisode(name)
	})
}
