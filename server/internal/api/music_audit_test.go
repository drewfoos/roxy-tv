package api

import (
	"archive/zip"
	"bytes"
	"compress/flate"
	"encoding/binary"
	"encoding/json"
	"github.com/roxy-media/roxy/server/internal/music"
	"github.com/roxy-media/roxy/server/internal/store"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"reflect"
	"strconv"
	"strings"
	"sync"
	"testing"
	"time"
)

// What an audit of the music API found (2026-12-13), each as the request that showed it.

// A genre's name made only of what a genre's key leaves out ("-", a space) is a genre
// nothing has. It was "no filter", and the whole library came back as that genre's.
func TestMusicGenreThatFoldsToNothingIsNoFilterForEverything(t *testing.T) {
	w := browseWorld(t)
	for _, g := range []string{"-", "%20", "_", "-%20_"} {
		for _, list := range []string{"tracks", "albums", "artists"} {
			var got musicList
			w.get("/v1/music/"+list+"?genre="+g, w.aliceTok, 200, &got)
			if got.Total != 0 || len(got.Tracks)+len(got.Albums)+len(got.Artists) != 0 {
				t.Errorf("%s?genre=%s: %d in all, %d listed; want none", list, g, got.Total, len(got.Tracks)+len(got.Albums)+len(got.Artists))
			}
		}
	}
	var rock musicList
	w.get("/v1/music/tracks?genre=rock", w.aliceTok, 200, &rock)
	if rock.Total != 3 {
		t.Errorf("a genre that is one: %d songs, want 3", rock.Total)
	}
}

// "Which of these songs are still there?", asked about none, is answered "none".
func TestMusicIdsNamedWithNoneInThemListNothing(t *testing.T) {
	w := browseWorld(t)
	for _, q := range []string{"ids=", "ids=,", "ids=%20", "ids=nope"} {
		var got musicList
		w.get("/v1/music/tracks?"+q, w.aliceTok, 200, &got)
		if got.Total != 0 || len(got.Tracks) != 0 {
			t.Errorf("tracks?%s: %d in all, %d listed; want none", q, got.Total, len(got.Tracks))
		}
	}
	var all musicList
	w.get("/v1/music/tracks", w.aliceTok, 200, &all)
	if all.Total != 6 {
		t.Errorf("without ids: %d songs, want 6", all.Total)
	}
}

// A listen is named by the time its player gave. A body that cannot be read was taken as
// "no time given", and every sending of it was one more listen.
func TestMusicPlayedBodyThatCannotBeReadIsRefused(t *testing.T) {
	w := browseWorld(t)
	id := w.songIDs()["Apple"]
	post := func(raw string) *httptest.ResponseRecorder {
		t.Helper()
		return w.do("POST", "/v1/music/tracks/"+id+"/played", w.aliceTok, nil, func(r *http.Request) { r.Body = io.NopCloser(strings.NewReader(raw)) })
	}
	for _, raw := range []string{`{"at": 1796000000000.5}`, `{"at": "1796000000000"}`, `not json at all`, `{"at":`} {
		for i := 0; i < 2; i++ {
			if rec := post(raw); rec.Code != 400 {
				t.Errorf("%s: %d %s, want 400", raw, rec.Code, rec.Body.String())
			}
		}
	}
	var got struct {
		PlayCount int  `json:"playCount"`
		Counted   bool `json:"counted"`
	}
	// No body at all is a listen now, as it was.
	rec := w.do("POST", "/v1/music/tracks/"+id+"/played", w.aliceTok, nil)
	if err := json.Unmarshal(rec.Body.Bytes(), &got); err != nil || rec.Code != 200 || !got.Counted || got.PlayCount != 1 {
		t.Errorf("no body: %d %s (the refused ones must not have counted)", rec.Code, rec.Body.String())
	}
}

// Every file of an archive has a name of its own, also when a song is called what a
// second copy of another would be called.
func TestMusicArchiveNamesAreEachTheirOwn(t *testing.T) {
	w := browseWorld(t)
	w.song("Ann/Twins/a.mp3", nil, "title", "Same", "artist", "Ann", "album", "Twins", "track", "1")
	w.song("Ann/Twins/b.mp3", nil, "title", "Same", "artist", "Ann", "album", "Twins", "track", "1", "comment", "another file")
	w.song("Ann/Twins/c.mp3", nil, "title", "Same (2)", "artist", "Ann", "album", "Twins", "track", "1")
	w.song("Ann/Twins/d.mp3", nil, "title", "Same", "artist", "Ann", "album", "Twins", "track", "1", "comment", "a third")
	w.do("POST", "/v1/music/scan", w.adminTok, nil)
	w.scanned()
	var albums musicList
	w.get("/v1/music/albums", w.aliceTok, 200, &albums)
	for _, a := range albums.Albums {
		if a.Title != "Twins" {
			continue
		}
		names, _, _ := unzip(t, w.do("GET", "/v1/music/albums/"+a.ID+"/download", w.aliceTok, nil).Body.Bytes())
		seen := map[string]bool{}
		for _, n := range names {
			if seen[strings.ToLower(n)] {
				t.Errorf("two files named %q in one archive: %q", n, names)
			}
			seen[strings.ToLower(n)] = true
		}
		if len(names) != 4 {
			t.Errorf("four songs, %d files: %q", len(names), names)
		}
		return
	}
	t.Fatal("the album is not listed")
}

