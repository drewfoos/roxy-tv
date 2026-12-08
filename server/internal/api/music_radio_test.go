package api

import (
	"os"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

type radioAnswer struct {
	Tracks []model.MusicTrack `json:"tracks"`
	Seed   *int64             `json:"seed"`
}

// A radio is a run of songs that go with a song, an artist or an album: the closest
// first, the song it was asked for at its head, every song once.
//
// The library (browseWorld): Ann's album Red (Apple, Berry: rock, 1999), Bob's album Blue
// (Elder, Fig: pop, 2005), Bob's Cherry (pop and rock, 2010), Cy's Date (no tags).
func TestMusicRadio(t *testing.T) {
	w := browseWorld(t)
	var all musicList
	w.get("/v1/music/tracks?sort=title", w.aliceTok, 200, &all)
	song := map[string]model.MusicTrack{}
	for _, tr := range all.Tracks {
		song[tr.Title] = tr
	}
	titles := func(r radioAnswer) string { return trackTitles(r.Tracks) }

	// From a song: itself; its album mate (same artist, genre, year, album) is the closest
	// and comes after one song by someone else (one artist's songs are kept apart); the
	// song that shares nothing with it is last, whatever chance does in between.
	orders := map[string]bool{}
	for seed := 1; seed <= 12; seed++ {
		var r radioAnswer
		w.get("/v1/music/radio?track="+song["Apple"].ID+"&seed="+itoa(int64(seed)), w.aliceTok, 200, &r)
		got := strings.Split(titles(r), " | ")
		if len(got) != 6 || got[0] != "Apple" || got[1] == "Berry" || got[2] != "Berry" || got[5] != "Date" {
			t.Fatalf("radio %d from Apple: %v", seed, got)
		}
		seen := map[string]bool{}
		for _, title := range got {
			if seen[title] {
				t.Fatalf("radio %d has %s twice: %v", seed, title, got)
			}
			seen[title] = true
		}
		if r.Seed == nil || *r.Seed != int64(seed) {
			t.Errorf("radio %d says its seed is %v", seed, r.Seed)
		}
		orders[titles(r)] = true
	}
	// Chance has its part between the ends: twelve seeds are not twelve times one radio.
	if len(orders) < 2 {
		t.Errorf("twelve seeds gave one and the same radio: %v", orders)
	}

	// The same number is the same radio; with none, one is drawn and named, and asking
	// with that one gives the same run again.
	var first, again, drawn, same radioAnswer
	w.get("/v1/music/radio?track="+song["Cherry"].ID+"&seed=5", w.aliceTok, 200, &first)
	w.get("/v1/music/radio?track="+song["Cherry"].ID+"&seed=5", w.aliceTok, 200, &again)
	if titles(first) != titles(again) {
		t.Errorf("one seed, two radios: %q and %q", titles(first), titles(again))
	}
	w.get("/v1/music/radio?track="+song["Cherry"].ID, w.aliceTok, 200, &drawn)
	if drawn.Seed == nil {
		t.Fatal("a radio asked for without a seed does not say which it drew")
	}
	w.get("/v1/music/radio?track="+song["Cherry"].ID+"&seed="+itoa(*drawn.Seed), w.aliceTok, 200, &same)
	if titles(drawn) != titles(same) {
		t.Errorf("the seed a radio named gave another radio: %q and %q", titles(drawn), titles(same))
	}

	// From an artist: their songs (Bob has three) lead, each followed by one of someone
	// else's while there are any; the song with nothing in common is last.
	var r radioAnswer
	w.get("/v1/music/radio?artist="+song["Elder"].ArtistID+"&seed=3", w.aliceTok, 200, &r)
	got := strings.Split(titles(r), " | ")
	if len(got) != 6 || got[5] != "Date" {
		t.Fatalf("Bob's radio: %v", got)
	}
	for _, i := range []int{0, 2, 4} {
		if title := got[i]; title != "Elder" && title != "Fig" && title != "Cherry" {
			t.Errorf("Bob's radio %v: %s at %d is not his", got, title, i)
		}
	}
	// From an album: its songs first.
	w.get("/v1/music/radio?album="+song["Apple"].AlbumID+"&seed=3", w.aliceTok, 200, &r)
	got = strings.Split(titles(r), " | ")
	if len(got) != 6 || !(got[0] == "Apple" && got[2] == "Berry" || got[0] == "Berry" && got[2] == "Apple") {
		t.Errorf("the radio of the album Red: %v", got)
	}

	// The songs are the caller's: with their favourites on them.
	if rec := w.do("POST", "/v1/music/favorites/track/"+song["Berry"].ID, w.aliceTok, nil); rec.Code != 204 {
		t.Fatalf("favourite: %d", rec.Code)
	}
	w.get("/v1/music/radio?track="+song["Apple"].ID+"&seed=1", w.aliceTok, 200, &r)
	if r.Tracks[2].Title != "Berry" || !r.Tracks[2].Favorite {
		t.Errorf("a favourite in a radio: %+v", r.Tracks[2])
	}
	w.get("/v1/music/radio?track="+song["Apple"].ID+"&seed=1", w.adminTok, 200, &r)
	if r.Tracks[2].Title != "Berry" || r.Tracks[2].Favorite {
		t.Errorf("someone else's favourite shows in another profile's radio: %+v", r.Tracks[2])
	}

	// How long: as many as asked for, fifty when no number is given, two hundred at most.
	w.get("/v1/music/radio?track="+song["Apple"].ID+"&limit=2&seed=1", w.aliceTok, 200, &r)
	if titles(r) != "Apple | Berry" {
		t.Errorf("a radio of two: %q", titles(r))
	}
	oldDefault, oldMax := radioDefault, radioMax
	t.Cleanup(func() { radioDefault, radioMax = oldDefault, oldMax })
	radioDefault, radioMax = 3, 4
	for query, want := range map[string]int{"": 3, "&limit=0": 3, "&limit=4": 4, "&limit=5": 4, "&limit=900": 4, "&limit=1": 1} {
		w.get("/v1/music/radio?track="+song["Apple"].ID+query, w.aliceTok, 200, &r)
		if len(r.Tracks) != want {
			t.Errorf("radio%s: %d songs, want %d", query, len(r.Tracks), want)
		}
	}
	radioDefault, radioMax = oldDefault, oldMax

	// One thing to make it from, and one that is there.
	for path, want := range map[string]int{
		"/v1/music/radio": 400,
		"/v1/music/radio?track=" + song["Apple"].ID + "&artist=" + song["Apple"].ArtistID:      400,
		"/v1/music/radio?album=" + song["Apple"].AlbumID + "&artist=" + song["Apple"].ArtistID: 400,
		"/v1/music/radio?track=nothing":  404,
		"/v1/music/radio?artist=nothing": 404,
		"/v1/music/radio?album=nothing":  404,
	} {
		if rec := w.do("GET", path, w.aliceTok, nil); rec.Code != want {
			t.Errorf("GET %s: %d, want %d: %s", path, rec.Code, want, rec.Body.String())
		}
	}
	if rec := w.do("GET", "/v1/music/radio?track="+song["Apple"].ID, "", nil); rec.Code != 401 {
		t.Errorf("a radio without signing in: %d", rec.Code)
	}

	// A song whose file goes is in no radio any more, and cannot start one: the radio
	// follows the library.
	if err := os.Remove(w.root + "/Ann/Red/02 - Berry.mp3"); err != nil {
		t.Fatal(err)
	}
	w.do("POST", "/v1/music/scan", w.adminTok, nil)
	w.scanned()
	w.get("/v1/music/radio?track="+song["Apple"].ID+"&seed=1", w.aliceTok, 200, &r)
	if got := titles(r); strings.Contains(got, "Berry") || len(r.Tracks) != 5 {
		t.Errorf("after Berry's file went: %q", got)
	}
	if rec := w.do("GET", "/v1/music/radio?track="+song["Berry"].ID, w.aliceTok, nil); rec.Code != 404 {
		t.Errorf("a radio from a song whose file went: %d", rec.Code)
	}
	// ... and a song that comes is in the next one.
	w.song("Ann/Red/03 - Grape.mp3", nil, "title", "Grape", "artist", "Ann", "album", "Red", "track", "3", "date", "1999", "genre", "Rock")
	w.do("POST", "/v1/music/scan", w.adminTok, nil)
	w.scanned()
	w.get("/v1/music/radio?track="+song["Apple"].ID+"&seed=1", w.aliceTok, 200, &r)
	if got := strings.Split(titles(r), " | "); len(got) != 6 || got[2] != "Grape" {
		t.Errorf("after Grape came: %v", got)
	}
}

// Someone who only ever is a guest has a radio too: made from the songs they are on.
func TestMusicRadioOfAGuest(t *testing.T) {
	w := newMusicWorld(t)
	w.song("Ann/One.mp3", nil, "title", "One", "artist", "Ann feat. Zed", "genre", "Rock", "date", "2000")
	w.song("Ann/Two.mp3", nil, "title", "Two", "artist", "Ann", "genre", "Rock", "date", "2001")
	w.song("Bob/Three.mp3", nil, "title", "Three", "artist", "Bob", "genre", "Jazz", "date", "1960")
	if rec := w.do("POST", "/v1/music/folders", w.adminTok, map[string]string{"path": w.root}); rec.Code != 201 {
		t.Fatalf("adding the folder: %d %s", rec.Code, rec.Body.String())
	}
	w.scanned()
	var artists musicList
	w.get("/v1/music/artists?guests=1", w.aliceTok, 200, &artists)
	var zed string
	for _, a := range artists.Artists {
		if a.Name == "Zed" {
			zed = a.ID
		}
	}
	if zed == "" {
		t.Fatalf("the guest is not among the artists: %s", artistNames(artists.Artists))
	}
	var r radioAnswer
	w.get("/v1/music/radio?artist="+zed+"&seed=1", w.aliceTok, 200, &r)
	// The song they are on and the other song of the artist they were on it with, in the
	// order chance gives; the jazz of forty years before, which has nothing to do with
	// either, after both.
	if got := trackTitles(r.Tracks); got != "One | Two | Three" && got != "Two | One | Three" {
		t.Errorf("the radio of someone who is only ever a guest: %q", got)
	}
}
