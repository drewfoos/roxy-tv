package metadata

import (
	"image"
	"image/jpeg"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// The smaller .nfo and artwork tolerances of the Kodi audit of 2026-12-18 (library
// findings 3, 9, 10, 11 and 13).

// An .nfo is found under its name in any case, as artwork already was: "TVSHOW.NFO",
// "Movie.NFO" and an episode's "….NFO" were never read.
func TestNFONamesInAnyCase(t *testing.T) {
	f := newFixture(t, false)
	show := filepath.Join(f.lib.Root, "Show")
	writeFile(t, filepath.Join(show, "TVSHOW.NFO"), `<tvshow><title>Our Show</title></tvshow>`)
	f.nfoEpisode(filepath.Join(show, "Season 01"), "Show - S01E01.mkv", "e1", 1, 1)
	writeFile(t, filepath.Join(show, "Season 01", "Show - S01E01.NFO"), `<episodedetails><title>Our Pilot</title><season>1</season><episode>1</episode></episodedetails>`)
	if err := f.run(true); err != nil {
		t.Fatal(err)
	}
	it, _ := f.st.GetItem(f.ctx, f.series.ID)
	ep, _ := f.st.GetItem(f.ctx, "e1")
	if it.Title != "Our Show" || ep.Title != "Our Pilot" {
		t.Errorf("the show %q and its episode %q, want the .NFO files' titles", it.Title, ep.Title)
	}

	// A film's, and a name there as written wins over another case of it.
	dir := filepath.Join(f.lib.Root, "Film (2001)")
	writeFile(t, filepath.Join(dir, "Film (2001).mkv"), "x")
	writeFile(t, filepath.Join(dir, "Movie.NFO"), `<movie><title>Our Film</title></movie>`)
	names := nfoNames{}
	if got := names.find(filepath.Join(dir, "movie.nfo")); got != filepath.Join(dir, "Movie.NFO") {
		t.Errorf("movie.nfo found as %s", got)
	}
	writeFile(t, filepath.Join(dir, "movie.nfo"), `<movie><title>Exact</title></movie>`)
	if got := (nfoNames{}).find(filepath.Join(dir, "movie.nfo")); got != filepath.Join(dir, "movie.nfo") {
		t.Errorf("with both there, movie.nfo found as %s", got)
	}
}

// An .nfo date in another form is read as the day it is, or left out: "12/25/2019" was
// kept as it was, and its year read as 12 was laid over the provider's.
func TestAnNFODateThatIsNoDateIsLeftOut(t *testing.T) {
	for _, c := range []struct {
		premiered, want string
		year            int
	}{
		{"2019-03-01", "2019-03-01", 2019},
		{"2019-03-01 20:00:00", "2019-03-01", 2019},
		{"2019-3-1", "2019-03-01", 2019},
		{"2019/03/01", "2019-03-01", 2019},
		{"12/25/2019", "2019-12-25", 2019},
		{"04/05/2019", "2019-04-05", 2019}, // slashes: the US order
		{"25/12/2019", "2019-12-25", 2019}, // unless that is no date
		{"25-12-2019", "2019-12-25", 2019}, // Kodi's DD-MM-YYYY
		{"01.03.2019", "2019-03-01", 2019},
		{"2019", "", 2019},
		{"Christmas 2019", "", 0},
		{"12/25/19", "", 0},
		{"0012-25-20", "", 0},
	} {
		docs, err := decodeNFO([]byte("<movie><title>X</title><premiered>" + c.premiered + "</premiered></movie>"))
		if err != nil {
			t.Fatal(err)
		}
		m := docs[0].meta()
		year := 0
		if m.Year != nil {
			year = *m.Year
		}
		if m.Premiered != c.want || year != c.year {
			t.Errorf("%q: premiered %q, year %d; want %q, %d", c.premiered, m.Premiered, year, c.want, c.year)
		}
	}
	// <year> still wins.
	docs, _ := decodeNFO([]byte(`<movie><year>2018</year><premiered>12/25/2019</premiered></movie>`))
	if m := docs[0].meta(); m.Year == nil || *m.Year != 2018 {
		t.Errorf("<year> lost: %v", m.Year)
	}
}

// <rating max="100">85</rating> is 8.5 out of ten: the scale of <rating> is honoured as
// that of <ratings> was. It was no rating (anything over ten was left out), and a rating
// out of five read as out of ten.
func TestRatingMaxIsHonoured(t *testing.T) {
	for body, want := range map[string]float64{
		`<movie><rating max="100">85</rating></movie>`: 8.5,
		`<movie><rating max="5">4</rating></movie>`:    8,
		`<movie><rating max="10">7</rating></movie>`:   7,
		`<movie><rating>7.5</rating></movie>`:          7.5,
		`<movie><rating>85</rating></movie>`:           0,
	} {
		docs, err := decodeNFO([]byte(body))
		if err != nil {
			t.Fatal(err)
		}
		if got := docs[0].meta().CommunityRating; got < want-1e-9 || got > want+1e-9 {
			t.Errorf("%s: %v, want %v", body, got, want)
		}
	}
}

// Kodi 22 writes a multi-episode file's .nfo as one file an episode, "<file>-S01E01.nfo",
// "<file>-S01E02.nfo": they are read as the blocks of one .nfo are ("A / B", to episode
// 2). They were not read at all. One such file alone belongs to no multi-episode file.
func TestKodiPerEpisodeNFOsOfAMultiEpisodeFile(t *testing.T) {
	f := newFixture(t, false)
	season := filepath.Join(f.lib.Root, "Show", "Season 01")
	f.nfoEpisode(season, "Show - S01E01-E02.mkv", "e1", 1, 1)
	writeFile(t, filepath.Join(season, "Show - S01E01-E02-S01E02.nfo"), `<episodedetails><title>B</title><season>1</season><episode>2</episode></episodedetails>`)
	writeFile(t, filepath.Join(season, "Show - S01E01-E02-S01E01.nfo"), `<episodedetails><title>A</title><season>1</season><episode>1</episode></episodedetails>`)
	f.nfoEpisode(season, "Show - S01E03.mkv", "e3", 1, 3)
	writeFile(t, filepath.Join(season, "Show - S01E03-S01E04.nfo"), `<episodedetails><title>Not mine</title><season>1</season><episode>4</episode></episodedetails>`)
	f.tmdb.result = &Result{Provider: "tmdb", ID: "1", Title: "Show", ProviderIDs: map[string]string{"tmdb": "1"}}
	writeFile(t, filepath.Join(f.lib.Root, "Show", "tvshow.nfo"), `<tvshow><uniqueid type="tmdb">1</uniqueid></tvshow>`)
	if err := f.run(true); err != nil {
		t.Fatal(err)
	}
	ep, _ := f.st.GetItem(f.ctx, "e1")
	if ep.Title != "A / B" || ep.IndexAiredEnd == nil || *ep.IndexAiredEnd != 2 {
		end := 0
		if ep.IndexAiredEnd != nil {
			end = *ep.IndexAiredEnd
		}
		t.Errorf("the multi-episode file: %q to %d, want \"A / B\" to 2", ep.Title, end)
	}
	if e3, _ := f.st.GetItem(f.ctx, "e3"); e3.Title == "Not mine" || e3.IndexAiredEnd != nil {
		t.Errorf("another file's .nfo was read for S01E03: %q to %v", e3.Title, e3.IndexAiredEnd)
	}
}

// An episode .nfo's range is bounded as a name's is (library.MaxEpisodeRange).
func TestAnNFORangeIsBounded(t *testing.T) {
	f := newFixture(t, false)
	season := filepath.Join(f.lib.Root, "Show", "Season 01")
	f.nfoEpisode(season, "Show - S01E05.mkv", "e5", 1, 5)
	writeFile(t, filepath.Join(season, "Show - S01E05.nfo"), `<episodedetails><title>Five</title><season>1</season><episode>5</episode><episodenumberend>2019</episodenumberend></episodedetails>`)
	f.tmdb.result = &Result{Provider: "tmdb", ID: "1", Title: "Show", ProviderIDs: map[string]string{"tmdb": "1"}}
	writeFile(t, filepath.Join(f.lib.Root, "Show", "tvshow.nfo"), `<tvshow><uniqueid type="tmdb">1</uniqueid></tvshow>`)
	if err := f.run(true); err != nil {
		t.Fatal(err)
	}
	if ep, _ := f.st.GetItem(f.ctx, "e5"); ep.IndexAiredEnd != nil {
		t.Errorf("an .nfo's episode 5 to 2019 was kept: to %d", *ep.IndexAiredEnd)
	}
}

// A folder.jpg is a poster only when shaped as one (narrower than 4:5, Kodi's rule): a wide
// one (a banner, a still) is passed over for the next name, and with none the provider's
// poster stays. It was the poster whatever its shape.
func TestAWideFolderJpgIsNoPoster(t *testing.T) {
	picture := func(path string, w, h int) {
		t.Helper()
		if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
			t.Fatal(err)
		}
		fh, err := os.Create(path)
		if err != nil {
			t.Fatal(err)
		}
		defer fh.Close()
		if err := jpeg.Encode(fh, image.NewRGBA(image.Rect(0, 0, w, h)), nil); err != nil {
			t.Fatal(err)
		}
	}
	base := t.TempDir()
	name := func(src string) string {
		if src == "" {
			return ""
		}
		return filepath.Base(strings.TrimPrefix(src[:strings.LastIndex(src, "#")], "file://"))
	}
	wide, tall, both := filepath.Join(base, "wide"), filepath.Join(base, "tall"), filepath.Join(base, "both")
	picture(filepath.Join(wide, "folder.jpg"), 400, 100)
	picture(filepath.Join(tall, "folder.jpg"), 200, 300)
	picture(filepath.Join(both, "folder.jpg"), 300, 300)
	picture(filepath.Join(both, "cover.jpg"), 200, 300)
	for dir, want := range map[string]string{wide: "", tall: "folder.jpg", both: "cover.jpg"} {
		if got := name(posterOf(dir, "poster", "folder", "cover")); got != want {
			t.Errorf("%s: the poster is %q, want %q", filepath.Base(dir), got, want)
		}
	}
}