// An archive is written before its files' sizes are known. A reader that unpacks it as it
// arrives must find each file's end in the data: it can for a deflated file, and cannot
// for one stored plainly with its size after it. The songs are not packed again for it.
func TestMusicArchiveCanBeUnpackedAsItArrives(t *testing.T) {
	w := browseWorld(t)
	var albums musicList
	w.get("/v1/music/albums", w.aliceTok, 200, &albums)
	var id string
	for _, a := range albums.Albums {
		if a.Title == "Red" {
			id = a.ID
		}
	}
	// A song that could be packed to next to nothing, were it packed.
	sung := strings.Repeat("la ", 4000)
	if err := os.WriteFile(filepath.Join(w.root, "Ann", "Red", "01 - Apple.mp3"), []byte(sung), 0o644); err != nil {
		t.Fatal(err)
	}
	body := w.do("GET", "/v1/music/albums/"+id+"/download", w.aliceTok, nil).Body.Bytes()
	// The first file, read from the front with nothing but what stands there.
	if len(body) < 30 || binary.LittleEndian.Uint32(body) != 0x04034b50 {
		t.Fatalf("not a ZIP's first file: % x", body[:min(len(body), 8)])
	}
	method := binary.LittleEndian.Uint16(body[8:])
	nameLen, extraLen := int(binary.LittleEndian.Uint16(body[26:])), int(binary.LittleEndian.Uint16(body[28:]))
	if method != zip.Deflate {
		t.Fatalf("the first file is written by method %d: one that is stored (0) with its size after it cannot be read from the front", method)
	}
	data := body[30+nameLen+extraLen:]
	song, err := io.ReadAll(flate.NewReader(bytes.NewReader(data)))
	if err != nil || string(song) != sung {
		t.Errorf("read from the front: %d bytes of %d, %v", len(song), len(sung), err)
	}
	// Not packed again: as long as the song, and a few bytes for the blocks.
	zr, err := zip.NewReader(bytes.NewReader(body), int64(len(body)))
	if err != nil {
		t.Fatal(err)
	}
	for _, f := range zr.File {
		if f.CompressedSize64 < f.UncompressedSize64 || f.CompressedSize64 > f.UncompressedSize64+64 {
			t.Errorf("%s: %d bytes written for %d: songs go in as they are", f.Name, f.CompressedSize64, f.UncompressedSize64)
		}
	}
}

// An archive that is refused (two are being written for its asker) is refused before
// anything is read for it, and is counted against the rate limit like any request: it
// was refused after its whole list had been read, on a route that was never counted.
func TestMusicRefusedArchiveCostsNothing(t *testing.T) {
	w := browseWorld(t)
	var albums musicList
	w.get("/v1/music/albums", w.aliceTok, 200, &albums)
	path := "/v1/music/albums/" + albums.Albums[0].ID + "/download"
	release := make(chan struct{})
	var done sync.WaitGroup
	for i := 0; i < zipPerPerson; i++ {
		slow := &heldWriter{header: http.Header{}, started: make(chan struct{}), release: release}
		done.Add(1)
		go func() {
			defer done.Done()
			r := httptest.NewRequest("GET", path, nil)
			r.RemoteAddr = "192.168.1.50:5000"
			r.Header.Set("Authorization", "Bearer "+w.aliceTok)
			w.h.ServeHTTP(slow, r)
		}()
		<-slow.started
	}
	defer func() { close(release); done.Wait() }()
	// An album that is not there: found out only by reading. Refused first, it is not read.
	if rec := w.do("GET", "/v1/music/albums/nothing/download", w.aliceTok, nil); rec.Code != 429 {
		t.Errorf("a third archive, of an album that is not there: %d %s; want 429 before anything is looked up", rec.Code, rec.Body.String())
	}
	if rec := w.do("GET", "/v1/music/playlists/nothing/download", w.aliceTok, nil); rec.Code != 429 {
		t.Errorf("a third archive, of a playlist: %d", rec.Code)
	}
	for _, route := range []string{"GET /v1/music/albums/{id}/download", "GET /v1/music/playlists/{id}/download"} {
		if unmeteredRoutes[route] {
			t.Errorf("%s is not counted against the rate limit", route)
		}
	}
}

// The first screen of a server with no music has its lists, empty: it is the answer that
// tells a client to show no Music, and one with typed answers has to be able to read it.
func TestMusicAnswersOfAnEmptyServerHaveTheirLists(t *testing.T) {
	w := newMusicWorld(t)
	var home map[string]json.RawMessage
	w.get("/v1/music", w.aliceTok, 200, &home)
	for _, list := range []string{"recentlyAdded", "recentlyPlayed", "mostPlayed"} {
		if string(home[list]) != "[]" {
			t.Errorf("%s on a server with no music: %s, want []", list, home[list])
		}
	}
	var scan map[string]json.RawMessage
	rec := w.do("GET", "/v1/music/scan", w.adminTok, nil)
	if err := json.Unmarshal(rec.Body.Bytes(), &scan); err != nil || string(scan["folders"]) != "[]" {
		t.Errorf("the scan's folders before any pass: %s", rec.Body.String())
	}
}

