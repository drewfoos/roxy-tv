package transcode

import (
	"strings"
	"testing"
)

// What the hardware is not asked for. A picture past 4096 lines or columns (an 8K file
// kept at its size) is beyond the H.264 encoders of GPUs: it goes to the CPU before the GPU
// is tried, not after it fails (which also cost the GPU a test). Quick Sync's H.264
// encoder refuses a rate under 1000 kb/s: it is given 1000 at least.
func TestWhatTheHardwareIsNotAskedFor(t *testing.T) {
	for _, e := range []Encoder{VAAPI, NVENC, QSV} {
		d := hardware(e, 0, 0)
		if got := d.EncoderFor(Request{SrcWidth: 7680, SrcHeight: 4320, SrcFPS: 24}); got != Software {
			t.Errorf("%s: an 8K file kept at its size went to %s, want the CPU", e, got)
		}
		if got := d.EncoderFor(Request{SrcWidth: 7680, SrcHeight: 4320, MaxHeight: 2160, SrcFPS: 24}); got != e {
			t.Errorf("%s: the same at 2160p (3840 x 2160) went to %s, want the GPU", e, got)
		}
		if got := d.EncoderFor(Request{SrcWidth: 4096, SrcHeight: 2160, SrcFPS: 24}); got != e {
			t.Errorf("%s: DCI 4K (4096 wide) went to %s, want the GPU", e, got)
		}
	}
	qsv := strings.Join(videoCodec(QSV, 600, true), " ")
	if !strings.Contains(qsv, "-b:v 1000k -maxrate 1000k") {
		t.Errorf("Quick Sync at 600 kb/s: %s", qsv)
	}
	if other := strings.Join(videoCodec(VAAPI, 600, true), " "); !strings.Contains(other, "-b:v 600k") {
		t.Errorf("VAAPI at 600 kb/s keeps it: %s", other)
	}
}
