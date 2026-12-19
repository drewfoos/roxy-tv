package transcode

import (
	"strings"
	"testing"
)

// A picture of a profile no hardware decoder names (HEVC's range extensions: 4:2:2,
// 4:4:4, 12-bit; H.264 past High: High 10, 4:2:2, 4:4:4, CAVLC 4:4:4) is decoded on the
// CPU: it is handed to the GPU's decoder only where that decoder is used (NVIDIA's), and
// only when it is a profile the decoder is made for. The encoders that decode on the CPU
// anyway are as they were.
func TestAProfileNoHardwareDecoderNamesIsDecodedOnTheCPU(t *testing.T) {
	d := NewDetector("ffmpeg", string(NVENC), "")
	for _, c := range []struct {
		codec, profile, pixFmt string
		gpu                    bool
	}{
		{"h264", "High", "yuv420p", true},
		{"h264", "Main", "yuv420p", true},
		{"hevc", "Main", "yuv420p", true},
		{"hevc", "Main 10", "yuv420p10le", true},
		{"hevc", "Rext", "yuv444p", false},
		{"hevc", "Rext", "yuv420p12le", false},
		{"hevc", "Main 4:4:4", "yuv444p", false},
		{"h264", "High 4:4:4 Predictive", "yuv444p", false},
		{"h264", "High 4:2:2", "yuv422p10le", false},
		{"h264", "High 10", "yuv420p10le", false},
		{"h264", "CAVLC 4:4:4", "yuv444p", false},
		{"h264", "High", "yuv444p", false}, // the picture's own shape says it too
		{"hevc", "", "", true},             // not known: as before
	} {
		args := strings.Join(d.ArgsWith(Request{Path: "/m/a.mkv", MaxHeight: 720, BitrateK: 4000, SrcWidth: 1920, SrcHeight: 1080,
			SrcCodec: c.codec, SrcProfile: c.profile, SrcPixFmt: c.pixFmt}, NVENC), " ")
		if got := strings.Contains(args, "-hwaccel cuda"); got != c.gpu {
			t.Errorf("%s %q %s: decoded on the GPU %v, want %v: %s", c.codec, c.profile, c.pixFmt, got, c.gpu, args)
		}
	}
	// VAAPI and QSV decode on the CPU whatever the picture.
	for _, e := range []Encoder{VAAPI, QSV, Software} {
		if args := strings.Join(d.ArgsWith(Request{Path: "/m/a.mkv", SrcCodec: "hevc", SrcProfile: "Main"}, e), " "); strings.Contains(args, "-hwaccel ") {
			t.Errorf("%s: %s", e, args)
		}
	}
}
