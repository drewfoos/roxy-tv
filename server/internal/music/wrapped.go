package music

import (
	"context"
	"slices"
	"sort"
	"strings"
	"time"

	"github.com/roxy-media/roxy/server/internal/store"
)

// A profile's year in music ("Roxy Wrapped", the owner 2026-12-16): its listens of the
// library's songs and, from an imported history, of songs the library does not have,
// counted in the listener's own time zone. A song not in the library is known by its
// title and artist alone: it counts for its artist and among the songs, not for an album
// or a genre, and its minutes are the year's average song.

// Wrapped is a profile's year in music.
type Wrapped struct {
	Year  int   `json:"year"`
	Years []int `json:"years"` // the years there is something of, the latest first
	// Listens, the minutes they come to (those of songs not in the library at the year's
	// average song), the days with one or more, and how many songs and artists.
	Listens int `json:"listens"`
	Minutes int `json:"minutes"`
	Days    int `json:"days"`
	Songs   int `json:"songs"`
	Artists int `json:"artists"`
	// Listens of songs the library does not have (from an imported history).
	NotInLibrary int `json:"notInLibrary"`

	TopArtists []WrappedArtist `json:"topArtists"`
	TopSongs   []WrappedSong   `json:"topSongs"`
	TopAlbums  []WrappedAlbum  `json:"topAlbums"`
	TopGenres  []WrappedCount  `json:"topGenres"`
	// The songs played most that the library does not have.
	Missing []WrappedSong `json:"missing"`

	// When: listens by month (January first), by day of the week (Monday first) and by
	// hour of the day, in the listener's time zone.
	Months   [12]int `json:"months"`
	Weekdays [7]int  `json:"weekdays"`
	Hours    [24]int `json:"hours"`

	// Artists first heard this year, how many, and the ones played most.
	NewArtists    int             `json:"newArtists"`
	NewArtistsTop []WrappedArtist `json:"newArtistsTop"`

	BiggestDay *WrappedDay    `json:"biggestDay,omitempty"`
	Streak     *WrappedStreak `json:"streak,omitempty"`
	First      *WrappedFirst  `json:"first,omitempty"` // the year's first listen
}

type WrappedArtist struct {
	Name    string `json:"name"`
	ID      string `json:"id,omitempty"` // when the library has them
	Art     string `json:"art,omitempty"`
	Plays   int    `json:"plays"`
	Minutes int    `json:"minutes"`
	// Their song of the library played most that year (what the story plays under them).
	Song string `json:"song,omitempty"`
}

type WrappedSong struct {
	Title   string `json:"title"`
	Artist  string `json:"artist"`
	ID      string `json:"id,omitempty"` // when the library has it
	Art     string `json:"art,omitempty"`
	Plays   int    `json:"plays"`
	Minutes int    `json:"minutes"`
}

type WrappedAlbum struct {
	Title  string `json:"title"`
	Artist string `json:"artist"`
	ID     string `json:"id"`
	Art    string `json:"art,omitempty"`
	Plays  int    `json:"plays"`
}

type WrappedCount struct {
	Name  string `json:"name"`
	Plays int    `json:"plays"`
}

type WrappedDay struct {
	Date    string `json:"date"` // YYYY-MM-DD, in the listener's time zone
	Listens int    `json:"listens"`
}

type WrappedStreak struct {
	Days int    `json:"days"`
	From string `json:"from"`
	To   string `json:"to"`
}

type WrappedFirst struct {
	Title  string    `json:"title"`
	Artist string    `json:"artist"`
	At     time.Time `json:"at"`
}

// How many of each a Wrapped lists.
const (
	wrappedTop     = 10
	wrappedAlbums  = 5
	wrappedGenres  = 5
	wrappedNewTop  = 5
	wrappedMissing = 10
)

// wrappedNow is the time a Wrapped is asked at (a variable for the tests).
var wrappedNow = time.Now

// fallbackSongMs is a song's length when the year has no song of the library to average.
const fallbackSongMs = 210_000

// WrappedDefaultYear is the year a Wrapped asked for with no year is about, at now (in the
// listener's own zone): the current year; in the first half of January (Wrapped's season is
// December 1 to January 15, when the apps show its card) the year just ended, when it has
// listens; and the last year with listens when the one chosen has none (a story of nothing is
// not what anybody opened). years: the years with listens, the latest first.
func WrappedDefaultYear(now time.Time, years []int) int {
	year := now.Year()
	if now.Month() == time.January && now.Day() <= 15 && slices.Contains(years, year-1) {
		year--
	}
	if len(years) > 0 && years[0] < year {
		year = years[0]
	}
	return year
}

