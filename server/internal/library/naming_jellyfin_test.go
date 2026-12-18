package library

import (
	"fmt"
	"path/filepath"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// The episode names Jellyfin's own tests pin (EpisodeNumberTests, SeasonNumberTests,
// MultiEpisodeTests, EpisodeNumberWithoutSeasonTests, AbsoluteEpisodeNumberTests; many of
// them Emby's), each read by Roxy's whole resolver in a series library with no arr app's
// numbers: its season, episode or last episode is what Jellyfin reads. Before the audit of
// 2026-12-18 about a quarter of them came out otherwise.
//
// Read otherwise on purpose, and so not here: "2009x03" (a season of four digits before
// an x: widths such as 1920x800 and 2048x858 would read as one), leading ranges
// ("02-04 - blah", left to the loose parser, which reads the first number), "seriesname
// 05" and "One Piece 1001" under a show of another name (Roxy reads "<name> <number>" only
// for the show's own name), "The Simpsons - 02 Ep Name" (a free title after the number is
// left to the arr app's numbers), a loosely numbered file at the library's root (a show of
// its own), "Case Closed (1996-2007)" (every episode is in a season, 1 when nothing says).
func TestJellyfinsEpisodeNames(t *testing.T) {
	l, _, lib, ctx := testLibrary(t)
	for _, c := range []struct{ rel, what, want string }{
		{"Watchmen (2019)/Watchmen 1x03 [WEBDL-720p][EAC3 5.1][h264][-TBS] - She Was Killed by Space Junk.mkv", "episode", "3"},
		{"The Daily Show/The Daily Show 25x22 - [WEBDL-720p][AAC 2.0][x264] Noah Baumbach-TBS.mkv", "episode", "22"},
		{"Castle Rock 2x01 Que el rio siga su curso [WEB-DL HULU 1080p h264 Dual DD5.1 Subs].mkv", "episode", "1"},
		{"After Life 1x06 Episodio 6 [WEB-DL NF 1080p h264 Dual DD 5.1 Sub].mkv", "episode", "6"},
		{"Show/Season 02/S02E03 blah.avi", "episode", "3"},
		{"Show/Season 2/02x03 - 02x04 - 02x15 - Ep Name.mp4", "episode", "3"},
		{"Show/Season 02/02x03 - x04 - x15 - Ep Name.mp4", "episode", "3"},
		{"Show/Season 1/01x02 blah.avi", "episode", "2"},
		{"Show/Season 1/S01x02 blah.avi", "episode", "2"},
		{"Show/Season 1/S01E02 blah.avi", "episode", "2"},
		{"Show/Season 2/Elementary - 02x03-04-15 - Ep Name.mp4", "episode", "3"},
		{"Show/Season 1/S01xE02 blah.avi", "episode", "2"},
		{"Show/Season 1/seriesname S01E02 blah.avi", "episode", "2"},
		{"Show/Season 2/Episode - 16.avi", "episode", "16"},
		{"Show/Season 2/Episode 16.avi", "episode", "16"},
		{"Show/Season 2/Episode 16 - Some Title.avi", "episode", "16"},
		{"Show/Season 2/16 Some Title.avi", "episode", "16"},
		{"Show/Season 2/16 - 12 Some Title.avi", "episode", "16"},
		{"Show/Season 2/7 - 12 Angry Men.avi", "episode", "7"},
		{"Show/Season 1/seriesname 01x02 blah.avi", "episode", "2"},
		{"Show/Season 25/The Simpsons.S25E09.Steal this episode.mp4", "episode", "9"},
		{"Show/Season 1/seriesname S01x02 blah.avi", "episode", "2"},
		{"Show/Season 2/Elementary - 02x03 - 02x04 - 02x15 - Ep Name.mp4", "episode", "3"},
		{"Show/Season 1/seriesname S01xE02 blah.avi", "episode", "2"},
		{"Show/Season 02/Elementary - 02x03 - x04 - x15 - Ep Name.mp4", "episode", "3"},
		{"Show/Season 02/Elementary - 02x03x04x15 - Ep Name.mp4", "episode", "3"},
		{"Show/Season 2/02x03-04-15 - Ep Name.mp4", "episode", "3"},
		{"Show/Season 02/02x03-E15 - Ep Name.mp4", "episode", "3"},
		{"Show/Season 02/Elementary - 02x03-E15 - Ep Name.mp4", "episode", "3"},
		{"Show/Season 1/Elementary - S01E23-E24-E26 - The Woman.mp4", "episode", "23"},
		{"Show/Season 2009/S2009E23-E24-E26 - The Woman.mp4", "episode", "23"},
		{"Show/Season 2009/S2009x02 blah.avi", "episode", "2"},
		{"Show/Season 2009/S2009E02 blah.avi", "episode", "2"},
		{"Show/Season 2009/S2009xE02 blah.avi", "episode", "2"},
		{"Show/Season 2009/Elementary - S2009E23-E24-E26 - The Woman.mp4", "episode", "23"},
		{"Show/Season 2009/seriesname S2009xE02 blah.avi", "episode", "2"},
		{"Show/Season 2009/seriesname S2009E02 blah.avi", "episode", "2"},
		{"Show/Season 2009/seriesname S2009x02 blah.avi", "episode", "2"},
		{"Show/Season 1/02 - blah-02 a.avi", "episode", "2"},
		{"Show/Season 1/02 - blah.avi", "episode", "2"},
		{"Show/Season 2/02 - blah 14 blah.avi", "episode", "2"},
		{"Show/Season 2/02.avi", "episode", "2"},
		{"Show/Season 2/2. Infestation.avi", "episode", "2"},
		{"The Wonder Years/The.Wonder.Years.S04.PDTV.x264-JCH/The Wonder Years s04e07 Christmas Party NTSC PDTV.avi", "episode", "7"},
		{"Running Man/Running Man S2017E368.mkv", "episode", "368"},
		{"Show/Season 2/[HorribleSubs] Hunter X Hunter - 136 [720p].mkv", "episode", "136"},
		{"Log Horizon 2/[HorribleSubs] Log Horizon 2 - 03 [720p].mkv", "episode", "3"},
		{"[BBT-RMX] Ranma ½ - 154 [50AC421A].mkv", "episode", "154"},
		{"Show/Season 2/Episode 21 - 94 Meetings.mp4", "episode", "21"},
		{"The.Legend.of.Condor.Heroes.2017.V2.web-dl.1080p.h264.aac-hdctv/The.Legend.of.Condor.Heroes.2017.E07.V2.web-dl.1080p.h264.aac-hdctv.mkv", "episode", "7"},
		{"Show/Season 3/The Series Season 3 Episode 9 - The title.avi", "episode", "9"},
		{"Show/Season 3/The Series S3 E9 - The title.avi", "episode", "9"},
		{"Show/Season 3/S003 E009.avi", "episode", "9"},
		{"Show/Season 3/Season 3 Episode 9.avi", "episode", "9"},
		{"Show/Season 2/Hunter X Hunter - 101.mkv", "episode", "101"},
		{"Show/Season 1/Show Name - 1234 [720p].mkv", "episode", "1234"},
		{"The Simpsons/12.avi", "episode", "12"},
		{"The Simpsons/The Simpsons 12.avi", "episode", "12"},
		{"The Simpsons/The Simpsons 82.avi", "episode", "82"},
		{"The Simpsons/The Simpsons 112.avi", "episode", "112"},
		{"The Simpsons/Foo_ep_02.avi", "episode", "2"},
		{"The Simpsons/The Simpsons 889.avi", "episode", "889"},
		{"The Simpsons/The Simpsons 101.avi", "episode", "101"},
		{"The Simpsons/The Simpsons.S25E08.Steal this episode.mp4", "episode", "8"},
		{"The Simpsons/The Simpsons - 02 - Ep Name.avi", "episode", "2"},
		{"The Simpsons/02.avi", "episode", "2"},
		{"The Simpsons/02 - Ep Name.avi", "episode", "2"},
		{"The Simpsons/02-Ep Name.avi", "episode", "2"},
		{"The Simpsons/02.EpName.avi", "episode", "2"},
		{"The Simpsons/The Simpsons - 02.avi", "episode", "2"},
		{"GJ Club (2013)/GJ Club - 07.mkv", "episode", "7"},
		{"Show/Season 1/4x01 – 20 Hours in America (1).mkv", "end", "-"},
		{"Show/Season 1/01x02 blah.avi", "end", "-"},
		{"Show/Season 1/S01x02 blah.avi", "end", "-"},
		{"Show/Season 1/S01E02 blah.avi", "end", "-"},
		{"Show/Season 1/S01xE02 blah.avi", "end", "-"},
		{"Show/Season 1/seriesname 01x02 blah.avi", "end", "-"},
		{"Show/Season 1/seriesname S01x02 blah.avi", "end", "-"},
		{"Show/Season 1/seriesname S01E02 blah.avi", "end", "-"},
		{"Show/Season 1/seriesname S01xE02 blah.avi", "end", "-"},
		{"Show/Season 2/02x03 - 04 Ep Name.mp4", "end", "-"},
		{"Show/Season 2/My show name 02x03 - 04 Ep Name.mp4", "end", "-"},
		{"Show/Season 2/Elementary - 02x03 - 02x04 - 02x15 - Ep Name.mp4", "end", "15"},
		{"Show/Season 2/02x03 - 02x04 - 02x15 - Ep Name.mp4", "end", "15"},
		{"Show/Season 2/02x03-04-15 - Ep Name.mp4", "end", "15"},
		{"Show/Season 2/Elementary - 02x03-04-15 - Ep Name.mp4", "end", "15"},
		{"Show/Season 02/02x03-E15 - Ep Name.mp4", "end", "15"},
		{"Show/Season 02/Elementary - 02x03-E15 - Ep Name.mp4", "end", "15"},
		{"Show/Season 02/02x03 - x04 - x15 - Ep Name.mp4", "end", "15"},
		{"Show/Season 02/Elementary - 02x03 - x04 - x15 - Ep Name.mp4", "end", "15"},
		{"Show/Season 02/02x03x04x15 - Ep Name.mp4", "end", "15"},
		{"Show/Season 02/Elementary - 02x03x04x15 - Ep Name.mp4", "end", "15"},
		{"Show/Season 1/Elementary - S01E23-E24-E26 - The Woman.mp4", "end", "26"},
		{"Show/Season 1/S01E23-E24-E26 - The Woman.mp4", "end", "26"},
		{"Show/Season 2009/S2009x02 blah.avi", "end", "-"},
		{"Show/Season 2009/S2009E02 blah.avi", "end", "-"},
		{"Show/Season 2009/S2009xE02 blah.avi", "end", "-"},
		{"Show/Season 2009/seriesname S2009x02 blah.avi", "end", "-"},
		{"Show/Season 2009/seriesname S2009E02 blah.avi", "end", "-"},
		{"Show/Season 2009/seriesname S2009xE02 blah.avi", "end", "-"},
		{"Show/Season 2009/Elementary - S2009E23-E24-E26 - The Woman.mp4", "end", "26"},
		{"Show/Season 2009/S2009E23-E24-E26 - The Woman.mp4", "end", "26"},
		{"Show/Season 1/02 - blah.avi", "end", "-"},
		{"Show/Season 2/02 - blah 14 blah.avi", "end", "-"},
		{"Show/Season 1/02 - blah-02 a.avi", "end", "-"},
		{"Show/Season 2/02.avi", "end", "-"},
		{"Show/Season 2 /[HorribleSubs] Hunter X Hunter - 136[720p].mkv", "end", "-"},
		{"Show/Season 1/series-s09e14-1080p.mkv", "end", "-"},
		{"Show/Season 1/series-s09e14-720p.mkv", "end", "-"},
		{"Show/Season 1/series-s09e14-720i.mkv", "end", "-"},
		{"Show/Season 1/MOONLIGHTING_s01e01-e04.mkv", "end", "4"},
		{"Show/Season 1/MOONLIGHTING_s01e01-e04", "end", "4"},
		{"Show/Season 1/S01E01 The 6-10 to Lubbock [WEBRip-1080p][AV1 Opus].mkv", "end", "-"},
		{"Show/Season 5/S05E23 11-59 [HDTV-1080p][x265 AC3].mkv", "end", "-"},
		{"Show/Season 5/S05E23 11-59 [HDTV-1080p][HEVC AC3].mkv", "end", "-"},
		{"Show/Season 1/S01E01 1-23-45 [Bluray-1080p][AV1 Opus].mkv", "end", "-"},
		{"Show/Season 03/Star Trek Enterprise (2001) - S03E21 - E2 (1080p BluRay x265).mkv", "end", "-"},
		{"Show/Season 02/Series Name (2001) - S02E10 - E5 [WEBRip-1080p].mkv", "end", "-"},
		{"The Daily Show/The Daily Show 25x22 - [WEBDL-720p][AAC 2.0][x264] Noah Baumbach-TBS.mkv", "season", "25"},
		{"Show/Season 02/S02E03 blah.avi", "season", "2"},
		{"Show/Season 1/seriesname S01x02 blah.avi", "season", "1"},
		{"Show/Season 1/S01x02 blah.avi", "season", "1"},
		{"Show/Season 1/seriesname S01xE02 blah.avi", "season", "1"},
		{"Show/Season 1/01x02 blah.avi", "season", "1"},
		{"Show/Season 1/S01E02 blah.avi", "season", "1"},
		{"Show/Season 1/S01xE02 blah.avi", "season", "1"},
		{"Show/Season 1/seriesname 01x02 blah.avi", "season", "1"},
		{"Show/Season 1/seriesname S01E02 blah.avi", "season", "1"},
		{"Show/Season 2/Elementary - 02x03 - 02x04 - 02x15 - Ep Name.mp4", "season", "2"},
		{"Show/Season 2/02x03 - 02x04 - 02x15 - Ep Name.mp4", "season", "2"},
		{"Show/Season 2/02x03-04-15 - Ep Name.mp4", "season", "2"},
		{"Show/Season 2/Elementary - 02x03-04-15 - Ep Name.mp4", "season", "2"},
		{"Show/Season 02/02x03-E15 - Ep Name.mp4", "season", "2"},
		{"Show/Season 02/Elementary - 02x03-E15 - Ep Name.mp4", "season", "2"},
		{"Show/Season 02/02x03 - x04 - x15 - Ep Name.mp4", "season", "2"},
		{"Show/Season 02/Elementary - 02x03 - x04 - x15 - Ep Name.mp4", "season", "2"},
		{"Show/Season 02/02x03x04x15 - Ep Name.mp4", "season", "2"},
		{"Show/Season 02/Elementary - 02x03x04x15 - Ep Name.mp4", "season", "2"},
		{"Show/Season 1/Elementary - S01E23-E24-E26 - The Woman.mp4", "season", "1"},
		{"Show/Season 1/S01E23-E24-E26 - The Woman.mp4", "season", "1"},
		{"Show/Season 25/The Simpsons.S25E09.Steal this episode.mp4", "season", "25"},
		{"The Simpsons/The Simpsons.S25E09.Steal this episode.mp4", "season", "25"},
		{"2016/Season s2016e1.mp4", "season", "2016"},
		{"Show/Season 2009/S2009x02 blah.avi", "season", "2009"},
		{"Show/Season 2009/S2009E02 blah.avi", "season", "2009"},
		{"Show/Season 2009/S2009xE02 blah.avi", "season", "2009"},
		{"Show/Season 2009/seriesname S2009x02 blah.avi", "season", "2009"},
		{"Show/Season 2009/seriesname S2009E02 blah.avi", "season", "2009"},
		{"Show/Season 2009/Elementary - S2009E23-E24-E26 - The Woman.mp4", "season", "2009"},
		{"Show/Season 2009/S2009E23-E24-E26 - The Woman.mp4", "season", "2009"},
		{"Series/1-12 - The Woman.mp4", "season", "1"},
		{"Running Man/Running Man S2017E368.mkv", "season", "2017"},
	} {
		touch(t, lib.Root, c.rel) // a name read as a film has its folder listed
		it, err := l.resolveItem(ctx, lib, filepath.Join(lib.Root, filepath.FromSlash(c.rel)))
		if err != nil {
			t.Errorf("%s: %v", c.rel, err)
			continue
		}
		if it.Type != model.TypeEpisode {
			t.Errorf("%s: a %s, want an episode", c.rel, it.Type)
			continue
		}
		got := map[string]any{"season": deref(it.SeasonAired), "episode": deref(it.IndexAired), "end": deref(it.IndexAiredEnd)}[c.what]
		if fmt.Sprint(got) != c.want {
			t.Errorf("%s: %s %v, want %s", c.rel, c.what, got, c.want)
		}
	}
}
