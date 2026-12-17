package api

import (
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"syscall"
	"testing"
	"time"
)

// aProgram is the start of a Windows program: "MZ", its own header's place at 0x3C, and
// that header ("PE") at 0x40.
var aProgram = "MZ\x90\x00" + strings.Repeat("\x00", 0x3c-4) + "\x40\x00\x00\x00" +
	"PE\x00\x00\x4c\x01 This program cannot be run in DOS mode."

// A video replaced by a program after the library read it (before a scan takes it out) is
// not sent: what is looked at is the file open to be sent.
func TestAVideoReplacedByAProgramIsNotSent(t *testing.T) {
	_, h, video := streamFixture(t)
	if rec := get(h, "/v1/stream/src1"); rec.Code != 200 {
		t.Fatalf("the real video: %d", rec.Code)
	}
	if err := os.WriteFile(video, []byte(aProgram), 0o644); err != nil {
		t.Fatal(err)
	}
	rec := get(h, "/v1/stream/src1")
	if rec.Code != http.StatusUnsupportedMediaType || strings.Contains(rec.Body.String(), "This program") {
		t.Errorf("a program in the video's place: %d %q", rec.Code, rec.Body.String())
	}
}

// The same of a song, played, downloaded, or in its album's archive (left out and named
// there, as a song whose file is gone is).
func TestASongReplacedByAProgramIsNotSent(t *testing.T) {
	w := browseWorld(t)
	id := w.songIDs()["Apple"]
	var albums musicList
	w.get("/v1/music/albums", w.aliceTok, 200, &albums)
	red := ""
	for _, a := range albums.Albums {
		if a.Title == "Red" {
			red = a.ID
		}
	}
	if err := os.WriteFile(w.root+"/Ann/Red/01 - Apple.mp3", []byte(aProgram), 0o644); err != nil {
		t.Fatal(err)
	}
	for _, path := range []string{"/stream", "/download"} {
		rec := w.do("GET", "/v1/music/tracks/"+id+path, w.aliceTok, nil)
		if rec.Code != http.StatusUnsupportedMediaType || strings.Contains(rec.Body.String(), "This program") {
			t.Errorf("%s of a program in the song's place: %d %q", path, rec.Code, rec.Body.String())
		}
	}
	rec := w.do("GET", "/v1/music/albums/"+red+"/download", w.aliceTok, nil)
	names, files, _ := unzip(t, rec.Body.Bytes())
	if strings.Join(names, " | ") != "Ann - Red (1999)/02 - Berry.mp3 | Ann - Red (1999)/not included.txt" || !strings.Contains(files["Ann - Red (1999)/not included.txt"], "01 - Apple.mp3") {
		t.Errorf("the album with a program in a song's place: %v %q", names, files["Ann - Red (1999)/not included.txt"])
	}
}

// getWithin asks h for path and gives up after a while: a file opened by its name may be a
// pipe that never answers, and a request held by one waited for ever.
func getWithin(t *testing.T, h http.Handler, path string) int {
	t.Helper()
	done := make(chan int, 1)
	go func() { done <- get(h, path).Code }()
	select {
	case code := <-done:
		return code
	case <-time.After(5 * time.Second):
		t.Fatalf("%s: no answer after 5 s (held by a pipe in a file's place)", path)
		return 0
	}
}

// A video or a sidecar replaced by a named pipe after the scan is refused at once: it is
// opened without waiting and looked at as it was opened (it used to be checked by its name
// and opened again, which waited for a writer that never came).
func TestAPipeInAMediaFilesPlaceIsRefusedAtOnce(t *testing.T) {
	_, h, video := streamFixture(t)
	sidecar := filepath.Join(filepath.Dir(video), "ep.en.srt")
	for _, c := range []struct{ file, path string }{{sidecar, "/v1/sources/src1/subtitles/5"}, {video, "/v1/stream/src1"}} {
		if code := getWithin(t, h, c.path); code != 200 {
			t.Fatalf("%s before: %d", c.path, code)
		}
		if err := os.Remove(c.file); err != nil {
			t.Fatal(err)
		}
		if err := syscall.Mkfifo(c.file, 0o644); err != nil {
			t.Skip("no named pipes here:", err)
		}
		if code := getWithin(t, h, c.path); code == 200 {
			t.Errorf("%s: a pipe was served", c.path)
		}
	}
}
