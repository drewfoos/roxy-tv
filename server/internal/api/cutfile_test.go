package api

import (
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// A conversion of a file cut short begins no later than a little before where its bytes
// end, not where its header says it ends: ffmpeg was handed a start past the end, and
// gave an empty stream (on the RX 550's VAAPI, a crash taken for a failed GPU).
func TestAConversionStartIsHeldToWhereACutFilePlays(t *testing.T) {
	cut := &model.MediaSource{DurationMs: 600_039, Incomplete: true, PlayableMs: 329_686}
	if got := clampStart(450, cut); got > 329.686-lastStart+0.001 {
		t.Errorf("a start of 450 s in a file that plays to 329.7 s: %v", got)
	}
	if got := clampStart(100, cut); got != 100 {
		t.Errorf("a start inside what plays: %v", got)
	}
	unknown := &model.MediaSource{DurationMs: 600_039, Incomplete: true}
	if got := clampStart(450, unknown); got != 450 {
		t.Errorf("cut, how far it plays not known: the header's length stands: %v", got)
	}
}
