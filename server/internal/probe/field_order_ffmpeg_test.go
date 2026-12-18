package probe

import (
	"context"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

// The probe reads a video's field order (what deinterlacing goes by), and only that: a
// progressive file says so, a file that does not say is left unknown, never guessed.
func TestTheProbeReadsTheFieldOrder(t *testing.T) {
	ff := needFFmpeg(t)
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Minute)
	defer cancel()
	dir := t.TempDir()
	pic := []string{"-f", "lavfi", "-i", "testsrc2=size=720x480:rate=30000/1001:duration=1", "-an"}
	for _, c := range []struct {
		file       string
		args       []string
		interlaced bool
	}{
		// An interlaced DVD-like MPEG-2, top field first.
		{"dvd.mkv", []string{"-vf", "setfield=tff", "-c:v", "mpeg2video", "-flags", "+ilme+ildct", "-top", "1"}, true},
		{"progressive.mkv", []string{"-c:v", "mpeg2video"}, false},
	} {
		path := filepath.Join(dir, c.file)
		if out, err := exec.CommandContext(ctx, ff.FFmpeg, append(append(append([]string{"-v", "error", "-y"}, pic...), c.args...), path)...).CombinedOutput(); err != nil {
			t.Fatalf("%s: %v %s", c.file, err, out)
		}
		res, err := File(ctx, ff, path)
		if err != nil || len(res.Streams) == 0 {
			t.Fatalf("%s: %v %+v", c.file, err, res)
		}
		v := res.Streams[0]
		if v.Interlaced() != c.interlaced || v.FieldOrder == "" || strings.Contains(v.FieldOrder, "unknown") {
			t.Errorf("%s: field order %q (interlaced %v), want interlaced %v", c.file, v.FieldOrder, v.Interlaced(), c.interlaced)
		}
	}
}
