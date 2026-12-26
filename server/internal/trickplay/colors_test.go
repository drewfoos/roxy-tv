package trickplay

import (
	"context"
	"fmt"
	"image"
	_ "image/jpeg"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// strongColours are the four columns of the videos below: the ones two matrices show
// furthest apart.
var strongColours = [4][3]int{{20, 160, 30}, {180, 30, 30}, {200, 190, 20}, {40, 60, 190}}

// A JPEG is always read with BT.601, and HD video is BT.709: written into the JPEG as it
// was, every preview of an HD file was in other colours than the film it is held over
// (greens lighter, reds darker), whether the file names its colours or not. A DVD's were
// right by luck.
func TestPreviewsHaveTheColoursOfTheVideo(t *testing.T) {
	ff := needFFmpeg(t)
	for _, c := range []struct {
		name          string
		size          string
		matrix, named string
	}{
		{"HD that names its colours", "1280x720", "bt709", "bt709"},
		{"HD that names none", "1280x720", "bt709", ""},
		{"a DVD that names none", "720x480", "smpte170m", ""},
		{"a small video that is BT.709 and says so", "640x360", "bt709", "bt709"},
	} {
		t.Run(c.name, func(t *testing.T) {
			cfg, media := setup(t)
			video := filepath.Join(media, "Film.mkv")
			var w, h int
			fmt.Sscanf(c.size, "%dx%d", &w, &h)
			named := c.named
			if named == "" {
				named = "unknown"
			}
			var bars []string
			for i, rgb := range strongColours {
				bars = append(bars, fmt.Sprintf("color=0x%02x%02x%02x:s=%dx%d:r=5[%d]", rgb[0], rgb[1], rgb[2], w/4, h, i))
			}
			graph := strings.Join(bars, ";") + ";[0][1][2][3]hstack=inputs=4,scale=out_color_matrix=" + c.matrix + ",format=yuv420p"
			say := "setparams=colorspace=" + named + ":color_primaries=" + named + ":color_trc=" + named
			if out, err := exec.Command(ff.FFmpeg, "-v", "error", "-y", "-f", "lavfi", "-i", graph, "-t", "12", "-vf", say,
				"-c:v", "libx264", "-preset", "ultrafast", "-crf", "10", "-g", "10", video).CombinedOutput(); err != nil {
				t.Fatalf("making the video: %v %s", err, out)
			}
			s, id := service(t, cfg, ff, video, 12_000)
			ctx := context.Background()
			src := mustSource(t, s, id)
			src.Streams = []model.MediaStream{{Type: model.StreamVideo, Codec: "h264", Width: w, Height: h, ColorSpace: c.named, ColorPrimaries: c.named, ColorTransfer: c.named, RangeType: model.RangeSDR}}
			if err := s.store.ReplaceSource(ctx, src, "{}"); err != nil {
				t.Fatal(err)
			}
			if err := s.generate(ctx, id); err != nil {
				t.Fatal(err)
			}
			m := s.Manifest(id)
			sheet := pictureOf(t, s.SheetPath(id, 0))
			for i, want := range strongColours {
				sameColour(t, "the preview", sheet, m.Width*(2*i+1)/8, m.Height/2, want)
			}
			// A frame fetched by itself, for a tile the keyframes say little about.
			tmp := filepath.Join(t.TempDir(), "work")
			if err := os.MkdirAll(filepath.Join(tmp, framesDir), 0o755); err != nil {
				t.Fatal(err)
			}
			frames, picks := s.fillGaps(ctx, tmp, video, before(s.ff, mustSource(t, s, id)), []frame{{"x.jpg", 6}}, []int{0}, 10)
			if picks[0] == 0 {
				t.Fatal("no frame was fetched")
			}
			one := pictureOf(t, frames[picks[0]].file)
			for i, want := range strongColours {
				sameColour(t, "the frame fetched", one, one.Bounds().Dx()*(2*i+1)/8, one.Bounds().Dy()/2, want)
			}
		})
	}
}

func pictureOf(t *testing.T, file string) image.Image {
	t.Helper()
	f, err := os.Open(file)
	if err != nil {
		t.Fatal(err)
	}
	defer f.Close()
	img, _, err := image.Decode(f)
	if err != nil {
		t.Fatal(err)
	}
	return img
}

func sameColour(t *testing.T, what string, img image.Image, x, y int, want [3]int) {
	t.Helper()
	r, g, b, _ := img.At(x, y).RGBA()
	got := [3]int{int(r >> 8), int(g >> 8), int(b >> 8)}
	for c := range got {
		if d := got[c] - want[c]; d > 6 || d < -6 {
			t.Errorf("%s shows %v where the video is %v", what, got, want)
			return
		}
	}
}
