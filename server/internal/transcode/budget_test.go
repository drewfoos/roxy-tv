package transcode

import (
	"strings"
	"testing"
)

// The 480p class is for slow connections, and its rate is the whole stream's: the sound
// is counted inside it. It was the video's alone, with every audio track on top (128 kb/s
// each, kept so the app switches dub and sub at once), so "1500 kb/s" of a dual-audio
// episode sent 1756. The video gives way, down to half the rate at most. Above 480p the
// rate stays the video's: there the sound is a small part of it.
func TestThe480pClassCountsItsSound(t *testing.T) {
	two := []AudioTrack{{Codec: "aac", Channels: 2}, {Codec: "eac3", Channels: 6, Bitrate: 640_000}}
	eight := make([]AudioTrack, 8)
	for i := range eight {
		eight[i] = AudioTrack{Codec: "ac3", Channels: 6}
	}
	for _, c := range []struct {
		name string
		r    Request
		want int
	}{
		{"two tracks at 480p (a small AAC copied, a surround one made stereo)", Request{MaxHeight: 480, BitrateK: 1500, Audio: two}, 1500 - 128 - 128},
		{"a copied track of known rate", Request{MaxHeight: 480, BitrateK: 1500, Audio: []AudioTrack{{Codec: "opus", Channels: 2, Bitrate: 96_000}}}, 1500 - 96},
		{"no track known: the 160k fallback", Request{MaxHeight: 480, BitrateK: 1500}, 1500 - 160},
		{"a browser's one track", Request{MaxHeight: 480, BitrateK: 1500, Web: true, WebAudio: &WebAudioTrack{Index: 1, Codec: "eac3", Channels: 6}, Audio: two}, 1500 - 160},
		{"eight tracks: the video keeps half", Request{MaxHeight: 480, BitrateK: 1500, Audio: eight}, 750},
		{"720p: the video's own rate", Request{MaxHeight: 720, BitrateK: 4000, Audio: two}, 4000},
	} {
		if got := c.r.videoKbps(); got != c.want {
			t.Errorf("%s: video %d kb/s, want %d", c.name, got, c.want)
		}
	}
	d := NewDetector("ffmpeg", string(Software), "")
	args := strings.Join(d.Args(Request{Path: "/m/a.mkv", MaxHeight: 480, BitrateK: 1500, SrcWidth: 1920, SrcHeight: 1080, Audio: two}), " ")
	if !strings.Contains(args, "-maxrate 1244k") || !strings.Contains(args, "-map 0:a?") {
		t.Errorf("want a 1244k video ceiling and every audio track: %s", args)
	}
}
