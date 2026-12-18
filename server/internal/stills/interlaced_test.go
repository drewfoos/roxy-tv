package stills

import (
	"context"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/ffmpeg"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

func markInterlaced(t *testing.T, st *store.Store, order string) {
	t.Helper()
	ctx := context.Background()
	src, err := st.GetSource(ctx, "src")
	if err != nil || src == nil {
		t.Fatalf("source: %v %v", src, err)
	}
	src.Streams = []model.MediaStream{{SourceID: "src", Index: 0, Type: model.StreamVideo, Codec: "mpeg2video", FieldOrder: order}}
	if err := st.ReplaceSource(ctx, src, "{}"); err != nil {
		t.Fatal(err)
	}
}

// The thumb of an interlaced video (a DVD, a TV recording) is deinterlaced: each of its
// pictures holds two moments, and the thumb showed every moving edge combed. A video
// that is progressive, or does not say, is left as it is.
func TestAThumbOfAnInterlacedVideoIsDeinterlaced(t *testing.T) {
	if runtime.GOOS == "windows" {
		t.Skip("needs a shell")
	}
	for _, c := range []struct {
		order string
		want  bool
	}{{"bb", true}, {"progressive", false}, {"", false}} {
		dir := t.TempDir()
		video := filepath.Join(dir, "media", "DVD.mkv")
		if err := os.MkdirAll(filepath.Dir(video), 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(video, []byte("video"), 0o644); err != nil {
			t.Fatal(err)
		}
		args, script := filepath.Join(dir, "args"), filepath.Join(dir, "ffmpeg")
		if err := os.WriteFile(script, []byte(fmt.Sprintf("#!/bin/sh\necho \"$*\" >> %q\nexit 1\n", args)), 0o755); err != nil {
			t.Fatal(err)
		}
		ff := &ffmpeg.FFmpeg{FFmpeg: script, FFprobe: script}
		st, cfg := setup(t, ff, video, 60_000)
		markInterlaced(t, st, c.order)
		_, _ = Grab(context.Background(), ff, st, cfg, "film")
		failMu.Lock()
		delete(failures, "film")
		failMu.Unlock()
		b, _ := os.ReadFile(args)
		if got := string(b); got == "" || strings.Contains(got, "estdif=mode=frame:parity=auto:deint=interlaced,") != c.want {
			t.Errorf("field order %q: want deinterlaced %v; ffmpeg was run with: %s", c.order, c.want, got)
		}
	}
}

// The same with ffmpeg: an interlaced video's thumb is made, in its shape.
func TestAThumbOfARealInterlacedVideo(t *testing.T) {
	ff := needFFmpeg(t)
	video := filepath.Join(t.TempDir(), "media", "DVD.mkv")
	if err := os.MkdirAll(filepath.Dir(video), 0o755); err != nil {
		t.Fatal(err)
	}
	if out, err := exec.Command(ff.FFmpeg, "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=s=720x480:r=60000/1001", "-t", "12",
		"-vf", "tinterlace=mode=interleave_top,setfield=tff", "-c:v", "mpeg2video", "-flags", "+ilme+ildct", "-top", "1", video).CombinedOutput(); err != nil {
		t.Fatalf("making the video: %v %s", err, out)
	}
	st, cfg := setup(t, ff, video, 12_000)
	markInterlaced(t, st, "tt")
	t.Cleanup(func() { failMu.Lock(); delete(failures, "film"); failMu.Unlock() })
	img, err := Grab(context.Background(), ff, st, cfg, "film")
	if err != nil || img == nil || img.Width != 640 || img.Height != 426 {
		t.Fatalf("Grab: %+v, %v; want a 640x426 thumb", img, err)
	}
}
