package trickplay

import (
	"context"
	"os/exec"
	"path/filepath"
	"testing"
)

// The previews are of the video the server knows the file by: its first video stream
// that is not a cover picture (what the probe records and the conversions map). Left to
// itself ffmpeg takes the LARGEST picture when no track is marked the default, so a file
// with a second, larger picture (a cover stored as a video track, an extra angle) had
// previews of that one.
func TestPreviewsAreOfTheFirstVideo(t *testing.T) {
	ff := needFFmpeg(t)
	cfg, media := setup(t)
	video := filepath.Join(media, "Two pictures.mkv")
	if out, err := exec.Command(ff.FFmpeg, "-v", "error", "-y",
		"-f", "lavfi", "-i", "color=red:s=320x240:d=12:r=10",
		"-f", "lavfi", "-i", "color=blue:s=640x360:d=12:r=10",
		"-map", "0:v", "-map", "1:v", "-disposition:v", "0", "-c:v", "libx264", "-preset", "ultrafast", "-g", "10", "-f", "matroska", video).CombinedOutput(); err != nil {
		t.Fatalf("making the video: %v %s", err, out)
	}
	s, id := service(t, cfg, ff, video, 12_000)
	if err := s.generate(context.Background(), id); err != nil {
		t.Fatal(err)
	}
	m := s.Manifest(id)
	if m == nil || m.Width != 320 || m.Height != 240 {
		t.Fatalf("manifest: %+v, want 320x240 tiles (the first video, 4:3)", m)
	}
	if got := tileColour(t, s.SheetPath(id, 0), 0, m.Width, m.Height); got != "red" {
		t.Errorf("the first tile is %s, want red (the first video)", got)
	}
}
