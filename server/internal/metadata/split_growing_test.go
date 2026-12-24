package metadata

import (
	"context"
	"fmt"
	"image"
	"image/png"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

// oneLongSeason is The Apothecary Diaries on TMDB: one season of 72 where the folders (and
// Sonarr) have three of 24. Episode n is "T<n>", a week after the one before.
func (f *svcFixture) oneLongSeason() {
	f.tmdb.result = &Result{Provider: "tmdb", ID: "220542", Title: "Show", ProviderIDs: map[string]string{"tmdb": "220542"},
		Seasons: []SeasonInfo{{Number: 1, EpisodeCount: 72}}}
	f.tmdb.seasons[1] = weekly(1, 72, "2023-10-22", "T")
}

// arrives puts a season's folder and one real episode of it in the library, as an import does.
func (f *svcFixture) arrives(season, episode int) {
	f.t.Helper()
	sn, en := season, episode
	id := fmt.Sprintf("season%d", season)
	if se, _ := f.st.GetItem(f.ctx, id); se == nil {
		f.realSeason(season, 0)
	}
	f.upsert(&model.Item{ID: fmt.Sprintf("s%de%d", season, episode), GUID: fmt.Sprintf("%s:s%02de%04d", f.series.GUID, season, episode), LibraryID: f.lib.ID,
		Type: model.TypeEpisode, ParentID: &id, Title: fmt.Sprintf("Episode %d", episode), IndexAired: &en, SeasonAired: &sn})
}

func (f *svcFixture) wantTitles(when string, want map[[2]int]string) {
	f.t.Helper()
	got := f.layout()
	for at, title := range want {
		if e := got[at[0]][at[1]]; e.title != title {
			f.t.Errorf("%s: S%dE%d is %q, want %q", when, at[0], at[1], e.title, title)
		}
	}
}

// The Apothecary Diaries (Drew's phone, 2026-12-24): sixty files came in over five hours in
// no order, S03E05 while S1 held a few and S2 sixteen. The seasons before it were counted by
// what lay on the disk just then, so S03E05 was named TMDB's 44th ("The Stronghold", 2025),
// and episodes that were there were listed again as "Not in your library". Sonarr knows how
// long each season is.
func TestASplitSeasonIsPlacedByTheLengthsSonarrKnows(t *testing.T) {
	f := newFixture(t, false)
	f.series.ProviderIDs = map[string]string{"tvdb": "431162"}
	f.upsert(f.series)
	f.oneLongSeason()
	sonarr := map[[2]int]string{}
	for i, e := range weekly(1, 72, "2023-10-22", "").Episodes {
		sonarr[[2]int{i/24 + 1, i%24 + 1}] = e.AirDate
	}
	f.svc.UseEpisodeAirDates(func(context.Context, int) (map[[2]int]string, error) { return sonarr, nil })
	for n := 61; n <= 72; n++ { // not out yet: TMDB has no titles for them
		f.tmdb.seasons[1].Episodes[n-1].Title = fmt.Sprintf("Episode %d", n)
	}
	f.arrives(1, 1)
	f.arrives(1, 3)
	f.arrives(3, 5) // nothing of S2 yet
	if err := f.run(false); err != nil {
		t.Fatal(err)
	}
	f.wantTitles("S1 and S2 still coming in", map[[2]int]string{{1, 1}: "T1", {1, 3}: "T3", {3, 5}: "T53"})
	got := f.layout()
	if e := got[2][24]; e.title != "T48" || !e.virtual {
		t.Errorf("S2E24, not here yet: %+v, want T48 as missing", e)
	}
	if e := got[3][6]; e.title != "T54" || !e.virtual {
		t.Errorf("S3E6, not here yet: %+v, want T54 as missing", e)
	}
	if e := got[3][13]; e.title != "Episode 13" || !e.virtual {
		t.Errorf("S3E13, no title yet: %+v, want Episode 13 as missing", e)
	}
	if n := len(got[1]); n != 24 {
		t.Errorf("S1 lists %d episodes, want 24", n)
	}
}

// Without Sonarr the lengths are only what the files say, and those grow while a library
// fills: when a season turns out to begin elsewhere, its episodes are named again, not only
// the ones that just came (they kept their wrong names until the weekly refresh).
func TestASplitSeasonIsNamedAgainWhenItsPlaceMoves(t *testing.T) {
	f := newFixture(t, false)
	f.oneLongSeason()
	f.realSeason(1, 23)
	f.realSeason(2, 16)
	f.realSeason(3, 5)
	if err := f.run(false); err != nil {
		t.Fatal(err)
	}
	f.wantTitles("S1 of 23, S2 of 16", map[[2]int]string{{2, 1}: "T24", {3, 1}: "T40", {3, 5}: "T44"})
	time.Sleep(5 * time.Millisecond) // an episode's arrival is dated to the millisecond
	f.arrives(1, 24)
	for e := 17; e <= 24; e++ {
		f.arrives(2, e)
	}
	if err := f.run(false); err != nil {
		t.Fatal(err)
	}
	f.wantTitles("all of S1 and S2", map[[2]int]string{{1, 23}: "T23", {1, 24}: "T24", {2, 1}: "T25", {2, 24}: "T48", {3, 1}: "T49", {3, 5}: "T53", {3, 6}: "T54"})
	// Nothing moved since: one more file asks for that one alone.
	if _, err := f.st.DB().ExecContext(f.ctx, `UPDATE items SET title = 'by hand' WHERE id = 's3e1'`); err != nil {
		t.Fatal(err)
	}
	time.Sleep(5 * time.Millisecond)
	f.arrives(3, 6)
	if err := f.run(false); err != nil {
		t.Fatal(err)
	}
	f.wantTitles("one more", map[[2]int]string{{3, 1}: "by hand", {3, 6}: "T54"})
}

// An episode months from airing has no description and no still at the provider. Placed wrong
// it had those of an episode that is out, and with its place put right it kept them: nothing
// came to be written over them (The Apothecary Diaries S03E13 with E04's, 2026-12-24).
func TestAnEpisodeWithNoWordsOfItsOwnDoesNotKeepAnothers(t *testing.T) {
	pic := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) { _ = png.Encode(w, image.NewGray(image.Rect(0, 0, 4, 4))) }))
	defer pic.Close()
	f := artFixture(t)
	f.svc.images = pic.Client()
	f.oneLongSeason()
	eps := f.tmdb.seasons[1].Episodes
	for n := 1; n <= 60; n++ {
		eps[n-1].Overview, eps[n-1].Thumb = fmt.Sprintf("About %d.", n), fmt.Sprintf("%s/%d.png", pic.URL, n)
	}
	for n := 61; n <= 72; n++ {
		eps[n-1].Title = fmt.Sprintf("Episode %d", n)
	}
	told := func(season, episode int) (string, string) {
		t.Helper()
		list, err := f.st.Children(f.ctx, fmt.Sprintf("season%d", season), model.TypeEpisode)
		if err != nil {
			t.Fatal(err)
		}
		for _, e := range list {
			if e.IndexAired != nil && *e.IndexAired == episode {
				img, err := f.st.GetItemImage(f.ctx, e.ID, "thumb")
				if err != nil {
					t.Fatal(err)
				}
				if img == nil {
					return e.Overview, ""
				}
				return e.Overview, strings.TrimPrefix(img.SourceURL, pic.URL)
			}
		}
		t.Fatalf("no S%dE%d", season, episode)
		return "", ""
	}
	check := func(when string, season, episode int, overview, still string) {
		t.Helper()
		if o, s := told(season, episode); o != overview || s != still {
			t.Errorf("%s: S%dE%d says %q with the still %q, want %q and %q", when, season, episode, o, s, overview, still)
		}
	}
	f.realSeason(1, 24)
	f.realSeason(2, 15)
	f.realSeason(3, 12)
	if err := f.run(false); err != nil {
		t.Fatal(err)
	}
	check("S2 of 15", 3, 13, "About 52.", "/52.png")
	time.Sleep(5 * time.Millisecond)
	for e := 16; e <= 24; e++ {
		f.arrives(2, e)
	}
	if err := f.run(false); err != nil {
		t.Fatal(err)
	}
	check("all of S2", 3, 4, "About 52.", "/52.png")
	check("all of S2", 3, 13, "", "")
	f.wantTitles("all of S2", map[[2]int]string{{3, 12}: "T60", {3, 13}: "Episode 13"})

	// Words that are no other episode's (the owner's own) stay, also beside a still that is one's,
	// and so do a still the owner chose and one that is no other episode's (a picture of the file).
	if _, err := f.st.DB().ExecContext(f.ctx, `UPDATE items SET overview = 'Mine.' WHERE index_aired IN (14, 15, 16) AND season_aired = 3`); err != nil {
		t.Fatal(err)
	}
	for ep, still := range map[int]struct {
		source string
		locked int
	}{14: {pic.URL + "/53.png", 0}, 15: {pic.URL + "/53.png", 1}, 16: {"frame://src", 0}} {
		if _, err := f.st.DB().ExecContext(f.ctx, `INSERT INTO item_images (item_id, type, path, source_url, fetched_at, locked)
			SELECT id, 'thumb', '/x.jpg', ?, '2026-12-24T00:00:00.000Z', ? FROM items WHERE index_aired = ? AND season_aired = 3`, still.source, still.locked, ep); err != nil {
			t.Fatal(err)
		}
	}
	// And a show left as the first build of this left it is looked at again by itself.
	if _, err := f.st.DB().ExecContext(f.ctx, `UPDATE items SET overview = 'About 52.' WHERE index_aired = 13 AND season_aired = 3`); err != nil {
		t.Fatal(err)
	}
	defer func(was time.Time) { episodesOnceSince = was }(episodesOnceSince)
	episodesOnceSince = time.Now().Add(time.Hour)
	if err := f.run(false); err != nil {
		t.Fatal(err)
	}
	check("after a start", 3, 13, "", "")
	check("after a start", 3, 14, "Mine.", "")
	check("after a start", 3, 15, "Mine.", "/53.png")
	check("after a start", 3, 16, "Mine.", "frame://src")
}

