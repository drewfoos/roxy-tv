package metadata

import (
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

// Whatever an .nfo holds (it comes with a download): it is read without a panic, and the
// numbers taken from it stay within what a file name can say.
func FuzzDecodeNFO(f *testing.F) {
	f.Add([]byte(`<episodedetails><title>Three</title><season>1</season><episode>3</episode><episodenumberend>5</episodenumberend></episodedetails>`))
	f.Add([]byte(`<tvshow><title>Show</title><uniqueid type="tvdb" default="true">123</uniqueid><namedseason number="1">One</namedseason></tvshow>`))
	f.Add([]byte(`<movie><title>Film</title><year>2020</year><rating>7.5</rating><airsbefore_season>2</airsbefore_season></movie>`))
	f.Add([]byte("https://www.themoviedb.org/movie/129-spirited-away\nhttps://www.imdb.com/title/tt0245429/"))
	f.Add([]byte("\xff\xfe<\x00m\x00o\x00v\x00i\x00e\x00>\x00"))
	f.Add([]byte(`<tvshow><id>81189</id><episodeguide>{"tvdb": 81189, "tmdb": "1396"}</episodeguide><premiered>12/25/2019</premiered><rating max="5">4</rating></tvshow>`))
	f.Add([]byte("https://www.themoviedb.org/movie/278\n<b>x</b><movie><episodeguide><url>http://thetvdb.com/api/k/series/81189/all/en.zip</url></episodeguide></movie>"))
	f.Add([]byte(`<tvshow><imdb_id>tt0444444</imdb_id><tmdbid>4444</tmdbid></tvshow>`))
	f.Add([]byte(`<movie><mpaa>Rated PG-13</mpaa></movie><movie><mpaa>US:PG-13 / GB:12A</mpaa></movie><movie><mpaa>DE-FSK-18</mpaa></movie>`))
	f.Add([]byte(`<movie><rating>6.5</rating><votes>1,234</votes><ratings><rating name="imdb" max="10" default="true"><value>8.1</value><votes>12345</votes></rating></ratings></movie>`))
	f.Add([]byte(`<movie><director>Uncle Bob / Aunt Sue</director><credits>Writer One</credits><writer>W</writer><actor><name>Bride Person</name><role>Bride</role><order>0</order></actor><actor><name>Groom</name><order>-1</order></actor></movie>`))
	f.Fuzz(func(t *testing.T, b []byte) {
		docs, err := decodeNFO(b)
		if err != nil {
			return
		}
		for _, d := range docs {
			m := d.meta()
			if m.Premiered != "" {
				if _, err := time.Parse("2006-01-02", m.Premiered); err != nil {
					t.Fatalf("a date %q", m.Premiered)
				}
			}
			if !strings.Contains(d.MPAA, m.OfficialRating) {
				t.Fatalf("an age rating %q not taken from %q", m.OfficialRating, d.MPAA)
			}
			if r, votes, ok := d.rating(); ok && (r <= 0 || r > 10 || votes < 0 || votes > maxVotes) {
				t.Fatalf("a rating of %v from %d votes", r, votes)
			}
			for _, kind := range []model.ItemType{model.TypeMovie, model.TypeSeries, model.TypeEpisode} {
				for k, v := range d.ids(kind) {
					if !model.ProviderIDValid(k, v) {
						t.Fatalf("an id not of its provider's shape: %s=%q", k, v)
					}
				}
			}
			kinds := map[string]int{}
			for _, p := range d.people() {
				kinds[p.Kind]++
				if strings.TrimSpace(p.Name) == "" || len([]rune(p.Name)) > nfoMaxPersonText || len([]rune(p.Role)) > nfoMaxPersonText {
					t.Fatalf("a person %q as %q", p.Name, p.Role)
				}
			}
			if kinds["actor"] > nfoMaxActors || kinds["director"] > nfoMaxCrew || kinds["writer"] > nfoMaxCrew || len(kinds) > 3 {
				t.Fatalf("people %v", kinds)
			}
			d.locked()
			bs, be, as := d.placement()
			for _, p := range []*int{bs, as} {
				if p != nil && (*p < 0 || *p > nfoMaxSeason) {
					t.Fatalf("a season of %d", *p)
				}
			}
			if be != nil && (*be < 0 || *be > nfoMaxEpisode) {
				t.Fatalf("an episode of %d", *be)
			}
		}
	})
}
