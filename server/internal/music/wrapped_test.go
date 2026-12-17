package music

import (
	"fmt"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/store"
)

// A year in music, worked out from the profile's listens of the library and what an
// imported history played elsewhere, in the listener's time zone.
func TestAYearInMusic(t *testing.T) {
	l := newTestLib(t)
	l.put("A/One.mp3", song{tags: tags("title", "One", "artist", "Alpha", "album", "First", "genre", "Rock"), seconds: 240})
	l.put("A/Two.mp3", song{tags: tags("title", "Two", "artist", "Alpha", "album", "First", "genre", "Rock"), seconds: 120})
	l.put("B/Single.mp3", song{tags: tags("title", "Single", "artist", "Beta", "album", "Single", "genre", "Pop"), seconds: 180})
	l.scan(false)
	id := map[string]string{}
	for _, tr := range l.tracks() {
		id[tr.Title] = tr.ID
	}
	chicago, _ := time.LoadLocation("America/Chicago")
	at := func(month time.Month, day, hour int) time.Time {
		return time.Date(2025, month, day, hour, 0, 0, 0, chicago)
	}
	listen := func(title string, when time.Time) {
		t.Helper()
		if _, err := l.st.RecordMusicPlay(l.ctx, l.scope, id[title], when, when.UnixMilli()); err != nil {
			t.Fatal(err)
		}
	}
	// 2024 is another year: Alpha was first heard then.
	listen("One", at(1, 1, 12).AddDate(-1, 0, 0))
	// 2025: a run of three days (Mar 3-5), then a day alone; Mar 4 the biggest.
	listen("One", at(3, 3, 9))
	listen("One", at(3, 4, 21))
	listen("Two", at(3, 4, 22))
	listen("Single", at(3, 4, 23))
	listen("One", at(3, 5, 8))
	listen("Two", at(7, 1, 8))
	listen("One", at(7, 1, 9)) // Jul 1: as many as Mar 4, which came first
	listen("One", at(7, 1, 10))
	// Just before 2026 in Chicago (already 2026 in UTC): 2025's.
	listen("Single", time.Date(2025, 12, 31, 23, 30, 0, 0, chicago))
	// Played elsewhere: a song the library does not have, by an artist it does not have
	// (first heard this year), and one by an artist it has, written otherwise.
	elsewhere := []store.MusicImportedEntry{
		{Service: "music", Video: "aaaaaaaaaa1", Title: "Gone Song", Artist: "Gamma", At: at(5, 1, 10)},
		{Service: "music", Video: "aaaaaaaaaa2", Title: "Gone Song", Artist: "Gamma", At: at(5, 2, 10)},
		{Service: "music", Video: "aaaaaaaaaa3", Title: "B-side", Artist: "ALPHA", At: at(5, 3, 10)},
		{Service: "video", Video: "aaaaaaaaaa4", Title: "A cat", Artist: "Cats", At: at(5, 4, 10)}, // not music
	}
	if _, err := l.st.SaveMusicImported(l.ctx, l.scope, elsewhere); err != nil {
		t.Fatal(err)
	}

	w, err := l.svc.WrappedYear(l.ctx, l.scope, 2025, chicago)
	if err != nil {
		t.Fatal(err)
	}
	if w.Year != 2025 || fmt.Sprint(w.Years) != "[2026 2025 2024]" {
		t.Errorf("year %d, years %v", w.Year, w.Years)
	}
	if w.Listens != 12 || w.NotInLibrary != 3 || w.Days != 8 || w.Songs != 5 || w.Artists != 3 {
		t.Errorf("listens %d, elsewhere %d, days %d, songs %d, artists %d", w.Listens, w.NotInLibrary, w.Days, w.Songs, w.Artists)
	}
	// Minutes: the library's own lengths (240*5 + 120*2 + 180*2 = 1800 s), and the year's
	// average song (1800 s / 9 listens) for each of the three played elsewhere.
	if want := (1800 + 3*1800/9) / 60; w.Minutes != want {
		t.Errorf("minutes %d, want %d", w.Minutes, want)
	}
	if len(w.TopArtists) != 3 || w.TopArtists[0].Name != "Alpha" || w.TopArtists[0].Plays != 8 || w.TopArtists[0].ID == "" {
		t.Errorf("top artists: %+v", w.TopArtists)
	}
	if w.TopArtists[0].Song != id["One"] {
		t.Errorf("Alpha's song played most: %q, want One's", w.TopArtists[0].Song)
	}
	for _, a := range w.TopArtists {
		if a.Name == "Gamma" && a.Song != "" {
			t.Errorf("an artist the library does not have has a song of it: %+v", a)
		}
	}
	if w.TopSongs[0].Title != "One" || w.TopSongs[0].Plays != 5 || w.TopSongs[0].ID == "" {
		t.Errorf("top songs: %+v", w.TopSongs)
	}
	if len(w.TopAlbums) != 1 || w.TopAlbums[0].Title != "First" || w.TopAlbums[0].Plays != 7 {
		t.Errorf("albums (a single is no album here): %+v", w.TopAlbums)
	}
	if len(w.TopGenres) != 2 || w.TopGenres[0] != (WrappedCount{Name: "Rock", Plays: 7}) {
		t.Errorf("genres: %+v", w.TopGenres)
	}
	if len(w.Missing) != 2 || w.Missing[0].Title != "Gone Song" || w.Missing[0].Plays != 2 || w.Missing[0].ID != "" {
		t.Errorf("not in the library: %+v", w.Missing)
	}
	if w.Months[2] != 5 || w.Months[4] != 3 || w.Months[6] != 3 || w.Months[11] != 1 {
		t.Errorf("months: %v", w.Months)
	}
	if w.Hours[23] != 2 || w.Hours[21] != 1 || w.Weekdays[1] != 6 { // Mar 4 and Jul 1 2025 were Tuesdays
		t.Errorf("hours %v, weekdays %v", w.Hours, w.Weekdays)
	}
	if w.NewArtists != 2 || len(w.NewArtistsTop) != 2 {
		t.Errorf("new artists (Beta and Gamma; Alpha was heard in 2024): %d %+v", w.NewArtists, w.NewArtistsTop)
	}
	if w.BiggestDay == nil || *w.BiggestDay != (WrappedDay{Date: "2025-03-04", Listens: 3}) {
		t.Errorf("biggest day: %+v", w.BiggestDay)
	}
	if w.Streak == nil || *w.Streak != (WrappedStreak{Days: 3, From: "2025-03-03", To: "2025-03-05"}) {
		t.Errorf("streak: %+v", w.Streak)
	}
	if w.First == nil || w.First.Title != "One" || !w.First.At.Equal(at(3, 3, 9)) {
		t.Errorf("first: %+v", w.First)
	}

	// A year with nothing: empty lists, not none.
	none, err := l.svc.WrappedYear(l.ctx, l.scope, 2019, chicago)
	if err != nil || none.Listens != 0 || none.TopArtists == nil || none.TopSongs == nil || none.Streak != nil {
		t.Errorf("an empty year: %+v, %v", none, err)
	}

	// Asked for no year in a year with nothing yet, the story is the last year with listens.
	was := wrappedNow
	wrappedNow = func() time.Time { return time.Date(2027, 1, 2, 12, 0, 0, 0, chicago) }
	defer func() { wrappedNow = was }()
	latest, err := l.svc.WrappedYear(l.ctx, l.scope, 0, chicago)
	if err != nil || latest.Year != 2026 {
		t.Errorf("no year asked for, early in 2027: %d, %v (want 2026, the last with listens)", latest.Year, err)
	}

	// In January's first half the story is of the year just ended even when the new one has
	// listens already (Wrapped's season, Dec 1 - Jan 15, as the apps show its card); from the
	// 16th, the new year's. Read in the listener's own zone.
	listen("One", time.Date(2027, 1, 1, 10, 0, 0, 0, chicago))
	for _, c := range []struct {
		now  time.Time
		loc  *time.Location
		want int
	}{
		{time.Date(2027, 1, 10, 12, 0, 0, 0, chicago), chicago, 2026},
		{time.Date(2027, 1, 16, 12, 0, 0, 0, chicago), chicago, 2027},
		// 05:00 UTC on the 16th: still the 15th in Chicago, already the 16th in Tokyo.
		{time.Date(2027, 1, 16, 5, 0, 0, 0, time.UTC), chicago, 2026},
		{time.Date(2027, 1, 16, 5, 0, 0, 0, time.UTC), tokyo(t), 2027},
	} {
		wrappedNow = func() time.Time { return c.now }
		w, err := l.svc.WrappedYear(l.ctx, l.scope, 0, c.loc)
		if err != nil || w.Year != c.want {
			t.Errorf("no year asked for at %v in %v: %d, %v (want %d)", c.now, c.loc, w.Year, err, c.want)
		}
	}
	if got := WrappedDefaultYear(time.Date(2027, 1, 5, 0, 0, 0, 0, time.UTC), []int{2027, 2025}); got != 2027 {
		t.Errorf("the year just ended has no listens: %d (want 2027)", got)
	}
}

func tokyo(t *testing.T) *time.Location {
	loc, err := time.LoadLocation("Asia/Tokyo")
	if err != nil {
		t.Fatal(err)
	}
	return loc
}
