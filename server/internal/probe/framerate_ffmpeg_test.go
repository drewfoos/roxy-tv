package probe

import (
	"bytes"
	"context"
	"encoding/binary"
	"math"
	"os"
	"os/exec"
	"path/filepath"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

// A 23.976 Matroska whose frame duration says 42 ms (as mkvmerge writes it when its
// source gave no exact rate) and that has no statistics: ffprobe and mpv read 23.81, and
// the probe measures its frames to 23.976. An MP4 at 25 is 25 by what it says.
func TestARealWholeMillisecondMatroskaIsMeasured(t *testing.T) {
	ff := needFFmpeg(t)
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Minute)
	defer cancel()
	dir := t.TempDir()
	mkv := filepath.Join(dir, "ms.mkv")
	if out, err := exec.CommandContext(ctx, ff.FFmpeg, "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=s=64x36:r=24000/1001:d=12",
		"-c:v", "mpeg4", "-g", "12", mkv).CombinedOutput(); err != nil {
		t.Fatalf("making the film: %v: %s", err, out)
	}
	b, err := os.ReadFile(mkv)
	if err != nil {
		t.Fatal(err)
	}
	// The track's DefaultDuration (0x23E383), its value made 42 ms in the width it has.
	at := bytes.Index(b, []byte{0x23, 0xE3, 0x83})
	if at < 0 {
		t.Fatal("no DefaultDuration in the Matroska ffmpeg made")
	}
	n := int(b[at+3] & 0x7F) // a one-byte size: 0x80 | length
	if b[at+3]&0x80 == 0 || n < 4 || n > 8 {
		t.Fatalf("a DefaultDuration of an unexpected shape: % x", b[at:at+12])
	}
	var v [8]byte
	binary.BigEndian.PutUint64(v[:], 42_000_000)
	copy(b[at+4:at+4+n], v[8-n:])
	if err := os.WriteFile(mkv, b, 0o644); err != nil {
		t.Fatal(err)
	}
	mp4 := filepath.Join(dir, "pal.mp4")
	if out, err := exec.CommandContext(ctx, ff.FFmpeg, "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=s=64x36:r=25:d=4",
		"-c:v", "mpeg4", mp4).CombinedOutput(); err != nil {
		t.Fatalf("making the film: %v: %s", err, out)
	}
	for _, c := range []struct {
		path      string
		fps, want float64
	}{{mkv, 1000.0 / 42, 24000.0 / 1001}, {mp4, 25, 25}} {
		res, err := File(ctx, ff, c.path)
		if err != nil {
			t.Fatal(err)
		}
		var v *model.MediaStream
		for i := range res.Streams {
			if res.Streams[i].Type == model.StreamVideo {
				v = &res.Streams[i]
			}
		}
		if v == nil {
			t.Fatalf("%s: no video", filepath.Base(c.path))
		}
		if math.Abs(v.FPS-c.fps) > 0.01 {
			t.Errorf("%s: declared %.4f, want %.4f (the test's file is not what it means to be)", filepath.Base(c.path), v.FPS, c.fps)
		}
		if math.Abs(v.DisplayFPS-c.want) > 1e-6 || v.VariableRate {
			t.Errorf("%s: display rate %.4f (variable %v), want %.4f", filepath.Base(c.path), v.DisplayFPS, v.VariableRate, c.want)
		}
	}
}
