package api

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

// A search is looked for by its first words and bytes only. Every word is one more pass
// over every song; a thousand of them came back as an error from the database, and a
// megabyte of them held its one connection for most of a second.
func TestMusicSearchIsBounded(t *testing.T) {
	w := newMusicWorld(t)
	w.song("A/song.mp3", nil, "title", "Needle In The Hay", "artist", "A")
	if rec := w.do("POST", "/v1/music/folders", w.adminTok, map[string]string{"path": w.root}); rec.Code != 201 {
		t.Fatalf("%d %s", rec.Code, rec.Body.String())
	}
	w.scanned()
	many := strings.TrimSpace(strings.Repeat("a e o ", 600)) // 1800 words
	for _, path := range []string{"/v1/music/tracks?q=", "/v1/music/search?q=", "/v1/music/albums?q=", "/v1/music/artists?q="} {
		if rec := w.do("GET", path+url.QueryEscape(many), w.aliceTok, nil); rec.Code != 200 {
			t.Errorf("%s with 1800 words: %d %s", path, rec.Code, rec.Body.String())
		}
	}
	// The words that are looked for still find the song, with more words behind them.
	var list musicList
	w.get("/v1/music/tracks?q="+url.QueryEscape("needle hay"), w.aliceTok, 200, &list)
	if list.Total != 1 {
		t.Errorf("an ordinary search: %d", list.Total)
	}
	ask := func(q string) string {
		return musicQuery(httptest.NewRequest("GET", "/v1/music/tracks?q="+url.QueryEscape(q), nil))
	}
	if got := ask(many); len(strings.Fields(got)) != maxSearchWords {
		t.Errorf("1800 words looked for as %d, want %d", len(strings.Fields(got)), maxSearchWords)
	}
	if got := ask(strings.Repeat("é", 5000)); len(got) > maxSearchLen || !strings.HasPrefix(got, "eee") {
		t.Errorf("a search of 10,000 bytes was looked for as %d bytes: %.20q", len(got), got)
	}
	if got := ask("  Björk   Jóga "); got != "bjork joga" {
		t.Errorf("an ordinary search became %q", got)
	}
}

// A profile has at most store.MaxPlaylists playlists, a playlist is filled in a few
// statements however long it is (ids that are not songs left out, a song twice where it
// is given twice, in the order given), and one past its size is refused whole.
func TestMusicPlaylistsAreBounded(t *testing.T) {
	w := newMusicWorld(t)
	w.song("A/a.mp3", nil, "title", "A", "artist", "X")
	w.song("A/b.mp3", nil, "title", "B", "artist", "X")
	if rec := w.do("POST", "/v1/music/folders", w.adminTok, map[string]string{"path": w.root}); rec.Code != 201 {
		t.Fatalf("%d %s", rec.Code, rec.Body.String())
	}
	w.scanned()
	var list musicList
	w.get("/v1/music/tracks?sort=title", w.aliceTok, 200, &list)
	a, b := list.Tracks[0].ID, list.Tracks[1].ID

	// Ten thousand ids, a third of them no song's: 6,667 entries, in the order given.
	ids := make([]string, 0, store.MaxPlaylistEntries)
	want := 0
	for i := 0; len(ids) < store.MaxPlaylistEntries; i++ {
		switch i % 3 {
		case 0:
			ids = append(ids, a)
			want++
		case 1:
			ids = append(ids, "not-a-song-"+fmt.Sprint(i))
		default:
			ids = append(ids, b)
			want++
		}
	}
	var made struct {
		ID         string `json:"id"`
		TrackCount int    `json:"trackCount"`
	}
	start := time.Now()
	rec := w.do("POST", "/v1/music/playlists", w.aliceTok, map[string]any{"name": "Long", "trackIds": ids})
	if rec.Code != 201 {
		t.Fatalf("a playlist of ten thousand ids: %d %s", rec.Code, rec.Body.String())
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &made); err != nil {
		t.Fatal(err)
	}
	if made.TrackCount != want {
		t.Errorf("entries: %d, want %d", made.TrackCount, want)
	}
	t.Logf("ten thousand ids added in %v", time.Since(start))
	var got struct {
		Tracks []struct {
			ID string `json:"id"`
		} `json:"tracks"`
	}
	w.get("/v1/music/playlists/"+made.ID, w.aliceTok, 200, &got)
	if len(got.Tracks) != want || got.Tracks[0].ID != a || got.Tracks[1].ID != b || got.Tracks[2].ID != a || got.Tracks[want-1].ID != []string{a, b}[(want-1)%2] {
		t.Errorf("the order given was not kept: %d entries, first %v", len(got.Tracks), got.Tracks[:3])
	}
	// More than it holds: refused, and nothing of it added.
	rec = w.do("POST", "/v1/music/playlists/"+made.ID+"/tracks", w.aliceTok, map[string]any{"trackIds": ids})
	if rec.Code != 400 {
		t.Errorf("songs past a playlist's size: %d %s", rec.Code, rec.Body.String())
	}
	w.get("/v1/music/playlists/"+made.ID, w.aliceTok, 200, &got)
	if len(got.Tracks) != want {
		t.Errorf("a refused addition left %d entries, want %d", len(got.Tracks), want)
	}

	// As many playlists as a profile has, and then no more: for that profile.
	ctx := context.Background()
	alice := profileOf(t, w, w.aliceTok)
	for i := 1; i < store.MaxPlaylists; i++ { // one is there already
		if _, err := w.st.CreateMusicPlaylist(ctx, alice, fmt.Sprint("list ", i), nil); err != nil {
			t.Fatalf("playlist %d: %v", i, err)
		}
	}
	if rec := w.do("POST", "/v1/music/playlists", w.aliceTok, map[string]any{"name": "one too many"}); rec.Code != 400 || !strings.Contains(rec.Body.String(), "as many playlists") {
		t.Errorf("playlist %d: %d %s", store.MaxPlaylists+1, rec.Code, rec.Body.String())
	}
	if rec := w.do("POST", "/v1/music/playlists", w.adminTok, map[string]any{"name": "somebody else's first"}); rec.Code != 201 {
		t.Errorf("another profile's playlist: %d %s", rec.Code, rec.Body.String())
	}
}

