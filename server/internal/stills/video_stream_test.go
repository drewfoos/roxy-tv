package stills

import (
	"context"
	"os"
	"os/exec"
	"path/filepath"
	"testing"
)

// A thumb is of the video the server knows the file by: its first video stream
// that is not a cover picture (what the probe records and the conversions map). Left to
// itself ffmpeg takes the LARGEST picture when no track is marked the default, so a file
// with a second, larger picture (a cover stored as a video track, an extra angle) had
// a thumb of that one.
func TestAThumbIsOfTheFirstVideo(t *testing.T) {
	ff := needFFmpeg(t)
	video := filepath.Join(t.TempDir(), "media", "Two pictures.mkv")
	if err := os.MkdirAll(filepath.Dir(video), 0o755); err != nil {
		t.Fatal(err)
	}
	if out, err := exec.Command(ff.FFmpeg, "-v", "error", "-y",
		"-f", "lavfi", "-i", "testsrc=duration=12:size=320x240:rate=10",
		"-f", "lavfi", "-i", "testsrc=duration=12:size=640x360:rate=10",
		"-map", "0:v", "-map", "1:v", "-disposition:v", "0", "-c:v", "mpeg4", "-q:v", "5", "-f", "matroska", video).CombinedOutput(); err != nil {
		t.Fatalf("making the video: %v %s", err, out)
	}
	st, cfg := setup(t, ff, video, 12_000)
	t.Cleanup(func() { failMu.Lock(); delete(failures, "film"); failMu.Unlock() })
	img, err := Grab(context.Background(), ff, st, cfg, "film")
	if err != nil || img == nil {
		t.Fatalf("Grab: %+v, %v", img, err)
	}
	if img.Width != 640 || img.Height != 480 {
		t.Errorf("thumb is %dx%d, want 640x480 (the first video, 4:3)", img.Width, img.Height)
	}
}
