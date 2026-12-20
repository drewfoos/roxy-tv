package transcode

import (
	"context"
	"math"
	"os/exec"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/ffmpeg"
)

// A browser's stream and the page's clock: the page takes a stream's zero for the start
// point it asked for (a conversion), for 0 (a remux from the start) or for what
// /remux/start says (a remux from a point), and shows a picture at zero + its time in the
// stream. So the picture of file time t must be at t - zero in the stream, and the sound
// with it.

// A film is a made-up film and where this ffmpeg takes it to begin. ffmpeg counts a file's
// time from its start (what -ss counts from, and what the players show as zero), and
// its versions do not agree where a Matroska file starts: at 0 to ffmpeg 6 and later, at
// its first packet to ffmpeg 5 (the lead-in an encoder puts before the sound: 21 ms
// before 0 here). The tests count as the ffmpeg they run does.
type film struct {
	path  string
	start float64
}

// filmWithBFrames is a film at 24000/1001 pictures a second with B-frames and a keyframe
// every 10 s (as the library's files are: 2,851 of 2,915 have B-frames), with two sound
// tracks: AC-3 (index 1: a browser plays none, it becomes AAC) and AAC (index 2: copied).
func filmWithBFrames(t *testing.T, ff *ffmpeg.FFmpeg, dir string) film {
	t.Helper()
	in := filepath.Join(dir, "in.mkv")
	if out, err := exec.Command(ff.FFmpeg, "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=size=160x120:rate=24000/1001",
		"-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000", "-t", "80",
		"-map", "0:v", "-map", "1:a", "-map", "1:a",
		"-c:v", "libx264", "-preset", "veryfast", "-bf", "3", "-g", "240", "-keyint_min", "240", "-sc_threshold", "0",
		"-c:a:0", "ac3", "-b:a:0", "96k", "-c:a:1", "aac", "-b:a:1", "96k", "-ac", "2",
		// Its own times as they are: the first picture at 0, whatever lead-in the sound has.
		"-avoid_negative_ts", "disabled", in).CombinedOutput(); err != nil {
		t.Fatalf("making the film: %v %s", err, out)
	}
	if v := packetTimes(t, ff, in, "v:0", 12)[0]; v != 0 {
		t.Fatalf("the film's first picture is at %.3f, want 0", v)
	}
	out, err := ff.Probe(context.Background(), "-v", "error", "-show_entries", "format=start_time", "-of", "csv=p=0", in)
	start, perr := strconv.ParseFloat(strings.Trim(strings.TrimSpace(string(out)), ","), 64)
	if err != nil || perr != nil || start > 0 || start < -0.03 {
		t.Fatalf("where the film begins: %q %v %v", out, err, perr)
	}
	return film{path: in, start: start}
}

// pictureAfter is the time, on the film's clock (from its start), of the first picture at
// or after at: its pictures are written at n * 1001/24000 s, to the millisecond.
func (f film) pictureAfter(at float64) float64 {
	n := math.Ceil((at+f.start)*24000/1001 - 1e-6)
	return math.Round(n*1001/24)/1000 - f.start + 0 // (+ 0: never "-0")
}

// packetTimes is the first n packets' presentation times of a stream of the file, in
// seconds, lowest first (packets come in decode order).
func packetTimes(t *testing.T, ff *ffmpeg.FFmpeg, file, stream string, n int) []float64 {
	t.Helper()
	out, err := ff.Probe(context.Background(), "-v", "error", "-select_streams", stream, "-show_entries", "packet=pts_time", "-read_intervals", "%+#"+strconv.Itoa(n), "-of", "csv=p=0", file)
	if err != nil {
		t.Fatal(err)
	}
	var at []float64
	for _, line := range strings.Split(strings.TrimSpace(string(out)), "\n") {
		v, err := strconv.ParseFloat(strings.TrimSpace(strings.SplitN(line, ",", 2)[0]), 64)
		if err != nil {
			t.Fatalf("%s of %s: %q: %v", stream, filepath.Base(file), out, err)
		}
		at = append(at, v)
	}
	sort.Float64s(at)
	return at
}

