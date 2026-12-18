package transcode

import (
	"context"
	"math"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
)

// A file whose clock does not begin at zero (an MPEG-TS recording, a cut that kept its
// times: here 10 s). The players show it from zero (mpv's rebase-start-time; ffmpeg
// without -copyts does the same), and a start asked for is counted from the file's start.
// The app's conversion kept the file's own clock (-copyts) with no -start_at_zero, so it
// ran the file's start time ahead of direct play: positions saved, skip markers and the
// subtitles of a stream started at 5 s were shown at 15 s.
func TestAConversionKeepsTheClockOfDirectPlay(t *testing.T) {
	ff := integrationFFmpeg(t)
	ctx := context.Background()
	dir := t.TempDir()
	in := filepath.Join(dir, "in.mkv")
	// Keyframes every 10 s of the file's own clock, which begins at 10 s.
	if out, err := exec.Command(ff.FFmpeg, "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=size=160x120:rate=24",
		"-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000", "-t", "40",
		"-c:v", "libx264", "-preset", "veryfast", "-g", "240", "-keyint_min", "240", "-sc_threshold", "0",
		"-c:a", "aac", "-output_ts_offset", "10", in).CombinedOutput(); err != nil {
		t.Fatalf("making the video: %v %s", err, out)
	}
	out, err := ff.Probe(ctx, "-v", "error", "-show_entries", "format=start_time", "-of", "csv=p=0", in)
	if at, perr := strconv.ParseFloat(strings.Trim(strings.TrimSpace(string(out)), ","), 64); err != nil || perr != nil || math.Abs(at-10) > 0.1 {
		t.Fatalf("the file's clock should begin near 10 s: %q %v", out, err)
	}
	d := NewDetector(ff.FFmpeg, string(Software), "")
	args := d.Args(Request{Path: in, StartSec: 5, MaxHeight: 720, BitrateK: 2000, SrcWidth: 160, SrcHeight: 120, Container: "mkv",
		Audio: []AudioTrack{{Codec: "aac", Channels: 1}}})
	conv := filepath.Join(dir, "conversion.mkv")
	// A count of frames, not -t: with the file's clock kept, -t counts from zero.
	if _, err := ff.Run(ctx, "", append(append([]string{}, args[:len(args)-1]...), "-frames:v", "24", "-y", conv)...); err != nil {
		t.Fatal(err)
	}
	if v := firstPacket(t, ff, conv, "v:0"); math.Abs(v-5) > 0.1 {
		t.Errorf("a conversion started at 5 s begins at %.3f on its clock, want 5 (as direct play shows that picture)", v)
	}
	// Where a remux of 25 s begins: the keyframe at 20 s of the shown clock (30 of the file's).
	got, err := ff.Run(ctx, "", RemuxStartArgs(in, 25)...)
	k, ok := ParseRemuxStart(got)
	if err != nil || !ok || k < 19.9 || k > 20.2 {
		t.Errorf("the remux of 25 s begins at %v (%v %v), want the keyframe at 20 s", k, ok, err)
	}
}