// One who only is an album's artist ("Various Artists" over a compilation) has a page
// since the last sweep. Its heart and its radio answered "not found", the page was empty
// when their albums had one song each, and what was liked was never listed.
func TestMusicAlbumOnlyArtistIsAnArtistAllTheWay(t *testing.T) {
	w := newMusicWorld(t)
	w.song("Mix/1.mp3", nil, "title", "One", "artist", "Ann", "album", "Hits", "album_artist", "Various Artists")
	w.song("Mix/2.mp3", nil, "title", "Two", "artist", "Bob", "album", "Hits", "album_artist", "Various Artists")
	w.song("Mix/3.mp3", nil, "title", "Lone", "artist", "Cy", "album", "Single", "album_artist", "Sampler Makers")
	if rec := w.do("POST", "/v1/music/folders", w.adminTok, map[string]string{"path": w.root}); rec.Code != 201 {
		t.Fatalf("adding the folder: %d", rec.Code)
	}
	w.scanned()
	var albums musicList
	w.get("/v1/music/albums?singles=1", w.aliceTok, 200, &albums)
	artistOf := map[string]string{}
	albumID := map[string]string{}
	for _, a := range albums.Albums {
		artistOf[a.Title], albumID[a.Title] = a.ArtistID, a.ID
	}
	va, makers := artistOf["Hits"], artistOf["Single"]
	if va == "" || makers == "" {
		t.Fatalf("the albums: %+v", albums.Albums)
	}
	// The radio of one who leads no song: from what their albums hold.
	var radio musicList
	rec := w.do("GET", "/v1/music/radio?artist="+va, w.aliceTok, nil)
	if err := json.Unmarshal(rec.Body.Bytes(), &radio); err != nil || rec.Code != 200 || len(radio.Tracks) == 0 {
		t.Errorf("the radio of an album's artist: %d %s", rec.Code, rec.Body.String())
	}
	// The heart on their page.
	if rec := w.do("POST", "/v1/music/favorites/artist/"+va, w.aliceTok, nil); rec.Code >= 300 {
		t.Errorf("liking an album's artist: %d %s", rec.Code, rec.Body.String())
	}
	var liked musicList
	w.get("/v1/music/artists?favorite=1", w.aliceTok, 200, &liked)
	if len(liked.Artists) != 1 || liked.Artists[0].ID != va {
		t.Errorf("the liked artists: %+v, want the album's artist", liked.Artists)
	}
	// An album of one song can be liked from its page, and is then among the liked albums.
	if rec := w.do("POST", "/v1/music/favorites/album/"+albumID["Single"], w.aliceTok, nil); rec.Code >= 300 {
		t.Fatalf("liking an album of one song: %d", rec.Code)
	}
	w.get("/v1/music/albums?favorite=1", w.aliceTok, 200, &liked)
	if len(liked.Albums) != 1 || liked.Albums[0].Title != "Single" {
		t.Errorf("the liked albums: %+v, want the album of one song", liked.Albums)
	}
	// The page of one whose albums have one song each is not an empty page.
	var page struct {
		Albums []struct {
			Title string `json:"title"`
		} `json:"albums"`
	}
	w.get("/v1/music/artists/"+makers, w.aliceTok, 200, &page)
	if len(page.Albums) != 1 || page.Albums[0].Title != "Single" {
		t.Errorf("the page of an artist with one album of one song: %+v", page.Albums)
	}
}

// A song's address names the song; its file can be replaced. The stream is asked for
// again each time (and answered "the same" by its validator), not kept unasked.
func TestMusicStreamIsAskedAgain(t *testing.T) {
	w := browseWorld(t)
	rec := w.do("GET", "/v1/music/tracks/"+w.songIDs()["Apple"]+"/stream", w.aliceTok, nil)
	if cc := rec.Header().Get("Cache-Control"); rec.Code != 200 || !strings.Contains(cc, "no-cache") || strings.Contains(cc, "max-age") {
		t.Errorf("the stream: %d, Cache-Control %q", rec.Code, cc)
	}
	if rec.Header().Get("ETag") == "" {
		t.Error("the stream has no validator to be asked again by")
	}
}

