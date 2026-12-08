package music

import (
	"fmt"
	"strings"
	"testing"
)

func rs(id, artist string, year int, genres string, credits ...string) RadioSong {
	s := RadioSong{ID: id, Artist: artist, Year: year, Credits: append([]string{artist}, credits...)}
	if genres != "" {
		s.Genres = strings.Split(genres, ",")
	}
	return s
}

// radioPool is a small library: a rock band with a guest, another rock band of the same
// years, a pop singer, a jazz trio of long ago, and songs with no tags at all.
func radioPool() []RadioSong {
	pool := []RadioSong{
		rs("band-1", "band", 2001, "rock"),
		rs("band-2", "band", 2002, "rock,indie"),
		rs("band-3", "band", 2003, "rock", "guest"),
		rs("guest-1", "guest", 2015, "folk"),
		rs("other-1", "other", 2002, "rock"),
		rs("other-2", "other", 2004, "rock,indie"),
		rs("pop-1", "singer", 2003, "pop"),
		rs("pop-2", "singer", 2020, "pop"),
		rs("jazz-1", "trio", 1959, "jazz"),
		rs("jazz-2", "trio", 1961, "jazz"),
		rs("bare-1", "nobody", 0, ""),
		rs("bare-2", "nobody", 0, ""),
	}
	pool[0].Album, pool[1].Album = "debut", "debut"
	return pool
}

func byID(pool []RadioSong, id string) RadioSong {
	for _, s := range pool {
		if s.ID == id {
			return s
		}
	}
	panic("no song " + id)
}

func TestRadioCloseness(t *testing.T) {
	pool := radioPool()
	seed := SeedOfSong(byID(pool, "band-3")) // band with guest, 2003, rock
	for id, want := range map[string]int{
		"band-1":  6 + 3 + 2, // same band, rock, two years off
		"band-2":  6 + 3 + 2, // one genre in common (indie is not the seed's)
		"guest-1": 4,         // the guest's own song: someone of the seed's plays on it; 2015 is too far, folk is not rock
		"other-1": 3 + 2,     // rock of the same years
		"pop-1":   2,         // nothing but the year
		"pop-2":   0,         // nothing at all
		"jazz-1":  0,         // 44 years off
		"bare-1":  0,         // no tags
	} {
		if got := radioCloseness(seed, byID(pool, id)); got != want {
			t.Errorf("%s against band-3: %d, want %d", id, got, want)
		}
	}
	// A song of someone else's that the seed's own artist plays on is closer than one a
	// guest of the seed's made alone.
	if got := radioCloseness(seed, rs("x", "stranger", 0, "", "band")); got != 5 {
		t.Errorf("the seed's lead artist as a guest on a stranger's song: %d, want 5", got)
	}
	if got := radioCloseness(seed, rs("y", "stranger", 0, "", "guest")); got != 4 {
		t.Errorf("the seed's guest as a guest on a stranger's song: %d, want 4", got)
	}
	// A song led by a guest of the seed's is found by who leads it, also when nothing
	// lists its credits.
	if got := radioCloseness(seed, RadioSong{ID: "z", Artist: "guest"}); got != 4 {
		t.Errorf("a song led by the seed's guest, with no credits listed: %d, want 4", got)
	}
	// The album counts for one more, and several genres in common for more than one.
	debut := SeedOfSong(byID(pool, "band-2")) // rock, indie, 2002, on "debut"
	if got := radioCloseness(debut, byID(pool, "band-1")); got != 6+3+2+1 {
		t.Errorf("an album mate: %d", got)
	}
	if got := radioCloseness(debut, byID(pool, "other-2")); got != 4+2 {
		t.Errorf("two genres in common, two years off: %d", got)
	}
	many := RadioSeed{Genres: map[string]bool{"a": true, "b": true, "c": true, "d": true}, Artists: map[string]bool{}}
	if got := radioCloseness(many, RadioSong{Genres: []string{"a", "b", "c", "d"}}); got != 5 {
		t.Errorf("four genres in common count as three: %d", got)
	}
	// Ten years is still near, eleven is not; a song or a seed with no year has no nearness.
	y := RadioSeed{Year: 2000, Artists: map[string]bool{}, Genres: map[string]bool{}}
	for year, want := range map[int]int{2000: 2, 1997: 2, 2003: 2, 1996: 1, 2010: 1, 1990: 1, 2011: 0, 1989: 0, 0: 0} {
		if got := radioCloseness(y, RadioSong{Year: year}); got != want {
			t.Errorf("year %d against 2000: %d, want %d", year, got, want)
		}
	}
	if got := radioCloseness(RadioSeed{Artists: map[string]bool{}, Genres: map[string]bool{}}, RadioSong{Year: 2000}); got != 0 {
		t.Errorf("a seed with no year: %d", got)
	}
}

