package api

import (
	"context"
	"strings"
	"testing"
	"time"
)

// The conversion's rate is held under what the source can use (transcode.Request's
// videoKbps): the handler tells it what the source is, by the video's own rate or, as
// Matroska rarely says that, the whole file's.
func TestAConversionIsToldWhatItsSourceIs(t *testing.T) {
	w := newPipeWorld(t)
	ctx := context.Background()
	src, err := w.s.store.GetSource(ctx, "src")
	if err != nil || src == nil {
		t.Fatalf("source: %v %v", src, err)
	}
	src.Bitrate = 2_000_000 // the whole file: 2 Mb/s of 8-bit H.264
	src.Streams[0].BitDepth = 8
	if err := w.s.store.ReplaceSource(ctx, src, "{}"); err != nil {
		t.Fatal(err)
	}
	resp := w.open(t, "/v1/sources/src/transcode?height=1080&bitrate=8000&web=1")
	resp.Body.Close()
	if got := w.lastArgs(t); !strings.Contains(got, "-maxrate 5000k ") {
		t.Errorf("a 2 Mb/s file asked for at 8000 kb/s: want a 5000k ceiling, got: %s", got)
	}
	waitUntil(t, "ffmpeg to stop", 5*time.Second, func() bool { return len(w.running()) == 0 })

	src.Streams[0].Bitrate = 600_000 // the video's own rate wins
	if err := w.s.store.ReplaceSource(ctx, src, "{}"); err != nil {
		t.Fatal(err)
	}
	resp = w.open(t, "/v1/sources/src/transcode?height=1080&bitrate=8000")
	resp.Body.Close()
	if got := w.lastArgs(t); !strings.Contains(got, "-maxrate 3750k ") {
		t.Errorf("a 600 kb/s video: want a 3750k ceiling (600 x 2.5 x 2.5), got: %s", got)
	}
	waitUntil(t, "ffmpeg to stop", 5*time.Second, func() bool { return len(w.running()) == 0 })
}