// An album's genres are spelled as the list of genres spells them: by what most songs of
// the library say, not by what the album's own files say.
func TestMusicAlbumGenresAreSpelledAsTheGenreListSpellsThem(t *testing.T) {
	w := newMusicWorld(t)
	for i, name := range []string{"a", "b", "c"} {
		w.song("Many/Big/"+name+".mp3", nil, "title", "Big "+name, "artist", "Many", "album", "Big", "track", string(rune('1'+i)), "genre", "Hip-Hop")
	}
	w.song("Few/Small/1.mp3", nil, "title", "Small one", "artist", "Few", "album", "Small", "track", "1", "genre", "Hip Hop")
	w.song("Few/Small/2.mp3", nil, "title", "Small two", "artist", "Few", "album", "Small", "track", "2", "genre", "Hip Hop")
	if rec := w.do("POST", "/v1/music/folders", w.adminTok, map[string]string{"path": w.root}); rec.Code != 201 {
		t.Fatalf("adding the folder: %d", rec.Code)
	}
	w.scanned()
	var albums musicList
	w.get("/v1/music/albums", w.aliceTok, 200, &albums)
	for _, a := range albums.Albums {
		if len(a.Genres) != 1 || a.Genres[0] != "Hip-Hop" {
			t.Errorf("%s: genres %q, want the library's spelling, Hip-Hop", a.Title, a.Genres)
		}
	}
	if len(albums.Albums) != 2 {
		t.Fatalf("the albums: %+v", albums.Albums)
	}
}

// A playlist's song whose file is gone for now is hidden and keeps its place. A change of
// order names only the entries a client was shown: the hidden one stays behind the entry
// it followed, and is there again when its file comes back (it went to the end).
func TestMusicPlaylistOrderLeavesAHiddenSongInItsPlace(t *testing.T) {
	w := browseWorld(t)
	id := w.songIDs()
	var made struct {
		ID string `json:"id"`
	}
	rec := w.do("POST", "/v1/music/playlists", w.aliceTok, map[string]any{"name": "four", "trackIds": []string{id["Apple"], id["Berry"], id["Elder"], id["Fig"]}})
	if err := json.Unmarshal(rec.Body.Bytes(), &made); err != nil || made.ID == "" {
		t.Fatalf("making the playlist: %d %s", rec.Code, rec.Body.String())
	}
	read := func() (titles []string, entries map[string]int64) {
		t.Helper()
		var got struct {
			Tracks []struct {
				EntryID int64  `json:"entryId"`
				Title   string `json:"title"`
			} `json:"tracks"`
		}
		w.get("/v1/music/playlists/"+made.ID, w.aliceTok, 200, &got)
		entries = map[string]int64{}
		for _, e := range got.Tracks {
			titles = append(titles, e.Title)
			entries[e.Title] = e.EntryID
		}
		return titles, entries
	}
	// Berry's file goes.
	berry := filepath.Join(w.root, "Ann", "Red", "02 - Berry.mp3")
	for _, f := range []string{berry, berry + ".probe", berry + ".pic"} {
		os.Remove(f)
	}
	w.do("POST", "/v1/music/scan", w.adminTok, nil)
	w.scanned()
	titles, entries := read()
	if strings.Join(titles, " ") != "Apple Elder Fig" {
		t.Fatalf("with Berry's file gone: %v", titles)
	}
	// The last two change places.
	if rec := w.do("PUT", "/v1/music/playlists/"+made.ID+"/order", w.aliceTok, map[string]any{"entryIds": []int64{entries["Apple"], entries["Fig"], entries["Elder"]}}); rec.Code != 200 {
		t.Fatalf("the new order: %d %s", rec.Code, rec.Body.String())
	}
	// Berry's file is back.
	w.song("Ann/Red/02 - Berry.mp3", smallPNG(t), "title", "Berry", "artist", "Ann", "album", "Red", "track", "2", "date", "1999", "genre", "rock; Indie", "__duration", "300")
	w.do("POST", "/v1/music/scan", w.adminTok, nil)
	w.scanned()
	if titles, _ := read(); strings.Join(titles, " ") != "Apple Berry Fig Elder" {
		t.Errorf("after Berry came back: %v, want Apple Berry Fig Elder (Berry behind Apple, where it was)", titles)
	}
}

// One profile's playlists hold only so many songs together (the list of them is a look at
// every entry): past that, adding a song and making a playlist with songs are refused in
// words that say so, and nothing is half done.
func TestMusicPlaylistsHoldOnlySoManySongsTogether(t *testing.T) {
	w := browseWorld(t)
	id := w.songIDs()
	var made struct {
		ID string `json:"id"`
	}
	rec := w.do("POST", "/v1/music/playlists", w.aliceTok, map[string]any{"name": "Mine", "trackIds": []string{id["Apple"]}})
	if err := json.Unmarshal(rec.Body.Bytes(), &made); err != nil || made.ID == "" {
		t.Fatalf("making the playlist: %d %s", rec.Code, rec.Body.String())
	}
	// The profile's playlists are full to the brim with one more.
	old := store.MaxPlaylistEntriesInAll
	store.MaxPlaylistEntriesInAll = 3
	t.Cleanup(func() { store.MaxPlaylistEntriesInAll = old })
	if rec := w.do("POST", "/v1/music/playlists", w.aliceTok, map[string]any{"name": "Fill", "trackIds": []string{id["Berry"], id["Fig"]}}); rec.Code != 201 {
		t.Fatalf("the playlist that fills them: %d %s", rec.Code, rec.Body.String())
	}
	rec = w.do("POST", "/v1/music/playlists/"+made.ID+"/tracks", w.aliceTok, map[string]any{"trackIds": []string{id["Elder"]}})
	if rec.Code != 400 || !strings.Contains(rec.Body.String(), "hold together") {
		t.Errorf("a song past what the profile's playlists hold: %d %s", rec.Code, rec.Body.String())
	}
	rec = w.do("POST", "/v1/music/playlists", w.aliceTok, map[string]any{"name": "One More", "trackIds": []string{id["Elder"]}})
	if rec.Code != 400 || !strings.Contains(rec.Body.String(), "hold together") {
		t.Errorf("a new playlist with a song, past what they hold: %d %s", rec.Code, rec.Body.String())
	}
	var n int
	if err := w.st.DB().QueryRow(`SELECT COUNT(*) FROM music_playlists WHERE name = 'One More'`).Scan(&n); err != nil || n != 0 {
		t.Errorf("the playlist that was refused is there: %d, %v", n, err)
	}
}

