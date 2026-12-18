package transcode

import (
	"strings"
	"testing"
)

// A browser stream can be fragmented MP4 (Firefox waits for the whole of a Matroska
// stream before it plays one, and a stream through a pipe has no whole: a remux never
// started, a conversion only once it was over). Matroska stays the default.
func TestBrowserStreamsCanBeFragmentedMP4(t *testing.T) {
	const frag = "-f mp4 -movflags frag_keyframe+empty_moov+default_base_moof -frag_duration 1000000 pipe:1"
	d := NewDetector("ffmpeg", string(Software), "")
	for name, args := range map[string][]string{
		"remux":   RemuxArgs(RemuxRequest{Path: "/m/a.mkv", AudioIndex: 1, Codec: "aac", Channels: 2, VideoCodec: "h264", MP4: true}),
		"convert": d.Args(Request{Path: "/m/a.mkv", MaxHeight: 720, BitrateK: 4000, SrcHeight: 1080, Web: true, WebAudio: &WebAudioTrack{Index: 1, Codec: "aac", Channels: 2}, MP4: true}),
	} {
		line := strings.Join(args, " ")
		if !strings.HasSuffix(line, frag) || strings.Contains(line, "matroska") {
			t.Errorf("%s as MP4: %s", name, line)
		}
		if !strings.Contains(line, "-c:a copy") {
			t.Errorf("%s: AAC is copied into MP4: %s", name, line)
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
