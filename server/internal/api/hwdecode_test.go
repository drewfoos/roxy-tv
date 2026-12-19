package api

import (
	"context"
	"strings"
	"testing"
	"time"
)

// The conversion is told the video's profile and pixel format: one no hardware decoder
// is made for (HEVC's range extensions) is decoded on the CPU, where NVIDIA's decoder
// would be handed it.
func TestAConversionIsToldTheVideosProfile(t *testing.T) {
	w := newPipeWorldWith(t, "nvenc", `case "$*" in *testsrc2*) exit 0;; esac
`)
	ctx := context.Background()
	src, err := w.s.store.GetSource(ctx, "src")
	if err != nil || src == nil {
		t.Fatalf("source: %v %v", src, err)
	}
	for _, c := range []struct {
		codec, profile, pixFmt string
		gpu                    bool
	}{{"hevc", "Main 10", "yuv420p10le", true}, {"hevc", "Rext", "yuv444p", false}} {
		src.Streams[0].Codec, src.Streams[0].Profile, src.Streams[0].PixFmt = c.codec, c.profile, c.pixFmt
		if err := w.s.store.ReplaceSource(ctx, src, "{}"); err != nil {
			t.Fatal(err)
		}
		resp := w.open(t, "/v1/sources/src/transcode?height=120&bitrate=300")
		resp.Body.Close()
		got := w.lastArgs(t)
		if !strings.Contains(got, "h264_nvenc") {
			t.Fatalf("the conversion did not go to the GPU's encoder: %s", got)
		}
		if strings.Contains(got, "-hwaccel cuda") != c.gpu {
			t.Errorf("%s %s: decoded on the GPU %v, want %v: %s", c.profile, c.pixFmt, !c.gpu, c.gpu, got)
		}
		waitUntil(t, "ffmpeg to stop", 5*time.Second, func() bool { return len(w.running()) == 0 })
	}
}