// A list read in pages compares a counter between its pages to know they were read from
// one state of the library. The one counter there was also counts every song a measuring
// pass finishes: a paged read started over for as long as such a pass ran. Lists carry a
// second one, shape, that moves only with what can change a list's rows or their order.
func TestMusicListsCarryTheCounterPagesCompare(t *testing.T) {
	w := browseWorld(t)
	type counters struct {
		Version int64 `json:"version"`
		Shape   int64 `json:"shape"`
	}
	var first counters
	for _, path := range []string{"/v1/music/tracks?limit=2", "/v1/music/albums", "/v1/music/artists", "/v1/music/genres", "/v1/music/version", "/v1/music"} {
		var got counters
		w.get(path, w.aliceTok, 200, &got)
		if got.Shape == 0 || got.Version == 0 {
			t.Errorf("%s: version %d, shape %d", path, got.Version, got.Shape)
		}
		if first == (counters{}) {
			first = got
		} else if got != first {
			t.Errorf("%s: %+v, the list before it said %+v", path, got, first)
		}
	}
	// A song is measured between two pages.
	if _, err := w.st.DB().Exec(`UPDATE music_tracks SET loudness = -9.5, true_peak = -0.2, loudness_blocks = x'00', loudness_mtime = mtime, measured_ms = 100 WHERE title = 'Apple'`); err != nil {
		t.Fatal(err)
	}
	var second counters
	w.get("/v1/music/tracks?limit=2&offset=2", w.aliceTok, 200, &second)
	if second.Shape != first.Shape || second.Version == first.Version {
		t.Errorf("a song was measured: version %d to %d (it moves), shape %d to %d (it stands still)", first.Version, second.Version, first.Shape, second.Shape)
	}
	// A song's file goes: the rows of the list are others now.
	if _, err := w.st.DB().Exec(`UPDATE music_tracks SET missing_since = 'now' WHERE title = 'Fig'`); err != nil {
		t.Fatal(err)
	}
	var third counters
	w.get("/v1/music/tracks?limit=2&offset=4", w.aliceTok, 200, &third)
	if third.Shape == second.Shape {
		t.Errorf("a song went and the shape stood still at %d", third.Shape)
	}
}

