package transcode

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// A quality's bitrate is a ceiling, not a target. x264 was given -b:v, an average to
// reach, so a flat anime episode at "1080p" went out at the full 8 Mb/s anyway. It now
// encodes at a constant quality under the rate as a ceiling (VBV). Measured on 40 s of
// three episodes at 1080p / 8 Mb/s: anime 7.3-7.4 Mb/s -> 1.7-2.0 Mb/s (SSIM 0.003-0.005
// lower), a grainy Blu-ray film 7.8 -> 5.2 Mb/s (SSIM the same), each 10-25% faster.
func TestX264EncodesAtAQualityUnderTheRate(t *testing.T) {
	d := NewDetector("ffmpeg", string(Software), "")
	args := strings.Join(d.Args(Request{Path: "/m/a.mkv", MaxHeight: 1080, BitrateK: 8000, SrcWidth: 1920, SrcHeight: 1080}), " ")
	if !strings.Contains(args, "-c:v libx264 -preset veryfast -profile:v high -crf 20 -maxrate 8000k -bufsize 16000k") {
		t.Errorf("x264: want a constant quality under an 8000k ceiling: %s", args)
	}
	if strings.Contains(args, "-b:v") {
		t.Errorf("x264 must not be given an average to reach (-b:v): %s", args)
	}
}

// VAAPI's rate is a ceiling too: VBR up to it, not the driver's own choice (CBR when the
// rate and its ceiling are the same, which pads easy pictures with filler).
func TestVAAPIEncodesInVBRUnderTheRate(t *testing.T) {
	d := hardware(VAAPI, 0, 0)
	args := strings.Join(d.Args(Request{Path: "/m/a.mkv", MaxHeight: 720, BitrateK: 4000, SrcWidth: 1920, SrcHeight: 1080}), " ")
	if !strings.Contains(args, "-c:v h264_vaapi") || !strings.Contains(args, "-rc_mode VBR -b:v 4000k -maxrate 4000k -bufsize 8000k") {
		t.Errorf("VAAPI: want VBR under a 4000k ceiling: %s", args)
	}
}

// Intel's old VAAPI driver (i965) is known to make pixelated pictures in VBR, so on it the
// driver keeps its own choice. Which driver it is, the encoder's test says (ffmpeg names
// the driver it opened).
func TestVAAPIOnIntelsOldDriverKeepsItsOwnRateControl(t *testing.T) {
	for _, c := range []struct {
		driver string
		vbr    bool
	}{
		{"Intel i965 driver for Intel(R) Haswell Desktop - 2.4.1", false},
		{"Mesa Gallium driver 26.0.8 for AMD Radeon RX 550 / 550 Series (radeonsi, polaris12, ACO, DRM 3.64)", true},
		{"Intel iHD driver for Intel(R) Gen Graphics - 24.1.0", true},
	} {
		base := t.TempDir()
		fake := filepath.Join(base, "ffmpeg")
		script := "#!/bin/sh\ncase \"$*\" in *-filters*) exit 0;; esac\n" +
			"case \"$*\" in *h264_vaapi*) echo '[VAAPI @ 0x5c1ba7451080] VAAPI driver: " + c.driver + ".' >&2; exit 0;; *_nvenc*|*_qsv*|*_amf*) exit 1;; esac\nexit 0\n"
		if err := os.WriteFile(fake, []byte(script), 0o755); err != nil {
			t.Fatal(err)
		}
		d := NewDetector(fake, "vaapi", "")
		d.measures = false
		if e := d.Encoder(); e != VAAPI {
			t.Fatalf("%s: encoder %s, want vaapi", c.driver, e)
		}
		args := strings.Join(d.Args(Request{Path: "/m/a.mkv", MaxHeight: 720, BitrateK: 4000}), " ")
		if got := strings.Contains(args, "-rc_mode VBR"); got != c.vbr || !strings.Contains(args, "-maxrate 4000k") {
			t.Errorf("%s: VBR %v, want %v: %s", c.driver, got, c.vbr, args)
		}
	}
}
