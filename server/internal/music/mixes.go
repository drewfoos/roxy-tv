package music

import (
	"context"
	"fmt"
	"hash/fnv"
	"sort"
	"strconv"
	"time"

	"github.com/roxy-media/roxy/server/internal/store"
)

// Mixes are runs of songs made for a profile from the library and from what the profile
// listened to: what it plays now, what it played once and left, what it never played, and
// more of its artists, genres and years. Like a radio they are made from the library's own
// tags, with no service outside the house asked. A day's mixes are the same all day: the
// tile that was pressed and the page behind it are the same songs.

// Mix is one of them. Its id says what it is made around and holds from day to day
// ("artist-<id>"), so an address kept yesterday opens today's.
type Mix struct {
	ID    string
	Kind  string // "repeat", "rewind", "unheard", "artist", "genre", "decade"
	Name  string
	Note  string   // what is in it, in a line
	Songs []string // their ids, in order
}

const (
	mixLength = 50
	// mixLeast is the fewest songs that make a mix: fewer is a handful, not something to put on.
	mixLeast = 8
	// repeatFor is how far back "On repeat" looks, and rewindAfter how long a song has to have been left alone.
	repeatFor   = 30 * 24 * time.Hour
	rewindAfter = 60 * 24 * time.Hour
	rewindPlays = 3 // and how often it has to have been played before that
)

// mixNames says what an artist and a genre are called.
type mixNames struct {
	artist func(id string) string
	genre  func(key string) string
}

// mixesOf makes a day's mixes: pool is the library, plays the profile's listens by song,
// lately what it played most in the last weeks (the most first), and number what chance
// goes by (the same number is the same mixes).
func mixesOf(pool []RadioSong, plays map[string]store.MusicPlayed, lately []string, names mixNames, now time.Time, number int64) []Mix {
	seedOf := func(id string) int64 {
		h := fnv.New64a()
		h.Write([]byte(strconv.FormatInt(number, 10) + "\x00" + id))
		return int64(h.Sum64() >> 1)
	}
	// What a song weighs when the profile's artists, genres and years are looked for: its
	// listens, and a little for being there (a profile that never played anything has the
	// library's own).
	weight := func(s RadioSong) float64 { return float64(plays[s.ID].Plays) + 0.05 }

	// drawn is the songs of a mix out of those that fit, by chance and by how much they are
	// played, no artist with more than a fifth of it while there are others.
	drawn := func(id string, fit []RadioSong) []string {
		number := seedOf(id)
		type at struct {
			song RadioSong
			key  float64
		}
		list := make([]at, len(fit))
		for i, s := range fit {
			liked := plays[s.ID].Plays
			if liked > 20 {
				liked = 20
			}
			list[i] = at{s, radioChance(s.ID, number, 40) + float64(liked)}
		}
		sort.Slice(list, func(i, j int) bool {
			if list[i].key != list[j].key {
				return list[i].key > list[j].key
			}
			return list[i].song.ID < list[j].song.ID
		})
		var out, held []string
		by := map[string]int{}
		for _, s := range list {
			if by[s.song.Artist] >= mixLength/5 {
				held = append(held, s.song.ID)
				continue
			}
			by[s.song.Artist]++
			out = append(out, s.song.ID)
		}
		out = append(out, held...)
		return out[:min(len(out), mixLength)]
	}

	var repeat, rewind, unheard []Mix
	if len(lately) >= mixLeast {
		repeat = []Mix{{ID: "repeat", Kind: "repeat", Name: "On repeat", Note: "What you play most right now", Songs: lately[:min(len(lately), mixLength)]}}
	}
	var left, never []RadioSong
	for _, s := range pool {
		p := plays[s.ID]
		switch {
		case p.Plays == 0:
			never = append(never, s)
		case p.Plays >= rewindPlays && !p.LastAt.IsZero() && now.Sub(p.LastAt) > rewindAfter:
			left = append(left, s)
		}
	}
	if len(left) >= mixLeast {
		rewind = []Mix{{ID: "rewind", Kind: "rewind", Name: "Rewind", Note: "Songs you used to play a lot", Songs: drawn("rewind", left)}}
	}
	// (A profile that played nothing yet has not left the library unheard: all of it is.)
	if len(never) >= mixLeast && len(never) < len(pool) {
		unheard = []Mix{{ID: "unheard", Kind: "unheard", Name: "Never played", Note: "In your library, not heard yet", Songs: drawn("unheard", never)}}
	}

	// What the profile listens to most, by artist, genre and decade.
	type group struct {
		key     string
		songs   []RadioSong
		artists map[string]bool
		weight  float64
	}
	groups := func(keys func(RadioSong) []string, least, artists int) []*group {
		by := map[string]*group{}
		for _, s := range pool {
			for _, k := range keys(s) {
				g := by[k]
				if g == nil {
					g = &group{key: k, artists: map[string]bool{}}
					by[k] = g
				}
				g.songs = append(g.songs, s)
				g.artists[s.Artist] = true
				g.weight += weight(s)
			}
		}
		var out []*group
		for _, g := range by {
			if len(g.songs) >= least && len(g.artists) >= artists {
				out = append(out, g)
			}
		}
		sort.Slice(out, func(i, j int) bool {
			if out[i].weight != out[j].weight {
				return out[i].weight > out[j].weight
			}
			return out[i].key < out[j].key
		})
		return out
	}
	var byArtist, byGenre, byDecade []Mix
	for _, g := range groups(func(s RadioSong) []string { return []string{s.Artist} }, 3, 1) {
		if len(byArtist) == 3 {
			break
		}
		name := names.artist(g.key)
		if name == "" {
			continue
		}
		id := "artist-" + g.key
		songs := Radio(pool, SeedOfSongs(g.songs, g.key, ""), mixLength, seedOf(id))
		if len(songs) >= mixLeast {
			byArtist = append(byArtist, Mix{ID: id, Kind: "artist", Name: name + " mix", Note: name + " and what goes with it", Songs: songs})
		}
	}
	for _, g := range groups(func(s RadioSong) []string { return s.Genres }, mixLeast, 3) {
		if len(byGenre) == 4 {
			break
		}
		name := names.genre(g.key)
		if name == "" {
			continue
		}
		id := "genre-" + g.key
		byGenre = append(byGenre, Mix{ID: id, Kind: "genre", Name: name + " mix", Note: name + " from your library, new every day", Songs: drawn(id, g.songs)})
	}
	for _, g := range groups(func(s RadioSong) []string {
		if s.Year < 1900 {
			return nil
		}
		return []string{strconv.Itoa(s.Year / 10 * 10)}
	}, mixLeast, 3) {
		if len(byDecade) == 2 {
			break
		}
		id := "decade-" + g.key
		byDecade = append(byDecade, Mix{ID: id, Kind: "decade", Name: "The " + g.key + "s", Note: fmt.Sprintf("Your songs from %s to %s9", g.key, g.key[:3]), Songs: drawn(id, g.songs)})
	}

	// One of each kind before the second of any.
	out := append([]Mix{}, repeat...)
	kinds := [][]Mix{byArtist, byGenre, rewind, byDecade, unheard}
	for i := 0; ; i++ {
		more := false
		for _, k := range kinds {
			if i < len(k) {
				out = append(out, k[i])
				more = true
			}
		}
		if !more {
			return out
		}
	}
}

