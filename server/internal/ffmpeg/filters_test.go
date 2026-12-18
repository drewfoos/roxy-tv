package ffmpeg

import (
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"testing"
)

// Whether this ffmpeg has a filter is asked of it once, from its list of filters.
func TestHasFilterAsksOnce(t *testing.T) {
	if runtime.GOOS == "windows" {
		t.Skip("needs a shell")
	}
	dir := t.TempDir()
	runs := filepath.Join(dir, "runs")
	script := filepath.Join(dir, "ffmpeg")
	src := "#!/bin/sh\necho run >> '" + runs + "'\ncat <<'END'\nFilters:\n  T.. = Timeline support\n  ---\n TSC tonemapx          V->V       SIMD optimized HDR to SDR tonemapping\n ... scale             V->V       Scale the input video size.\nEND\n"
	if err := os.WriteFile(script, []byte(src), 0o755); err != nil {
		t.Fatal(err)
	}
	ff := &FFmpeg{FFmpeg: script}
	for i := 0; i < 3; i++ {
		if !ff.HasFilter("tonemapx") || !ff.HasFilter("scale") || ff.HasFilter("tonemap_vaapi") || ff.HasFilter("SIMD") {
			t.Fatal("the filter list was misread")
		}
	}
	if b, _ := os.ReadFile(runs); strings.Count(string(b), "run") != 1 {
		t.Errorf("ffmpeg was asked %d times, want once", strings.Count(string(b), "run"))
	}
}