// A write of what a profile noted is answered with the profile's marks as they are after
// it (a header): a client that keeps lists sees marks move after its own change and could
// not tell that from another device's without asking again.
func TestMusicWritesSayTheMarks(t *testing.T) {
	w := browseWorld(t)
	id := w.songIDs()
	marks := func() string {
		t.Helper()
		var v struct {
			Marks int64 `json:"marks"`
		}
		w.get("/v1/music/version", w.aliceTok, 200, &v)
		return strconv.FormatInt(v.Marks, 10)
	}
	var playlist string
	said := func(what, method, path string, body any, want int) *httptest.ResponseRecorder {
		t.Helper()
		before := marks()
		rec := w.do(method, path, w.aliceTok, body)
		if rec.Code != want {
			t.Fatalf("%s: %d %s", what, rec.Code, rec.Body.String())
		}
		got := rec.Header().Get(musicMarksHeader)
		if got == "" || got != marks() || got == before {
			t.Errorf("%s: answered marks %q; they were %s and are %s", what, got, before, marks())
		}
		return rec
	}
	said("a favourite", "POST", "/v1/music/favorites/track/"+id["Apple"], nil, 204)
	said("a favourite taken back", "DELETE", "/v1/music/favorites/track/"+id["Apple"], nil, 204)
	said("a listen", "POST", "/v1/music/tracks/"+id["Apple"]+"/played", map[string]any{"at": 1765600000000}, 200)
	rec := said("a playlist made", "POST", "/v1/music/playlists", map[string]any{"name": "Mine", "trackIds": []string{id["Apple"], id["Berry"]}}, 201)
	var made struct {
		ID string `json:"id"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &made); err != nil || made.ID == "" {
		t.Fatal(rec.Body.String())
	}
	playlist = "/v1/music/playlists/" + made.ID
	said("a song added", "POST", playlist+"/tracks", map[string]any{"trackIds": []string{id["Fig"]}}, 200)
	said("a playlist renamed", "PATCH", playlist, map[string]any{"name": "Ours"}, 200)
	var read struct {
		Tracks []struct {
			EntryID int64 `json:"entryId"`
		} `json:"tracks"`
	}
	w.get(playlist, w.aliceTok, 200, &read)
	said("a new order", "PUT", playlist+"/order", map[string]any{"entryIds": []int64{read.Tracks[2].EntryID, read.Tracks[0].EntryID, read.Tracks[1].EntryID}}, 200)
	said("a song taken out", "POST", playlist+"/remove", map[string]any{"entryIds": []int64{read.Tracks[0].EntryID}}, 200)
	said("a playlist deleted", "DELETE", playlist, nil, 204)
	// A write that was refused changed nothing, and says nothing of marks.
	if rec := w.do("POST", "/v1/music/favorites/track/nothing", w.aliceTok, nil); rec.Code != 404 || rec.Header().Get(musicMarksHeader) != "" {
		t.Errorf("a refused write: %d, marks %q", rec.Code, rec.Header().Get(musicMarksHeader))
	}
}

// Adding songs to a playlist answers with the entries that were made, in order: a client
// learned them only by reading the whole playlist again, and adding songs none of which
// is there was a success like any other.
func TestMusicPlaylistAddSaysWhatWasAdded(t *testing.T) {
	w := browseWorld(t)
	id := w.songIDs()
	rec := w.do("POST", "/v1/music/playlists", w.aliceTok, map[string]any{"name": "Mine", "trackIds": []string{id["Elder"]}})
	var made struct {
		ID string `json:"id"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &made); err != nil || made.ID == "" {
		t.Fatalf("%d %s", rec.Code, rec.Body.String())
	}
	type place struct {
		EntryID int64  `json:"entryId"`
		TrackID string `json:"trackId"`
	}
	var answer struct {
		ID         string  `json:"id"`
		TrackCount int     `json:"trackCount"`
		Added      []place `json:"added"`
	}
	rec = w.do("POST", "/v1/music/playlists/"+made.ID+"/tracks", w.aliceTok, map[string]any{"trackIds": []string{id["Apple"], "no-such-song", id["Berry"], id["Apple"]}})
	if err := json.Unmarshal(rec.Body.Bytes(), &answer); err != nil || rec.Code != 200 {
		t.Fatalf("%d %s", rec.Code, rec.Body.String())
	}
	var read struct {
		Tracks []struct {
			EntryID int64  `json:"entryId"`
			ID      string `json:"id"`
		} `json:"tracks"`
	}
	w.get("/v1/music/playlists/"+made.ID, w.aliceTok, 200, &read)
	if answer.ID != made.ID || answer.TrackCount != 4 || len(answer.Added) != 3 || len(read.Tracks) != 4 {
		t.Fatalf("the answer: %+v; the playlist has %d songs", answer, len(read.Tracks))
	}
	for i, want := range []string{id["Apple"], id["Berry"], id["Apple"]} {
		if got := answer.Added[i]; got.TrackID != want || got.EntryID != read.Tracks[i+1].EntryID || read.Tracks[i+1].ID != want {
			t.Errorf("added %d: %+v; the playlist has entry %d of song %s there", i, got, read.Tracks[i+1].EntryID, read.Tracks[i+1].ID)
		}
	}
	// None of the songs asked for is there: said, by an empty list.
	rec = w.do("POST", "/v1/music/playlists/"+made.ID+"/tracks", w.aliceTok, map[string]any{"trackIds": []string{"no-such-song"}})
	if rec.Code != 200 || !strings.Contains(rec.Body.String(), `"added":[]`) {
		t.Errorf("adding a song that is not there: %d %s", rec.Code, rec.Body.String())
	}
	// A change that adds nothing does not speak of added songs.
	rec = w.do("PATCH", "/v1/music/playlists/"+made.ID, w.aliceTok, map[string]any{"name": "Other"})
	if rec.Code != 200 || strings.Contains(rec.Body.String(), `"added"`) {
		t.Errorf("a rename: %d %s", rec.Code, rec.Body.String())
	}
}

