package api

import (
	"archive/zip"
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"sort"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

// browseWorld is a music folder for the lists: two albums and two songs that stand alone,
// with genres, years and lengths that tell every sort apart.
//
//	Ann  - Red (1999):   Apple (100 s, Rock), Berry (300 s, rock; Indie)
//	Bob  - Blue (2005):  Elder (10 s, Pop),   Fig (20 s, Pop)
//	Bob  - Cherry (2010, 200 s, Pop, Rock)    no album
//	Cy   - Date (50 s)                         no album, no year, no genre
func browseWorld(t *testing.T) *musicWorld {
	t.Helper()
	w := newMusicWorld(t)
	pic := smallPNG(t)
	w.song("Ann/Red/01 - Apple.mp3", pic, "title", "Apple", "artist", "Ann", "album", "Red", "track", "1", "date", "1999", "genre", "Rock", "__duration", "100")
	w.song("Ann/Red/02 - Berry.mp3", pic, "title", "Berry", "artist", "Ann", "album", "Red", "track", "2", "date", "1999", "genre", "rock; Indie", "__duration", "300")
	w.song("Bob/Blue/01 - Elder.mp3", nil, "title", "Elder", "artist", "Bob", "album", "Blue", "track", "1", "date", "2005", "genre", "Pop", "__duration", "10")
	w.song("Bob/Blue/02 - Fig.mp3", nil, "title", "Fig", "artist", "Bob", "album", "Blue", "track", "2", "date", "2005", "genre", "Pop", "__duration", "20")
	w.song("Bob/Cherry.mp3", nil, "title", "Cherry", "artist", "Bob", "date", "2010", "genre", "Pop, Rock", "__duration", "200")
	w.song("Cy/Date.mp3", nil, "title", "Date", "artist", "Cy", "__duration", "50")
	if rec := w.do("POST", "/v1/music/folders", w.adminTok, map[string]string{"path": w.root}); rec.Code != 201 {
		t.Fatalf("adding the folder: %d %s", rec.Code, rec.Body.String())
	}
	w.scanned()
	return w
}

func (w *musicWorld) titles(query string) string {
	w.t.Helper()
	var list musicList
	w.get("/v1/music/tracks"+query, w.aliceTok, 200, &list)
	return trackTitles(list.Tracks)
}

func albumTitles(as []model.MusicAlbum) string {
	out := make([]string, len(as))
	for i, a := range as {
		out[i] = a.Title
	}
	return strings.Join(out, " | ")
}

func artistNames(as []model.MusicArtist) string {
	out := make([]string, len(as))
	for i, a := range as {
		out[i] = a.Name
	}
	return strings.Join(out, " | ")
}

// The genres the songs' tags name can be listed, are on songs and albums, and choose
// songs, albums and artists, however the name is spelled.
func TestMusicGenres(t *testing.T) {
	w := browseWorld(t)

	var out struct {
		Genres []model.MusicGenre `json:"genres"`
	}
	w.get("/v1/music/genres", w.aliceTok, 200, &out)
	for i := range out.Genres {
		out.Genres[i].Art = nil // (TestMusicGenresHavePictures)
	}
	// "Rock" and "rock" are one genre, under the spelling that sorts first; an album counts
	// for a genre when it is a listed album and one of its songs has the genre.
	want := []model.MusicGenre{{Name: "Indie", TrackCount: 1, AlbumCount: 1}, {Name: "Pop", TrackCount: 3, AlbumCount: 1}, {Name: "Rock", TrackCount: 3, AlbumCount: 1}}
	if fmt.Sprint(out.Genres) != fmt.Sprint(want) {
		t.Fatalf("genres = %+v, want %+v", out.Genres, want)
	}

	for query, want := range map[string]string{
		"?genre=Rock":  "Apple | Berry | Cherry",
		"?genre=ROCK":  "Apple | Berry | Cherry",
		"?genre=indie": "Berry",
		"?genre=Pop":   "Cherry | Elder | Fig",
		"?genre=Jazz":  "",
		// With the other filters, not in their place.
		"?genre=rock&q=cherry": "Cherry",
	} {
		if got := w.titles(query); got != want {
			t.Errorf("tracks%s = %q, want %q", query, got, want)
		}
	}

	// A song says its genres as its file spells them; a song with none says nothing.
	var list musicList
	w.get("/v1/music/tracks?q=berry", w.aliceTok, 200, &list)
	if len(list.Tracks) != 1 || strings.Join(list.Tracks[0].Genres, ",") != "rock,Indie" {
		t.Errorf("Berry's genres: %+v", list.Tracks)
	}
	rec := w.do("GET", "/v1/music/tracks?q=date", w.aliceTok, nil)
	if strings.Contains(rec.Body.String(), `"genres"`) {
		t.Errorf("a song without a genre names some: %s", rec.Body.String())
	}

	// An album has its songs' genres, the one most of them have first.
	w.get("/v1/music/albums?genre=indie", w.aliceTok, 200, &list)
	if albumTitles(list.Albums) != "Red" || strings.Join(list.Albums[0].Genres, ",") != "Rock,Indie" {
		t.Errorf("albums of a genre: %+v", list.Albums)
	}
	w.get("/v1/music/albums?genre=pop", w.aliceTok, 200, &list)
	if albumTitles(list.Albums) != "Blue" || list.Total != 1 {
		t.Errorf("the albums with a Pop song (Cherry is on no album): %s (%d)", albumTitles(list.Albums), list.Total)
	}
	w.get("/v1/music/artists?genre=rock", w.aliceTok, 200, &list)
	if artistNames(list.Artists) != "Ann | Bob" {
		t.Errorf("artists with a Rock song: %s", artistNames(list.Artists))
	}

	// A song whose file goes takes its genres out of the list; one that is tagged anew
	// has its new ones.
	if err := os.Remove(w.root + "/Ann/Red/02 - Berry.mp3"); err != nil {
		t.Fatal(err)
	}
	w.song("Cy/Date.mp3", nil, "title", "Date", "artist", "Cy", "genre", "Jazz", "__duration", "50")
	// ... and one whose genres are changed has the new ones only (Cherry was Pop and Rock).
	w.song("Bob/Cherry.mp3", nil, "title", "Cherry", "artist", "Bob", "date", "2010", "genre", "Jazz", "__duration", "200")
	w.do("POST", "/v1/music/scan", w.adminTok, map[string]bool{"force": true})
	w.scanned()
	w.get("/v1/music/genres", w.aliceTok, 200, &out)
	names := []string{}
	for _, g := range out.Genres {
		names = append(names, fmt.Sprintf("%s:%d", g.Name, g.TrackCount))
	}
	if got := strings.Join(names, " "); got != "Jazz:2 Pop:2 Rock:1" {
		t.Errorf("after a song went and two were retagged: %s", got)
	}
	if got := w.titles("?genre=rock"); got != "Apple" {
		t.Errorf("Rock now: %q", got)
	}
}

// The rows a database from before had no genres to look into: they are made from the
// list each song carries, keyed the way a song read today keys them.
func TestMusicGenresOfSongsAlreadyThere(t *testing.T) {
	w := browseWorld(t)
	ctx := context.Background()
	db := w.st.DB()
	type row struct{ track, key, genre string }
	read := func() []row {
		rows, err := db.QueryContext(ctx, `SELECT track_id, genre_key, genre FROM music_track_genres ORDER BY track_id, genre_key`)
		if err != nil {
			t.Fatal(err)
		}
		defer rows.Close()
		var out []row
		for rows.Next() {
			var r row
			if err := rows.Scan(&r.track, &r.key, &r.genre); err != nil {
				t.Fatal(err)
			}
			out = append(out, r)
		}
		return out
	}
	written := read()
	if len(written) != 7 {
		t.Fatalf("the scan wrote %d genre rows, want 7: %+v", len(written), written)
	}
	if _, err := db.ExecContext(ctx, `DELETE FROM music_track_genres`); err != nil {
		t.Fatal(err)
	}
	sqlText, err := os.ReadFile("../store/migrations/0055_music_genres.sql")
	if err != nil {
		t.Fatal(err)
	}
	fill := string(sqlText)[strings.Index(string(sqlText), "INSERT OR IGNORE"):]
	if _, err := db.ExecContext(ctx, fill); err != nil {
		t.Fatal(err)
	}
	if got := read(); fmt.Sprint(got) != fmt.Sprint(written) {
		t.Errorf("made from the songs' lists:\n%+v\nas the scan writes them:\n%+v", got, written)
	}
	// Letters outside ASCII are left as they are (the database's lower() leaves them too).
	for name, want := range map[string]string{"  Hip-Hop ": "hiphop", "hip hop": "hiphop", "Hip_Hop": "hiphop", "R&B": "r&b", "ÉLECTRO Pop": "Électropop", " - ": ""} {
		if got := store.GenreKey(name); got != want {
			t.Errorf("GenreKey(%q) = %q, want %q", name, got, want)
		}
	}
}

// One genre spelled three ways by three taggers is one genre, under the name most files
// give it, and is found by any of the spellings.
func TestMusicGenreSpellings(t *testing.T) {
	w := newMusicWorld(t)
	w.song("A/one.mp3", nil, "title", "One", "artist", "A", "genre", "Hip-Hop")
	w.song("A/two.mp3", nil, "title", "Two", "artist", "A", "genre", "Hip-Hop")
	w.song("A/three.mp3", nil, "title", "Three", "artist", "A", "genre", "hip hop")
	w.song("A/four.mp3", nil, "title", "Four", "artist", "A", "genre", "HipHop; R&B")
	w.song("A/five.mp3", nil, "title", "Five", "artist", "A", "genre", "RnB")
	if rec := w.do("POST", "/v1/music/folders", w.adminTok, map[string]string{"path": w.root}); rec.Code != 201 {
		t.Fatalf("adding the folder: %d %s", rec.Code, rec.Body.String())
	}
	w.scanned()
	var out struct {
		Genres []model.MusicGenre `json:"genres"`
	}
	w.get("/v1/music/genres", w.aliceTok, 200, &out)
	want := []model.MusicGenre{{Name: "Hip-Hop", TrackCount: 4}, {Name: "R&B", TrackCount: 1}, {Name: "RnB", TrackCount: 1}}
	if fmt.Sprint(out.Genres) != fmt.Sprint(want) {
		t.Fatalf("genres = %+v, want %+v", out.Genres, want)
	}
	for _, spelled := range []string{"Hip-Hop", "hip hop", "HIPHOP", "hip_hop", " Hip Hop "} {
		if got := w.titles("?genre=" + url.QueryEscape(spelled)); got != "Four | One | Three | Two" {
			t.Errorf("tracks of %q = %q", spelled, got)
		}
	}
	if got := w.titles("?genre=" + url.QueryEscape("R&B")); got != "Four" {
		t.Errorf("R&B = %q", got)
	}
}

// Every list sorts more ways than by name, either way round; what a sort cannot place
// (no year) comes last both ways; and a list read in pages has every row once.
func TestMusicSortsAndDirections(t *testing.T) {
	w := browseWorld(t)
	for query, want := range map[string]string{
		"":                             "Apple | Berry | Cherry | Date | Elder | Fig",
		"?sort=title&dir=desc":         "Fig | Elder | Date | Cherry | Berry | Apple",
		"?sort=nonsense":               "Apple | Berry | Cherry | Date | Elder | Fig",
		"?sort=duration":               "Elder | Fig | Date | Apple | Cherry | Berry",
		"?sort=duration&dir=desc":      "Berry | Cherry | Apple | Date | Fig | Elder",
		"?sort=duration&dir=sideways":  "Elder | Fig | Date | Apple | Cherry | Berry",
		"?sort=year":                   "Cherry | Elder | Fig | Apple | Berry | Date",
		"?sort=year&dir=asc":           "Apple | Berry | Elder | Fig | Cherry | Date", // no year: last both ways
		"?sort=album":                  "Elder | Fig | Apple | Berry | Cherry | Date", // by album, then its own order; songs on no album last
		"?sort=album&dir=desc":         "Apple | Berry | Elder | Fig | Cherry | Date", // and last this way too
		"?sort=artist&dir=desc":        "Date | Cherry | Elder | Fig | Apple | Berry", // the artists turned around, each one's songs as they were
		"?yearFrom=2000":               "Cherry | Elder | Fig",
		"?yearTo=2005":                 "Apple | Berry | Elder | Fig", // a song with no year is in no range
		"?yearFrom=1999&yearTo=1999":   "Apple | Berry",
		"?yearFrom=2005&sort=duration": "Elder | Fig | Cherry",
	} {
		if got := w.titles(query); got != want {
			t.Errorf("tracks%s\n got %q\nwant %q", query, got, want)
		}
	}

	// Listens: Berry twice, Cherry once. An album and an artist have their songs' listens.
	var list musicList
	w.get("/v1/music/tracks", w.aliceTok, 200, &list)
	id := map[string]string{}
	for _, tr := range list.Tracks {
		id[tr.Title] = tr.ID
	}
	for i, title := range []string{"Berry", "Cherry", "Berry"} {
		if rec := w.do("POST", "/v1/music/tracks/"+id[title]+"/played", w.aliceTok, map[string]int64{"at": int64(1_800_000_000_000 + i*60_000)}); rec.Code != 200 {
			t.Fatalf("a listen: %d %s", rec.Code, rec.Body.String())
		}
	}
	if got := w.titles("?sort=plays&dir=asc&played=1"); got != "Cherry | Berry" {
		t.Errorf("fewest listens first: %q", got)
	}

	albums := func(query string) string {
		t.Helper()
		w.get("/v1/music/albums"+query, w.aliceTok, 200, &list)
		return albumTitles(list.Albums)
	}
	for query, want := range map[string]string{
		"":                        "Blue | Red",
		"?dir=desc":               "Red | Blue",
		"?sort=year":              "Blue | Red",
		"?sort=year&dir=asc":      "Red | Blue",
		"?sort=duration":          "Blue | Red",
		"?sort=duration&dir=desc": "Red | Blue",
		"?sort=plays":             "Red | Blue",
		"?sort=plays&dir=asc":     "Blue | Red",
		"?sort=recent":            "Red | Blue", // never played: last
		"?sort=recent&dir=asc":    "Red | Blue", // ... both ways
		"?sort=artist&dir=desc":   "Blue | Red",
		"?yearFrom=2000":          "Blue",
		"?yearTo=2000":            "Red",
	} {
		if got := albums(query); got != want {
			t.Errorf("albums%s = %q, want %q", query, got, want)
		}
	}
	w.get("/v1/music/albums?sort=plays", w.aliceTok, 200, &list)
	if red := list.Albums[0]; red.PlayCount != 2 || red.LastPlayedAt == nil || list.Albums[1].PlayCount != 0 || list.Albums[1].LastPlayedAt != nil {
		t.Errorf("an album's listens are its songs': %+v", list.Albums)
	}

	artists := func(query string) string {
		t.Helper()
		w.get("/v1/music/artists"+query, w.aliceTok, 200, &list)
		return artistNames(list.Artists)
	}
	for query, want := range map[string]string{
		"":                     "Ann | Bob | Cy",
		"?dir=desc":            "Cy | Bob | Ann",
		"?sort=plays":          "Ann | Bob | Cy",
		"?sort=plays&dir=asc":  "Cy | Bob | Ann",
		"?sort=tracks":         "Bob | Ann | Cy",
		"?sort=tracks&dir=asc": "Cy | Ann | Bob",
		"?sort=albums":         "Ann | Bob | Cy", // one each, then by name; Cy has none
		"?sort=recent":         "Ann | Bob | Cy", // Berry was heard last
	} {
		if got := artists(query); got != want {
			t.Errorf("artists%s = %q, want %q", query, got, want)
		}
	}
	w.get("/v1/music/artists?sort=plays", w.aliceTok, 200, &list)
	if ann, bob := list.Artists[0], list.Artists[1]; ann.PlayCount != 2 || bob.PlayCount != 1 || ann.LastPlayedAt == nil {
		t.Errorf("an artist's listens: %+v", list.Artists)
	}
	// Another profile's listens are its own.
	var other musicList
	w.get("/v1/music/albums?sort=plays", w.adminTok, 200, &other)
	if other.Albums[0].PlayCount != 0 || albumTitles(other.Albums) != "Blue | Red" {
		t.Errorf("somebody who has heard nothing: %+v", other.Albums)
	}
	w.get("/v1/music/artists?sort=plays", w.adminTok, 200, &other)
	if other.Artists[0].PlayCount != 0 || other.Artists[0].LastPlayedAt != nil || artistNames(other.Artists) != "Ann | Bob | Cy" {
		t.Errorf("... and their artists: %+v", other.Artists)
	}
}

// "Random" is one order for one seed, so it can be read in pages, and another for another.
func TestMusicRandomOrderCanBePaged(t *testing.T) {
	w := browseWorld(t)
	type answer struct {
		musicList
		Seed *int64 `json:"seed"`
	}
	var a answer
	w.get("/v1/music/tracks?sort=random&seed=7", w.aliceTok, 200, &a)
	first := trackTitles(a.Tracks)
	if a.Seed == nil || *a.Seed != 7 || len(a.Tracks) != 6 {
		t.Fatalf("a random list: seed %v, %q", a.Seed, first)
	}
	w.get("/v1/music/tracks?sort=random&seed=7", w.aliceTok, 200, &a)
	if got := trackTitles(a.Tracks); got != first {
		t.Errorf("the same seed again: %q, was %q", got, first)
	}
	// In pages of two: every song once, in that order.
	var paged []string
	for off := 0; off < 6; off += 2 {
		w.get(fmt.Sprintf("/v1/music/tracks?sort=random&seed=7&limit=2&offset=%d", off), w.aliceTok, 200, &a)
		for _, tr := range a.Tracks {
			paged = append(paged, tr.Title)
		}
	}
	if got := strings.Join(paged, " | "); got != first {
		t.Errorf("read in pages: %q, whole: %q", got, first)
	}
	// Other seeds give other orders (not every one of them the same as this one).
	orders := map[string]bool{first: true}
	for seed := 0; seed < 40; seed++ {
		w.get(fmt.Sprintf("/v1/music/tracks?sort=random&seed=%d", seed), w.aliceTok, 200, &a)
		titles := strings.Split(trackTitles(a.Tracks), " | ")
		orders[strings.Join(titles, " | ")] = true
		sort.Strings(titles)
		if strings.Join(titles, " | ") != "Apple | Berry | Cherry | Date | Elder | Fig" {
			t.Fatalf("seed %d lost or doubled a song: %v", seed, titles)
		}
	}
	if len(orders) < 5 {
		t.Errorf("40 seeds gave %d orders", len(orders))
	}
	// Without a seed one is drawn, and said, for the next page. A list not sorted at random says none.
	w.get("/v1/music/tracks?sort=random", w.aliceTok, 200, &a)
	if a.Seed == nil {
		t.Error("a random list without a seed did not say which it drew")
	}
	w.get("/v1/music/tracks?seed=7", w.aliceTok, 200, &a)
	if a.Seed != nil {
		t.Error("a list by title names a seed")
	}
	w.get("/v1/music/albums?sort=random&seed=3", w.aliceTok, 200, &a)
	if a.Seed == nil || *a.Seed != 3 || len(a.Albums) != 2 {
		t.Errorf("albums at random: %+v", a)
	}
	w.get("/v1/music/artists?sort=random&seed=3", w.aliceTok, 200, &a)
	if a.Seed == nil || len(a.Artists) != 3 {
		t.Errorf("artists at random: %+v", a)
	}
}

func unzip(t *testing.T, body []byte) (names []string, files map[string]string, methods map[string]uint16) {
	t.Helper()
	zr, err := zip.NewReader(bytes.NewReader(body), int64(len(body)))
	if err != nil {
		t.Fatalf("not a ZIP: %v", err)
	}
	files, methods = map[string]string{}, map[string]uint16{}
	for _, f := range zr.File {
		rc, err := f.Open()
		if err != nil {
			t.Fatal(err)
		}
		b, err := io.ReadAll(rc)
		rc.Close()
		if err != nil {
			t.Fatalf("%s: %v", f.Name, err)
		}
		names = append(names, f.Name)
		files[f.Name] = string(b)
		methods[f.Name] = f.Method
	}
	return names, files, methods
}

// A song, an album and a playlist can be saved as files: the song under a name made
// from what it is, the other two as an archive of the songs as they are on the server.
func TestMusicDownloads(t *testing.T) {
	w := browseWorld(t)
	w.song("Ann/Odd.mp3", nil, "title", `AC/DC: "Live"?`, "artist", "Ann")
	w.song("Ann/Ünï.mp3", nil, "title", "Ünïcode", "artist", "Ann")
	w.song("Ann/Twins/a.mp3", nil, "title", "Same", "artist", "Ann", "album", "Twins", "track", "1")
	w.song("Ann/Twins/b.mp3", nil, "title", "Same", "artist", "Ann", "album", "Twins", "track", "1", "comment", "another file")
	w.do("POST", "/v1/music/scan", w.adminTok, nil)
	w.scanned()
	var list musicList
	w.get("/v1/music/tracks?limit=1000", w.aliceTok, 200, &list)
	id := map[string]string{}
	for _, tr := range list.Tracks {
		id[tr.Title] = tr.ID
	}

	// A song: the stream's bytes, as an attachment named for the song.
	rec := w.do("GET", "/v1/music/tracks/"+id["Apple"]+"/download", w.aliceTok, nil)
	if rec.Code != 200 || rec.Body.String() != "the bytes of Ann/Red/01 - Apple.mp3" {
		t.Fatalf("a song's download: %d %q", rec.Code, rec.Body.String())
	}
	if cd := rec.Header().Get("Content-Disposition"); cd != `attachment; filename="Ann - Apple.mp3"` {
		t.Errorf("named %q", cd)
	}
	if rec := w.do("GET", "/v1/music/tracks/"+id["Apple"]+"/stream", w.aliceTok, nil); !strings.HasPrefix(rec.Header().Get("Content-Disposition"), "inline") {
		t.Errorf("the stream is still played, not saved: %q", rec.Header().Get("Content-Disposition"))
	}
	// In parts, like any file (whatever saves it may ask for the rest of what it has).
	rec = w.do("GET", "/v1/music/tracks/"+id["Apple"]+"/download", w.aliceTok, nil, func(r *http.Request) { r.Header.Set("Range", "bytes=4-8") })
	if rec.Code != 206 || rec.Body.String() != "bytes" {
		t.Errorf("a part of it: %d %q", rec.Code, rec.Body.String())
	}
	if rec := w.do("HEAD", "/v1/music/tracks/"+id["Apple"]+"/download", w.aliceTok, nil); rec.Code != 200 || rec.Body.Len() != 0 {
		t.Errorf("HEAD: %d, %d bytes", rec.Code, rec.Body.Len())
	}
	// A title is not a path, and not what a file system refuses.
	rec = w.do("GET", "/v1/music/tracks/"+id[`AC/DC: "Live"?`]+"/download", w.aliceTok, nil)
	if cd := rec.Header().Get("Content-Disposition"); cd != `attachment; filename="Ann - AC_DC_ _Live__.mp3"` {
		t.Errorf("an awkward title is named %q", cd)
	}
	rec = w.do("GET", "/v1/music/tracks/"+id["Ünïcode"]+"/download", w.aliceTok, nil)
	if cd := rec.Header().Get("Content-Disposition"); !strings.Contains(cd, "filename*=utf-8''Ann%20-%20%C3%9Cn%C3%AFcode.mp3") {
		t.Errorf("letters outside ASCII: %q", cd)
	}
	if rec := w.do("GET", "/v1/music/tracks/nope/download", w.aliceTok, nil); rec.Code != 404 {
		t.Errorf("a song that is not there: %d", rec.Code)
	}
	if rec := w.do("GET", "/v1/music/tracks/"+id["Apple"]+"/download", "", nil); rec.Code != 401 {
		t.Errorf("nobody: %d", rec.Code)
	}

	// An album: its songs in a folder named for it, numbered, stored as they are.
	var albums musicList
	w.get("/v1/music/albums", w.aliceTok, 200, &albums)
	album := map[string]string{}
	for _, a := range albums.Albums {
		album[a.Title] = a.ID
	}
	rec = w.do("GET", "/v1/music/albums/"+album["Red"]+"/download", w.aliceTok, nil)
	if rec.Code != 200 || rec.Header().Get("Content-Type") != "application/zip" || rec.Header().Get("Content-Disposition") != `attachment; filename="Ann - Red (1999).zip"` {
		t.Fatalf("an album's download: %d %q %q", rec.Code, rec.Header().Get("Content-Type"), rec.Header().Get("Content-Disposition"))
	}
	names, files, methods := unzip(t, rec.Body.Bytes())
	if strings.Join(names, " | ") != "Ann - Red (1999)/01 - Apple.mp3 | Ann - Red (1999)/02 - Berry.mp3" {
		t.Errorf("in the archive: %v", names)
	}
	if files["Ann - Red (1999)/02 - Berry.mp3"] != "the bytes of Ann/Red/02 - Berry.mp3" || methods["Ann - Red (1999)/01 - Apple.mp3"] != zip.Deflate { // (deflate that packs nothing: music_audit_test.go)
		t.Errorf("the songs as they are, not packed again: %v %v", files, methods)
	}
	// Two songs of one name are two files.
	rec = w.do("GET", "/v1/music/albums/"+album["Twins"]+"/download", w.aliceTok, nil)
	names, files, _ = unzip(t, rec.Body.Bytes())
	if strings.Join(names, " | ") != "Ann - Twins/01 - Same.mp3 | Ann - Twins/01 - Same (2).mp3" || files[names[0]] == files[names[1]] {
		t.Errorf("two songs of one name: %v", names)
	}
	if rec := w.do("GET", "/v1/music/albums/nope/download", w.aliceTok, nil); rec.Code != 404 {
		t.Errorf("an album that is not there: %d", rec.Code)
	}

	// A playlist: in its order, each song with its place, the same song twice as two files.
	rec = w.do("POST", "/v1/music/playlists", w.aliceTok, map[string]any{"name": "Road: trip/1", "trackIds": []string{id["Cherry"], id["Apple"], id["Cherry"]}})
	if rec.Code != 201 {
		t.Fatalf("a playlist: %d %s", rec.Code, rec.Body.String())
	}
	var made model.MusicPlaylist
	if err := json.Unmarshal(rec.Body.Bytes(), &made); err != nil {
		t.Fatal(err)
	}
	rec = w.do("GET", "/v1/music/playlists/"+made.ID+"/download", w.aliceTok, nil)
	if rec.Code != 200 || rec.Header().Get("Content-Disposition") != `attachment; filename="Road_ trip_1.zip"` {
		t.Fatalf("a playlist's download: %d %q", rec.Code, rec.Header().Get("Content-Disposition"))
	}
	names, _, _ = unzip(t, rec.Body.Bytes())
	if strings.Join(names, " | ") != "Road_ trip_1/001 - Bob - Cherry.mp3 | Road_ trip_1/002 - Ann - Apple.mp3 | Road_ trip_1/003 - Bob - Cherry.mp3" {
		t.Errorf("in the playlist's archive: %v", names)
	}
	// Somebody else's playlist is not there to download either.
	if rec := w.do("GET", "/v1/music/playlists/"+made.ID+"/download", w.adminTok, nil); rec.Code != 404 {
		t.Errorf("another person's playlist: %d", rec.Code)
	}

	// A song whose file has gone since is left out and named, and the rest is there.
	if err := os.Remove(w.root + "/Ann/Red/01 - Apple.mp3"); err != nil {
		t.Fatal(err)
	}
	rec = w.do("GET", "/v1/music/albums/"+album["Red"]+"/download", w.aliceTok, nil)
	names, files, _ = unzip(t, rec.Body.Bytes())
	if strings.Join(names, " | ") != "Ann - Red (1999)/02 - Berry.mp3 | Ann - Red (1999)/not included.txt" || !strings.Contains(files["Ann - Red (1999)/not included.txt"], "01 - Apple.mp3") {
		t.Errorf("with a song gone: %v %q", names, files["Ann - Red (1999)/not included.txt"])
	}
}

// A download is the browser going to an address: it has the login's cookie and no
// header, also no header to name a profile with.
func TestMusicDownloadsOpenWithTheMediaCookie(t *testing.T) {
	w := browseWorld(t)
	var list musicList
	w.get("/v1/music/tracks?q=apple", w.aliceTok, 200, &list)
	var albums musicList
	w.get("/v1/music/albums?q=red", w.aliceTok, 200, &albums)
	// The playlist is of her second profile: a request that names no profile (the cookie's)
	// is taken for her first, where this playlist is not.
	second, err := w.st.CreateProfile(context.Background(), "alice", "Second", "", "")
	if err != nil {
		t.Fatal(err)
	}
	asSecond := func(r *http.Request) { r.Header.Set("X-Roxy-Profile", second.ID) }
	rec := w.do("POST", "/v1/music/playlists", w.aliceTok, map[string]any{"name": "Mine", "trackIds": []string{list.Tracks[0].ID}}, asSecond)
	var made model.MusicPlaylist
	if err := json.Unmarshal(rec.Body.Bytes(), &made); err != nil || made.ID == "" {
		t.Fatalf("a playlist: %v %s", err, rec.Body.String())
	}
	if rec := w.do("GET", "/v1/music/playlists/"+made.ID, w.aliceTok, nil); rec.Code != 404 {
		t.Fatalf("the playlist is her first profile's too: %d", rec.Code)
	}

	rec = w.do("POST", "/v1/auth/cookie", w.aliceTok, nil)
	var cookie *http.Cookie
	for _, c := range rec.Result().Cookies() {
		if c.Name == "roxy_media" {
			cookie = c
		}
	}
	if cookie == nil {
		t.Fatalf("no media cookie: %d %v", rec.Code, rec.Header())
	}
	with := func(r *http.Request) { r.AddCookie(cookie) }
	for _, path := range []string{
		"/v1/music/tracks/" + list.Tracks[0].ID + "/download",
		"/v1/music/albums/" + albums.Albums[0].ID + "/download",
		"/v1/music/playlists/" + made.ID + "/download",
	} {
		if rec := w.do("GET", path, "", nil, with); rec.Code != 200 || !strings.HasPrefix(rec.Header().Get("Content-Disposition"), "attachment") {
			t.Errorf("with the cookie, GET %s = %d %q", path, rec.Code, rec.Header().Get("Content-Disposition"))
		}
	}
	// The cookie still opens nothing that changes anything, and no list.
	if rec := w.do("DELETE", "/v1/music/playlists/"+made.ID, "", nil, with); rec.Code != 401 {
		t.Errorf("the cookie deleted a playlist: %d", rec.Code)
	}
	if rec := w.do("GET", "/v1/music/playlists/"+made.ID, "", nil, with); rec.Code != 401 {
		t.Errorf("the cookie read a playlist: %d", rec.Code)
	}
}

// Archives are read off the disk for as long as their download takes: a person has two
// going at most, and everybody together six.
func TestMusicArchivesHaveAShare(t *testing.T) {
	z := newZipSlots()
	a1, ok1 := z.take("ann")
	_, ok2 := z.take("ann")
	if _, ok3 := z.take("ann"); !ok1 || !ok2 || ok3 {
		t.Fatalf("a person's share: %v %v %v", ok1, ok2, ok3)
	}
	if _, ok := z.take("bob"); !ok {
		t.Error("another person has their own")
	}
	a1()
	if _, ok := z.take("ann"); !ok {
		t.Error("a finished download gives its place back")
	}
	z = newZipSlots()
	var first func()
	for i := 0; i < zipInAll; i++ {
		release, ok := z.take(fmt.Sprint("p", i))
		if !ok {
			t.Fatalf("place %d of %d refused", i+1, zipInAll)
		}
		if i == 0 {
			first = release
		}
	}
	defer func() {
		// One that ends makes room for one more, whoever's it is.
		first()
		if _, ok := z.take("one more"); !ok {
			t.Error("a finished archive did not give the server's place back")
		}
	}()
	last, ok := z.take("p0") // (p0 has one of its two)
	if ok {
		t.Error("more archives at once than the server writes")
	}
	_ = last
	if _, ok := z.take("one more"); ok {
		t.Error("more archives at once than the server writes")
	}

	// Over the router: two of a person's downloads still being read hold their two places;
	// a third is told to come back, and goes through once one of them has ended.
	w := browseWorld(t)
	var albums musicList
	w.get("/v1/music/albums?q=red", w.aliceTok, 200, &albums)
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
		select {
		case <-slow.started:
		case <-time.After(10 * time.Second):
			t.Fatal("a download did not begin")
		}
	}
	rec := w.do("GET", path, w.aliceTok, nil)
	if rec.Code != 429 || rec.Header().Get("Retry-After") == "" {
		t.Errorf("a third archive: %d, Retry-After %q", rec.Code, rec.Header().Get("Retry-After"))
	}
	// Somebody else is not kept waiting by them.
	if rec := w.do("GET", path, w.adminTok, nil); rec.Code != 200 {
		t.Errorf("another person meanwhile: %d", rec.Code)
	}
	close(release)
	done.Wait()
	if rec := w.do("GET", path, w.aliceTok, nil); rec.Code != 200 {
		t.Errorf("once they have ended: %d", rec.Code)
	}
}