func TestRadioStartsWithItsSongAndStaysClose(t *testing.T) {
	pool := radioPool()
	seed := SeedOfSong(byID(pool, "band-3"))
	for number := int64(0); number < 50; number++ {
		got := Radio(pool, seed, 6, number)
		if len(got) != 6 || got[0] != "band-3" {
			t.Fatalf("radio %d: %v", number, got)
		}
		seen := map[string]bool{}
		for _, id := range got {
			if seen[id] {
				t.Fatalf("radio %d has %s twice: %v", number, id, got)
			}
			seen[id] = true
		}
		// Six songs have something in common with it besides itself (band-1, band-2,
		// guest-1, other-1, other-2, pop-1): the five after the first are among those, and
		// never one that has nothing to do with it.
		for _, id := range got[1:] {
			if radioCloseness(seed, byID(pool, id)) == 0 {
				t.Fatalf("radio %d took %s, which has nothing in common, while closer songs were left: %v", number, id, got)
			}
		}
	}
}

func TestRadioIsTheSameForTheSameNumberAndAnotherForAnother(t *testing.T) {
	pool := radioPool()
	// A bigger pool of like songs, so that chance has something to order.
	for i := 0; i < 40; i++ {
		pool = append(pool, rs(fmt.Sprintf("more-%02d", i), fmt.Sprintf("artist-%d", i%10), 2002, "rock"))
	}
	seed := SeedOfSong(byID(pool, "band-1"))
	a, again, b := Radio(pool, seed, 20, 7), Radio(pool, seed, 20, 7), Radio(pool, seed, 20, 8)
	if strings.Join(a, " ") != strings.Join(again, " ") {
		t.Errorf("the same number gave two radios:\n%v\n%v", a, again)
	}
	if strings.Join(a, " ") == strings.Join(b, " ") {
		t.Errorf("another number gave the same radio: %v", a)
	}
	// The pool's order is not part of it, even between two songs that are as close as
	// each other and drew the same chance (found here by trying names until two do).
	drawn := map[float64]string{}
	var twin [2]string
	for i := 0; twin[0] == ""; i++ {
		id := fmt.Sprintf("twin-%d", i)
		c := radioChance(id, 7, radioSpread)
		if other, ok := drawn[c]; ok {
			twin = [2]string{other, id}
		}
		drawn[c] = id
	}
	pair := []RadioSong{rs(twin[0], "x", 2002, "rock"), rs(twin[1], "y", 2002, "rock")}
	one := Radio(pair, seed, 2, 7)
	other := Radio([]RadioSong{pair[1], pair[0]}, seed, 2, 7)
	if strings.Join(one, " ") != strings.Join(other, " ") {
		t.Errorf("two songs that tie came in the pool's order: %v and %v", one, other)
	}
	turned := append([]RadioSong(nil), pool...)
	for i, j := 0, len(turned)-1; i < j; i, j = i+1, j-1 {
		turned[i], turned[j] = turned[j], turned[i]
	}
	if got := Radio(turned, seed, 20, 7); strings.Join(got, " ") != strings.Join(a, " ") {
		t.Errorf("the pool in another order gave another radio:\n%v\n%v", a, got)
	}
}

