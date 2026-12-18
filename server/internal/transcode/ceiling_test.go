package transcode

import (
	"strings"
	"testing"
)

// A conversion is never given more than its source can use: the rate asked for is held
// under a ceiling worked out from the source's own rate, with room for what a real-time
// H.264 encode of an already compressed picture needs more (more for a small rate, for a
// 10-bit source made 8-bit, for a source in a more efficient codec). The web asked for
// a class's whole rate (8000 kb/s at 1080p) whatever the file, and VAAPI, whose VBR aims
// at its target, then sent 8 Mb/s of a 2 Mb/s episode.
func TestAConversionIsHeldUnderWhatItsSourceCanUse(t *testing.T) {
	cases := []struct {
		name string
		r    Request
		want int
	}{
		{"rate not known: as asked", Request{BitrateK: 8000, SrcCodec: "h264"}, 8000},
		{"8-bit H.264 at 2 Mb/s: 2.5 times its rate", Request{BitrateK: 8000, SrcCodec: "h264", SrcBitDepth: 8, SrcKbps: 2000}, 5000},
		{"8-bit H.264 at 2.8 Mb/s: twice", Request{BitrateK: 8000, SrcCodec: "h264", SrcBitDepth: 8, SrcKbps: 2800}, 5600},
		{"8-bit H.264 at 5 Mb/s: its own rate", Request{BitrateK: 8000, SrcCodec: "h264", SrcBitDepth: 8, SrcKbps: 5000}, 5000},
		{"10-bit H.264 at 670 kb/s (an SD encode)", Request{BitrateK: 8000, SrcCodec: "h264", SrcBitDepth: 10, SrcKbps: 670}, 5025},
		{"10-bit HEVC at 1.2 Mb/s", Request{BitrateK: 8000, SrcCodec: "hevc", SrcBitDepth: 10, SrcKbps: 1205}, 7531},
		{"the same at 720p: as asked", Request{BitrateK: 4000, SrcCodec: "hevc", SrcBitDepth: 10, SrcKbps: 1205}, 4000},
		{"8-bit HEVC at 4 Mb/s", Request{BitrateK: 16000, SrcCodec: "hevc", SrcBitDepth: 8, SrcKbps: 4000}, 6666},
		{"AV1 at 4 Mb/s", Request{BitrateK: 16000, SrcCodec: "av1", SrcBitDepth: 10, SrcKbps: 4000}, 12000},
		{"a Blu-ray at 20 Mb/s: as asked", Request{BitrateK: 8000, SrcCodec: "h264", SrcBitDepth: 8, SrcKbps: 19500}, 8000},
		{"a 4K HEVC remux at 60 Mb/s, asked 40 Mb/s", Request{BitrateK: 40000, SrcCodec: "hevc", SrcBitDepth: 10, SrcKbps: 60000}, 40000},
		{"a tiny rate is never made a ceiling of nothing", Request{BitrateK: 1500, SrcCodec: "h264", SrcBitDepth: 8, SrcKbps: 40}, 400},
	}
	for _, c := range cases {
		if got := c.r.videoKbps(); got != c.want {
			t.Errorf("%s: %d kb/s, want %d", c.name, got, c.want)
		}
	}
	// The command line carries it; the audio's choice still goes by the quality asked.
	d := NewDetector("ffmpeg", string(Software), "")
	r := Request{Path: "/m/a.mkv", MaxHeight: 1080, BitrateK: 8000, SrcWidth: 1920, SrcHeight: 1080, SrcCodec: "h264", SrcBitDepth: 8, SrcKbps: 2000,
		Audio: []AudioTrack{{Codec: "eac3", Channels: 6, Bitrate: 640_000}}}
	args := strings.Join(d.Args(r), " ")
	if !strings.Contains(args, "-maxrate 5000k -bufsize 10000k") || !strings.Contains(args, "-c:a:0 copy") {
		t.Errorf("want a 5000k ceiling and the surround track copied (a 1080p conversion): %s", args)
	}
}
