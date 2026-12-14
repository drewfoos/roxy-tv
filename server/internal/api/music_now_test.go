package api

import (
	"os"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

type nowAnswer struct {
	Sessions []struct {
		ID         string            `json:"id"`
		Kind       string            `json:"kind"`
		State      string            `json:"state"`
		PositionMs int64             `json:"positionMs"`
		DurationMs int64             `json:"durationMs"`
		Item       *model.Item       `json:"item"`
		Track      *model.MusicTrack `json:"track"`
		User       struct{ Name string }
		Profile    struct {
			ID        string `json:"id"`
			HasAvatar bool   `json:"hasAvatar"`
			AvatarKey string `json:"avatarKey"`
		} `json:"profile"`
		Play struct {
			Method    string `json:"method"`
			Sending   bool   `json:"sending"`
			Reason    string `json:"reason"`
			Container string `json:"container"`
			Audio     *struct {
				Codec string `json:"codec"`
				To    *struct {
					Codec    string `json:"codec"`
					BitrateK int    `json:"bitrateK"`
				} `json:"to"`
			} `json:"audio"`
		} `json:"play"`
	} `json:"sessions"`
}

// What somebody listens to shows on the owner's "Now playing" page beside what is being
// watched: who, which song, where in it, and how the server is sending it.
func TestMusicInNowPlaying(t *testing.T) {
	w := browseWorld(t)
	var all musicList
	w.get("/v1/music/tracks?sort=title", w.aliceTok, 200, &all)
	apple, berry := all.Tracks[0], all.Tracks[1] // Apple is 100 s long
	say := func(tok string, body any, want int) {
		t.Helper()
		if rec := w.do("POST", "/v1/music/playing", tok, body); rec.Code != want {
			t.Fatalf("POST /v1/music/playing %v: %d, want %d: %s", body, rec.Code, want, rec.Body.String())
		}
	}
	now := func() nowAnswer {
		t.Helper()
		var a nowAnswer
		w.get("/v1/sessions/active", w.adminTok, 200, &a)
		return a
	}
	if got := now(); len(got.Sessions) != 0 {
		t.Fatalf("before anything plays: %+v", got)
	}

	// A song starts.
	say(w.aliceTok, map[string]any{"trackId": apple.ID, "state": "playing", "positionMs": 30_000}, 204)
	got := now()
	if len(got.Sessions) != 1 {
		t.Fatalf("one song playing: %+v", got)
	}
	s := got.Sessions[0]
	if s.Kind != "music" || !strings.HasSuffix(s.ID, ":music") || s.State != "playing" || s.PositionMs != 30_000 || s.DurationMs != 100_000 ||
		s.Track == nil || s.Track.Title != "Apple" || s.Item != nil || s.User.Name != "alice" {
		t.Errorf("the session of a song: %+v", s)
	}
	// Nothing has been read of it yet: how it is sent is not known, what the file is, is.
	if s.Play.Method != "" || s.Play.Container != "mp3" || s.Play.Audio == nil || s.Play.Audio.Codec != "mp3" || s.Play.Audio.To != nil {
		t.Errorf("a song no stream was asked for yet: %+v", s.Play)
	}

	// Whose it is says whether that profile has a picture to ask for: without one there is
	// nothing to fetch, and with one its key is given (it changes with the picture).
	if s.Profile.ID == "" || s.Profile.HasAvatar || s.Profile.AvatarKey != "" {
		t.Errorf("a profile with no picture: %+v", s.Profile)
	}
	if _, err := w.st.DB().Exec(`UPDATE profiles SET avatar_url = 'https://example.org/a.png' WHERE id = ?`, s.Profile.ID); err != nil {
		t.Fatal(err)
	}
	if p := now().Sessions[0].Profile; !p.HasAvatar || p.AvatarKey == "" {
		t.Errorf("a profile with a picture: %+v", p)
	}

	// A copy saved and a question about the file are not a player reading it.
	stream := "/v1/music/tracks/" + apple.ID + "/stream"
	if rec := w.do("GET", "/v1/music/tracks/"+apple.ID+"/download", w.aliceTok, nil); rec.Code != 200 {
		t.Fatalf("download: %d", rec.Code)
	}
	if rec := w.do("HEAD", stream, w.aliceTok, nil); rec.Code != 200 {
		t.Fatalf("HEAD: %d", rec.Code)
	}
	if p := now().Sessions[0].Play; p.Method != "" {
		t.Errorf("after a download and a HEAD: sent %q", p.Method)
	}
	// The player reads the file as it is.
	if rec := w.do("GET", stream, w.aliceTok, nil); rec.Code != 200 {
		t.Fatalf("stream: %d", rec.Code)
	}
	if p := now().Sessions[0].Play; p.Method != "direct" || p.Sending || p.Audio.To != nil || p.Reason != "" {
		t.Errorf("after the file was read as it is: %+v", p)
	}
	// ... and then asks for it converted.
	if rec := w.do("GET", stream+"?format=opus&bitrate=96", w.aliceTok, nil); rec.Code != 200 {
		t.Fatalf("converted stream: %d %s", rec.Code, rec.Body.String())
	}
	if p := now().Sessions[0].Play; p.Method != "convert" || p.Audio.To == nil || p.Audio.To.Codec != "opus" || p.Audio.To.BitrateK != 96 || !strings.Contains(p.Reason, "asked for Opus") {
		t.Errorf("after it was read converted: %+v (to %+v)", p, p.Audio.To)
	}

	// Paused where it is; then the next song; a position past the end or before the start
	// is the end and the start.
	say(w.aliceTok, map[string]any{"trackId": apple.ID, "state": "paused", "positionMs": 45_000}, 204)
	if s := now().Sessions[0]; s.State != "paused" || s.PositionMs != 45_000 {
		t.Errorf("paused: %+v", s)
	}
	say(w.aliceTok, map[string]any{"trackId": berry.ID, "state": "playing", "positionMs": 999_999_999}, 204)
	if got := now(); len(got.Sessions) != 1 || got.Sessions[0].Track.Title != "Berry" || got.Sessions[0].PositionMs != 300_000 || got.Sessions[0].Play.Method != "" {
		t.Errorf("the next song (nothing read of it yet), reported past its end: %+v", got.Sessions)
	}
	say(w.aliceTok, map[string]any{"trackId": berry.ID, "state": "playing", "positionMs": -5}, 204)
	if s := now().Sessions[0]; s.PositionMs != 0 {
		t.Errorf("a position before the start: %d", s.PositionMs)
	}

	// Someone else listening is a session of their own.
	say(w.adminTok, map[string]any{"trackId": apple.ID, "state": "playing"}, 204)
	if got := now(); len(got.Sessions) != 2 {
		t.Errorf("two people listening: %+v", got.Sessions)
	}
	// Stopped, with no song named: that device's music is over, the other's goes on.
	say(w.aliceTok, map[string]any{"state": "stopped"}, 204)
	if got := now(); len(got.Sessions) != 1 || got.Sessions[0].User.Name != "admin" {
		t.Errorf("after one of two stopped: %+v", got.Sessions)
	}

	// A song whose file goes while it plays is not listed (there is nothing to show of it).
	if err := os.Remove(w.root + "/Ann/Red/01 - Apple.mp3"); err != nil {
		t.Fatal(err)
	}
	w.do("POST", "/v1/music/scan", w.adminTok, nil)
	w.scanned()
	if got := now(); len(got.Sessions) != 0 {
		t.Errorf("after the playing song's file went: %+v", got.Sessions)
	}

	// What is not a report.
	say(w.aliceTok, map[string]any{"trackId": berry.ID, "state": "dancing"}, 400)
	say(w.aliceTok, map[string]any{"trackId": "nothing", "state": "playing"}, 404)
	say(w.aliceTok, map[string]any{"trackId": apple.ID, "state": "playing"}, 404) // its file is gone
	say(w.aliceTok, map[string]any{"state": "playing"}, 400)
	say("", map[string]any{"trackId": berry.ID, "state": "playing"}, 401)
	if rec := w.do("POST", "/v1/music/playing", w.aliceTok, nil); rec.Code != 400 {
		t.Errorf("no body: %d", rec.Code)
	}
	// And the page is the owner's.
	if rec := w.do("GET", "/v1/sessions/active", w.aliceTok, nil); rec.Code != 403 {
		t.Errorf("Now playing for someone who is not an admin: %d", rec.Code)
	}
}

// A player that names itself and numbers its reports has them taken in the order it made
// them: the last report of a closing page, come after its "stopped", does not bring the
// song back, and another tab's stop does not end this tab's song.
func TestMusicPlayingReportsInTheOrderTheyWereMade(t *testing.T) {
	w := browseWorld(t)
	id := w.songIDs()
	say := func(body map[string]any, want int) {
		t.Helper()
		if rec := w.do("POST", "/v1/music/playing", w.aliceTok, body); rec.Code != want {
			t.Fatalf("POST /v1/music/playing %v: %d, want %d: %s", body, rec.Code, want, rec.Body.String())
		}
	}
	playing := func() string {
		t.Helper()
		var a nowAnswer
		w.get("/v1/sessions/active", w.adminTok, 200, &a)
		if len(a.Sessions) == 0 {
			return ""
		}
		return a.Sessions[0].Track.Title
	}
	say(map[string]any{"trackId": id["Apple"], "state": "playing", "player": "tab-1", "seq": 1}, 204)
	say(map[string]any{"state": "stopped", "player": "tab-1", "seq": 3}, 204)
	say(map[string]any{"trackId": id["Apple"], "state": "playing", "player": "tab-1", "seq": 2}, 204)
	if got := playing(); got != "" {
		t.Errorf("a report made before the stop, come after it: %q is playing", got)
	}
	say(map[string]any{"trackId": id["Berry"], "state": "playing", "player": "tab-2", "seq": 1}, 204)
	say(map[string]any{"state": "stopped", "player": "tab-1", "seq": 4}, 204)
	if got := playing(); got != "Berry" {
		t.Errorf("one tab's stop with another tab playing: %q is playing", got)
	}
	// What is no name and no number is refused, not guessed at.
	say(map[string]any{"trackId": id["Apple"], "state": "playing", "player": strings.Repeat("x", 65), "seq": 1}, 400)
	say(map[string]any{"trackId": id["Apple"], "state": "playing", "player": "tab-2", "seq": -1}, 400)
}