func TestRadioGivesNoArtistMoreThanAShare(t *testing.T) {
	var pool []RadioSong
	// A band with a hundred songs, and thirty other rock songs by ten artists.
	for i := 0; i < 100; i++ {
		pool = append(pool, rs(fmt.Sprintf("band-%03d", i), "band", 2000, "rock"))
	}
	for i := 0; i < 30; i++ {
		pool = append(pool, rs(fmt.Sprintf("other-%02d", i), fmt.Sprintf("artist-%d", i%10), 2000, "rock"))
	}
	seed := SeedOfSong(pool[0])
	for number := int64(1); number <= 20; number++ {
		got := Radio(pool, seed, 25, number)
		if len(got) != 25 {
			t.Fatalf("radio %d: %d songs", number, len(got))
		}
		by := map[string]int{}
		for _, id := range got {
			by[byID(pool, id).Artist]++
		}
		// A fifth of 25: five, the song it starts with among them.
		if by["band"] != 5 {
			t.Errorf("radio %d: %d songs by the band of a hundred, want its share of 5", number, by["band"])
		}
		for artist, n := range by {
			if n > 5 {
				t.Errorf("radio %d: %d songs by %s", number, n, artist)
			}
		}
	}
	// A short radio still lets an artist have three.
	by := 0
	for _, id := range Radio(pool, seed, 6, 3) {
		if byID(pool, id).Artist == "band" {
			by++
		}
	}
	if by != 3 {
		t.Errorf("a radio of six: %d by the band, want 3", by)
	}
}

// One artist's songs do not follow each other where that can be helped: a radio that
// plays the band five times and then moves on is two records.
func TestRadioKeepsAnArtistsSongsApart(t *testing.T) {
	var pool []RadioSong
	for i := 0; i < 100; i++ {
		pool = append(pool, rs(fmt.Sprintf("band-%03d", i), "band", 2000, "rock"))
	}
	for i := 0; i < 30; i++ {
		pool = append(pool, rs(fmt.Sprintf("other-%02d", i), fmt.Sprintf("artist-%d", i%10), 2000, "rock"))
	}
	seed := SeedOfSong(pool[0])
	for number := int64(1); number <= 20; number++ {
		got := Radio(pool, seed, 25, number)
		if byID(pool, got[1]).Artist == "band" {
			t.Errorf("radio %d: the band's song is followed by another of the band's: %v", number, got[:4])
		}
		band := 0
		for i := 1; i < len(got); i++ {
			if byID(pool, got[i]).Artist == "band" {
				band++
				if byID(pool, got[i-1]).Artist == "band" {
					t.Errorf("radio %d: two of the band's songs in a row at %d: %v", number, i, got)
				}
			}
		}
		// Still the same songs as before they were put apart: the band's share of five.
		if band != 4 {
			t.Errorf("radio %d: %d more of the band's songs, want 4", number, band)
		}
	}
	// Keeping them apart never brings a song that has nothing to do with the seed before
	// one that has: two close songs by one artist stay together when the only other song
	// is a far one.
	small := []RadioSong{rs("a1", "ann", 2000, "rock"), rs("a2", "ann", 2000, "rock"), rs("a3", "ann", 2001, "rock"), rs("far", "zed", 1950, "polka")}
	if got := Radio(small, SeedOfSong(small[0]), 4, 1); len(got) != 4 || got[0] != "a1" || got[3] != "far" {
		t.Errorf("a far song among close ones by one artist: %v", got)
	}
	// And among the songs that only fill up, the same holds.
	fill := []RadioSong{rs("s", "ann", 2000, "rock"), rs("x1", "bob", 0, ""), rs("x2", "bob", 0, ""), rs("y1", "cy", 0, ""), rs("y2", "cy", 0, "")}
	got := Radio(fill, SeedOfSong(fill[0]), 5, 1)
	for i := 2; i < len(got); i++ {
		if byID(fill, got[i]).Artist == byID(fill, got[i-1]).Artist {
			t.Errorf("fill-up songs of one artist in a row: %v", got)
		}
	}
}

