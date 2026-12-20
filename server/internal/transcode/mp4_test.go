package transcode

import (
	"strings"
	"testing"
)

// A browser stream can be fragmented MP4 (Firefox waits for the whole of a Matroska
// stream before it plays one, and a stream through a pipe has no whole: a remux never
// started, a conversion only once it was over). Matroska stays the default.
func TestBrowserStreamsCanBeFragmentedMP4(t *testing.T) {
	// The header says where each track begins (delay_moov) for a stream whose times are the
	// file's own from its zero; a remux from a point, shifted to its first decode time, has
	// the empty header it always had (see mp4Muxing).
	const timed = "-avoid_negative_ts disabled -max_muxing_queue_size 4096 -f mp4 -movflags frag_keyframe+delay_moov+default_base_moof -frag_duration 1000000 pipe:1"
	const shifted = "-avoid_negative_ts make_zero -max_muxing_queue_size 4096 -f mp4 -movflags frag_keyframe+empty_moov+default_base_moof -frag_duration 1000000 pipe:1"
	d := NewDetector("ffmpeg", string(Software), "")
	for name, c := range map[string]struct {
		args []string
		end  string
	}{
		"remux from the start":   {RemuxArgs(RemuxRequest{Path: "/m/a.mkv", AudioIndex: 1, Codec: "aac", Channels: 2, VideoCodec: "h264", MP4: true}), timed},
		"remux from a point":     {RemuxArgs(RemuxRequest{Path: "/m/a.mkv", StartSec: 61.3, AudioIndex: 1, Codec: "aac", Channels: 2, VideoCodec: "h264", MP4: true}), shifted},
		"convert from the start": {d.Args(Request{Path: "/m/a.mkv", MaxHeight: 720, BitrateK: 4000, SrcHeight: 1080, Web: true, WebAudio: &WebAudioTrack{Index: 1, Codec: "aac", Channels: 2}, MP4: true}), timed},
		"convert from a point":   {d.Args(Request{Path: "/m/a.mkv", StartSec: 61.3, MaxHeight: 720, BitrateK: 4000, SrcHeight: 1080, Web: true, WebAudio: &WebAudioTrack{Index: 1, Codec: "aac", Channels: 2}, MP4: true}), timed},
	} {
		line := strings.Join(c.args, " ")
		if !strings.HasSuffix(line, c.end) || strings.Contains(line, "matroska") {
			t.Errorf("%s as MP4: %s", name, line)
		}
		if !strings.Contains(line, "-c:a copy") {
			t.Errorf("%s: AAC is copied into MP4: %s", name, line)
		}
	}
	// As Matroska: from the start as the file has its times, from a point shifted to zero.
	for start, want := range map[float64]string{0: "-avoid_negative_ts disabled", 61.3: "-avoid_negative_ts make_zero"} {
		line := strings.Join(RemuxArgs(RemuxRequest{Path: "/m/a.mkv", StartSec: start, AudioIndex: 1, Codec: "ac3", Channels: 6, VideoCodec: "h264"}), " ")
		if !strings.Contains(line, want) || !strings.HasSuffix(line, "-f matroska pipe:1") {
			t.Errorf("a remux from %v: want %q in %s", start, want, line)
		}
	}
	for name, args := range map[string][]string{
		"remux":   RemuxArgs(RemuxRequest{Path: "/m/a.mkv", AudioIndex: 1, Codec: "opus", Channels: 2, VideoCodec: "h264"}),
		"convert": d.Args(Request{Path: "/m/a.mkv", MaxHeight: 720, BitrateK: 4000, Web: true, WebAudio: &WebAudioTrack{Index: 1, Codec: "opus", Channels: 2}}),
	} {
		if line := strings.Join(args, " "); !strings.HasSuffix(line, "-f matroska pipe:1") || strings.Contains(line, "-f mp4") {
			t.Errorf("%s by default: %s", name, line)
		}
	}
	// Into MP4 only what every browser plays from it is copied; Matroska keeps Opus.
	opusMP4 := strings.Join(RemuxArgs(RemuxRequest{Path: "/m/a.mkv", AudioIndex: 1, Codec: "opus", Channels: 2, MP4: true}), " ")
	if !strings.Contains(opusMP4, "-c:a aac") {
		t.Errorf("Opus into MP4 is converted: %s", opusMP4)
	}
	opusMKV := strings.Join(RemuxArgs(RemuxRequest{Path: "/m/a.mkv", AudioIndex: 1, Codec: "opus", Channels: 2}), " ")
	if !strings.Contains(opusMKV, "-c:a copy") {
		t.Errorf("Opus into Matroska is copied: %s", opusMKV)
	}
	// HEVC copied into MP4 is named as Safari wants it.
	hevc := strings.Join(RemuxArgs(RemuxRequest{Path: "/m/a.mkv", AudioIndex: 1, Codec: "aac", VideoCodec: "hevc", MP4: true}), " ")
	if !strings.Contains(hevc, "-c:v copy -tag:v hvc1") {
		t.Errorf("HEVC into MP4: %s", hevc)
	}
	if mkv := strings.Join(RemuxArgs(RemuxRequest{Path: "/m/a.mkv", AudioIndex: 1, Codec: "aac", VideoCodec: "hevc"}), " "); strings.Contains(mkv, "hvc1") {
		t.Errorf("HEVC into Matroska is not retagged: %s", mkv)
	}
}
