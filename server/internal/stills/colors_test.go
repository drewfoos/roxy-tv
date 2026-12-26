package stills

import (
	"context"
	"fmt"
	"image"
	_ "image/jpeg"
	"os"
	"os/exec"
	"path/filepath"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// A still of an HD video was in other colours than the video: a JPEG is always read with
// BT.601, HD is BT.709, and the one was written into the other as it was (trickplay has
// the same test for the previews).
func TestAThumbHasTheColoursOfTheVideo(t *testing.T) {
	ff := needFFmpeg(t)
	for _, named := range []string{"bt709", ""} {
		for _, want := range [][3]int{{20, 160, 30}, {180, 30, 30}} {
			video := filepath.Join(t.TempDir(), "media", "Film.mkv")
			if err := os.MkdirAll(filepath.Dir(video), 0o755); err != nil {
				t.Fatal(err)
			}
			says := named
			if says == "" {
				says = "unknown"
			}
			graph := fmt.Sprintf("color=0x%02x%02x%02x:s=1280x720:r=5,scale=out_color_matrix=bt709,format=yuv420p", want[0], want[1], want[2])
			say := fmt.Sprintf("setparams=colorspace=%s:color_primaries=%s:color_trc=%s", says, says, says)
			if out, err := exec.Command(ff.FFmpeg, "-v", "error", "-y", "-f", "lavfi", "-i", graph, "-t", "12", "-vf", say,
				"-c:v", "libx264", "-preset", "ultrafast", "-crf", "10", video).CombinedOutput(); err != nil {
				t.Fatalf("making the video: %v %s", err, out)
			}
			st, cfg := setup(t, ff, video, 12_000)
			ctx := context.Background()
			src, err := st.GetSource(ctx, "src")
			if err != nil || src == nil {
				t.Fatal(src, err)
			}
			src.Streams = []model.MediaStream{{Type: model.StreamVideo, Codec: "h264", Width: 1280, Height: 720, ColorSpace: named, ColorPrimaries: named, ColorTransfer: named, RangeType: model.RangeSDR}}
			if err := st.ReplaceSource(ctx, src, "{}"); err != nil {
				t.Fatal(err)
			}
			img, err := Grab(ctx, ff, st, cfg, "film")
			failMu.Lock()
			delete(failures, "film")
			failMu.Unlock()
			if err != nil || img == nil {
				t.Fatalf("Grab: %+v, %v", img, err)
			}
			f, err := os.Open(img.Path)
			if err != nil {
				t.Fatal(err)
			}
			pic, _, err := image.Decode(f)
			f.Close()
			if err != nil {
				t.Fatal(err)
			}
			r, g, b, _ := pic.At(320, 180).RGBA()
			got := [3]int{int(r >> 8), int(g >> 8), int(b >> 8)}
			for c := range got {
				if d := got[c] - want[c]; d > 6 || d < -6 {
					t.Errorf("a video that names %q as its colours: the thumb shows %v where it is %v", named, got, want)
					break
				}
			}
		}
	}
}
