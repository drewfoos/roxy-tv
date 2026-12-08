package api

import (
	"net/url"
	"os"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

type playsAnswer struct {
	Plays []struct {
		At    time.Time         `json:"at"`
		Track *model.MusicTrack `json:"track"`
	} `json:"plays"`
	Next string `json:"next"`
}

func (a playsAnswer) titles() string {
	out := make([]string, len(a.Plays))
	for i, p := range a.Plays {
		out[i] = p.Track.Title
	}
	return strings.Join(out, " | ")
}

// The listening log: every listen that was counted, with its time, the latest first.
func TestMusicListeningLog(t *testing.T) {
	w := browseWorld(t)
	var all musicList
	w.get("/v1/music/tracks?sort=title", w.aliceTok, 200, &all)
	apple, berry := all.Tracks[0], all.Tracks[1]
	base := time.Now().Add(-5 * time.Hour).Truncate(time.Second)
	listen := func(tok string, tr model.MusicTrack, at time.Time) {
		t.Helper()
		if rec := w.do("POST", "/v1/music/tracks/"+tr.ID+"/played", tok, map[string]any{"at": at.UnixMilli()}); rec.Code != 200 {
			t.Fatalf("a listen: %d %s", rec.Code, rec.Body.String())
		}
	}
	var log playsAnswer
	w.get("/v1/music/plays", w.aliceTok, 200, &log)
	if len(log.Plays) != 0 || log.Next != "" {
		t.Fatalf("before anything was listened to: %+v", log)
	}
	// Apple, then Berry, then Apple again (reported out of order: the log goes by when
	// they were listened to, not by when the report came).
	listen(w.aliceTok, apple, base.Add(3*time.Hour))
	listen(w.aliceTok, apple, base.Add(1*time.Hour))
	listen(w.aliceTok, berry, base.Add(2*time.Hour))
	listen(w.adminTok, berry, base.Add(4*time.Hour)) // someone else's

	w.get("/v1/music/plays", w.aliceTok, 200, &log)
	if log.titles() != "Apple | Berry | Apple" || log.Next != "" {
		t.Fatalf("the log: %q, next %q", log.titles(), log.Next)
	}
	for i, hours := range []int{3, 2, 1} {
		if want := base.Add(time.Duration(hours) * time.Hour); !log.Plays[i].At.Equal(want) {
			t.Errorf("listen %d was at %v, want %v", i, log.Plays[i].At, want)
		}
	}
	// A song listened to twice says so on both of its listens (the song as the profile has it).
	if log.Plays[0].Track.PlayCount != 2 || log.Plays[1].Track.PlayCount != 1 {
		t.Errorf("play counts on the log's songs: %d, %d", log.Plays[0].Track.PlayCount, log.Plays[1].Track.PlayCount)
	}

	// In pages, by place: a listen made between two pages (it arrives at the head) does not
	// bring a listen twice or leave one out.
	w.get("/v1/music/plays?limit=1", w.aliceTok, 200, &log)
	if log.titles() != "Apple" || log.Next == "" {
		t.Fatalf("the first page of one: %q, next %q", log.titles(), log.Next)
	}
	listen(w.aliceTok, berry, base.Add(4*time.Hour+30*time.Minute))
	w.get("/v1/music/plays?limit=1&before="+url.QueryEscape(log.Next), w.aliceTok, 200, &log)
	if log.titles() != "Berry" || !log.Plays[0].At.Equal(base.Add(2*time.Hour)) || log.Next == "" {
		t.Fatalf("the second page: %q at %v, next %q", log.titles(), log.Plays, log.Next)
	}
	w.get("/v1/music/plays?limit=1&before="+url.QueryEscape(log.Next), w.aliceTok, 200, &log)
	if log.titles() != "Apple" || !log.Plays[0].At.Equal(base.Add(1*time.Hour)) || log.Next != "" {
		t.Fatalf("the last page: %q, next %q", log.titles(), log.Next)
	}

	// Pages of two: the second begins after the last listen of the first.
	w.get("/v1/music/plays?limit=2", w.aliceTok, 200, &log)
	if log.titles() != "Berry | Apple" || log.Next == "" {
		t.Fatalf("the first page of two: %q, next %q", log.titles(), log.Next)
	}
	w.get("/v1/music/plays?limit=2&before="+url.QueryEscape(log.Next), w.aliceTok, 200, &log)
	if log.titles() != "Berry | Apple" || !log.Plays[0].At.Equal(base.Add(2*time.Hour)) || log.Next != "" {
		t.Fatalf("the second page of two: %q from %v, next %q", log.titles(), log.Plays[0].At, log.Next)
	}

	// From a time on, and one song's.
	w.get("/v1/music/plays?since="+url.QueryEscape(base.Add(2*time.Hour).Format(time.RFC3339)), w.aliceTok, 200, &log)
	if log.titles() != "Berry | Apple | Berry" {
		t.Errorf("since the second hour (the listen at that very time counts): %q", log.titles())
	}
	w.get("/v1/music/plays?track="+apple.ID, w.aliceTok, 200, &log)
	if log.titles() != "Apple | Apple" {
		t.Errorf("one song's listens: %q", log.titles())
	}
	// Each profile's own.
	w.get("/v1/music/plays", w.adminTok, 200, &log)
	if log.titles() != "Berry" {
		t.Errorf("another profile's log: %q", log.titles())
	}

	// It can be kept like the lists.
	rec := w.do("GET", "/v1/music/plays", w.aliceTok, nil)
	if rec.Header().Get("ETag") == "" {
		t.Error("the log carries no validator")
	}
	// What is not a question about it.
	for path, want := range map[string]int{
		"/v1/music/plays?before=nonsense":                               400,
		"/v1/music/plays?before=" + url.QueryEscape("bm90IGEgY3Vyc29y"): 400, // base64 of words that are no place
		"/v1/music/plays?since=yesterday":                               400,
	} {
		if rec := w.do("GET", path, w.aliceTok, nil); rec.Code != want {
			t.Errorf("GET %s: %d, want %d", path, rec.Code, want)
		}
	}
	if rec := w.do("GET", "/v1/music/plays", "", nil); rec.Code != 401 {
		t.Errorf("without signing in: %d", rec.Code)
	}

	// A song whose file went is out of the log with its listens, and the pages still end.
	if err := os.Remove(w.root + "/Ann/Red/02 - Berry.mp3"); err != nil {
		t.Fatal(err)
	}
	w.do("POST", "/v1/music/scan", w.adminTok, nil)
	w.scanned()
	w.get("/v1/music/plays", w.aliceTok, 200, &log)
	if log.titles() != "Apple | Apple" || log.Next != "" {
		t.Errorf("after Berry's file went: %q, next %q", log.titles(), log.Next)
	}
	// ... and a page is as full as it can be: the listens that are left out do not take
	// places in it.
	w.get("/v1/music/plays?limit=2", w.aliceTok, 200, &log)
	if log.titles() != "Apple | Apple" || log.Next != "" {
		t.Errorf("a page of two after Berry's file went: %q, next %q", log.titles(), log.Next)
	}
}
