package probe

import (
	"context"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/safefs"
)

// A MicroDVD file counts frames, and ffmpeg took 23.976 a second for one that does not say
// its rate ({1}{1}25): a cue at frame 1250 of a 25 fps video, 50 s, landed at 52.135, and
// the end of a 25-minute episode a minute late. It is converted at the video's own rate
// now; a file that names its rate keeps its own.
func TestMicroDVDTakesTheVideosFrameRate(t *testing.T) {
	ff := needFFmpeg(t)
	ctx, cancel := context.WithTimeout(context.Background(), time.Minute)
	defer cancel()
	dir := t.TempDir()
	safefs.Init(filepath.Join(dir, "config"))
	cues := "{1250}{1300}Fifty seconds\n{37500}{37550}Twenty-five minutes\n{37600}{37650}And a line more\n"
	for _, c := range []struct {
		name, body string
		fps        float64
		want       []string
	}{
		{"bare.sub", cues, 25, []string{"00:00:50,000 -->", "00:25:00,000 -->"}},
		{"named.sub", "{1}{1}23.976\n" + cues, 25, []string{"00:00:52,135 -->", "00:26:04,064 -->"}},
	} {
		sub := filepath.Join(dir, c.name)
		if err := os.WriteFile(sub, []byte(c.body), 0o644); err != nil {
			t.Fatal(err)
		}
		out := filepath.Join(dir, "config", "cache", "subtitles", c.name+".srt")
		if err := EnsureTextSubtitles(ctx, ff, sub, []TextTrack{{Index: 0, Codec: "microdvd", Dst: out, FrameRate: c.fps}})[0]; err != nil {
			t.Fatalf("%s: %v", c.name, err)
		}
		b, err := os.ReadFile(out)
		if err != nil {
			t.Fatal(err)
		}
		for _, w := range c.want {
			if !strings.Contains(string(b), w) {
				t.Errorf("%s: no cue %q in\n%s", c.name, w, b)
			}
		}
	}
}