// WrappedYear works out a profile's year (year 0: WrappedDefaultYear), in loc.
func (s *Service) WrappedYear(ctx context.Context, scope string, year int, loc *time.Location) (*Wrapped, error) {
	years, err := s.store.MusicListeningYears(ctx, scope)
	if err != nil {
		return nil, err
	}
	if year == 0 {
		year = WrappedDefaultYear(wrappedNow().In(loc), years)
	}
	from := time.Date(year, 1, 1, 0, 0, 0, 0, loc)
	to := from.AddDate(1, 0, 0)
	w := &Wrapped{Year: year, TopArtists: []WrappedArtist{}, TopSongs: []WrappedSong{}, TopAlbums: []WrappedAlbum{},
		TopGenres: []WrappedCount{}, Missing: []WrappedSong{}, NewArtistsTop: []WrappedArtist{}}
	w.Years = append([]int{}, years...)

	type artistTally struct {
		WrappedArtist
		ms    int64
		songs map[string]int // their songs of the library heard, how often
	}
	type songTally struct {
		WrappedSong
		ms int64
	}
	artists := map[string]*artistTally{} // by the artist's folded name
	songs := map[string]*songTally{}     // by the song's id, or folded title and artist
	albums := map[string]*WrappedAlbum{}
	albumSongs := map[string]map[string]bool{} // an album's songs heard: a single is not an album here
	genres := map[string]*WrappedCount{}       // by the folded genre
	days := map[string]int{}
	var knownMs, known int64
	note := func(at time.Time) {
		local := at.In(loc)
		w.Listens++
		w.Months[local.Month()-1]++
		w.Weekdays[(int(local.Weekday())+6)%7]++
		w.Hours[local.Hour()]++
		days[local.Format(time.DateOnly)]++
	}
	artistOf := func(name, id, art string) *artistTally {
		key := Fold(name)
		a := artists[key]
		if a == nil {
			a = &artistTally{WrappedArtist: WrappedArtist{Name: name}}
			artists[key] = a
		}
		if a.ID == "" && id != "" { // the library's name and picture go before a history's
			a.ID, a.Name = id, name
		}
		if a.Art == "" {
			a.Art = art
		}
		return a
	}

	err = s.store.EachMusicListen(ctx, scope, from, to, func(l store.MusicListen) error {
		note(l.At)
		if w.First == nil {
			w.First = &WrappedFirst{Title: l.Title, Artist: l.Artist, At: l.At}
		}
		knownMs += l.DurationMs
		known++
		a := artistOf(l.Artist, l.ArtistID, l.ArtistArt)
		a.Plays++
		a.ms += l.DurationMs
		if a.songs == nil {
			a.songs = map[string]int{}
		}
		a.songs[l.TrackID]++
		sg := songs[l.TrackID]
		if sg == nil {
			art := l.TrackArt
			if art == "" {
				art = l.AlbumArt
			}
			sg = &songTally{WrappedSong: WrappedSong{Title: l.Title, Artist: l.Artist, ID: l.TrackID, Art: art}}
			songs[l.TrackID] = sg
		}
		sg.Plays++
		sg.ms += l.DurationMs
		if l.AlbumID != "" {
			al := albums[l.AlbumID]
			if al == nil {
				al = &WrappedAlbum{Title: l.Album, Artist: l.AlbumArtist, ID: l.AlbumID, Art: l.AlbumArt}
				albums[l.AlbumID] = al
			}
			al.Plays++
			if albumSongs[l.AlbumID] == nil {
				albumSongs[l.AlbumID] = map[string]bool{}
			}
			albumSongs[l.AlbumID][l.TrackID] = true
		}
		for _, g := range l.Genres {
			key := Fold(g)
			if key == "" {
				continue
			}
			gc := genres[key]
			if gc == nil {
				gc = &WrappedCount{Name: strings.TrimSpace(g)}
				genres[key] = gc
			}
			gc.Plays++
		}
		return nil
	})
	if err != nil {
		return nil, err
	}

	// What was played elsewhere: after the library's, so an artist the library has keeps
	// its name and picture; a song's minutes are the year's average song.
	avg := int64(fallbackSongMs)
	if known > 0 {
		avg = knownMs / known
	}
	var elsewhereMs int64
	err = s.store.EachMusicPlayedElsewhere(ctx, scope, from, to, func(e store.MusicPlayedElsewhere) error {
		note(e.At)
		w.NotInLibrary++
		elsewhereMs += avg
		if w.First == nil || e.At.Before(w.First.At) {
			w.First = &WrappedFirst{Title: e.Title, Artist: e.Artist, At: e.At}
		}
		if e.Artist != "" {
			a := artistOf(e.Artist, "", "")
			a.Plays++
			a.ms += avg
		}
		key := Fold(e.Title) + keySep + Fold(e.Artist)
		sg := songs[key]
		if sg == nil {
			sg = &songTally{WrappedSong: WrappedSong{Title: e.Title, Artist: e.Artist}}
			songs[key] = sg
		}
		sg.Plays++
		sg.ms += avg
		return nil
	})
	if err != nil {
		return nil, err
	}

	w.Minutes = int((knownMs + elsewhereMs) / 60000)
	w.Days = len(days)
	w.Songs = len(songs)
	w.Artists = len(artists)

	var artistList []WrappedArtist
	for _, a := range artists {
		a.Minutes = int(a.ms / 60000)
		for id, n := range a.songs { // the most heard, the lowest id of equals
			if n > a.songs[a.Song] || (n == a.songs[a.Song] && (a.Song == "" || id < a.Song)) {
				a.Song = id
			}
		}
		artistList = append(artistList, a.WrappedArtist)
	}
	sort.Slice(artistList, func(i, j int) bool { return artistBefore(artistList[i], artistList[j]) })
	w.TopArtists = firstOf(artistList, wrappedTop)

	var songList, missing []WrappedSong
	for _, sg := range songs {
		sg.Minutes = int(sg.ms / 60000)
		songList = append(songList, sg.WrappedSong)
		if sg.ID == "" {
			missing = append(missing, sg.WrappedSong)
		}
	}
	songBefore := func(a, b WrappedSong) bool {
		if a.Plays != b.Plays {
			return a.Plays > b.Plays
		}
		if a.Minutes != b.Minutes {
			return a.Minutes > b.Minutes
		}
		return a.Title < b.Title
	}
	sort.Slice(songList, func(i, j int) bool { return songBefore(songList[i], songList[j]) })
	sort.Slice(missing, func(i, j int) bool { return songBefore(missing[i], missing[j]) })
	w.TopSongs = firstOf(songList, wrappedTop)
	w.Missing = firstOf(missing, wrappedMissing)

	var albumList []WrappedAlbum
	for id, al := range albums {
		// An album of which one song was heard is that song (a single, mostly): it is among
		// the songs already.
		if len(albumSongs[id]) >= 2 {
			albumList = append(albumList, *al)
		}
	}
	sort.Slice(albumList, func(i, j int) bool {
		if albumList[i].Plays != albumList[j].Plays {
			return albumList[i].Plays > albumList[j].Plays
		}
		return albumList[i].Title < albumList[j].Title
	})
	w.TopAlbums = firstOf(albumList, wrappedAlbums)

	var genreList []WrappedCount
	for _, g := range genres {
		genreList = append(genreList, *g)
	}
	sort.Slice(genreList, func(i, j int) bool {
		if genreList[i].Plays != genreList[j].Plays {
			return genreList[i].Plays > genreList[j].Plays
		}
		return genreList[i].Name < genreList[j].Name
	})
	w.TopGenres = firstOf(genreList, wrappedGenres)

	// Artists first heard this year: never before it, in the library or elsewhere.
	first, err := s.store.MusicArtistsFirstHeard(ctx, scope)
	if err != nil {
		return nil, err
	}
	earliest := map[string]time.Time{}
	for _, f := range first {
		key := Fold(f.Artist)
		if t, ok := earliest[key]; !ok || f.At.Before(t) {
			earliest[key] = f.At
		}
	}
	var fresh []WrappedArtist
	for _, a := range artistList {
		if t, ok := earliest[Fold(a.Name)]; ok && !t.Before(from) && t.Before(to) {
			fresh = append(fresh, a)
		}
	}
	w.NewArtists = len(fresh)
	w.NewArtistsTop = firstOf(fresh, wrappedNewTop)

	// The day with the most listens (the earliest of equals), and the longest run of days
	// with one or more.
	var dates []string
	for d := range days {
		dates = append(dates, d)
	}
	sort.Strings(dates)
	for _, d := range dates {
		if n := days[d]; w.BiggestDay == nil || n > w.BiggestDay.Listens {
			w.BiggestDay = &WrappedDay{Date: d, Listens: n}
		}
	}
	for i := 0; i < len(dates); {
		j := i
		for j+1 < len(dates) && nextDay(dates[j]) == dates[j+1] {
			j++
		}
		if n := j - i + 1; w.Streak == nil || n > w.Streak.Days {
			w.Streak = &WrappedStreak{Days: n, From: dates[i], To: dates[j]}
		}
		i = j + 1
	}
	return w, nil
}

func artistBefore(a, b WrappedArtist) bool {
	if a.Plays != b.Plays {
		return a.Plays > b.Plays
	}
	if a.Minutes != b.Minutes {
		return a.Minutes > b.Minutes
	}
	return a.Name < b.Name
}

// nextDay is the date after d (YYYY-MM-DD).
func nextDay(d string) string {
	t, err := time.Parse(time.DateOnly, d)
	if err != nil {
		return ""
	}
	return t.AddDate(0, 0, 1).Format(time.DateOnly)
}

func firstOf[T any](list []T, n int) []T {
	if len(list) > n {
		list = list[:n]
	}
	if list == nil {
		return []T{}
	}
	return list
}
