package music

import (
	"context"
	"hash/fnv"
	"sort"
	"strconv"
)

// A radio is a run of songs that go with something: a song, an artist or an album. It is
// made from what the library itself says (who plays on a song, its genres, its year),
// with no service outside the house asked: nothing about the library leaves it, and it
// works with no network. That also bounds how clever it can be. It is "more of this",
// not a recommendation.

// RadioSong is what a radio needs to know of one song.
type RadioSong struct {
	ID      string
	Artist  string   // who leads it
	Album   string   // "" for none
	Year    int      // 0 for unknown
	Genres  []string // their keys (store.GenreKey)
	Credits []string // everyone credited, the lead artist too
}

// RadioSeed is what a radio is made around: the artists, genres and time of a song, of an
// artist's songs, or of an album's.
type RadioSeed struct {
	First   string          // the song the radio starts with ("" for none)
	Artists map[string]bool // who it is by (for a song: everyone credited)
	Lead    string          // the lead artist ("" when there is no single one)
	Album   string
	Genres  map[string]bool
	Year    int
}

// SeedOfSong is the seed a song makes.
func SeedOfSong(s RadioSong) RadioSeed {
	seed := RadioSeed{First: s.ID, Artists: map[string]bool{}, Lead: s.Artist, Album: s.Album, Genres: map[string]bool{}, Year: s.Year}
	seed.Artists[s.Artist] = true
	for _, a := range s.Credits {
		seed.Artists[a] = true
	}
	for _, g := range s.Genres {
		seed.Genres[g] = true
	}
	return seed
}

// SeedOfSongs is the seed several songs make together (an artist's, an album's): lead is
// the artist they are gathered under ("" when there is no single one). A genre counts when at least a quarter of the songs
// name it (one odd song does not make a rock band a jazz act); the year is the middle one
// of those that have a year.
func SeedOfSongs(songs []RadioSong, lead, album string) RadioSeed {
	seed := RadioSeed{Artists: map[string]bool{}, Lead: lead, Album: album, Genres: map[string]bool{}}
	if lead != "" {
		seed.Artists[lead] = true
	}
	counts := map[string]int{}
	var years []int
	for _, s := range songs {
		seed.Artists[s.Artist] = true // whoever leads one of them is one of "its" artists (an album of several)
		for _, g := range s.Genres {
			counts[g]++
		}
		if s.Year > 0 {
			years = append(years, s.Year)
		}
	}
	for g, n := range counts {
		if n*4 >= len(songs) {
			seed.Genres[g] = true
		}
	}
	if len(years) > 0 {
		sort.Ints(years)
		seed.Year = years[len(years)/2]
	}
	return seed
}

// radioCloseness says how well a song goes with a seed; 0 is "nothing in common".
//
//	6  led by the seed's lead artist
//	5  otherwise: the seed's lead artist plays on it (as a guest)
//	4  otherwise: someone else of the seed's plays on it (a guest of its, a collaborator)
//	3  a genre in common, +1 for each further one (two at most)
//	2  within 3 years of it, 1 within 10 (when both have a year)
//	1  on the seed's album
func radioCloseness(seed RadioSeed, s RadioSong) int {
	n := 0
	switch {
	case seed.Lead != "" && s.Artist == seed.Lead:
		n += 6
	default:
		shared, lead := seed.Artists[s.Artist], false
		for _, a := range s.Credits {
			shared = shared || seed.Artists[a]
			lead = lead || (seed.Lead != "" && a == seed.Lead)
		}
		switch {
		case lead:
			n += 5
		case shared:
			n += 4
		}
	}
	genres := 0
	for _, g := range s.Genres {
		if seed.Genres[g] {
			genres++
		}
	}
	switch {
	case genres >= 3:
		n += 5
	case genres == 2:
		n += 4
	case genres == 1:
		n += 3
	}
	if seed.Year > 0 && s.Year > 0 {
		d := seed.Year - s.Year
		if d < 0 {
			d = -d
		}
		switch {
		case d <= 3:
			n += 2
		case d <= 10:
			n += 1
		}
	}
	if seed.Album != "" && s.Album == seed.Album {
		n++
	}
	return n
}

