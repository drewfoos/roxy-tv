package transcode

import (
	"strings"
	"testing"
)

// A web transcode carries one audio track in a browser codec, no subtitles, and a clock
// that restarts at the start point; the normal path keeps every track and the file's clock.
// Its timestamps are written as they are, counted finely and each picture at its own:
// shifted until the first decode time was zero (make_zero) they stood two frames late with
// B-frames (TestAWebConversionKeepsTheFilesTimesFromItsStartPoint runs it).
func TestWebArgs(t *testing.T) {
	d := NewDetector("ffmpeg", string(Software), "")
	web := strings.Join(d.Args(Request{Path: "/m/a.mkv", StartSec: 30, MaxHeight: 720, BitrateK: 4000, SrcHeight: 1080, Web: true, WebAudio: &WebAudioTrack{Index: 2, Codec: "eac3", Channels: 6}}), " ")
	for _, want := range []string{"-ss 30.000 -i /m/a.mkv -map 0:V:0 -map 0:2", "-c:a aac -ac 6 -b:a 384k", "-sn -dn", "-fps_mode vfr -enc_time_base:v 1:90000 -avoid_negative_ts disabled", "-f matroska pipe:1"} {
		if !strings.Contains(web, want) {
			t.Errorf("missing %q in %s", want, web)
		}
	}
	for _, bad := range []string{"-copyts", "-map 0:s?", "-map 0:t?", "-c:s", "make_zero"} {
		if strings.Contains(web, bad) {
			t.Errorf("web stream must not carry %q: %s", bad, web)
		}
	}
	opus := strings.Join(d.Args(Request{Path: "/m/a.mkv", MaxHeight: 1080, BitrateK: 8000, Web: true, WebAudio: &WebAudioTrack{Index: 1, Codec: "opus", Channels: 2}}), " ")
	if !strings.Contains(opus, "-c:a copy -copypriorss:a 0") {
		t.Errorf("a browser codec is copied at normal quality, from the start point on (TestWebConversionStartsAtTheStartPoint): %s", opus)
	}
	// AAC from MPEG-TS (a recording) is ADTS, which neither stream's header can describe
	// before its first packet: converted, at any quality (see copiesFrom).
	for _, mp4 := range []bool{false, true} {
		rec := strings.Join(d.Args(Request{Path: "/m/a.ts", MaxHeight: 1080, BitrateK: 8000, Container: "ts", MP4: mp4, Web: true, WebAudio: &WebAudioTrack{Index: 1, Codec: "aac", Channels: 2}}), " ")
		if !strings.Contains(rec, "-c:a aac -ac 2 -b:a 160k") || strings.Contains(rec, "-c:a copy") {
			t.Errorf("AAC from MPEG-TS (MP4 %v) is converted: %s", mp4, rec)
		}
	}
	low := strings.Join(d.Args(Request{Path: "/m/a.mkv", MaxHeight: 480, BitrateK: 1500, Web: true, WebAudio: &WebAudioTrack{Index: 1, Codec: "opus", Channels: 2}}), " ")
	if !strings.Contains(low, "-c:a aac -ac 2 -b:a 160k") {
		t.Errorf("480p-class streams get stereo AAC: %s", low)
	}
	normal := strings.Join(d.Args(Request{Path: "/m/a.mkv", MaxHeight: 720, BitrateK: 4000}), " ")
	if !strings.Contains(normal, "-copyts") || !strings.Contains(normal, "-map 0:s?") || strings.Contains(normal, "-sn") {
		t.Errorf("the mpv path keeps the file's clock and its subtitles: %s", normal)
	}
}