// A conversion for a browser, from the start and from points that lie on a picture and
// between two: the first picture is in the stream at its own time in the file less the
// start point, and the sound of the start point at zero. It was two frames later (the
// stream shifted until its first decode time was zero: 0.083 s with B-frames), and on a
// whole frame from the start point whatever its own time was.
func TestAWebConversionKeepsTheFilesTimesFromItsStartPoint(t *testing.T) {
	ff := integrationFFmpeg(t)
	ctx := context.Background()
	dir := t.TempDir()
	f := filmWithBFrames(t, ff, dir)
	d := NewDetector(ff.FFmpeg, string(Software), "")
	for _, mp4 := range []bool{false, true} {
		for _, sound := range []WebAudioTrack{{Index: 1, Codec: "ac3", Channels: 2}, {Index: 2, Codec: "aac", Channels: 2}} {
			// 0; 30.03 is the 720th picture's own time; 61.3 lies 11 ms before a picture and
			// 65.0 lies 23 ms before one (more than half a frame after the one before).
			for _, start := range []float64{0, 30.03, 61.3, 65} {
				name := map[bool]string{false: "matroska", true: "mp4"}[mp4] + ", " + sound.Codec + ", from " + strconv.FormatFloat(start, 'f', -1, 64)
				r := Request{Path: f.path, StartSec: start, MaxHeight: 720, BitrateK: 4000, SrcWidth: 160, SrcHeight: 120, Web: true, WebAudio: &sound, MP4: mp4}
				args := d.Args(r)
				if copied := strings.Contains(strings.Join(args, " "), "-c:a copy"); copied != (sound.Codec == "aac") {
					t.Fatalf("%s: the test wants AC-3 converted and AAC copied: %v", name, args)
				}
				out := filepath.Join(dir, "web."+map[bool]string{false: "mkv", true: "mp4"}[mp4])
				if _, err := ff.Run(ctx, "", toFile(args, out, 6)...); err != nil {
					t.Fatalf("%s: %v", name, err)
				}
				want := f.pictureAfter(start) - start
				if v := packetTimes(t, ff, out, "v:0", 12)[0]; math.Abs(v-want) > 0.0015 {
					t.Errorf("%s: the first picture (%.3f s in the file) is at %.3f in the stream, want %.3f: the page shows it as %.3f s", name, f.pictureAfter(start), v, want, start+v)
				}
				a := packetTimes(t, ff, out, "a:0", 3)
				if sound.Codec == "aac" {
					// Copied: its packets are the file's (21 ms each), the first one at or after
					// the start point.
					if a[0] < -0.0015 || a[0] > 0.023 {
						t.Errorf("%s: the copied sound begins at %.3f in the stream, want its first packet at or after the start point", name, a[0])
					}
				} else if late := map[bool]float64{true: 0.023, false: 0.0015}[start == 0]; a[1] < -0.0015 || a[1] > late || a[0] > a[1]-0.015 {
					// Converted: the encoder's own lead-in packet, then the sound of the start point
					// at zero (cut there to the sample). From the start nothing is cut: the sound
					// begins where the file's does, which is zero or, to an ffmpeg that takes the
					// file to begin at its sound's lead-in, a little after.
					t.Errorf("%s: the sound's packets are at %.3f and %.3f in the stream, want the start point's at 0 after the encoder's lead-in", name, a[0], a[1])
				}
			}
		}
	}
}

// A remux for a browser from the start: the first picture is at the time it has in the
// file (the page asks nothing for a start at 0 and takes zero for 0). It was shifted two
// frames with B-frames. From a point the stream begins at the keyframe before it, shifted
// to zero, and RemuxStartArgs says where that is: the first picture's time in the stream
// plus that answer is its time in the file.
func TestARemuxKeepsTheFilesTimes(t *testing.T) {
	ff := integrationFFmpeg(t)
	ctx := context.Background()
	dir := t.TempDir()
	f := filmWithBFrames(t, ff, dir)
	in, first := f.path, f.pictureAfter(0)
	for _, mp4 := range []bool{false, true} {
		for _, sound := range []RemuxRequest{{AudioIndex: 1, Codec: "ac3", Channels: 2}, {AudioIndex: 2, Codec: "aac", Channels: 2}} {
			name := map[bool]string{false: "matroska", true: "mp4"}[mp4] + ", " + sound.Codec
			out := filepath.Join(dir, "remux."+map[bool]string{false: "mkv", true: "mp4"}[mp4])
			r := sound
			r.Path, r.MP4, r.VideoCodec = in, mp4, "h264"
			if _, err := ff.Run(ctx, "", toFile(RemuxArgs(r), out, 6)...); err != nil {
				t.Fatalf("%s: %v", name, err)
			}
			if v := packetTimes(t, ff, out, "v:0", 12)[0]; math.Abs(v-first) > 0.0015 {
				t.Errorf("%s from the start: the first picture is at %.3f in the stream and at %.3f in the file: the page shows it %.0f ms off", name, v, first, (v-first)*1000)
			}
			if a := packetTimes(t, ff, out, "a:0", 3); a[0] > 0.0015 || a[1] < -0.0015 || a[1] > 0.035 {
				t.Errorf("%s from the start: the sound's first packets are at %.3f and %.3f in the stream, want it from zero", name, a[0], a[1])
			}
			// From 25 s: the keyframe at 20.02 s (the 480th picture).
			r.StartSec = 25
			if _, err := ff.Run(ctx, "", toFile(RemuxArgs(r), out, 6)...); err != nil {
				t.Fatalf("%s from 25: %v", name, err)
			}
			answer, err := ff.Run(ctx, "", RemuxStartArgs(in, 25)...)
			zero, ok := ParseRemuxStart(answer)
			if err != nil || !ok {
				t.Fatalf("%s: the remux's zero: %v %v", name, ok, err)
			}
			if v := packetTimes(t, ff, out, "v:0", 12)[0]; math.Abs(zero+v-f.pictureAfter(20)) > 0.0015 {
				t.Errorf("%s from 25 s: the keyframe (%.3f s in the file) is at %.3f in the stream and the zero is %.3f: the page shows it as %.3f s", name, f.pictureAfter(20), v, zero, zero+v)
			}
			// Converted sound begins at the start point (25 s less the zero into the stream);
			// copied sound comes with the video, from the keyframe on, at its own times.
			a := packetTimes(t, ff, out, "a:0", 3)
			if at := zero + a[1]; (sound.Codec == "ac3" && math.Abs(at-25) > 0.03) || at < f.pictureAfter(20)-0.2 || at > 25.03 {
				t.Errorf("%s from 25 s: the sound's second packet is at %.3f in the stream (%.3f s as the page counts)", name, a[1], at)
			}
		}
	}
}