// radioChance is a number from 0 up to (not including) spread that is the same for the
// same song and seed number, and as good as random across songs: what mixes a radio so
// that it is not the same list every time, and the same list for the same seed number.
func radioChance(id string, seed int64, spread int) float64 {
	h := fnv.New64a()
	h.Write([]byte(strconv.FormatInt(seed, 10)))
	h.Write([]byte{0})
	h.Write([]byte(id))
	return float64(h.Sum64()%100000) / 100000 * float64(spread)
}

// radioSpread is how far chance can lift a song: less than the step between "by the same
// artist" and "shares a genre and no more", so the closest songs lead, and enough for
// songs of like closeness to come in another order each time.
const radioSpread = 4

// Radio picks up to n songs of pool that go with seed, the closest first with chance
// mixed in (number: the same number is the same radio). The seed's own song, when it has
// one, is first. No artist gets more than a share of the run (a fifth, three at least), so
// a radio from a song of a band with two hundred songs is not that band's catalog, and
// one artist's songs do not follow each other where that can be helped. Songs with
// nothing in common fill up the end, and only when there are not enough of the others.
func Radio(pool []RadioSong, seed RadioSeed, n int, number int64) []string {
	if n <= 0 {
		return nil
	}
	type scored struct {
		song  RadioSong
		close int
		key   float64
	}
	var first *RadioSong
	list := make([]scored, 0, len(pool))
	for i := range pool {
		s := pool[i]
		if seed.First != "" && s.ID == seed.First {
			first = &pool[i]
			continue
		}
		c := radioCloseness(seed, s)
		list = append(list, scored{s, c, float64(c) + radioChance(s.ID, number, radioSpread)})
	}
	sort.Slice(list, func(i, j int) bool {
		// What has something in common before what has nothing, whatever chance says.
		if (list[i].close > 0) != (list[j].close > 0) {
			return list[i].close > 0
		}
		if list[i].key != list[j].key {
			return list[i].key > list[j].key
		}
		return list[i].song.ID < list[j].song.ID
	})
	share := n / 5
	if share < 3 {
		share = 3
	}
	out := make([]string, 0, n)
	by := map[string]int{}
	last := "" // who leads the song the run ends with so far
	if first != nil {
		out = append(out, first.ID)
		by[first.Artist]++
		last = first.Artist
	}
	// take picks songs in their order, each artist up to the share and then, when there
	// were not enough artists to go round, the ones held back; and adds what it picked
	// with one artist's songs kept apart (spaced).
	take := func(songs []scored) {
		var picked, held []scored
		for _, s := range songs {
			if len(out)+len(picked) >= n {
				break
			}
			if by[s.song.Artist] >= share {
				held = append(held, s)
				continue
			}
			by[s.song.Artist]++
			picked = append(picked, s)
		}
		for _, s := range held {
			if len(out)+len(picked) >= n {
				break
			}
			picked = append(picked, s)
		}
		// A radio that plays one artist ten times and then moves on is two records, not a
		// radio: at each place comes the next song in line that is not by whoever was
		// just played (when only theirs are left, theirs).
		for len(picked) > 0 {
			at := 0
			for i, s := range picked {
				if s.song.Artist != last {
					at = i
					break
				}
			}
			out = append(out, picked[at].song.ID)
			last = picked[at].song.Artist
			picked = append(picked[:at], picked[at+1:]...)
		}
	}
	cut := sort.Search(len(list), func(i int) bool { return list[i].close == 0 })
	take(list[:cut]) // what goes with the seed
	take(list[cut:]) // and only then, to fill up, what has nothing in common with it
	return out
}

// RadioPool is every song that is there, as a radio sees it. It is read once for each
// state of the library (store.MusicVersion says when that moved) and kept: a radio is
// asked for with a press and should answer like one.
func (s *Service) RadioPool(ctx context.Context) ([]RadioSong, error) {
	version, err := s.store.MusicVersion(ctx)
	if err != nil {
		return nil, err
	}
	s.radioMu.Lock()
	defer s.radioMu.Unlock()
	if s.radioPool != nil && s.radioVersion == version {
		return s.radioPool, nil
	}
	rows, err := s.store.MusicRadioRows(ctx)
	if err != nil {
		return nil, err
	}
	pool := make([]RadioSong, len(rows))
	for i, r := range rows {
		pool[i] = RadioSong{ID: r.ID, Artist: r.ArtistID, Album: r.AlbumID, Year: r.Year, Genres: r.Genres, Credits: r.Credits}
	}
	s.radioPool, s.radioVersion = pool, version
	return pool, nil
}
