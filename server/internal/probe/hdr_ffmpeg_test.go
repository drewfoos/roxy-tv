package probe

import (
	"context"
	"os/exec"
	"path/filepath"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

// HDR10 said only in the HEVC bitstream, as a file the real ffmpeg writes: x265 told the
// colours, the Matroska colour record given the matrix alone. ffmpeg 8 (the image's) then
// names no transfer for the stream; older ones took it from the decoder. Either way the
// file is HDR10 and its conversion is tone-mapped.
func TestRealHDRFromTheBitstreamOnly(t *testing.T) {
	ff := needFFmpeg(t)
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Minute)
	defer cancel()
	path := filepath.Join(t.TempDir(), "hdr.mkv")
	params := "log-level=error:colorprim=bt2020:transfer=smpte2084:colormatrix=bt2020nc:" +
		"master-display=G(13250,34500)B(7500,3000)R(34000,16000)WP(15635,16450)L(10000000,1):max-cll=1000,400"
	if out, err := exec.CommandContext(ctx, ff.FFmpeg, "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=size=160x120:rate=24:duration=1",
		"-c:v", "libx265", "-preset", "ultrafast", "-pix_fmt", "yuv420p10le", "-x265-params", params, "-colorspace", "bt2020nc", path).CombinedOutput(); err != nil {
		t.Skipf("this ffmpeg cannot make it: %v: %s", err, out)
	}
	res, err := File(ctx, ff, path)
	if err != nil {
		t.Fatal(err)
	}
	for _, st := range res.Streams {
		if st.Type == model.StreamVideo && (st.RangeType != model.RangeHDR10 || !st.NeedsToneMapping()) {
			t.Errorf("read as %s, transfer %q: want HDR10", st.RangeType, st.ColorTransfer)
		}
	}
}
