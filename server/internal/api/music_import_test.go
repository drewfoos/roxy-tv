package api

import (
	"encoding/json"
	"fmt"
	"testing"

	"github.com/roxy-media/roxy/server/internal/music"
)

// A Takeout's history sent in pieces becomes the profile's listens, for that profile
// alone; sent again it adds nothing; it can be taken back.
func TestMusicImportFromATakeout(t *testing.T) {
	w := newMusicWorld(t)
	w.song("Joost/Shrek.mp3", nil, "title", "Shrek", "artist", "Joost", "__duration", "120")
	if rec := w.do("POST", "/v1/music/folders", w.adminTok, map[string]string{"path": w.root}); rec.Code != 201 {
		t.Fatalf("adding the folder: %d", rec.Code)
	}
	w.scanned()

	entry := func(minute int, title, artist string) map[string]any {
		return map[string]any{
			"header": "YouTube Music", "title": "Watched " + title, "titleUrl": "https://music.youtube.com/watch?v=" + (title[:4] + "xxxxxxxxxxx")[:11],
			"subtitles": []map[string]string{{"name": artist + " - Topic"}}, "time": fmt.Sprintf("2024-03-01T12:%02d:00Z", minute),
		}
	}
	history := []any{entry(0, "Shrek", "Joost"), entry(5, "Shrek", "Joost"), entry(10, "Gone Song", "Nobody"),
		// A video of the main site that is no song: not listed among the songs missing.
		map[string]any{"header": "YouTube", "title": "Watched A cat", "titleUrl": "https://www.youtube.com/watch?v=catcatcatca", "subtitles": []map[string]string{{"name": "Cats"}}, "time": "2024-03-01T12:12:00Z"},
		map[string]any{"header": "YouTube", "title": "Watched an ad", "titleUrl": "https://www.youtube.com/watch?v=aaaaaaaaaaa", "time": "2024-03-01T12:11:00Z", "details": []map[string]string{{"name": "From Google Ads"}}}}
	var sent struct{ Read, Added, Skipped int }
	if rec := w.do("POST", "/v1/music/import/takeout", w.aliceTok, map[string]any{"entries": history}); rec.Code != 200 {
		t.Fatalf("sending the history: %d %s", rec.Code, rec.Body)
	} else if json.Unmarshal(rec.Body.Bytes(), &sent); sent.Read != 4 || sent.Added != 4 || sent.Skipped != 1 {
		t.Errorf("sent: %+v", sent)
	}
	if rec := w.do("POST", "/v1/music/import/takeout", w.aliceTok, map[string]any{"entries": history}); rec.Code != 200 {
		t.Fatalf("sending it again: %d", rec.Code)
	} else if json.Unmarshal(rec.Body.Bytes(), &sent); sent.Added != 0 {
		t.Errorf("the same history sent again added %d", sent.Added)
	}
	many := make([]any, importPiece+1)
	for i := range many {
		many[i] = entry(0, "Shrek", "Joost")
	}
	if rec := w.do("POST", "/v1/music/import/takeout", w.aliceTok, map[string]any{"entries": many}); rec.Code != 400 {
		t.Errorf("a piece too large: %d", rec.Code)
	}

	var sum struct {
		Entries, Listens, Missing, Added int
		Video, Pending                   bool
		Misses                           []struct {
			Title, Artist string
			Plays         int
		}
	}
	// Sent and not matched yet (an import that stopped there): the summary says so.
	w.get("/v1/music/import", w.aliceTok, 200, &sum)
	if !sum.Pending {
		t.Error("entries sent and not matched are not said to be waiting")
	}
	rec := w.do("POST", "/v1/music/import/match", w.aliceTok, nil)
	if rec.Code != 200 {
		t.Fatalf("matching: %d %s", rec.Code, rec.Body)
	}
	json.Unmarshal(rec.Body.Bytes(), &sum)
	if sum.Entries != 4 || sum.Listens != 2 || sum.Added != 2 || sum.Missing != 1 || sum.Video || len(sum.Misses) != 1 || sum.Misses[0].Title != "Gone Song" || sum.Misses[0].Plays != 1 {
		t.Errorf("matched: %+v", sum)
	}
	if sum.Pending {
		t.Error("matched, the history is still said to be waiting")
	}
	if rec.Header().Get(musicMarksHeader) == "" {
		t.Error("the listens moved what the profile noted, and the answer does not say so")
	}
	plays := func(tok string) int {
		var list musicList
		w.get("/v1/music/tracks?q=shrek", tok, 200, &list)
		if len(list.Tracks) != 1 {
			t.Fatalf("Shrek: %+v", list.Tracks)
		}
		return list.Tracks[0].PlayCount
	}
	if n := plays(w.aliceTok); n != 2 {
		t.Errorf("Shrek's plays: %d, want 2", n)
	}
	// Another profile has no import, and no listens from this one.
	w.get("/v1/music/import", w.adminTok, 200, &sum)
	if sum.Entries != 0 || plays(w.adminTok) != 0 {
		t.Errorf("another profile: %+v, %d plays", sum, plays(w.adminTok))
	}
	// The main site's songs, asked for, are kept as the profile's choice.
	rec = w.do("POST", "/v1/music/import/match", w.aliceTok, map[string]bool{"video": true})
	json.Unmarshal(rec.Body.Bytes(), &sum)
	if rec.Code != 200 || !sum.Video || sum.Added != 0 {
		t.Errorf("asking for the main site's songs too: %d %+v", rec.Code, sum)
	}

	var back struct{ Listens int }
	rec = w.do("DELETE", "/v1/music/import", w.aliceTok, nil)
	if json.Unmarshal(rec.Body.Bytes(), &back); rec.Code != 200 || back.Listens != 2 {
		t.Fatalf("taking it back: %d %s", rec.Code, rec.Body)
	}
	if n := plays(w.aliceTok); n != 0 {
		t.Errorf("Shrek's plays after the import was taken back: %d", n)
	}
	w.get("/v1/music/import", w.aliceTok, 200, &sum)
	if sum.Entries != 0 {
		t.Errorf("after it was taken back: %+v", sum)
	}
}