func TestRadioFillsUpWhenThereIsNotEnoughToChooseFrom(t *testing.T) {
	pool := radioPool()
	seed := SeedOfSong(byID(pool, "band-3"))
	// Everything there is, asked for more than there is: every song once, the ones that go
	// with it before the ones that do not.
	got := Radio(pool, seed, 50, 1)
	if len(got) != len(pool) {
		t.Fatalf("a radio of everything: %d of %d songs: %v", len(got), len(pool), got)
	}
	far := false
	for _, id := range got[1:] {
		c := radioCloseness(seed, byID(pool, id))
		if c == 0 {
			far = true
		} else if far {
			t.Fatalf("%s goes with the seed and came after one that does not: %v", id, got)
		}
	}
	// One artist's songs only: the share does not leave the radio short.
	var band []RadioSong
	for i := 0; i < 10; i++ {
		band = append(band, rs(fmt.Sprintf("b-%d", i), "band", 2000, "rock"))
	}
	if got := Radio(band, SeedOfSong(band[0]), 8, 1); len(got) != 8 {
		t.Errorf("a library of one artist: %d songs, want 8: %v", len(got), got)
	}
	if got := Radio(pool, seed, 0, 1); len(got) != 0 {
		t.Errorf("a radio of no songs: %v", got)
	}
	// A seed that is no song (an artist's): nothing is put first, and a song of the pool
	// is not left out for being "the seed".
	artist := SeedOfSongs([]RadioSong{byID(pool, "band-1"), byID(pool, "band-2"), byID(pool, "band-3")}, "band", "")
	got = Radio(pool, artist, 50, 1)
	if len(got) != len(pool) || byID(pool, got[0]).Artist != "band" {
		t.Errorf("an artist's radio: %v", got)
	}
}

func TestSeedOfSongs(t *testing.T) {
	songs := []RadioSong{
		rs("1", "band", 1999, "rock"), rs("2", "band", 2001, "rock"), rs("3", "band", 2005, "rock,indie"),
		rs("4", "band", 0, "rock"), rs("5", "band", 2003, "polka"), rs("6", "band", 2003, "rock"), rs("7", "band", 2004, "rock"), rs("8", "band", 2002, "rock"),
	}
	seed := SeedOfSongs(songs, "band", "")
	if !seed.Genres["rock"] || seed.Genres["polka"] || seed.Genres["indie"] {
		t.Errorf("genres of eight songs, one of them a polka and one also indie: %v", seed.Genres)
	}
	// Seven have a year: 1999 2001 2002 2003 2003 2004 2005, the middle one 2003.
	if seed.Year != 2003 || seed.Lead != "band" || !seed.Artists["band"] || seed.First != "" {
		t.Errorf("seed: %+v", seed)
	}
	// A genre on a quarter of the songs counts.
	four := SeedOfSongs(songs[:4], "band", "x")
	if !four.Genres["indie"] || four.Album != "x" {
		t.Errorf("a genre on one of four songs: %+v", four)
	}
	// Songs with no year say nothing about when: three of them do not make two songs of
	// around 2000 a seed of no time at all.
	undated := SeedOfSongs([]RadioSong{rs("a", "band", 0, ""), rs("b", "band", 0, ""), rs("c", "band", 0, ""), rs("d", "band", 1999, ""), rs("e", "band", 2001, "")}, "band", "")
	if undated.Year != 2001 {
		t.Errorf("the year of two dated songs among five: %d", undated.Year)
	}
	// An album by several artists: each of them is one of "its" artists, and there is no
	// single lead.
	various := SeedOfSongs([]RadioSong{rs("a", "ann", 2000, "pop"), rs("b", "bob", 2000, "pop")}, "", "hits")
	if !various.Artists["ann"] || !various.Artists["bob"] || various.Lead != "" {
		t.Errorf("an album of two artists: %+v", various)
	}
	if got := radioCloseness(various, rs("c", "bob", 1960, "jazz")); got != 4 {
		t.Errorf("another song by one of a compilation's artists: %d, want 4", got)
	}
	if none := SeedOfSongs(nil, "", ""); none.Year != 0 || len(none.Genres) != 0 || len(none.Artists) != 0 {
		t.Errorf("a seed of nothing: %+v", none)
	}
}
