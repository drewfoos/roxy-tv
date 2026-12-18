package api

import (
	"bufio"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/music"
	"github.com/roxy-media/roxy/server/internal/store"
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
	w.song("Joost/Shrek.mp3", nil, "title", "Shrek", "artist", "Joost", "__duration", "120")
	if rec := w.do("POST", "/v1/music/folders", w.adminTok, map[string]string{"path": w.root}); rec.Code != 201 {
		t.Fatalf("adding the folder: %d", rec.Code)
	}
	w.scanned()
	// A song under its own name, played before (the second play is followed by a stop in
	// the listening, and is not a listen): not one to look at.
	history := []any{
		map[string]any{"header": "YouTube Music", "title": "Watched Shrek", "titleUrl": "https://music.youtube.com/watch?v=shrek000001", "subtitles": []map[string]string{{"name": "Joost - Topic"}}, "time": "2024-03-01T11:00:00Z"},
		map[string]any{"header": "YouTube Music", "title": "Watched Shrek", "titleUrl": "https://music.youtube.com/watch?v=shrek000002", "subtitles": []map[string]string{{"name": "Joost - Topic"}}, "time": "2024-03-01T11:05:00Z"},
	}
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
	} else if json.Unmarshal(rec.Body.Bytes(), &sum); sum.Listens != 1 || sum.Missing != 3 {
		t.Fatalf("before the name is said: %+v", sum)
	}
	if rec := w.do("PUT", "/v1/music/import/aliases", w.aliceTok, map[string]string{"name": "Lilas", "artistId": "no-such-artist"}); rec.Code != 404 {
		t.Errorf("an artist that is not there: %d", rec.Code)
	}
	rec := w.do("PUT", "/v1/music/import/aliases", w.aliceTok, map[string]string{"name": "Lilas", "artistId": music.ArtistID("幾田りら")})
	if json.Unmarshal(rec.Body.Bytes(), &sum); rec.Code != 200 || sum.Added != 2 || sum.Listens != 3 || sum.Missing != 0 {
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
	// What was taken for a song under another name is listed, to be looked at.
	var matched struct {
		Matches []struct {
			Title, Artist string
			Plays         int
			Track         struct{ Title, Artist string }
		}
	}
	w.get("/v1/music/import/matches", w.aliceTok, 200, &matched)
	if len(matched.Matches) != 1 || matched.Matches[0].Artist != "Lilas" || matched.Matches[0].Track.Artist != "幾田りら" || matched.Matches[0].Plays != 3 {
		t.Errorf("matched under another name: %+v", matched)
	}
	// Taken back: the word goes, and the listens it brought with it.
	rec = w.do("PUT", "/v1/music/import/aliases", w.aliceTok, map[string]string{"name": "Lilas", "artistId": ""})
	if json.Unmarshal(rec.Body.Bytes(), &sum); rec.Code != 200 || sum.Listens != 1 || sum.Missing != 3 {
		t.Errorf("taking it back: %d %+v", rec.Code, sum)
	}
	var list musicList
	w.get("/v1/music/tracks?q=百花繚乱", w.aliceTok, 200, &list)
	if len(list.Tracks) != 1 || list.Tracks[0].PlayCount != 0 {
		t.Errorf("the song's plays after the name was taken back: %+v", list.Tracks)
	}
	w.get("/v1/music/import/aliases", w.aliceTok, 200, &said)
	if len(said.Aliases) != 0 {
		t.Errorf("after it was taken back: %+v", said)
	}
	// Said again, then the artist is renamed by a retag: the name points at no one, and says so.
	w.do("PUT", "/v1/music/import/aliases", w.aliceTok, map[string]string{"name": "Lilas", "artistId": music.ArtistID("幾田りら")})
	w.song("Ikuta/百花繚乱.mp3", nil, "title", "百花繚乱", "artist", "Lilas Ikuta", "__duration", "120")
	w.do("POST", "/v1/music/scan", w.adminTok, map[string]bool{"force": true})
	w.scanned()
	var gone struct {
		Aliases []struct {
			Name, Artist string
			Gone         bool
		}
	}
	w.get("/v1/music/import/aliases", w.aliceTok, 200, &gone)
	if len(gone.Aliases) != 1 || !gone.Aliases[0].Gone {
		t.Errorf("a name whose artist was renamed: %+v", gone)
	}
}

