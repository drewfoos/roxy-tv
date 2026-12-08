package api

import (
	"context"
	"fmt"
	"net/http"
	"os"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

// What a sweep of the music API found.

func (w *musicWorld) songIDs() map[string]string {
	w.t.Helper()
	var all musicList
	w.get("/v1/music/tracks?sort=title", w.aliceTok, 200, &all)
	out := map[string]string{}
	for _, tr := range all.Tracks {
		out[tr.Title] = tr.ID
	}
	return out
}

// "Random" is many orders, one for each seed, and a seed of 0 is not the order of the ids.
func TestMusicRandomIsManyOrders(t *testing.T) {
	w := newMusicWorld(t)
	for i := 0; i < 40; i++ {
		w.song(fmt.Sprintf("A/%02d.mp3", i), nil, "title", fmt.Sprintf("Song %02d", i), "artist", fmt.Sprintf("Artist %d", i%7))
	}
	if rec := w.do("POST", "/v1/music/folders", w.adminTok, map[string]string{"path": w.root}); rec.Code != 201 {
		t.Fatalf("adding the folder: %d", rec.Code)
	}
	w.scanned()
	orders, firsts := map[string]bool{}, map[string]bool{}
	var zero musicList
	for seed := 0; seed < 30; seed++ {
		var list musicList
		w.get(fmt.Sprintf("/v1/music/tracks?sort=random&seed=%d", seed), w.aliceTok, 200, &list)
		if seed == 0 {
			zero = list
		}
		titles := trackTitles(list.Tracks)
		orders[titles] = true
		firsts[strings.Join(strings.Split(titles, " | ")[:5], " | ")] = true
	}
	if len(orders) < 28 || len(firsts) < 25 {
		t.Errorf("30 seeds gave %d orders and %d first fives", len(orders), len(firsts))
	}
	isSorted := true
	for i := 1; i < len(zero.Tracks); i++ {
		if zero.Tracks[i].ID < zero.Tracks[i-1].ID {
			isSorted = false
		}
	}
	if isSorted {
		t.Error("seed 0 is the order of the ids")
	}
}

// Songs asked for by their ids come in the order asked, page by page.
func TestMusicIdsInPagesKeepTheirOrder(t *testing.T) {
	w := browseWorld(t)
	id := w.songIDs()
	ids := id["Fig"] + "," + id["Apple"] + "," + id["Date"] + "," + id["Cherry"]
	for query, want := range map[string]string{
		"&limit=2":          "Fig | Apple",
		"&limit=2&offset=2": "Date | Cherry",
		"&offset=3":         "Cherry",
		"&limit=9&offset=9": "",
	} {
		var list musicList
		w.get("/v1/music/tracks?ids="+ids+query, w.aliceTok, 200, &list)
		if got := trackTitles(list.Tracks); got != want || list.Total != 4 {
			t.Errorf("ids%s: %q (total %d), want %q", query, got, list.Total, want)
		}
	}
}

// A genre longer than any tag is a genre nothing has, not "no genre asked for".
func TestMusicGenreLongerThanATag(t *testing.T) {
	w := browseWorld(t)
	var list musicList
	w.get("/v1/music/tracks?genre="+strings.Repeat("x", 1001), w.aliceTok, 200, &list)
	if len(list.Tracks) != 0 || list.Total != 0 {
		t.Errorf("a genre of 1001 letters: %d songs", list.Total)
	}
	w.get("/v1/music/albums?genre="+strings.Repeat("x", 1001), w.aliceTok, 200, &list)
	if len(list.Albums) != 0 {
		t.Errorf("albums of it: %d", len(list.Albums))
	}
	// One as long as a tag may be is asked for as it is (it finds nothing here, and no error).
	w.get("/v1/music/tracks?genre="+strings.Repeat("y", 300), w.aliceTok, 200, &list)
	if list.Total != 0 {
		t.Errorf("a genre of 300 letters: %d songs", list.Total)
	}
}

// An artist who is only an album's artist (a compilation's) has a page: their albums.
func TestMusicAlbumOnlyArtistHasAPage(t *testing.T) {
	w := newMusicWorld(t)
	w.song("Mix/1.mp3", nil, "title", "One", "artist", "Ann", "album", "Hits", "album_artist", "Various Artists")
	w.song("Mix/2.mp3", nil, "title", "Two", "artist", "Bob", "album", "Hits", "album_artist", "Various Artists")
	if rec := w.do("POST", "/v1/music/folders", w.adminTok, map[string]string{"path": w.root}); rec.Code != 201 {
		t.Fatalf("adding the folder: %d", rec.Code)
	}
	w.scanned()
	var albums musicList
	w.get("/v1/music/albums", w.aliceTok, 200, &albums)
	if len(albums.Albums) != 1 {
		t.Fatalf("albums: %+v", albums.Albums)
	}
	var page struct {
		Artist model.MusicArtist  `json:"artist"`
		Tracks []model.MusicTrack `json:"tracks"`
		Albums []model.MusicAlbum `json:"albums"`
	}
	w.get("/v1/music/artists/"+albums.Albums[0].ArtistID, w.aliceTok, 200, &page)
	if len(page.Albums) != 1 || page.Albums[0].Title != "Hits" || len(page.Tracks) != 0 {
		t.Errorf("the compilation artist's page: %d albums, %d songs", len(page.Albums), len(page.Tracks))
	}
	if rec := w.do("GET", "/v1/music/artists/nobody", w.aliceTok, nil); rec.Code != 404 {
		t.Errorf("an artist that is not there: %d", rec.Code)
	}
}

// A favourite or playlist request that changes nothing writes nothing: the profile's
// counter stays, a list keeps its place among "changed last", "recently liked" keeps its order.
func TestMusicWritesThatChangeNothing(t *testing.T) {
	w := browseWorld(t)
	id := w.songIDs()
	start := w.counters(w.aliceTok).Marks
	if rec := w.do("DELETE", "/v1/music/favorites/track/"+id["Apple"], w.aliceTok, nil); rec.Code != 204 {
		t.Fatalf("unmark: %d", rec.Code)
	}
	if got := w.counters(w.aliceTok).Marks; got != start {
		t.Errorf("taking back a favourite never made moved the counter: %d, was %d", got, start)
	}
	// Liked: Apple, then Berry. Apple liked again does not come first.
	for _, title := range []string{"Apple", "Berry", "Apple"} {
		if rec := w.do("POST", "/v1/music/favorites/track/"+id[title], w.aliceTok, nil); rec.Code != 204 {
			t.Fatalf("mark: %d", rec.Code)
		}
		time.Sleep(5 * time.Millisecond) // (times are kept to the millisecond: one apart, the order is theirs)
	}
	var liked musicList
	w.get("/v1/music/tracks?favorite=1&sort=favorited", w.aliceTok, 200, &liked)
	if got := trackTitles(liked.Tracks); got != "Berry | Apple" {
		t.Errorf("recently liked after Apple was liked a second time: %q", got)
	}
	marks := w.counters(w.aliceTok).Marks
	w.do("POST", "/v1/music/favorites/track/"+id["Apple"], w.aliceTok, nil)
	if got := w.counters(w.aliceTok).Marks; got != marks {
		t.Errorf("a favourite made again moved the counter")
	}

	rec := w.do("POST", "/v1/music/playlists", w.aliceTok, map[string]any{"name": "Mine", "trackIds": []string{id["Apple"], id["Berry"]}})
	var made struct {
		ID string `json:"id"`
	}
	decode(t, rec.Body.Bytes(), &made)
	var pl struct {
		Playlist model.MusicPlaylist `json:"playlist"`
		Tracks   []struct {
			EntryID int64 `json:"entryId"`
		} `json:"tracks"`
	}
	w.get("/v1/music/playlists/"+made.ID, w.aliceTok, 200, &pl)
	marks = w.counters(w.aliceTok).Marks
	same := func(what, method, path string, body any) {
		t.Helper()
		if rec := w.do(method, path, w.aliceTok, body); rec.Code >= 300 {
			t.Fatalf("%s: %d %s", what, rec.Code, rec.Body.String())
		}
		if got := w.counters(w.aliceTok).Marks; got != marks {
			t.Errorf("%s moved the counter: %d, was %d", what, got, marks)
			marks = got
		}
	}
	same("the order it has", "PUT", "/v1/music/playlists/"+made.ID+"/order", map[string]any{"entryIds": []int64{pl.Tracks[0].EntryID, pl.Tracks[1].EntryID}})
	same("taking out entries it does not hold", "POST", "/v1/music/playlists/"+made.ID+"/remove", map[string]any{"entryIds": []int64{999999}})
	same("the name it has", "PATCH", "/v1/music/playlists/"+made.ID, map[string]any{"name": "Mine"})
	var after struct {
		Playlist model.MusicPlaylist `json:"playlist"`
	}
	w.get("/v1/music/playlists/"+made.ID, w.aliceTok, 200, &after)
	if !after.Playlist.UpdatedAt.Equal(pl.Playlist.UpdatedAt) {
		t.Errorf("the list's time of change moved: %v, was %v", after.Playlist.UpdatedAt, pl.Playlist.UpdatedAt)
	}
	// What does change still counts.
	if rec := w.do("PATCH", "/v1/music/playlists/"+made.ID, w.aliceTok, map[string]any{"name": "Ours"}); rec.Code != 200 {
		t.Fatalf("rename: %d", rec.Code)
	}
	if got := w.counters(w.aliceTok).Marks; got == marks {
		t.Error("a real rename did not move the counter")
	}
	if rec := w.do("PATCH", "/v1/music/playlists/nothing", w.aliceTok, map[string]any{"name": "X"}); rec.Code != 404 {
		t.Errorf("renaming a list that is not there: %d", rec.Code)
	}
}

// A song whose file went is not added to a playlist.
func TestMusicHiddenSongIsNotAddedToAPlaylist(t *testing.T) {
	w := browseWorld(t)
	id := w.songIDs()
	if err := os.Remove(w.root + "/Cy/Date.mp3"); err != nil {
		t.Fatal(err)
	}
	w.do("POST", "/v1/music/scan", w.adminTok, nil)
	w.scanned()
	rec := w.do("POST", "/v1/music/playlists", w.aliceTok, map[string]any{"name": "Mine", "trackIds": []string{id["Date"], id["Apple"]}})
	var made struct {
		ID         string `json:"id"`
		TrackCount int    `json:"trackCount"`
	}
	decode(t, rec.Body.Bytes(), &made)
	w.do("POST", "/v1/music/playlists/"+made.ID+"/tracks", w.aliceTok, map[string]any{"trackIds": []string{id["Date"]}})
	var n int
	if err := w.st.DB().QueryRow(`SELECT COUNT(*) FROM music_playlist_tracks WHERE playlist_id = ?`, made.ID).Scan(&n); err != nil || n != 1 {
		t.Errorf("entries kept: %d (%v), want only Apple", n, err)
	}
}

// The library's counters and a radio can be kept like the lists.
func TestMusicVersionAndRadioCanBeKept(t *testing.T) {
	w := browseWorld(t)
	id := w.songIDs()
	for _, path := range []string{"/v1/music/version", "/v1/music/radio?track=" + id["Apple"] + "&seed=3"} {
		first := w.do("GET", path, w.aliceTok, nil)
		tag := first.Header().Get("ETag")
		if first.Code != 200 || tag == "" {
			t.Errorf("%s: %d, ETag %q", path, first.Code, tag)
			continue
		}
		again := w.do("GET", path, w.aliceTok, nil, func(r *http.Request) { r.Header.Set("If-None-Match", tag) })
		if again.Code != http.StatusNotModified {
			t.Errorf("%s asked about by its name: %d", path, again.Code)
		}
	}
}

// The count a listen answers with is the count as it is stored.
func TestMusicListenAnswersTheStoredCount(t *testing.T) {
	w := browseWorld(t)
	id := w.songIDs()
	// Another device of the profile counted a listen the moment before.
	var scope string
	if err := w.st.DB().QueryRow(`SELECT id FROM profiles WHERE user_id = 'alice'`).Scan(&scope); err != nil {
		t.Fatal(err)
	}
	var got struct {
		PlayCount int  `json:"playCount"`
		Counted   bool `json:"counted"`
	}
	rec := w.do("POST", "/v1/music/tracks/"+id["Apple"]+"/played", w.aliceTok, map[string]any{"at": 1_800_000_000_000})
	decode(t, rec.Body.Bytes(), &got)
	if !got.Counted || got.PlayCount != 1 {
		t.Fatalf("the first listen: %+v", got)
	}
	if _, err := w.st.RecordMusicPlay(context.Background(), scope, id["Apple"], time.Now().Add(-time.Hour), 0); err != nil {
		t.Fatal(err)
	}
	rec = w.do("POST", "/v1/music/tracks/"+id["Apple"]+"/played", w.aliceTok, map[string]any{"at": 1_800_000_100_000})
	decode(t, rec.Body.Bytes(), &got)
	if got.PlayCount != 3 {
		t.Errorf("after a listen from another device and this one: %d, want 3", got.PlayCount)
	}
}