// profileOf is the profile a token's requests act as.
func profileOf(t *testing.T, w *musicWorld, tok string) string {
	t.Helper()
	var me struct {
		Profiles []struct {
			ID string `json:"id"`
		} `json:"profiles"`
	}
	w.get("/v1/me/profiles", tok, 200, &me)
	if len(me.Profiles) == 0 {
		t.Fatal("no profile")
	}
	return me.Profiles[0].ID
}

// The log of listens keeps each profile's newest and no more; a song's count of plays is
// kept apart and stays what it was.
func TestMusicPlaysLogIsTrimmed(t *testing.T) {
	w := newMusicWorld(t)
	w.song("A/a.mp3", nil, "title", "A", "artist", "X")
	if rec := w.do("POST", "/v1/music/folders", w.adminTok, map[string]string{"path": w.root}); rec.Code != 201 {
		t.Fatalf("%d %s", rec.Code, rec.Body.String())
	}
	w.scanned()
	var list musicList
	w.get("/v1/music/tracks", w.aliceTok, 200, &list)
	id := list.Tracks[0].ID
	ctx := context.Background()
	alice, admin := profileOf(t, w, w.aliceTok), profileOf(t, w, w.adminTok)
	base := time.Now().Add(-time.Hour)
	for i := 0; i < 30; i++ {
		at := base.Add(time.Duration(i) * time.Minute)
		if _, err := w.st.RecordMusicPlay(ctx, alice, id, at, at.UnixMilli()); err != nil {
			t.Fatal(err)
		}
	}
	for i := 0; i < 5; i++ {
		at := base.Add(time.Duration(i) * time.Minute)
		if _, err := w.st.RecordMusicPlay(ctx, admin, id, at, at.UnixMilli()); err != nil {
			t.Fatal(err)
		}
	}
	removed, err := w.st.TrimMusicPlays(ctx, 10)
	if err != nil || removed != 20 {
		t.Fatalf("trimmed %d, %v; want 20", removed, err)
	}
	count := func(scope string) (n int, oldest string) {
		if err := w.st.DB().QueryRow(`SELECT COUNT(*), MIN(played_at) FROM music_plays WHERE scope_id = ?`, scope).Scan(&n, &oldest); err != nil {
			t.Fatal(err)
		}
		return
	}
	if n, oldest := count(alice); n != 10 || oldest < base.Add(20*time.Minute).UTC().Format(store.TimeFormat) {
		t.Errorf("alice: %d listens kept, the oldest from %s; want the newest 10", n, oldest)
	}
	if n, _ := count(admin); n != 5 {
		t.Errorf("a profile under the limit lost listens: %d of 5 left", n)
	}
	w.get("/v1/music/tracks", w.aliceTok, 200, &list)
	if list.Tracks[0].PlayCount != 30 {
		t.Errorf("the song's count of plays changed: %d, want 30", list.Tracks[0].PlayCount)
	}
	if again, _ := w.st.TrimMusicPlays(ctx, 10); again != 0 {
		t.Errorf("a second trim removed %d more", again)
	}
}

// A song's conversion is counted against the person, whatever device asks: counted by
// device, an account signed in six times had six shares of the queue and filled it.
func TestSongConversionsAreCountedByPerson(t *testing.T) {
	as := func(user, device string) string {
		r := httptest.NewRequest("GET", "/v1/music/tracks/x/stream?format=mp3", nil)
		p := &model.Principal{UserID: user, DeviceID: device, User: &model.User{ID: user}}
		return songClient(r.WithContext(auth.WithPrincipal(r.Context(), p)))
	}
	if as("alice", "phone") != as("alice", "laptop") || as("alice", "phone") != as("alice", "") {
		t.Errorf("one person's devices are counted apart: %q, %q, %q", as("alice", "phone"), as("alice", "laptop"), as("alice", ""))
	}
	if as("alice", "phone") == as("bob", "phone") {
		t.Error("two people are counted as one")
	}
	if got := songClient(httptest.NewRequest("GET", "/v1/music/tracks/x/stream", nil)); !strings.HasPrefix(got, "ip|") {
		t.Errorf("nobody signed in is counted as %q", got)
	}
}
