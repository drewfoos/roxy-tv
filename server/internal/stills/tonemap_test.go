package stills

import (
	"context"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/ffmpeg"
	"github.com/roxy-media/roxy/server/internal/model"
)

// A still of an HDR film (or of Dolby Vision alone) is tone-mapped as the film is when
// converted: it came out grey and washed out. An SDR film's is not.
func TestAStillOfHDRIsToneMapped(t *testing.T) {
	if runtime.GOOS == "windows" {
		t.Skip("needs a shell")
	}
	for name, c := range map[string]struct {
		video model.MediaStream
		want  bool
	}{
		"HDR10":  {model.MediaStream{Index: 0, Type: model.StreamVideo, Codec: "hevc", ColorTransfer: "smpte2084", RangeType: model.RangeHDR10}, true},
		"HLG":    {model.MediaStream{Index: 0, Type: model.StreamVideo, Codec: "hevc", ColorTransfer: "arib-std-b67", RangeType: model.RangeHLG}, true},
		"DV5":    {model.MediaStream{Index: 0, Type: model.StreamVideo, Codec: "hevc", RangeType: model.RangeDV, DVProfile: 5}, true},
		"SDR":    {model.MediaStream{Index: 0, Type: model.StreamVideo, Codec: "h264", ColorTransfer: "bt709", RangeType: model.RangeSDR}, false},
		"cover?": {model.MediaStream{Index: 0, Type: model.StreamAudio, Codec: "aac"}, false},
	} {
		t.Run(name, func(t *testing.T) {
			dir := t.TempDir()
			video := filepath.Join(dir, "media", "Film.mkv")
			if err := os.MkdirAll(filepath.Dir(video), 0o755); err != nil {
				t.Fatal(err)
			}
			if err := os.WriteFile(video, []byte("video"), 0o644); err != nil {
				t.Fatal(err)
			}
			args := filepath.Join(dir, "args")
			script := filepath.Join(dir, "ffmpeg")
			src := "#!/bin/sh\ncase \"$*\" in *-filters*) echo ' TSC tonemapx          V->V       SIMD optimized HDR to SDR tonemapping'; exit 0;; esac\n" +
				"echo \"$*\" >> '" + args + "'\nexit 1\n"
			if err := os.WriteFile(script, []byte(src), 0o755); err != nil {
				t.Fatal(err)
			}
			ff := &ffmpeg.FFmpeg{FFmpeg: script, FFprobe: script}
			st, cfg := setup(t, ff, video, 60_000)
			t.Cleanup(func() { failMu.Lock(); delete(failures, "film"); failMu.Unlock() })
			src2, _ := st.GetSource(context.Background(), "src")
			src2.Streams = []model.MediaStream{c.video}
			if err := st.ReplaceSource(context.Background(), src2, "{}"); err != nil {
				t.Fatal(err)
			}
			Grab(context.Background(), ff, st, cfg, "film")
			b, _ := os.ReadFile(args)
			if got := strings.Contains(string(b), "tonemapx="); got != c.want {
				t.Errorf("tone-mapped %v, want %v: %s", got, c.want, b)
			}
		})
	}
}