// dayMixes is a profile's mixes of one day, of one state of the library.
type dayMixes struct {
	day   string
	shape int64
	mixes []Mix
}

// mixesKept is how many profiles' mixes are held at once.
const mixesKept = 64

// Mixes are the profile's mixes of the day now is in (its own time zone's day), made once
// for each day and each state of the library.
func (s *Service) Mixes(ctx context.Context, scope string, now time.Time) ([]Mix, error) {
	day := now.Format("2006-01-02")
	shape, err := s.store.MusicShape(ctx)
	if err != nil {
		return nil, err
	}
	s.mixMu.Lock()
	had, ok := s.mixes[scope]
	s.mixMu.Unlock()
	if ok && had.day == day && had.shape == shape {
		return had.mixes, nil
	}
	pool, err := s.RadioPool(ctx)
	if err != nil {
		return nil, err
	}
	plays, err := s.store.MusicPlayedBy(ctx, scope)
	if err != nil {
		return nil, err
	}
	lately, err := s.store.MusicPlayedMostSince(ctx, scope, now.Add(-repeatFor), mixLength)
	if err != nil {
		return nil, err
	}
	genres, err := s.store.ListMusicGenres(ctx)
	if err != nil {
		return nil, err
	}
	genreName := make(map[string]string, len(genres))
	for _, g := range genres {
		genreName[store.GenreKey(g.Name)] = g.Name
	}
	var failed error
	h := fnv.New64a()
	h.Write([]byte(day + "\x00" + scope))
	mixes := mixesOf(pool, plays, lately, mixNames{
		artist: func(id string) string {
			a, err := s.store.GetMusicArtist(ctx, scope, id)
			if err != nil {
				failed = err
			}
			if a == nil {
				return ""
			}
			return a.Name
		},
		genre: func(key string) string { return genreName[key] },
	}, now, int64(h.Sum64()>>1))
	if failed != nil {
		return nil, failed
	}
	s.mixMu.Lock()
	defer s.mixMu.Unlock()
	if s.mixes == nil || len(s.mixes) >= mixesKept {
		s.mixes = map[string]dayMixes{}
	}
	s.mixes[scope] = dayMixes{day, shape, mixes}
	return mixes, nil
}
