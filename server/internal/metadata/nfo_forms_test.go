package metadata

import (
	"os"
	"path/filepath"
	"reflect"
	"testing"
	"unicode/utf16"

	"github.com/roxy-media/roxy/server/internal/model"
)

func utf16Bytes(s string, little bool) []byte {
	units := utf16.Encode([]rune(s))
	out := make([]byte, 0, 2+2*len(units))
	if little {
		out = append(out, 0xFF, 0xFE)
	} else {
		out = append(out, 0xFE, 0xFF)
	}
	for _, u := range units {
		if little {
			out = append(out, byte(u), byte(u>>8))
		} else {
			out = append(out, byte(u>>8), byte(u))
		}
	}
	return out
}

// An .nfo in another encoding than UTF-8 is read: ISO-8859-1 and windows-1252 (as they
// declare), UTF-16 by its mark. Each was refused whole before ("encoding declared but
// Decoder.CharsetReader is nil", "invalid UTF-8"), and the title lost every field of it.
func TestNFOInOtherEncodingsIsRead(t *testing.T) {
	const title = "Amélie’s “Café”"
	latin1 := []byte("<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>\n<movie><title>Am\xe9lie</title><plot>Caf\xe9 cr\xe8me</plot></movie>")
	cp1252 := []byte("<?xml version=\"1.0\" encoding=\"windows-1252\"?>\n<movie><title>Am\xe9lie\x92s \x93Caf\xe9\x94</title></movie>")
	doc16 := "<?xml version=\"1.0\" encoding=\"UTF-16\"?>\n<movie><title>" + title + "</title></movie>"
	for _, c := range []struct {
		name  string
		bytes []byte
		want  string
	}{
		{"ISO-8859-1", latin1, "Amélie"},
		{"windows-1252", cp1252, title},
		{"UTF-16LE with its mark", utf16Bytes(doc16, true), title},
		{"UTF-16BE with its mark", utf16Bytes(doc16, false), title},
		{"UTF-8 with its mark", append([]byte{0xEF, 0xBB, 0xBF}, []byte("<?xml version=\"1.0\" encoding=\"utf-8\"?><movie><title>"+title+"</title></movie>")...), title},
	} {
		docs, err := decodeNFO(c.bytes)
		if err != nil || len(docs) != 1 {
			t.Errorf("%s: %v (%d documents)", c.name, err, len(docs))
			continue
		}
		if docs[0].Title != c.want {
			t.Errorf("%s: title %q, want %q", c.name, docs[0].Title, c.want)
		}
	}
	if docs, _ := decodeNFO(latin1); len(docs) == 1 && docs[0].Plot != "Café crème" {
		t.Errorf("ISO-8859-1 plot: %q", docs[0].Plot)
	}
}