// A playlist can be read a page at a time (a full one is ten thousand songs in one
// answer), with how many it has in all; asked for with no limit it comes whole.
func TestMusicPlaylistIsReadInPages(t *testing.T) {
	w := browseWorld(t)
	id := w.songIDs()
	order := []string{id["Fig"], id["Apple"], id["Elder"], id["Berry"], id["Cherry"]}
	rec := w.do("POST", "/v1/music/playlists", w.aliceTok, map[string]any{"name": "Mine", "trackIds": order})
	var made struct {
		ID string `json:"id"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &made); err != nil || made.ID == "" {
		t.Fatalf("%d %s", rec.Code, rec.Body.String())
	}
	type page struct {
		Total  int `json:"total"`
		Tracks []struct {
			ID string `json:"id"`
		} `json:"tracks"`
	}
	read := func(query string) (ids []string, total int) {
		t.Helper()
		var p page
		w.get("/v1/music/playlists/"+made.ID+query, w.aliceTok, 200, &p)
		for _, tr := range p.Tracks {
			ids = append(ids, tr.ID)
		}
		return ids, p.Total
	}
	if got, total := read(""); !reflect.DeepEqual(got, order) || total != 5 {
		t.Errorf("read whole: %v, total %d", got, total)
	}
	var paged []string
	for offset := 0; offset < 6; offset += 2 {
		got, total := read("?limit=2&offset=" + strconv.Itoa(offset))
		if total != 5 || len(got) > 2 {
			t.Errorf("from %d: %d songs, total %d", offset, len(got), total)
		}
		paged = append(paged, got...)
	}
	if !reflect.DeepEqual(paged, order) {
		t.Errorf("read in pages: %v, want %v", paged, order)
	}
	if got, _ := read("?limit=2&offset=40"); len(got) != 0 {
		t.Errorf("a page past the end: %v", got)
	}
}

// Songs can be asked for by their ids in a request's body: a thousand ids in an address
// are 37 KB of it, more than a proxy in front of the server may take.
func TestMusicTracksLookedUpByIDsInABody(t *testing.T) {
	w := browseWorld(t)
	id := w.songIDs()
	var list musicList
	ask := func(ids []string, want int) string {
		t.Helper()
		rec := w.do("POST", "/v1/music/tracks/lookup", w.aliceTok, map[string]any{"ids": ids})
		if rec.Code != want {
			t.Fatalf("looking up %d ids: %d %s", len(ids), rec.Code, rec.Body.String())
		}
		list = musicList{}
		json.Unmarshal(rec.Body.Bytes(), &list)
		return rec.Body.String()
	}
	ask([]string{id["Fig"], "no-such-song", id["Apple"], id["Fig"]}, 200)
	if got := trackTitles(list.Tracks); got != "Fig | Apple" || list.Total != 2 {
		t.Errorf("looked up: %s (total %d)", got, list.Total)
	}
	if body := ask(nil, 200); len(list.Tracks) != 0 || !strings.Contains(body, `"tracks":[]`) {
		t.Errorf("no ids: %s", body)
	}
	many := make([]string, musicPageMax+1)
	for i := range many {
		many[i] = "id-" + strconv.Itoa(i)
	}
	if body := ask(many, 400); !strings.Contains(body, `"code":"too_many_ids"`) {
		t.Errorf("more ids than a page: %s", body)
	}
	if rec := w.do("POST", "/v1/music/tracks/lookup", "", map[string]any{"ids": []string{id["Fig"]}}); rec.Code != 401 {
		t.Errorf("not signed in: %d", rec.Code)
	}
}

// A refusal a client may want to tell from another has a name beside its words: the
// words are for people, and four different answers are 429.
func TestMusicRefusalsHaveACode(t *testing.T) {
	w := browseWorld(t)
	id := w.songIDs()
	code := func(rec *httptest.ResponseRecorder) string {
		var e struct {
			Code string `json:"code"`
		}
		json.Unmarshal(rec.Body.Bytes(), &e)
		return e.Code
	}
	oldAll := store.MaxPlaylistEntriesInAll
	t.Cleanup(func() { store.MaxPlaylistEntriesInAll = oldAll })
	store.MaxPlaylistEntriesInAll = 2
	rec := w.do("POST", "/v1/music/playlists", w.aliceTok, map[string]any{"name": "Mine", "trackIds": []string{id["Apple"], id["Fig"]}})
	var made struct {
		ID string `json:"id"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &made); err != nil || made.ID == "" {
		t.Fatalf("%d %s", rec.Code, rec.Body.String())
	}
	if rec := w.do("POST", "/v1/music/playlists/"+made.ID+"/tracks", w.aliceTok, map[string]any{"trackIds": []string{id["Elder"]}}); rec.Code != 400 || code(rec) != "playlists_full" {
		t.Errorf("past what a profile's playlists hold: %d %s", rec.Code, rec.Body.String())
	}
	// (The profile is given as many playlists as it may have.)
	if _, err := w.st.DB().Exec(`WITH RECURSIVE n(i) AS (SELECT 2 UNION ALL SELECT i + 1 FROM n WHERE i < ?)
		INSERT INTO music_playlists (id, scope_id, name, created_at, updated_at) SELECT 'fill' || i, (SELECT id FROM profiles WHERE user_id = 'alice'), 'Fill ' || i, 'now', 'now' FROM n`, store.MaxPlaylists); err != nil {
		t.Fatal(err)
	}
	if rec := w.do("POST", "/v1/music/playlists", w.aliceTok, map[string]any{"name": "Another"}); rec.Code != 400 || code(rec) != "too_many_playlists" {
		t.Errorf("one playlist too many: %d %s", rec.Code, rec.Body.String())
	}
	many := make([]string, store.MaxPlaylistEntries+1)
	for i := range many {
		many[i] = "x"
	}
	if rec := w.do("POST", "/v1/music/playlists/"+made.ID+"/tracks", w.aliceTok, map[string]any{"trackIds": many}); rec.Code != 400 || code(rec) != "too_many_songs" {
		t.Errorf("more songs than one request takes: %d %s", rec.Code, code(rec))
	}
	// A seed is said back as a number every client can hold: one past 2^53 came back to a
	// JavaScript client as another number, and its second page was of another order.
	var list struct {
		Seed int64 `json:"seed"`
	}
	w.get("/v1/music/tracks?sort=random&seed=9007199254740993", w.aliceTok, 200, &list)
	if list.Seed != 1 {
		t.Errorf("a seed of 2^53+1 is said back as %d, want what is left of it under 2^53 (1)", list.Seed)
	}
	w.get("/v1/music/tracks?sort=random&seed=77", w.aliceTok, 200, &list)
	if list.Seed != 77 {
		t.Errorf("a seed of 77 is said back as %d", list.Seed)
	}
}

