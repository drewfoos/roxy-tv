package transcode

import (
	"strings"
	"testing"
)

// The VAAPI encoders write the A/53 closed captions a software decoder hands them as SEI
// (ffmpeg 6 and later), and a frame with real captions can outgrow VAAPI's fixed buffer
// ("Access unit too large"): the conversion died, the GPU was tested again (its test
// pattern has no captions, so it passed) and the file went to the CPU, every time it was
// opened. The captions are left out of the H.264 VAAPI encode; nothing is set that AMD's
// VAAPI is known to get wrong (a level corrupts frames there).
func TestVAAPILeavesCaptionsOut(t *testing.T) {
	d := hardware(VAAPI, 0, 0)
	args := strings.Join(d.Args(Request{Path: "/m/a.mkv", MaxHeight: 1080, BitrateK: 8000, SrcWidth: 1920, SrcHeight: 1080}), " ")
	if !strings.Contains(args, "-c:v h264_vaapi") || !strings.Contains(args, "-sei -a53_cc") {
		t.Errorf("a VAAPI conversion must leave the A/53 captions out (-sei -a53_cc): %s", args)
	}
	for _, not := range []string{"-level", "-compression_level"} {
		if strings.Contains(args, not) {
			t.Errorf("%s is not given to AMD's VAAPI: %s", not, args)
		}
	}
	// The encoder's own test runs with the same options, so a spelling the ffmpeg in use
	// does not know shows as "VAAPI unavailable", never as every conversion failing.
	if got := strings.Join(videoCodec(VAAPI, 2000, true), " "); !strings.Contains(got, "-sei -a53_cc") {
		t.Errorf("videoCodec(VAAPI): %s", got)
	}
}