// An .nfo that is only a provider's address (one of Kodi's two forms) names that id, and
// the address on the line after the XML (the other) names one the XML does not. A TMDB
// address counts only for what it is of: a film's for a film, a series' for a series.
func TestNFOAddressesNameIDs(t *testing.T) {
	dir := t.TempDir()
	read := func(body string) *nfoDoc {
		t.Helper()
		p := filepath.Join(dir, "x.nfo")
		if err := os.WriteFile(p, []byte(body), 0o644); err != nil {
			t.Fatal(err)
		}
		d, err := readNFO(p)
		if err != nil || d == nil {
			t.Fatalf("%q: %v %v", body, d, err)
		}
		return d
	}
	for _, c := range []struct {
		body string
		kind model.ItemType
		want map[string]string
	}{
		{"https://www.imdb.com/title/tt0245429/\n", model.TypeMovie, map[string]string{"imdb": "tt0245429"}},
		{"https://www.themoviedb.org/movie/129-spirited-away", model.TypeMovie, map[string]string{"tmdb": "129"}},
		{"https://www.themoviedb.org/movie/129-spirited-away", model.TypeSeries, map[string]string{}},
		{"https://www.themoviedb.org/tv/65844", model.TypeSeries, map[string]string{"tmdb": "65844"}},
		{"http://thetvdb.com/?tab=series&id=301311", model.TypeSeries, map[string]string{"tvdb": "301311"}},
		{"https://www.themoviedb.org/tv/65844\nhttps://www.imdb.com/title/tt5370118/", model.TypeSeries, map[string]string{"tmdb": "65844", "imdb": "tt5370118"}},
		// After the XML: what the XML does not name.
		{"<movie><title>Spirited Away</title></movie>\nhttps://www.themoviedb.org/movie/129", model.TypeMovie, map[string]string{"tmdb": "129"}},
		{"<movie><title>X</title><uniqueid type=\"tmdb\">5</uniqueid></movie>\nhttps://www.themoviedb.org/movie/129", model.TypeMovie, map[string]string{"tmdb": "5"}},
		// An address inside the XML is the XML's business, not an id.
		{"<movie><title>X</title><trailer>https://www.themoviedb.org/movie/77</trailer></movie>", model.TypeMovie, map[string]string{}},
	} {
		if got := read(c.body).ids(c.kind); !reflect.DeepEqual(got, c.want) {
			t.Errorf("%q as a %s: ids %v, want %v", c.body, c.kind, got, c.want)
		}
	}
	// Nothing that names anything is still nothing.
	p := filepath.Join(dir, "none.nfo")
	if err := os.WriteFile(p, []byte("just some words\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	if d, err := readNFO(p); err == nil {
		t.Errorf("words with no XML and no address were read as an .nfo: %+v", d)
	}
}

// Ratings as tools write them: a decimal comma, and Kodi 17's <ratings> with the default
// one first, brought to ten from its scale. A genre written "Action / Comedy" is two.
func TestNFORatingsAndGenresAsToolsWriteThem(t *testing.T) {
	for _, c := range []struct {
		body string
		want float64
	}{
		{`<movie><rating>7,5</rating></movie>`, 7.5},
		{`<movie><rating>8.1</rating></movie>`, 8.1},
		{`<movie><ratings><rating name="themoviedb" max="10"><value>6.1</value></rating><rating name="imdb" max="10" default="true"><value>7,8</value><votes>9</votes></rating></ratings></movie>`, 7.8},
		{`<movie><ratings><rating name="metacritic" max="100"><value>84</value></rating></ratings></movie>`, 8.4},
		{`<movie><rating>0</rating><ratings><rating name="imdb"><value>6</value></rating></ratings></movie>`, 6},
		{`<movie><rating>inf</rating></movie>`, 0},
	} {
		docs, err := decodeNFO([]byte(c.body))
		if err != nil {
			t.Fatal(err)
		}
		if got := docs[0].meta().CommunityRating; got < c.want-1e-9 || got > c.want+1e-9 {
			t.Errorf("%s: rating %v, want %v", c.body, got, c.want)
		}
	}
	docs, err := decodeNFO([]byte(`<movie><genre>Action / Comedy</genre><genre>Drama</genre><genre>comedy</genre></movie>`))
	if err != nil {
		t.Fatal(err)
	}
	if got := docs[0].meta().Genres; !reflect.DeepEqual(got, []string{"Action", "Comedy", "Drama"}) {
		t.Errorf("genres %q", got)
	}
}

// An id that is not of its provider's shape ("0", "-1", another provider's) is not an id:
// two films whose .nfo files both said tmdb "0" were taken for one.
func TestNFOIDsNotOfTheirProvidersShapeAreLeftOut(t *testing.T) {
	docs, err := decodeNFO([]byte(`<movie><uniqueid type="tmdb">0</uniqueid><uniqueid type="imdb">nm0000123</uniqueid><uniqueid type="tvdb">-4</uniqueid>
		<uniqueid type="anilist">abc</uniqueid><uniqueid type="mal">21</uniqueid><tmdbid>129</tmdbid><id>tt</id></movie>`))
	if err != nil {
		t.Fatal(err)
	}
	if got, want := docs[0].ids(model.TypeMovie), map[string]string{"mal": "21", "tmdb": "129"}; !reflect.DeepEqual(got, want) {
		t.Errorf("ids %v, want %v", got, want)
	}
}

// A multi-episode file's .nfo blocks are not always written in episode order: taken as
// written, E02 before E01 made the file episode 2 with no end, titled "B / A".
func TestNFOMultiEpisodeBlocksOutOfOrder(t *testing.T) {
	f := newFixture(t, false)
	show := filepath.Join(f.lib.Root, "Show")
	if err := os.MkdirAll(show, 0o755); err != nil {
		t.Fatal(err)
	}
	f.nfoEpisode(show, "Show - S01E01-E02.mkv", "a", 1, 1)
	writeFile(t, filepath.Join(show, "Show - S01E01-E02.nfo"), `<episodedetails><title>Part Two</title><season>1</season><episode>2</episode></episodedetails>
<episodedetails><title>Part One</title><season>1</season><episode>1</episode></episodedetails>`)
	if err := f.run(false); err != nil {
		t.Fatal(err)
	}
	a, _ := f.st.GetItem(f.ctx, "a")
	if a.Title != "Part One / Part Two" || a.IndexAired == nil || *a.IndexAired != 1 || a.IndexAiredEnd == nil || *a.IndexAiredEnd != 2 {
		t.Fatalf("blocks E02, E01: %q, episode %v to %v; want Part One / Part Two, 1 to 2", a.Title, a.IndexAired, a.IndexAiredEnd)
	}
}

// Age ratings as tools write them (interop audit 2026-12-20, META-3): Kodi's own scrapers
// put "Rated " before the rating, others a country or a list of countries' ratings. Each
// was shown in the age badge as written ("Rated PG-13"); the badge shows the rating.
func TestNFOAgeRatingsAsToolsWriteThem(t *testing.T) {
	for in, want := range map[string]string{
		"Rated PG-13":            "PG-13",
		"Rated TV-14":            "TV-14",
		"rated: R":               "R",
		"Rated : NC-17":          "NC-17",
		"US:PG-13":               "PG-13",
		"US:PG-13 / GB:12A":      "PG-13",
		"GB:12A / US:R":          "R",
		"GB:12A / DE:12":         "12A",
		"Germany: FSK-18":        "FSK-18",
		"DE-FSK-18":              "FSK-18",
		"  PG-13 ":               "PG-13",
		"TV-14":                  "TV-14",
		"TV-MA":                  "TV-MA",
		"TV-Y7":                  "TV-Y7",
		"TV-Y7-FV":               "TV-Y7-FV",
		"NC-17":                  "NC-17",
		"FSK 16":                 "FSK 16",
		"MA 15+":                 "MA 15+",
		"Rated":                  "Rated",
		"Ratedly":                "Ratedly",
		"":                       "",
		" / ":                    "",
		"United States: TV-PG/x": "TV-PG",
	} {
		docs, err := decodeNFO([]byte("<movie><mpaa>" + in + "</mpaa></movie>"))
		if err != nil {
			t.Fatal(err)
		}
		if got := docs[0].meta().OfficialRating; got != want {
			t.Errorf("%q: the age rating is %q, want %q", in, got, want)
		}
	}
}

// An .nfo that holds both forms (Radarr's writer: TMDB's value in <rating>, IMDb's, the
// default, in <ratings>) gives the one it marks default, as Kodi reads it, and its votes
// as the count the star line shows (interop audit 2026-12-20, META-7). <rating> was taken
// first, and with no count.
func TestNFORatingsBeforeRatingWithTheirVotes(t *testing.T) {
	for _, c := range []struct {
		body  string
		want  float64
		count int
	}{
		{`<movie><rating>6.4</rating><ratings><rating name="imdb" max="10" default="true"><value>7.9</value><votes>12,345</votes></rating>
			<rating name="themoviedb" max="10"><value>6.4</value><votes>222</votes></rating></ratings></movie>`, 7.9, 12345},
		{`<movie><rating>6.4</rating><ratings><rating name="themoviedb" max="10"><value>7.2</value><votes>222</votes></rating></ratings></movie>`, 7.2, 222},
		{`<movie><rating>8.1</rating><votes>1.234</votes></movie>`, 8.1, 1234},
		{`<movie><rating>8.1</rating></movie>`, 8.1, 0},
		{`<movie><ratings><rating name="imdb" default="true"><value>0</value></rating></ratings><rating>5</rating></movie>`, 5, 0},
		{`<movie><ratings><rating name="imdb" default="true"><value>7</value><votes>99999999999</votes></rating></ratings></movie>`, 7, 0},
	} {
		docs, err := decodeNFO([]byte(c.body))
		if err != nil {
			t.Fatal(err)
		}
		m := docs[0].meta()
		if m.CommunityRating < c.want-1e-9 || m.CommunityRating > c.want+1e-9 || m.RatingCount != c.count {
			t.Errorf("%s: rating %v from %d votes, want %v from %d", c.body, m.CommunityRating, m.RatingCount, c.want, c.count)
		}
	}

	// And a title described by its .nfo keeps the count with its rating.
	f := newFixture(t, false)
	dir := filepath.Join(f.lib.Root, "Film (2001)")
	p := filepath.Join(dir, "Film (2001).mkv")
	writeFile(t, p, "x")
	writeFile(t, filepath.Join(dir, "movie.nfo"), `<movie><title>Film</title><rating>6.4</rating>
		<ratings><rating name="imdb" max="10" default="true"><value>7.9</value><votes>12345</votes></rating></ratings></movie>`)
	f.upsert(&model.Item{ID: "film", GUID: "g:film", LibraryID: f.lib.ID, Type: model.TypeMovie, Title: "Film"})
	if err := f.st.ReplaceSource(f.ctx, &model.MediaSource{ID: "s-film", ItemID: "film", IsPrimary: true, Parts: []model.MediaPart{{ID: "p-film", Path: p}}}, "{}"); err != nil {
		t.Fatal(err)
	}
	it, _ := f.st.GetItem(f.ctx, "film")
	if handled, err := f.svc.applyLocal(f.ctx, it); err != nil || !handled {
		t.Fatalf("applyLocal: %v %v", handled, err)
	}
	it, _ = f.st.GetItem(f.ctx, "film")
	if it.CommunityRating == nil || *it.CommunityRating != 7.9 || it.RatingCount == nil || *it.RatingCount != 12345 {
		t.Errorf("the film's rating %v from %v votes, want 7.9 from 12345", it.CommunityRating, it.RatingCount)
	}
}
