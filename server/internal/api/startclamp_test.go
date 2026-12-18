package api

import (
	"context"
	"strings"
	"testing"
	"time"
)

// A conversion or remux asked to start past the end of the file (an app seeking to the
// very end, a position kept from a longer file) had nothing to convert: on the GPU that
// ends in an ffmpeg error, which was taken for a GPU that stopped working (its test run
// again, the same empty range converted again on the CPU); on the CPU it was a stream with
// nothing in it. The start is held to the last five seconds of the file.
func TestAStartPastTheEndIsHeldToTheLastSeconds(t *testing.T) {
	w := newPipeWorld(t)
	ctx := context.Background()
	src, err := w.s.store.GetSource(ctx, "src")
	if err != nil || src == nil {
		t.Fatalf("source: %v %v", src, err)
	}
	src.DurationMs = 60_000
	if err := w.s.store.ReplaceSource(ctx, src, "{}"); err != nil {
		t.Fatal(err)
	}
	for _, c := range []struct{ path, want string }{
		{"/v1/sources/src/transcode?height=120&bitrate=300&start=3600", "-ss 55.000 "},
		{"/v1/sources/src/transcode?height=120&bitrate=300&start=58&web=1", "-ss 55.000 "},
		{"/v1/sources/src/remux?start=61.5", "-ss 55.000 "},
		{"/v1/sources/src/transcode?height=120&bitrate=300&start=30", "-ss 30.000 "},
		{"/v1/sources/src/remux?start=54", "-ss 54.000 "},
	} {
		resp := w.open(t, c.path)
		resp.Body.Close()
		if got := w.lastArgs(t); !strings.Contains(got, c.want) {
			t.Errorf("%s: want %q in: %s", c.path, c.want, got)
		}
		waitUntil(t, "ffmpeg to stop", 5*time.Second, func() bool { return len(w.running()) == 0 })
	}

	// A file shorter than that starts at its beginning; one of no known length as asked.
	src.DurationMs = 3_000
	if err := w.s.store.ReplaceSource(ctx, src, "{}"); err != nil {
		t.Fatal(err)
	}
	resp := w.open(t, "/v1/sources/src/transcode?height=120&bitrate=300&start=10")
	resp.Body.Close()
	if got := w.lastArgs(t); strings.Contains(got, "-ss ") {
		t.Errorf("a 3 s file asked from 10 s: want it from its start, got: %s", got)
	}
	waitUntil(t, "ffmpeg to stop", 5*time.Second, func() bool { return len(w.running()) == 0 })
	src.DurationMs = 0
	if err := w.s.store.ReplaceSource(ctx, src, "{}"); err != nil {
		t.Fatal(err)
	}
	resp = w.open(t, "/v1/sources/src/transcode?height=120&bitrate=300&start=3600")
	resp.Body.Close()
	if got := w.lastArgs(t); !strings.Contains(got, "-ss 3600.000 ") {
		t.Errorf("length not known: want the start as asked, got: %s", got)
	}
	waitUntil(t, "ffmpeg to stop", 5*time.Second, func() bool { return len(w.running()) == 0 })
}
