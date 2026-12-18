package api

import (
	"io"
	"strings"
	"testing"
	"time"
)

// A browser's remux or conversion can be asked for as fragmented MP4 (container=mp4):
// Firefox waits for the whole of a Matroska stream before it plays (a remux through a
// pipe never started). Matroska stays the default, and Roxy's own players' conversion
// (not web=1) is Matroska only: its subtitles, fonts and chapters are in it.
func TestABrowserStreamCanBeAskedForAsMP4(t *testing.T) {
	w := newPipeWorld(t)
	for _, c := range []struct {
		path, kind, format string
	}{
		{"/v1/sources/src/remux?container=mp4", "video/mp4", "-f mp4"},
		{"/v1/sources/src/remux", "video/x-matroska", "-f matroska"},
		{"/v1/sources/src/remux?container=mkv", "video/x-matroska", "-f matroska"},
		{"/v1/sources/src/transcode?web=1&height=120&bitrate=300&container=mp4", "video/mp4", "-f mp4"},
		{"/v1/sources/src/transcode?web=1&height=120&bitrate=300", "video/x-matroska", "-f matroska"},
	} {
		resp := w.open(t, c.path)
		resp.Body.Close()
		if got := resp.Header.Get("Content-Type"); got != c.kind {
			t.Errorf("%s: Content-Type %q, want %q", c.path, got, c.kind)
		}
		if args := w.lastArgs(t); !strings.Contains(args, c.format+" ") {
			t.Errorf("%s: want %q in %s", c.path, c.format, args)
		}
		waitUntil(t, "ffmpeg to stop", 5*time.Second, func() bool { return len(w.running()) == 0 })
	}
	for _, path := range []string{
		"/v1/sources/src/transcode?height=120&bitrate=300&container=mp4", // the apps' conversion
		"/v1/sources/src/remux?container=avi",
	} {
		resp := w.get(t, "", path)
		b, _ := io.ReadAll(io.LimitReader(resp.Body, 512)) // (a stream would never end)
		resp.Body.Close()
		if resp.StatusCode != 400 {
			t.Errorf("%s: %d %s, want 400", path, resp.StatusCode, b)
		}
	}
}