// A name the history gives an artist that the matching cannot learn (one song of theirs in
// the library) is said by the profile: its plays become listens of that artist's songs.
func TestMusicImportNamesAnArtistAsTheProfileSays(t *testing.T) {
	w := newMusicWorld(t)
	w.song("Ikuta/百花繚乱.mp3", nil, "title", "百花繚乱", "artist", "幾田りら", "__duration", "120")
	if rec := w.do("POST", "/v1/music/folders", w.adminTok, map[string]string{"path": w.root}); rec.Code != 201 {
		t.Fatalf("adding the folder: %d", rec.Code)
	}
	w.scanned()
	var history []any
	for i := 0; i < 3; i++ {
		history = append(history, map[string]any{
			"header": "YouTube Music", "title": "Watched 百花繚乱", "titleUrl": fmt.Sprintf("https://music.youtube.com/watch?v=hyakka%05d", i),
			"subtitles": []map[string]string{{"name": "Lilas - Topic"}}, "time": fmt.Sprintf("2024-03-01T12:%02d:00Z", i*5),
		})
	}
	if rec := w.do("POST", "/v1/music/import/takeout", w.aliceTok, map[string]any{"entries": history}); rec.Code != 200 {
		t.Fatalf("sending: %d %s", rec.Code, rec.Body)
	}
	var sum struct{ Listens, Missing, Added int }
	if rec := w.do("POST", "/v1/music/import/match", w.aliceTok, nil); rec.Code != 200 {
		t.Fatalf("matching: %d", rec.Code)
	} else if json.Unmarshal(rec.Body.Bytes(), &sum); sum.Listens != 0 || sum.Missing != 3 {
		t.Fatalf("before the name is said: %+v", sum)
	}
	if rec := w.do("PUT", "/v1/music/import/aliases", w.aliceTok, map[string]string{"name": "Lilas", "artistId": "no-such-artist"}); rec.Code != 404 {
		t.Errorf("an artist that is not there: %d", rec.Code)
	}
	rec := w.do("PUT", "/v1/music/import/aliases", w.aliceTok, map[string]string{"name": "Lilas", "artistId": music.ArtistID("幾田りら")})
	if json.Unmarshal(rec.Body.Bytes(), &sum); rec.Code != 200 || sum.Added != 2 || sum.Listens != 2 || sum.Missing != 0 {
		t.Errorf("once the name is said: %d %+v", rec.Code, sum)
	}
	if rec.Header().Get(musicMarksHeader) == "" {
		t.Error("the listens moved what the profile noted, and the answer does not say so")
	}
	var said struct {
		Aliases []struct{ Name, Artist string }
	}
	w.get("/v1/music/import/aliases", w.aliceTok, 200, &said)
	if len(said.Aliases) != 1 || said.Aliases[0].Name != "Lilas" || said.Aliases[0].Artist != "幾田りら" {
		t.Errorf("the names said: %+v", said)
	}
	// Another profile has said nothing.
	var theirs struct {
		Aliases []struct{ Name, Artist string }
	}
	w.get("/v1/music/import/aliases", w.adminTok, 200, &theirs)
	if len(theirs.Aliases) != 0 {
		t.Errorf("another profile's names: %+v", theirs)
	}
	// Taken back: the word goes, the listens it counted stay until the import is taken back.
	if rec := w.do("PUT", "/v1/music/import/aliases", w.aliceTok, map[string]string{"name": "Lilas", "artistId": ""}); rec.Code != 200 {
		t.Errorf("taking it back: %d", rec.Code)
	}
	w.get("/v1/music/import/aliases", w.aliceTok, 200, &said)
	if len(said.Aliases) != 0 {
		t.Errorf("after it was taken back: %+v", said)
	}
}
