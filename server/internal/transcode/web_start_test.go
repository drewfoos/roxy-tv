package transcode

import (
	"context"
	"math"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/ffmpeg"
)

// integrationFFmpeg is the ffmpeg of the machine for a test that runs it, or a skip.
func integrationFFmpeg(t *testing.T) *ffmpeg.FFmpeg {
	t.Helper()
	ff, err := ffmpeg.New("", "")
	if err == nil {
		_, err = exec.LookPath(ff.FFprobe)
	}
	if err != nil {
		if os.Getenv("ROXY_REQUIRE_INTEGRATION") != "" {
			t.Fatalf("ROXY_REQUIRE_INTEGRATION is set but ffmpeg is not usable: %v", err)
		}
		t.Skip("needs ffmpeg and ffprobe")
	}
	return ff
}

// firstPacket is the time of the first packet of a stream of the file (ffprobe's stream
// specifier: "v:0", "a:0"), in seconds.
func firstPacket(t *testing.T, ff *ffmpeg.FFmpeg, file, stream string) float64 {
	t.Helper()
	out, err := ff.Probe(context.Background(), "-v", "error", "-select_streams", stream, "-show_entries", "packet=pts_time", "-read_intervals", "%+#1", "-of", "csv=p=0", file)
	if err != nil {
		t.Fatal(err)
	}
	// The first field of the first line: ffprobe 8 ends the line with a comma.
	line := strings.SplitN(string(out), "\n", 2)[0]
	at, err := strconv.ParseFloat(strings.TrimSpace(strings.SplitN(line, ",", 2)[0]), 64)
	if err != nil {
		t.Fatalf("%s of %s: pts %q: %v", stream, file, out, err)
	}
	return at
}

// toFile turns a command that writes to pipe:1 into one that writes [seconds] of it to
// a file.
func toFile(args []string, file string, seconds int) []string {
	out := append([]string{}, args[:len(args)-1]...)
	return append(out, "-t", strconv.Itoa(seconds), "-y", file)
}

// A browser's conversion (web=1) restarts its clock at the start point and the page adds
// the start point back. With the video converted and the audio copied (AAC, Opus: what a
// browser decodes), ffmpeg's seek lands on the keyframe before the start point; the
// decoded video is cut at the start point, but copied audio is not decoded and began at
// the keyframe. The stream's zero was then the keyframe, up to a GOP before the start
// point, and the page's clock (and its subtitles) ran early by that much.
func TestWebConversionStartsAtTheStartPoint(t *testing.T) {
	ff := integrationFFmpeg(t)
	ctx := context.Background()
	dir := t.TempDir()
	in := filepath.Join(dir, "in.mkv")
	// Keyframes every 10 s (240 frames at 24 fps), B-frames on, AAC audio.
	if out, err := exec.Command(ff.FFmpeg, "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=size=160x120:rate=24",
		"-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000", "-t", "80",
		"-c:v", "libx264", "-preset", "veryfast", "-g", "240", "-keyint_min", "240", "-sc_threshold", "0",
		"-c:a", "aac", "-b:a", "96k", "-ac", "2", in).CombinedOutput(); err != nil {
		t.Fatalf("making the video: %v %s", err, out)
	}
	d := NewDetector(ff.FFmpeg, string(Software), "")
	for _, start := range []float64{65, 60, 0} {
		r := Request{Path: in, StartSec: start, MaxHeight: 720, BitrateK: 4000, SrcWidth: 160, SrcHeight: 120,
			Web: true, WebAudio: &WebAudioTrack{Index: 1, Codec: "aac", Channels: 2}}
		args := d.Args(r)
		if !strings.Contains(strings.Join(args, " "), "-c:a copy") {
			t.Fatalf("the test wants the audio copied: %v", args)
		}
		out := filepath.Join(dir, "web.mkv")
		if _, err := ff.Run(ctx, "", toFile(args, out, 8)...); err != nil {
			t.Fatal(err)
		}
		// Near zero, not at it: the encoder's B-frames put the first picture a frame or
		// two after the first packet (the same as in the file itself at its start).
		v, a := firstPacket(t, ff, out, "v:0"), firstPacket(t, ff, out, "a:0")
		if math.Abs(v) > 0.25 {
			t.Errorf("start %v: the picture of the start point is at %.3f in the stream, want 0 (the page adds the start point to the stream's clock)", start, v)
		}
		if math.Abs(a) > 0.25 || math.Abs(a-v) > 0.15 {
			t.Errorf("start %v: the sound begins at %.3f in the stream, the picture at %.3f: want both at 0", start, a, v)
		}
	}
}
