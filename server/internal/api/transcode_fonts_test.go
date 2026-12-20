package api

import (
	"strings"
	"testing"
	"time"
)

// The app's conversion takes the stream's attachments=apart: the player has the fonts from
// /v1/sources/{id}/fonts and the conversion carries none (they went ahead of its first
// picture, again at every restart). Without it the fonts are carried as before, for the
// apps installed before this.
func TestAConversionWithItsFontsApartAsksFFmpegForNoAttachments(t *testing.T) {
	w := newPipeWorld(t)
	for _, c := range []struct {
		query string
		fonts bool
	}{
		{"height=480&bitrate=1500&start=600", true},
		{"height=480&bitrate=1500&start=600&attachments=apart", false},
		{"height=480&bitrate=1500&attachments=whole", true},
	} {
		resp := w.open(t, "/v1/sources/src/transcode?"+c.query)
		resp.Body.Close()
		got := w.lastArgs(t)
		if carried := strings.Contains(got, "-map 0:t?") && strings.Contains(got, "-c:t copy"); carried != c.fonts {
			t.Errorf("%s: fonts carried %v, want %v: %s", c.query, carried, c.fonts, got)
		}
		if !strings.Contains(got, "-map 0:s?") {
			t.Errorf("%s: the subtitle tracks stay: %s", c.query, got)
		}
		waitUntil(t, "ffmpeg to stop", 5*time.Second, func() bool { return len(w.running()) == 0 })
	}
}