// A provider that gave no answer for the season leaves its episodes as they were: the next
// look names them again (the new place is not noted as done).
func TestASeasonThatMovedIsTriedAgainAfterAnOutage(t *testing.T) {
	f := newFixture(t, false)
	f.oneLongSeason()
	f.realSeason(1, 23)
	f.realSeason(2, 5)
	if err := f.run(false); err != nil {
		t.Fatal(err)
	}
	time.Sleep(5 * time.Millisecond)
	f.arrives(1, 24)
	f.tmdb.seasonErr = map[int]error{1: context.DeadlineExceeded}
	if err := f.run(false); err != nil {
		t.Fatal(err)
	}
	f.wantTitles("TMDB away", map[[2]int]string{{2, 1}: "T24"})
	f.tmdb.seasonErr = nil
	f.svc.failed = map[string]time.Time{}
	if err := f.run(false); err != nil {
		t.Fatal(err)
	}
	f.wantTitles("TMDB back", map[[2]int]string{{1, 24}: "T24", {2, 1}: "T25"})
}

// A library named before this was right is put right once by itself: an episode listed twice
// in one show is the sign of it.
func TestAShowWithAnEpisodeListedTwiceIsLookedUpAgain(t *testing.T) {
	f := newFixture(t, false)
	f.oneLongSeason()
	f.realSeason(1, 24)
	f.realSeason(2, 24)
	if err := f.run(false); err != nil {
		t.Fatal(err)
	}
	defer func(was time.Time) { episodesOnceSince = was }(episodesOnceSince)
	episodesOnceSince = time.Now().Add(-time.Hour)
	old := episodesOnceSince.Add(-time.Hour).UTC().Format("2006-01-02T15:04:05.000Z") // and not a week ago
	for _, q := range []string{
		`UPDATE items SET metadata_refreshed_at = '` + old + `'`,
		`UPDATE items SET title = (SELECT title FROM items WHERE id = 's1e24'), premiere_date = (SELECT premiere_date FROM items WHERE id = 's1e24') WHERE id = 's2e1'`,
	} {
		if _, err := f.st.DB().ExecContext(f.ctx, q); err != nil {
			t.Fatal(err)
		}
	}
	f.wantTitles("as an earlier version left it", map[[2]int]string{{1, 24}: "T24", {2, 1}: "T24"})
	if err := f.run(false); err != nil {
		t.Fatal(err)
	}
	f.wantTitles("after a start", map[[2]int]string{{1, 24}: "T24", {2, 1}: "T25"})
	asked := f.tmdb.matches
	if err := f.run(false); err != nil {
		t.Fatal(err)
	}
	if f.tmdb.matches != asked {
		t.Error("looked up again although it is right")
	}
	// Two episodes of one name on one day, as the provider has them: looked at once, not at
	// every start.
	f.tmdb.seasons[1].Episodes[4].Title, f.tmdb.seasons[1].Episodes[4].AirDate = "T4", f.tmdb.seasons[1].Episodes[3].AirDate
	if err := f.run(true); err != nil {
		t.Fatal(err)
	}
	f.wantTitles("a name used twice", map[[2]int]string{{1, 4}: "T4", {1, 5}: "T4"})
	asked = f.tmdb.matches
	if err := f.run(false); err != nil {
		t.Fatal(err)
	}
	if f.tmdb.matches != asked {
		t.Error("a show that has a name twice is looked up at every start")
	}
}