// A song's shape that cannot be made now (its reading ran out of time, or no reading got
// its turn) is "not now", with when to ask again, and not "this song has no shape"; and a
// reading that ran out of time is not started again at the next look.
func TestMusicWaveformNotNowIsNotNoShape(t *testing.T) {
	old := music.WaveLimit
	music.WaveLimit = 200 * time.Millisecond
	t.Cleanup(func() { music.WaveLimit = old })
	w := browseWorld(t)
	id := w.songIDs()
	song := filepath.Join(w.root, "Ann", "Red", "01 - Apple.mp3")
	for name, body := range map[string]string{".wave": "frame:0 pts:0\nlavfi.astats.Overall.RMS_level=-6.000000\n", ".slowwave": ""} {
		if err := os.WriteFile(song+name, []byte(body), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	// (Readings for a shape alone: the server also measures the songs' loudness meanwhile.)
	runs := func() int {
		b, _ := os.ReadFile(filepath.Join(filepath.Dir(w.root), "ffmpeg.waves"))
		return strings.Count(string(b), "\n")
	}
	path := "/v1/music/tracks/" + id["Apple"] + "/waveform"
	rec := w.do("GET", path, w.aliceTok, nil)
	if rec.Code != 503 || rec.Header().Get("Retry-After") == "" || !strings.Contains(rec.Body.String(), `"code":"waveform_busy"`) {
		t.Fatalf("a reading that ran out of time: %d (Retry-After %q) %s", rec.Code, rec.Header().Get("Retry-After"), rec.Body.String())
	}
	before := runs()
	os.Remove(song + ".slowwave")
	if rec := w.do("GET", path, w.aliceTok, nil); rec.Code != 503 || runs() != before {
		t.Errorf("the look right after: %d, %d more readings started", rec.Code, runs()-before)
	}
	// A file that gives no shape is still "no shape".
	if rec := w.do("GET", "/v1/music/tracks/"+id["Berry"]+"/waveform", w.aliceTok, nil); rec.Code != 404 {
		t.Errorf("a file that gives no shape: %d %s", rec.Code, rec.Body.String())
	}
}

// A converted copy is known by the file it was made from as that file is now. It went by
// what the library last read of the file: a file replaced since was converted and kept
// under the old file's name (or the old copy was sent for it), and a player that held
// part of the old copy and asked for the rest of "the same" was given a range of other
// bytes.
func TestMusicConvertedCopyGoesByTheFileAsItIs(t *testing.T) {
	w := browseWorld(t)
	id := w.songIDs()
	song := filepath.Join(w.root, "Ann", "Red", "01 - Apple.mp3")
	path := "/v1/music/tracks/" + id["Apple"] + "/stream?format=opus"
	// (Conversions alone, which are the runs that write a file: the server also measures
	// the songs' loudness meanwhile, and each of those is a run too.)
	runs := func() (n int) {
		b, _ := os.ReadFile(filepath.Join(filepath.Dir(w.root), "ffmpeg.calls"))
		for _, out := range strings.Split(string(b), "\n") {
			if strings.HasPrefix(out, "/") {
				n++
			}
		}
		return n
	}
	first := w.do("GET", path, w.aliceTok, nil)
	etag := first.Header().Get("ETag")
	if first.Code != 200 || etag == "" {
		t.Fatalf("the first conversion: %d, ETag %q", first.Code, etag)
	}
	made := runs()
	if again := w.do("GET", path, w.aliceTok, nil); again.Header().Get("ETag") != etag || runs() != made {
		t.Fatalf("the same file asked for again: ETag %q (was %q), %d more conversions", again.Header().Get("ETag"), etag, runs()-made)
	}
	// The file is replaced; the library has not looked at the folder since.
	if err := os.WriteFile(song, []byte("another recording of the song, longer than the one before"), 0o644); err != nil {
		t.Fatal(err)
	}
	later := time.Now().Add(time.Hour)
	if err := os.Chtimes(song, later, later); err != nil {
		t.Fatal(err)
	}
	rest := w.do("GET", path, w.aliceTok, nil, func(r *http.Request) {
		r.Header.Set("Range", "bytes=4-")
		r.Header.Set("If-Range", etag)
	})
	if rest.Code != 200 || rest.Header().Get("ETag") == etag || rest.Header().Get("ETag") == "" {
		t.Errorf("the rest of the old copy, asked of the new file: %d, ETag %q (the old copy's was %q); want the whole of another copy", rest.Code, rest.Header().Get("ETag"), etag)
	}
	if runs() != made+1 {
		t.Errorf("the replaced file was converted %d times, want once", runs()-made)
	}
}
