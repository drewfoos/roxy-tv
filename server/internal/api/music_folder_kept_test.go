package api

import (
	"context"
	"encoding/json"
	"fmt"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

// Removing a music folder in the app and adding it again (the obvious way to "fix" a
// folder) keeps its songs' listens and favourites. Removing it deleted them, every one.
func TestRemovingAMusicFolderKeepsPlays(t *testing.T) {
	w := newMusicWorld(t)
	ctx := context.Background()
	w.song("A/one.mp3", nil, "title", "One", "artist", "A")
	add := func() model.MusicFolder {
		t.Helper()
		rec := w.do("POST", "/v1/music/folders", w.adminTok, map[string]string{"path": w.root})
		if rec.Code != 201 {
			t.Fatalf("adding the folder: %d %s", rec.Code, rec.Body.String())
		}
		var f model.MusicFolder
		json.Unmarshal(rec.Body.Bytes(), &f)
		w.scanned()
		return f
	}
	folder := add()
	var list musicList
	w.get("/v1/music/tracks", w.aliceTok, 200, &list)
	if len(list.Tracks) != 1 {
		t.Fatalf("tracks: %+v", list.Tracks)
	}
	id := list.Tracks[0].ID
	scope, err := w.st.DefaultProfileID(ctx, "alice")
	if err != nil {
		t.Fatal(err)
	}
	for i := 0; i < 2; i++ {
		if _, err := w.st.RecordMusicPlay(ctx, scope, id, time.Now().Add(time.Duration(i-2)*time.Hour), 0); err != nil {
			t.Fatal(err)
		}
	}
	if err := w.st.SetMusicFavorite(ctx, scope, "track", id, true); err != nil {
		t.Fatal(err)
	}

	if rec := w.do("DELETE", fmt.Sprintf("/v1/music/folders/%d", folder.ID), w.adminTok, nil); rec.Code != 204 {
		t.Fatalf("removing the folder: %d", rec.Code)
	}
	w.get("/v1/music/tracks", w.aliceTok, 200, &list)
	if len(list.Tracks) != 0 {
		t.Errorf("songs shown after the folder was removed: %+v", list.Tracks)
	}
	if again := add(); again.ID != folder.ID {
		t.Errorf("added again as folder %d, was %d", again.ID, folder.ID)
	}
	w.get("/v1/music/tracks", w.aliceTok, 200, &list)
	if len(list.Tracks) != 1 || list.Tracks[0].ID != id || list.Tracks[0].PlayCount != 2 || !list.Tracks[0].Favorite {
		t.Errorf("the song after the folder was added again: %+v", list.Tracks)
	}
}
