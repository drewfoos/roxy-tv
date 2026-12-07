//go:build linux

package api

import (
	"os"
	"strings"
	"syscall"
	"testing"
	"time"
)

// What lies beside a song under a lyrics file's name, or where the song was, is read
// only if it is a file. A named pipe nobody writes to held the request for good (and a
// thread with it: enough of them end the server); a folder or a device is not a song.
func TestMusicReadsOnlyFiles(t *testing.T) {
	w := newMusicWorld(t)
	song := w.song("A/song.mp3", nil, "title", "Song", "artist", "A")
	if rec := w.do("POST", "/v1/music/folders", w.adminTok, map[string]string{"path": w.root}); rec.Code != 201 {
		t.Fatalf("%d %s", rec.Code, rec.Body.String())
	}
	w.scanned()
	var list musicList
	w.get("/v1/music/tracks", w.aliceTok, 200, &list)
	if len(list.Tracks) != 1 {
		t.Fatalf("tracks: %+v", list.Tracks)
	}
	id := list.Tracks[0].ID
	pipe := strings.TrimSuffix(song, ".mp3") + ".lrc"
	if err := syscall.Mkfifo(pipe, 0o644); err != nil {
		t.Skip("no named pipes here:", err)
	}
	answered := make(chan int, 1)
	go func() { answered <- w.do("GET", "/v1/music/tracks/"+id+"/lyrics", w.aliceTok, nil).Code }()
	select {
	case code := <-answered:
		if code != 404 {
			t.Errorf("lyrics of a song whose lyrics file is a pipe: %d, want 404 (it has none)", code)
		}
	case <-time.After(3 * time.Second):
		// Let the stuck open go, so the test ends.
		if f, err := os.OpenFile(pipe, os.O_WRONLY|syscall.O_NONBLOCK, 0); err == nil {
			f.Close()
		}
		t.Fatal("the request for lyrics never came back: the pipe was opened as a file")
	}
	// The song's own file replaced by a pipe, and by a folder: neither is sent.
	if err := os.Remove(song); err != nil {
		t.Fatal(err)
	}
	if err := syscall.Mkfifo(song, 0o644); err != nil {
		t.Fatal(err)
	}
	go func() { answered <- w.do("GET", "/v1/music/tracks/"+id+"/stream", w.aliceTok, nil).Code }()
	select {
	case code := <-answered:
		if code != 403 {
			t.Errorf("a pipe where the song was: %d, want 403", code)
		}
	case <-time.After(3 * time.Second):
		if f, err := os.OpenFile(song, os.O_WRONLY|syscall.O_NONBLOCK, 0); err == nil {
			f.Close()
		}
		t.Fatal("the request for the song never came back: the pipe was opened as a file")
	}
}
