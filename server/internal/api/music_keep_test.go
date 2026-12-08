package api

import (
	"encoding/json"
	"net/http"
	"os"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// What a client that keeps what it read needs of the music lists: every list in pages of
// one size, counters that say whether anything changed, and answers that say "what you
// hold is still it" instead of being sent again.

// pagesOf sets how many rows a request lists, for one test (a thousand files to meet the
// real number would take longer than everything else in this package).
func pagesOf(t *testing.T, n int) {
	t.Helper()
	old := musicPageMax
	musicPageMax = n
	t.Cleanup(func() { musicPageMax = old })
}

func TestMusicPageOfARequest(t *testing.T) {
	for query, want := range map[string][2]int{
		"":                   {1000, 0},
		"?limit=0":           {1000, 0},
		"?limit=5000":        {1000, 0},
		"?limit=-3":          {1000, 0},
		"?limit=words":       {1000, 0},
		"?limit=7":           {7, 0},
		"?limit=7&offset=21": {7, 21},
		"?offset=40":         {1000, 40},
		"?offset=-1":         {1000, 0},
		"?limit=1000":        {1000, 0},
		"?limit=1001":        {1000, 0},
	} {
		r, _ := http.NewRequest("GET", "/v1/music/albums"+query, nil)
		if limit, offset := musicPage(r); limit != want[0] || offset != want[1] {
			t.Errorf("%q: limit %d offset %d, want %v", query, limit, offset, want)
		}
	}
}

// Songs, albums and artists are all read the same way: a page at most, whatever is asked
// for, with the total beside it. (Albums and artists came whole, however many.)
func TestMusicListsComeInPages(t *testing.T) {
	w := browseWorld(t)
	var all musicList
	w.get("/v1/music/tracks?sort=title", w.aliceTok, 200, &all)
	id := map[string]string{}
	for _, tr := range all.Tracks {
		id[tr.Title] = tr.ID
	}
	var bob model.MusicArtist
	var red model.MusicAlbum
	w.get("/v1/music/artists", w.aliceTok, 200, &all)
	for _, a := range all.Artists {
		if a.Name == "Bob" {
			bob = a
		}
	}
	w.get("/v1/music/albums", w.aliceTok, 200, &all)
	for _, a := range all.Albums {
		if a.Title == "Red" {
			red = a
		}
	}

	// Songs asked for by their ids come in the order asked, all of them, with no limit named.
	var list musicList
	w.get("/v1/music/tracks?ids="+id["Fig"]+","+id["Apple"]+","+id["Date"], w.aliceTok, 200, &list)
	if got := trackTitles(list.Tracks); got != "Fig | Apple | Date" {
		t.Errorf("songs by their ids: %q", got)
	}

	pagesOf(t, 2)
	for _, q := range []string{"", "?limit=0", "?limit=50", "?sort=title&limit=3"} {
		w.get("/v1/music/tracks"+q, w.aliceTok, 200, &list)
		if len(list.Tracks) != 2 || list.Total != 6 {
			t.Errorf("tracks%s: %d of %d, want a page of 2 of 6", q, len(list.Tracks), list.Total)
		}
	}
	w.get("/v1/music/tracks?sort=title&offset=4", w.aliceTok, 200, &list)
	if got := trackTitles(list.Tracks); got != "Elder | Fig" {
		t.Errorf("the third page of songs: %q", got)
	}
	w.get("/v1/music/artists", w.aliceTok, 200, &list)
	if artistNames(list.Artists) != "Ann | Bob" || list.Total != 3 {
		t.Errorf("artists with no limit named: %q of %d", artistNames(list.Artists), list.Total)
	}
	w.get("/v1/music/artists?limit=1000&offset=2", w.aliceTok, 200, &list)
	if artistNames(list.Artists) != "Cy" {
		t.Errorf("the second page of artists: %q", artistNames(list.Artists))
	}
	// More ids than a page holds: said, not cut short (the rest would look removed).
	if rec := w.do("GET", "/v1/music/tracks?ids="+id["Fig"]+","+id["Apple"]+","+id["Date"], w.aliceTok, nil); rec.Code != 400 || !strings.Contains(rec.Body.String(), "at most 2") {
		t.Errorf("three ids where a request takes two: %d %s", rec.Code, rec.Body.String())
	}
	w.get("/v1/music/tracks?ids="+id["Fig"]+","+id["Apple"], w.aliceTok, 200, &list)
	if got := trackTitles(list.Tracks); got != "Fig | Apple" {
		t.Errorf("as many ids as a request takes: %q", got)
	}

	// An artist's page and an album's are bounded the same way; the counts on them say
	// when there is more.
	var artist struct {
		Artist model.MusicArtist  `json:"artist"`
		Tracks []model.MusicTrack `json:"tracks"`
		Albums []model.MusicAlbum `json:"albums"`
	}
	w.get("/v1/music/artists/"+bob.ID, w.aliceTok, 200, &artist)
	if len(artist.Tracks) != 2 || artist.Artist.TrackCount != 3 {
		t.Errorf("an artist of three songs: %d listed, trackCount %d", len(artist.Tracks), artist.Artist.TrackCount)
	}
	pagesOf(t, 1)
	w.get("/v1/music/albums", w.aliceTok, 200, &list)
	if len(list.Albums) != 1 || list.Total != 2 {
		t.Errorf("albums with no limit named: %d of %d", len(list.Albums), list.Total)
	}
	var album struct {
		Album  model.MusicAlbum   `json:"album"`
		Tracks []model.MusicTrack `json:"tracks"`
	}
	w.get("/v1/music/albums/"+red.ID, w.aliceTok, 200, &album)
	if len(album.Tracks) != 1 || album.Album.TrackCount != 2 {
		t.Errorf("an album of two songs: %d listed, trackCount %d", len(album.Tracks), album.Album.TrackCount)
	}
}

func decode(t *testing.T, b []byte, out any) {
	t.Helper()
	if err := json.Unmarshal(b, out); err != nil {
		t.Fatalf("%v in %s", err, b)
	}
}

type musicCounters struct {
	Version  int64 `json:"version"`
	Marks    int64 `json:"marks"`
	Scanning bool  `json:"scanning"`
}

func (w *musicWorld) counters(tok string) musicCounters {
	w.t.Helper()
	var c musicCounters
	w.get("/v1/music/version", tok, 200, &c)
	return c
}

// The library's counter moves when the music changes and only then; a profile's counter
// moves with what that profile notes, and nobody else's.
func TestMusicVersionAndMarks(t *testing.T) {
	w := browseWorld(t)
	start := w.counters(w.aliceTok)
	if start.Version == 0 {
		t.Fatal("a library that was just read has a version")
	}
	if start.Marks != 0 {
		t.Errorf("a profile that noted nothing: marks %d", start.Marks)
	}

	// Every list says which state it was read from, and so does the first screen.
	for _, path := range []string{"/v1/music", "/v1/music/tracks", "/v1/music/albums", "/v1/music/artists", "/v1/music/genres"} {
		var got struct {
			Version *int64 `json:"version"`
		}
		w.get(path, w.aliceTok, 200, &got)
		if got.Version == nil || *got.Version != start.Version {
			t.Errorf("%s: version %v, want %d", path, got.Version, start.Version)
		}
	}

	// Looked at again with nothing changed, and read again from the files with nothing
	// changed: the same library. (The catalog of albums and artists is brought in line
	// with the songs on every pass.)
	for _, force := range []bool{false, true} {
		w.do("POST", "/v1/music/scan", w.adminTok, map[string]bool{"force": force})
		w.scanned()
		if got := w.counters(w.aliceTok); got != start {
			t.Errorf("after a pass that found nothing new (force %v): %+v, was %+v", force, got, start)
		}
	}

	var list musicList
	w.get("/v1/music/tracks?sort=title", w.aliceTok, 200, &list)
	apple, berry := list.Tracks[0].ID, list.Tracks[1].ID
	last := start
	// step runs something the profile does and wants its counter moved, the library's not.
	step := func(what string, do func()) {
		t.Helper()
		adminBefore := w.counters(w.adminTok)
		do()
		got := w.counters(w.aliceTok)
		if got.Marks <= last.Marks {
			t.Errorf("%s: marks %d, was %d", what, got.Marks, last.Marks)
		}
		if got.Version != start.Version {
			t.Errorf("%s moved the library's version: %d, was %d", what, got.Version, start.Version)
		}
		if after := w.counters(w.adminTok); after != adminBefore {
			t.Errorf("%s moved another profile's counters: %+v, were %+v", what, after, adminBefore)
		}
		last = got
	}
	ok := func(method, path string, body any, want int) {
		t.Helper()
		if rec := w.do(method, path, w.aliceTok, body); rec.Code != want {
			t.Fatalf("%s %s: %d %s", method, path, rec.Code, rec.Body.String())
		}
	}
	step("a favourite", func() { ok("POST", "/v1/music/favorites/track/"+apple, nil, 204) })
	step("a favourite taken back", func() { ok("DELETE", "/v1/music/favorites/track/"+apple, nil, 204) })
	step("a listen", func() { ok("POST", "/v1/music/tracks/"+apple+"/played", map[string]any{}, 200) })
	var made struct {
		ID string `json:"id"`
	}
	step("a playlist made", func() {
		rec := w.do("POST", "/v1/music/playlists", w.aliceTok, map[string]any{"name": "Mine"})
		if rec.Code != 201 {
			t.Fatalf("making a playlist: %d %s", rec.Code, rec.Body.String())
		}
		decode(t, rec.Body.Bytes(), &made)
	})
	step("songs put in it", func() {
		ok("POST", "/v1/music/playlists/"+made.ID+"/tracks", map[string]any{"trackIds": []string{apple, berry}}, 200)
	})
	var pl struct {
		Tracks []struct {
			EntryID int64 `json:"entryId"`
		} `json:"tracks"`
	}
	w.get("/v1/music/playlists/"+made.ID, w.aliceTok, 200, &pl)
	if len(pl.Tracks) != 2 {
		t.Fatalf("the playlist: %+v", pl)
	}
	step("its order turned", func() {
		ok("PUT", "/v1/music/playlists/"+made.ID+"/order", map[string]any{"entryIds": []int64{pl.Tracks[1].EntryID, pl.Tracks[0].EntryID}}, 200)
	})
	step("a song taken out", func() {
		ok("POST", "/v1/music/playlists/"+made.ID+"/remove", map[string]any{"entryIds": []int64{pl.Tracks[0].EntryID}}, 200)
	})
	step("its name changed", func() { ok("PATCH", "/v1/music/playlists/"+made.ID, map[string]any{"name": "Ours"}, 200) })
	step("the playlist deleted", func() { ok("DELETE", "/v1/music/playlists/"+made.ID, nil, 204) })

	// The music itself changing moves the library's counter, and no profile's.
	change := func(what string, do func()) {
		t.Helper()
		before := w.counters(w.aliceTok)
		do()
		w.do("POST", "/v1/music/scan", w.adminTok, map[string]bool{"force": true})
		w.scanned()
		got := w.counters(w.aliceTok)
		if got.Version <= before.Version {
			t.Errorf("%s: version %d, was %d", what, got.Version, before.Version)
		}
		if got.Marks != before.Marks {
			t.Errorf("%s moved the profile's marks: %d, was %d", what, got.Marks, before.Marks)
		}
	}
	change("a song given another title", func() {
		w.song("Cy/Date.mp3", nil, "title", "Date (Live)", "artist", "Cy", "__duration", "50")
	})
	change("a song's file gone", func() {
		if err := os.Remove(w.root + "/Bob/Cherry.mp3"); err != nil {
			t.Fatal(err)
		}
	})
	change("a song added", func() { w.song("Cy/Elm.mp3", nil, "title", "Elm", "artist", "Cy") })

	// The counters are the caller's own business: not without signing in. (Said in the
	// form every error has; it was {"Message": "Unauthorized"}, which no client reads.)
	rec := w.do("GET", "/v1/music/version", "", nil)
	var said struct{ Error, Code string }
	if err := json.Unmarshal(rec.Body.Bytes(), &said); rec.Code != 401 || err != nil || said.Code != "unauthorized" || said.Error == "" ||
		!strings.HasPrefix(rec.Header().Get("Content-Type"), "application/json") {
		t.Errorf("without a login: %d %q %s", rec.Code, rec.Header().Get("Content-Type"), rec.Body.String())
	}
}

// What can be read can be kept: an answer names itself, and asked about again by that
// name it is not sent a second time.
func TestMusicAnswersCanBeKept(t *testing.T) {
	w := browseWorld(t)
	var list musicList
	w.get("/v1/music/tracks?sort=title", w.aliceTok, 200, &list)
	apple := list.Tracks[0]
	rec := w.do("POST", "/v1/music/playlists", w.aliceTok, map[string]any{"name": "Mine", "trackIds": []string{apple.ID}})
	if rec.Code != 201 {
		t.Fatalf("making a playlist: %d %s", rec.Code, rec.Body.String())
	}
	var made struct {
		ID string `json:"id"`
	}
	decode(t, rec.Body.Bytes(), &made)
	if err := os.WriteFile(w.root+"/Ann/Red/01 - Apple.lrc", []byte("[00:01.00]An apple a day\n[00:05.00]keeps the doctor away\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	w.do("POST", "/v1/music/scan", w.adminTok, map[string]bool{"force": true})
	w.scanned()

	paths := []string{
		"/v1/music", "/v1/music/tracks?sort=title", "/v1/music/tracks/" + apple.ID, "/v1/music/tracks/" + apple.ID + "/lyrics",
		"/v1/music/albums", "/v1/music/albums/" + apple.AlbumID, "/v1/music/artists", "/v1/music/artists/" + apple.ArtistID,
		"/v1/music/genres", "/v1/music/search?q=apple", "/v1/music/search", "/v1/music/playlists", "/v1/music/playlists/" + made.ID,
	}
	with := func(tag string) func(*http.Request) {
		return func(r *http.Request) { r.Header.Set("If-None-Match", tag) }
	}
	for _, path := range paths {
		first := w.do("GET", path, w.aliceTok, nil)
		tag := first.Header().Get("ETag")
		if first.Code != 200 || !strings.HasPrefix(tag, `W/"`) || first.Body.Len() == 0 {
			t.Errorf("%s: %d, ETag %q, %d bytes", path, first.Code, tag, first.Body.Len())
			continue
		}
		if cc := first.Header().Get("Cache-Control"); cc != "private, no-cache" {
			t.Errorf("%s: Cache-Control %q", path, cc)
		}
		if vary := strings.Join(first.Header().Values("Vary"), ", "); !strings.Contains(vary, "Authorization") || !strings.Contains(vary, "X-Roxy-Profile") {
			t.Errorf("%s: Vary %q", path, vary)
		}
		if ct := first.Header().Get("Content-Type"); !strings.HasPrefix(ct, "application/json") {
			t.Errorf("%s: Content-Type %q", path, ct)
		}
		again := w.do("GET", path, w.aliceTok, nil, with(tag))
		if again.Code != http.StatusNotModified || again.Body.Len() != 0 || again.Header().Get("ETag") != tag {
			t.Errorf("%s asked about by its name: %d, %d bytes, ETag %q", path, again.Code, again.Body.Len(), again.Header().Get("ETag"))
		}
		// Something else was kept: the answer is sent.
		if other := w.do("GET", path, w.aliceTok, nil, with(`W/"000000000000000000000000"`)); other.Code != 200 || other.Body.String() != first.Body.String() {
			t.Errorf("%s asked about by another name: %d", path, other.Code)
		}
	}

	// What the profile notes changes what its lists say: the kept list is no longer it.
	path := "/v1/music/tracks?sort=title"
	tag := w.do("GET", path, w.aliceTok, nil).Header().Get("ETag")
	if rec := w.do("POST", "/v1/music/favorites/track/"+apple.ID, w.aliceTok, nil); rec.Code != 204 {
		t.Fatalf("favourite: %d", rec.Code)
	}
	after := w.do("GET", path, w.aliceTok, nil, with(tag))
	if after.Code != 200 || after.Header().Get("ETag") == tag || !strings.Contains(after.Body.String(), `"favorite":true`) {
		t.Errorf("the songs after a favourite: %d, ETag %q (was %q)", after.Code, after.Header().Get("ETag"), tag)
	}
	// ... and it is that profile's answer only: someone else's kept list is not confirmed by it.
	if other := w.do("GET", path, w.adminTok, nil, with(after.Header().Get("ETag"))); other.Code != 200 {
		t.Errorf("another profile, asking by the first one's name: %d", other.Code)
	}
	// An answer that is an error is not something to keep.
	if rec := w.do("GET", "/v1/music/tracks/nothing", w.aliceTok, nil); rec.Code != 404 || rec.Header().Get("ETag") != "" {
		t.Errorf("a song that is not there: %d, ETag %q", rec.Code, rec.Header().Get("ETag"))
	}
}

func TestTagMatches(t *testing.T) {
	const tag = `W/"abc"`
	for header, want := range map[string]bool{
		`W/"abc"`:          true,
		`"abc"`:            true, // a weak comparison: the same answer under either form
		`"x", W/"abc"`:     true,
		` "x" ,  "abc" `:   true,
		`*`:                true,
		``:                 false,
		`W/"abcd"`:         false,
		`"x", "y"`:         false,
		`abc`:              false,
		`W/"ab", W/"c"`:    false,
		`"abc"; q=1, "zz"`: false,
	} {
		if got := tagMatches(header, tag); got != want {
			t.Errorf("If-None-Match %q against %s: %v, want %v", header, tag, got, want)
		}
	}
}

// A favourite is put on what is there. A song whose file went is kept, hidden, for a
// while; a mark on it (or on an album or artist left with nothing else) could be neither
// seen nor taken back.
func TestMusicFavouritesAreForWhatIsThere(t *testing.T) {
	w := browseWorld(t)
	var all musicList
	w.get("/v1/music/tracks?sort=title", w.aliceTok, 200, &all)
	byTitle := map[string]model.MusicTrack{}
	for _, tr := range all.Tracks {
		byTitle[tr.Title] = tr
	}
	date, apple, elder := byTitle["Date"], byTitle["Apple"], byTitle["Elder"]

	// Cy's only song goes, and both songs of Ann's album.
	for _, f := range []string{"/Cy/Date.mp3", "/Ann/Red/01 - Apple.mp3", "/Ann/Red/02 - Berry.mp3"} {
		if err := os.Remove(w.root + f); err != nil {
			t.Fatal(err)
		}
	}
	w.do("POST", "/v1/music/scan", w.adminTok, nil)
	w.scanned()
	var n int
	if err := w.st.DB().QueryRow(`SELECT COUNT(*) FROM music_tracks WHERE id IN (?, ?) AND missing_since IS NOT NULL`, date.ID, apple.ID).Scan(&n); err != nil || n != 2 {
		t.Fatalf("the songs whose files went are kept, hidden: %d rows (%v)", n, err)
	}
	for what, path := range map[string]string{
		"a song whose file went":            "track/" + date.ID,
		"an artist with no song left":       "artist/" + date.ArtistID,
		"an album with no song left":        "album/" + apple.AlbumID,
		"a song that never was":             "track/nothing",
		"a kind of thing nobody can favour": "genre/Rock",
	} {
		if rec := w.do("POST", "/v1/music/favorites/"+path, w.aliceTok, nil); rec.Code != 404 {
			t.Errorf("a favourite on %s: %d", what, rec.Code)
		}
	}
	if err := w.st.DB().QueryRow(`SELECT COUNT(*) FROM music_user_data`).Scan(&n); err != nil || n != 0 {
		t.Errorf("marks were kept for what is not there: %d (%v)", n, err)
	}
	for what, path := range map[string]string{
		"a song that is there": "track/" + elder.ID,
		"its artist":           "artist/" + elder.ArtistID,
		"its album":            "album/" + elder.AlbumID,
	} {
		if rec := w.do("POST", "/v1/music/favorites/"+path, w.aliceTok, nil); rec.Code != 204 {
			t.Errorf("a favourite on %s: %d %s", what, rec.Code, rec.Body.String())
		}
	}
}
