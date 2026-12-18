package trickplay

import (
	"context"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// interlacedSource marks the service's film as an interlaced video (or not).
func interlacedSource(t *testing.T, s *Service, id, order string) {
	t.Helper()
	ctx := context.Background()
	src, err := s.store.GetSource(ctx, id)
	if err != nil || src == nil {
		t.Fatalf("source: %v %v", src, err)
	}
	src.Streams = []model.MediaStream{{SourceID: id, Index: 0, Type: model.StreamVideo, Codec: "mpeg2video", FieldOrder: order}}
	if err := s.store.ReplaceSource(ctx, src, "{}"); err != nil {
		t.Fatal(err)
	}
}

// The previews of an interlaced video (a DVD, a TV recording) are deinterlaced: each of
// its pictures holds two moments, and a preview of one showed every moving edge combed.
// The deinterlacer looks at the picture alone (estdif): the previews are made of
// keyframes, seconds apart, so a deinterlacer that looks at the frames around would mix
// two scenes. A video that is progressive, or does not say, is left as it is.
func TestPreviewsOfAnInterlacedVideoAreDeinterlaced(t *testing.T) {
	for _, c := range []struct {
		order string
		want  bool
	}{{"tt", true}, {"progressive", false}, {"", false}} {
		cfg, media := setup(t)
		video := filepath.Join(media, "DVD.mkv")
		if err := os.WriteFile(video, []byte("not a video"), 0o644); err != nil {
			t.Fatal(err)
		}
		args := filepath.Join(t.TempDir(), "args")
		ff := fakeFFmpeg(t, "echo \"$*\" >> '"+args+"'\nexit 1")
		s, id := service(t, cfg, ff, video, 60_000)
		interlacedSource(t, s, id, c.order)
		_ = s.generate(context.Background(), id)
		b, _ := os.ReadFile(args)
		if got := string(b); got == "" || strings.Contains(got, "estdif=mode=frame:parity=auto:deint=interlaced,") != c.want {
			t.Errorf("field order %q: want deinterlaced %v; ffmpeg was run with: %s", c.order, c.want, got)
		}
	}
}

// The same with ffmpeg: an interlaced video's previews are made, as before.
func TestPreviewsOfARealInterlacedVideo(t *testing.T) {
	ff := needFFmpeg(t)
	cfg, media := setup(t)
	video := filepath.Join(media, "DVD.mkv")
	if out, err := exec.Command(ff.FFmpeg, "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=s=720x480:r=60000/1001", "-t", "24",
		"-vf", "tinterlace=mode=interleave_top,setfield=tff", "-c:v", "mpeg2video", "-flags", "+ilme+ildct", "-top", "1", "-g", "15", video).CombinedOutput(); err != nil {
		t.Fatalf("making the video: %v %s", err, out)
	}
	s, id := service(t, cfg, ff, video, 24_000)
	interlacedSource(t, s, id, "tt")
	if err := s.generate(context.Background(), id); err != nil {
		t.Fatal(err)
	}
	if m := s.Manifest(id); m == nil || m.Count != 3 || m.Width != 320 {
		t.Fatalf("manifest: %+v, want three 320-wide tiles", m)
	}
}
