package api

import (
	"strings"
	"testing"
	"time"
)

// light=1 on a conversion is what makes it x264's on a server whose graphics card makes the
// others: a player on a slow line asks for it (transcode.Request.Light).
func TestALightConversionIsTheCPUs(t *testing.T) {
	w := newPipeWorldWith(t, "nvenc", `case "$*" in *testsrc*) exit 0;; esac
`)
	w.s.transcoder.Encoder()
	w.s.transcoder.SetRates(2000e6, 560e6)
	for path, want := range map[string]string{
		"/v1/sources/wide/transcode?height=1080&bitrate=2000":         "-c:v h264_nvenc",
		"/v1/sources/wide/transcode?height=1080&bitrate=2000&light=1": "-c:v libx264",
	} {
		w.open(t, path).Body.Close()
		if got := w.lastArgs(t); !strings.Contains(got, want) {
			t.Errorf("%s: want %q in: %s", path, want, got)
		}
		waitUntil(t, "ffmpeg to stop", 5*time.Second, func() bool { return len(w.running()) == 0 })
	}
}