// A year in music, asked for in the listener's time zone.
func TestMusicWrapped(t *testing.T) {
	w := newMusicWorld(t)
	w.song("Joost/Shrek.mp3", nil, "title", "Shrek", "artist", "Joost", "__duration", "120")
	if rec := w.do("POST", "/v1/music/folders", w.adminTok, map[string]string{"path": w.root}); rec.Code != 201 {
		t.Fatalf("adding the folder: %d", rec.Code)
	}
	w.scanned()
	var list musicList
	w.get("/v1/music/tracks?q=shrek", w.aliceTok, 200, &list)
	// A listen at 23:30 on New Year's Eve in Chicago: 2025 there, 2026 in UTC.
	at := time.Date(2026, 1, 1, 5, 30, 0, 0, time.UTC)
	if rec := w.do("POST", "/v1/music/tracks/"+list.Tracks[0].ID+"/played", w.aliceTok, map[string]int64{"at": at.UnixMilli()}); rec.Code != 200 {
		t.Fatalf("a listen: %d", rec.Code)
	}
	// (The listen is older than a report may be, and is taken as now: it is put back in place.)
	if _, err := w.st.DB().Exec(`UPDATE music_plays SET played_at = ?`, at.Format(store.TimeFormat)); err != nil {
		t.Fatal(err)
	}
	var y struct {
		Year, Listens int
		Hours         [24]int
		TopSongs      []struct{ Title string }
	}
	w.get("/v1/music/wrapped?year=2025&tz=America/Chicago", w.aliceTok, 200, &y)
	if y.Year != 2025 || y.Listens != 1 || y.Hours[23] != 1 || len(y.TopSongs) != 1 || y.TopSongs[0].Title != "Shrek" {
		t.Errorf("2025 in Chicago: %+v", y)
	}
	w.get("/v1/music/wrapped?year=2025&tz=UTC", w.aliceTok, 200, &y)
	if y.Listens != 0 {
		t.Errorf("2025 in UTC holds a listen of 2026: %+v", y)
	}
	if rec := w.do("GET", "/v1/music/wrapped?tz=Mars/Olympus", w.aliceTok, nil); rec.Code != 400 {
		t.Errorf("a zone that is none: %d", rec.Code)
	}
	if rec := w.do("GET", "/v1/music/wrapped?year=soon", w.aliceTok, nil); rec.Code != 400 {
		t.Errorf("a year that is none: %d", rec.Code)
	}
	// Another profile's year is its own.
	w.get("/v1/music/wrapped?year=2025&tz=America/Chicago", w.adminTok, 200, &y)
	if y.Listens != 0 {
		t.Errorf("another profile's year: %+v", y)
	}
}

// A piece of a listening history sent over a slow line is taken while it keeps coming:
// the whole request had two minutes, so a 7.6 MB piece over 40 KB/s was cut 4.9 MB in and
// answered "invalid request body", which reads as a broken file. A body that stops is
// still cut, and the answer says it timed out. (The times are shortened: the read limit
// is 400 ms here, and a body must average 2 KB a second to be given more.)
func TestASlowImportPieceIsTakenWhileItMoves(t *testing.T) {
	w := newMusicWorld(t)
	oldGrace, oldRate := bodyGrace, bodyMinRate
	bodyGrace, bodyMinRate = 400*time.Millisecond, 2<<10
	t.Cleanup(func() { bodyGrace, bodyMinRate = oldGrace, oldRate })
	srv := httptest.NewUnstartedServer(w.h)
	srv.Config.ReadTimeout = bodyGrace
	srv.Config.ReadHeaderTimeout = time.Second
	srv.Start()
	defer srv.Close()

	var entries []any
	for i := 0; i < 24; i++ {
		entries = append(entries, map[string]any{"header": "YouTube Music", "title": fmt.Sprintf("Watched Song %d", i),
			"titleUrl": "https://music.youtube.com/watch?v=abcdefghijk", "subtitles": []map[string]string{{"name": "Someone - Topic"}},
			"time": fmt.Sprintf("2024-03-01T12:%02d:00Z", i)})
	}
	body, _ := json.Marshal(map[string]any{"entries": entries})

	// send writes the request, then its body in pieces of 256 bytes every pause, up to
	// upTo bytes (and then nothing more), and reads the answer.
	send := func(pause time.Duration, upTo int) (int, string) {
		conn, err := net.Dial("tcp", srv.Listener.Addr().String())
		if err != nil {
			t.Fatal(err)
		}
		defer conn.Close()
		fmt.Fprintf(conn, "POST /v1/music/import/takeout HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer %s\r\nContent-Type: application/json\r\nContent-Length: %d\r\n\r\n", w.aliceTok, len(body))
		for at := 0; at < upTo; at += 256 {
			end := min(at+256, upTo)
			if _, err := conn.Write(body[at:end]); err != nil {
				break // cut: the answer says why
			}
			time.Sleep(pause)
		}
		_ = conn.SetReadDeadline(time.Now().Add(5 * time.Second))
		resp, err := http.ReadResponse(bufio.NewReader(conn), nil)
		if err != nil {
			t.Fatalf("no answer: %v", err)
		}
		defer resp.Body.Close()
		got, _ := io.ReadAll(resp.Body)
		return resp.StatusCode, string(got)
	}

	start := time.Now()
	code, answer := send(60*time.Millisecond, len(body)) // ~4 KB/s, for over twice the read limit
	if took := time.Since(start); code != 200 || took < 2*bodyGrace {
		t.Errorf("a body arriving steadily over %v (the limit is %v): %d %s", took, bodyGrace, code, answer)
	}
	code, answer = send(10*time.Millisecond, 1024) // a kilobyte, then nothing
	if code != http.StatusRequestTimeout || !strings.Contains(answer, `"code":"body_timeout"`) {
		t.Errorf("a body that stopped: %d %s, want 408 body_timeout", code, answer)
	}
}