// My Hero Academia (Drew's library): Season 2's files are numbered on from Season 1's, "Show
// - 14.mkv" to "Show - 38.mkv". They get the right names, but episodes 1 to 13 of the season
// were listed beside them as not in the library: the very episodes 14 to 26 are.
func TestFilesNumberedOnFromTheSeasonBeforeAreNotListedAsMissing(t *testing.T) {
	f := newFixture(t, false)
	f.tmdb.result = &Result{Provider: "tmdb", ID: "65930", Title: "Show", ProviderIDs: map[string]string{"tmdb": "65930"},
		Seasons: []SeasonInfo{{Number: 1, EpisodeCount: 13}, {Number: 2, EpisodeCount: 25}}}
	f.tmdb.seasons[1] = weekly(1, 13, "2016-04-03", "A")
	f.tmdb.seasons[2] = weekly(2, 25, "2017-04-01", "B")
	f.realSeason(1, 13)
	f.realSeason(2, 0)
	abs := func(n int) {
		season, num, sn := "season2", n, 2
		f.upsert(&model.Item{ID: fmt.Sprintf("abs%d", n), GUID: fmt.Sprintf("%s:s02abs%04d", f.series.GUID, n), LibraryID: f.lib.ID, Type: model.TypeEpisode,
			ParentID: &season, Title: fmt.Sprintf("Episode %d", n), IndexAired: &num, IndexAbsolute: &num, SeasonAired: &sn})
	}
	for n := 14; n <= 38; n++ {
		if n != 16 { // B3 is really missing
			abs(n)
		}
	}
	check := func(when string, missing int) {
		t.Helper()
		got := f.layout()[2]
		if got[14].title != "B1" || got[38].title != "B25" {
			t.Errorf("%s: 14 is %q and 38 %q, want B1 and B25", when, got[14].title, got[38].title)
		}
		if _, v := countVirtual(got); v != missing || (missing == 1 && got[3].title != "B3") {
			t.Errorf("%s: %d listed as missing (%v), want %d", when, v, got, missing)
		}
	}
	if err := f.run(true); err != nil {
		t.Fatal(err)
	}
	check("first look", 1)
	time.Sleep(5 * time.Millisecond)
	abs(16)
	if err := f.run(false); err != nil { // only the new one is looked up: the others still count
		t.Fatal(err)
	}
	check("the last one came", 0)
}
