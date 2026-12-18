package probe

import (
	"os"
	"testing"

	"github.com/roxy-media/roxy/server/internal/ffmpeg"
)

// This test program is the fence's helper, as the server's own program is (see fenced).
func TestMain(m *testing.M) {
	ffmpeg.RunFenced()
	os.Exit(m.Run())
}

// fenced puts the fence up around ffmpeg for the test, as the server does: it reads media
// and writes in cache, and nothing else of data. Skipped where the system has none (a
// failure where ROXY_REQUIRE_FENCE says there must be one).
func fenced(t *testing.T, ff *ffmpeg.FFmpeg, media, data, cache string) {
	t.Helper()
	self, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	st, err := ffmpeg.SetFence(ffmpeg.FenceAuto, ffmpeg.Fence{Helper: self, Data: data, Cache: cache, Roots: func() []string { return []string{media} }}, ff.FFmpeg)
	if err != nil {
		t.Fatal(err)
	}
	if !st.Up {
		if os.Getenv("ROXY_REQUIRE_FENCE") != "" {
			t.Fatalf("ROXY_REQUIRE_FENCE is set and the fence is not up: %s", st.Why)
		}
		t.Skipf("no fence here: %s", st.Why)
	}
	t.Cleanup(ffmpeg.DisableFence)
}