// heldWriter is a reader that has stopped reading: the first bytes written to it wait
// until it is let go.
type heldWriter struct {
	header  http.Header
	started chan struct{}
	release chan struct{}
	once    sync.Once
}

func (h *heldWriter) Header() http.Header { return h.header }
func (h *heldWriter) WriteHeader(int)     {}
func (h *heldWriter) Write(b []byte) (int, error) {
	h.once.Do(func() { close(h.started) })
	<-h.release
	return len(b), nil
}

func TestSafeFileName(t *testing.T) {
	for in, want := range map[string]string{
		"Plain Name":                  "Plain Name",
		`a/b\c:d*e?f"g<h>i|j`:         "a_b_c_d_e_f_g_h_i_j",
		"  spaced   out  ":            "spaced out",
		"...":                         "untitled",
		"":                            "untitled",
		"tab\tand\x00null":            "tab andnull",
		"ends with a dot.":            "ends with a dot",
		"../../etc/passwd":            "_.._etc_passwd",
		strings.Repeat("é", 90):       strings.Repeat("é", 60),
		"a" + strings.Repeat("é", 90): "a" + strings.Repeat("é", 59), // the limit falls inside a letter: cut before it
	} {
		if got := safeFileName(in); got != want {
			t.Errorf("safeFileName(%q) = %q, want %q", in, got, want)
		}
	}
}
