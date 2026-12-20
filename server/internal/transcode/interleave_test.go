package transcode

import (
	"bufio"
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"math"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/ffmpeg"
)

// A film of 40 s at 24 pictures a second, a keyframe every 2 s, with sound and a subtitle
// track that says nothing until 30 s (as a dialogue track before its first line, or a signs
// track for minutes), and an attachment, as an anime episode carries its fonts. It returns
// the file and the times of its subtitle lines.
func filmWithAQuietSubtitleTrack(t *testing.T, ff *ffmpeg.FFmpeg, dir string) (string, []float64) {
	t.Helper()
	lines := []float64{30, 33.5, 36}
	var ass strings.Builder
	ass.WriteString("[Script Info]\nScriptType: v4.00+\nPlayResX: 160\nPlayResY: 120\n\n[V4+ Styles]\n" +
		"Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding\n" +
		"Style: Default,Arial,20,&H00FFFFFF,&H000000FF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,1,0,2,10,10,10,1\n\n[Events]\n" +
		"Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n")
	for i, at := range lines {
		fmt.Fprintf(&ass, "Dialogue: 0,0:00:%05.2f,0:00:%05.2f,Default,,0,0,0,,Line %d\n", at, at+2, i+1)
	}
	subs := filepath.Join(dir, "lines.ass")
	font := filepath.Join(dir, "face.ttf")
	// The attachment is copied as it is, never read: a few bytes that begin as a font.
	if err := os.WriteFile(subs, []byte(ass.String()), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(font, append([]byte{0, 1, 0, 0}, make([]byte, 4096)...), 0o644); err != nil {
		t.Fatal(err)
	}
	in := filepath.Join(dir, "in.mkv")
	if out, err := exec.Command(ff.FFmpeg, "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=size=160x120:rate=24",
		"-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000", "-i", subs, "-t", "40",
		"-map", "0:v", "-map", "1:a", "-map", "2:s",
		"-c:v", "libx264", "-preset", "veryfast", "-g", "48", "-keyint_min", "48", "-sc_threshold", "0",
		"-c:a", "aac", "-b:a", "96k", "-ac", "2", "-c:s", "copy",
		"-attach", font, "-metadata:s:t", "mimetype=font/ttf", "-metadata:s:t", "filename=face.ttf", in).CombinedOutput(); err != nil {
		t.Fatalf("making the film: %v %s", err, out)
	}
	return in, lines
}

// The app's conversion of a film whose subtitle track is quiet where the stream starts:
// its first picture is in the stream while ffmpeg has only eight seconds of the film to
// read. With ffmpeg's own interleaving limit (10 s) the muxer held everything back for the
// quiet track and nothing at all came out of those eight seconds; at every start and far
// seek the player waited for ten seconds of the film to be encoded. And nothing is lost or
// moved for it: the whole conversion holds every subtitle line, each as far from the first
// picture as in the film, and the sound beside the picture.
func TestAQuietSubtitleTrackHoldsNothingBack(t *testing.T) {
	ff := integrationFFmpeg(t)
	dir := t.TempDir()
	in, lines := filmWithAQuietSubtitleTrack(t, ff, dir)
	d := NewDetector(ff.FFmpeg, string(Software), "")
	r := Request{MaxHeight: 480, BitrateK: 1500, SrcWidth: 160, SrcHeight: 120, Container: "matroska", Subtitles: []string{"ass"}}

	// Eight seconds of the film, and the input held open after them (a file read at the
	// speed of a disk is never at its end: the muxer's wait is what is looked at).
	cut := packetPosAfter(t, ff, in, 8)
	data, err := os.ReadFile(in)
	if err != nil {
		t.Fatal(err)
	}
	r.Path = "pipe:0"
	ctx, cancel := context.WithTimeout(context.Background(), 60*time.Second)
	defer cancel()
	cmd := exec.CommandContext(ctx, ff.FFmpeg, d.Args(r)...)
	stdin, err := cmd.StdinPipe()
	if err != nil {
		t.Fatal(err)
	}
	stdout, err := cmd.StdoutPipe()
	if err != nil {
		t.Fatal(err)
	}
	var stderr strings.Builder
	cmd.Stderr = &stderr
	if err := cmd.Start(); err != nil {
		t.Fatal(err)
	}
	defer func() { _ = cmd.Process.Kill(); _ = cmd.Wait() }()
	go func() { _, _ = stdin.Write(data[:cut]) }() // and never closed while the test looks
	got := make(chan error, 1)
	go func() { got <- firstPicture(bufio.NewReader(stdout)) }() // the picture is track 1 (mapped first)
	select {
	case err := <-got:
		if err != nil {
			t.Fatalf("reading the stream: %v (ffmpeg: %s)", err, stderr.String())
		}
	case <-time.After(15 * time.Second):
		t.Fatalf("no picture in the stream while 8 s of the film were in: the muxer waits for the quiet subtitle track (ffmpeg: %s)", stderr.String())
	}

	// The whole conversion, to a file: every line, at its own time; the picture and the
	// sound from the start, on the file's clock.
	r.Path = in
	out := filepath.Join(dir, "out.mkv")
	args := d.Args(r)
	if _, err := ff.Run(context.Background(), "", append(append([]string{}, args[:len(args)-1]...), "-y", out)...); err != nil {
		t.Fatal(err)
	}
	// Both clocks begin at the file's start (-start_at_zero), so times are compared as far
	// from the first picture.
	at, was := subtitleTimes(t, ff, out), subtitleTimes(t, ff, in)
	if len(was) != len(lines) || len(at) != len(was) {
		t.Fatalf("the conversion has %d subtitle lines, the film %d (%d written): %v %v", len(at), len(was), len(lines), at, was)
	}
	v, v0 := packetTimes(t, ff, out, "v:0", 3)[0], packetTimes(t, ff, in, "v:0", 3)[0]
	for i := range was {
		if math.Abs((at[i]-v)-(was[i]-v0)) > 0.0015 {
			t.Errorf("line %d is %.3f s after the first picture in the conversion, %.3f s in the film", i+1, at[i]-v, was[i]-v0)
		}
	}
	// The sound is converted (480p: stereo AAC): its first packet may be the encoder's
	// lead-in, one packet (21 ms) before the film's.
	if a, a0 := packetTimes(t, ff, out, "a:0", 3)[0], packetTimes(t, ff, in, "a:0", 3)[0]; (a-v)-(a0-v0) > 0.0015 || (a-v)-(a0-v0) < -0.023 {
		t.Errorf("the sound begins %.3f s from the first picture in the conversion, %.3f s in the film", a-v, a0-v0)
	}
}

// A conversion for a player that has the fonts apart carries no attachment; one for a
// player that does not ask carries the file's, as before.
func TestAConversionWithItsFontsApartHasNoAttachments(t *testing.T) {
	ff := integrationFFmpeg(t)
	dir := t.TempDir()
	in, _ := filmWithAQuietSubtitleTrack(t, ff, dir)
	d := NewDetector(ff.FFmpeg, string(Software), "")
	for _, apart := range []bool{false, true} {
		r := Request{Path: in, StartSec: 20, MaxHeight: 480, BitrateK: 1500, SrcWidth: 160, SrcHeight: 120, Container: "matroska", Subtitles: []string{"ass"}, FontsApart: apart}
		out := filepath.Join(dir, "out.mkv")
		args := d.Args(r) // written whole: with the file's clock an output's -t counts from zero
		if _, err := ff.Run(context.Background(), "", append(append([]string{}, args[:len(args)-1]...), "-y", out)...); err != nil {
			t.Fatal(err)
		}
		probed, err := ff.Probe(context.Background(), "-v", "error", "-show_entries", "stream=codec_type", "-of", "csv=p=0", out)
		if err != nil {
			t.Fatal(err)
		}
		kinds := strings.Fields(strings.ReplaceAll(string(probed), ",", " "))
		attached := strings.Count(" "+strings.Join(kinds, " ")+" ", " attachment ")
		if want := map[bool]int{false: 1, true: 0}[apart]; attached != want {
			t.Errorf("fonts apart %v: %d attachments in the conversion, want %d (streams %v)", apart, attached, want, kinds)
		}
		if !strings.Contains(string(probed), "subtitle") {
			t.Errorf("fonts apart %v: the subtitle track must stay: %v", apart, kinds)
		}
	}
}

// subtitleTimes is the times of every packet of the file's first subtitle track, in seconds.
func subtitleTimes(t *testing.T, ff *ffmpeg.FFmpeg, file string) []float64 {
	t.Helper()
	out, err := ff.Probe(context.Background(), "-v", "error", "-select_streams", "s:0", "-show_entries", "packet=pts_time", "-of", "csv=p=0", file)
	if err != nil {
		t.Fatal(err)
	}
	var at []float64
	for _, line := range strings.Split(strings.TrimSpace(string(out)), "\n") {
		if line = strings.Trim(strings.TrimSpace(line), ","); line == "" {
			continue
		}
		v, err := strconv.ParseFloat(line, 64)
		if err != nil {
			t.Fatalf("subtitle times of %s: %q: %v", filepath.Base(file), out, err)
		}
		at = append(at, v)
	}
	return at
}

// packetPosAfter is the byte position in the file of its first picture at or after at
// seconds.
func packetPosAfter(t *testing.T, ff *ffmpeg.FFmpeg, file string, at float64) int {
	t.Helper()
	out, err := ff.Probe(context.Background(), "-v", "error", "-select_streams", "v:0", "-show_entries", "packet=pts_time,pos", "-of", "csv=p=0", file)
	if err != nil {
		t.Fatal(err)
	}
	for _, line := range strings.Split(strings.TrimSpace(string(out)), "\n") {
		f := strings.Split(strings.TrimSpace(line), ",")
		if len(f) < 2 {
			continue
		}
		pts, err1 := strconv.ParseFloat(f[0], 64)
		pos, err2 := strconv.Atoi(f[1])
		if err1 == nil && err2 == nil && pts >= at {
			return pos
		}
	}
	t.Fatalf("no picture after %.1f s in %s", at, file)
	return 0
}

// firstPicture reads a Matroska stream up to the first Cluster that holds a block of track
// 1. Enough of EBML for what ffmpeg writes to a pipe: the header, a Segment of unknown size,
// and its children, each with its size.
func firstPicture(r *bufio.Reader) error {
	const (
		segmentID = 0x18538067
		clusterID = 0x1F43B675
		simpleID  = 0xA3
		groupID   = 0xA0
		blockID   = 0xA1
	)
	for {
		id, err := ebmlID(r)
		if err != nil {
			return err
		}
		size, known, err := ebmlSize(r)
		if err != nil {
			return err
		}
		switch {
		case id == segmentID:
			continue // into it
		case id != clusterID:
			if !known {
				return fmt.Errorf("element %x of unknown size", id)
			}
			if _, err := io.CopyN(io.Discard, r, size); err != nil {
				return err
			}
			continue
		case !known:
			return errors.New("a Cluster of unknown size")
		}
		body := make([]byte, size)
		if _, err := io.ReadFull(r, body); err != nil {
			return err
		}
		tracks := map[uint64]bool{}
		var walk func(b []byte) error
		walk = func(b []byte) error {
			br := bufio.NewReader(bytes.NewReader(b))
			for {
				id, err := ebmlID(br)
				if err == io.EOF {
					return nil
				}
				if err != nil {
					return err
				}
				size, _, err := ebmlSize(br)
				if err != nil {
					return err
				}
				child := make([]byte, size)
				if _, err := io.ReadFull(br, child); err != nil {
					return err
				}
				switch id {
				case groupID:
					if err := walk(child); err != nil {
						return err
					}
				case simpleID, blockID:
					n, _, err := ebmlSize(bufio.NewReader(bytes.NewReader(child)))
					if err != nil {
						return err
					}
					tracks[uint64(n)] = true
				}
			}
		}
		if err := walk(body); err != nil {
			return err
		}
		if tracks[1] {
			return nil
		}
	}
}

// ebmlID reads an element ID, its length marker kept.
func ebmlID(r *bufio.Reader) (uint32, error) {
	b, err := r.ReadByte()
	if err != nil {
		return 0, err
	}
	n := 1
	for m := byte(0x80); n <= 4 && b&m == 0; m >>= 1 {
		n++
	}
	if n > 4 {
		return 0, fmt.Errorf("bad element ID %x", b)
	}
	id := uint32(b)
	for i := 1; i < n; i++ {
		c, err := r.ReadByte()
		if err != nil {
			return 0, err
		}
		id = id<<8 | uint32(c)
	}
	return id, nil
}

// ebmlSize reads a size (a number with its length marker taken out); known is false for
// the "unknown" size.
func ebmlSize(r *bufio.Reader) (int64, bool, error) {
	b, err := r.ReadByte()
	if err != nil {
		return 0, false, err
	}
	n := 1
	m := byte(0x80)
	for ; n <= 8 && b&m == 0; m >>= 1 {
		n++
	}
	if n > 8 {
		return 0, false, errors.New("bad size")
	}
	v := int64(b & (m - 1))
	all := v == int64(m-1)
	for i := 1; i < n; i++ {
		c, err := r.ReadByte()
		if err != nil {
			return 0, false, err
		}
		all = all && c == 0xFF
		v = v<<8 | int64(c)
	}
	return v, !all, nil
}

// The app's conversion keeps the file's clock (-copyts, from the file's start): its first
// picture is at the time it has in the film, from the start and from points on a picture
// and between two. The encoder counted time in whole frames from zero, so a picture a part
// of a frame off that grid was moved to the frame before or after it, up to half a frame
// off its sound and its subtitles (the browser's conversion had the same and was mended
// the same way: TestAWebConversionKeepsTheFilesTimesFromItsStartPoint).
func TestTheAppsConversionKeepsEachPictureAtItsOwnTime(t *testing.T) {
	ff := integrationFFmpeg(t)
	dir := t.TempDir()
	f := filmWithBFrames(t, ff, dir)
	d := NewDetector(ff.FFmpeg, string(Software), "")
	out := filepath.Join(dir, "app.mkv")
	for _, start := range []float64{0, 30.03, 61.3, 65} {
		// 480p: every sound track converted (to AAC); 720p: the AAC track copied.
		for _, height := range []int{480, 720} {
			r := Request{Path: f.path, StartSec: start, MaxHeight: height, BitrateK: map[int]int{480: 1500, 720: 4000}[height], SrcWidth: 160, SrcHeight: 120,
				Container: "matroska", Audio: []AudioTrack{{Codec: "ac3", Channels: 2}, {Codec: "aac", Channels: 2}}}
			// Written whole: with the file's clock an output's -t counts from zero.
			args := d.Args(r)
			if _, err := ff.Run(context.Background(), "", append(append([]string{}, args[:len(args)-1]...), "-y", out)...); err != nil {
				t.Fatalf("from %v at %dp: %v", start, height, err)
			}
			want := f.pictureAfter(start)
			if v := packetTimes(t, ff, out, "v:0", 12)[0]; math.Abs(v-want) > 0.0015 {
				t.Errorf("from %v at %dp: the first picture (%.3f s from the film's start) is at %.3f s in the stream", start, height, want, v)
			}
		}
	}
}

// The app's conversion carries sparse tracks (subtitles), and ffmpeg's muxer holds back what
// it has until every track has a packet or what it holds spans max_interleave_delta (10 s
// by default): the first picture of a stream started where a subtitle track was quiet came
// only after ten seconds of the film were encoded. The limit is 1 s for the app's
// conversion; the web's (no subtitles) keep ffmpeg's own.
// TestAQuietSubtitleTrackHoldsNothingBack runs it with ffmpeg.
func TestAConversionWithSubtitlesDoesNotWaitForThem(t *testing.T) {
	d := NewDetector("ffmpeg", string(Software), "")
	for _, apart := range []bool{false, true} {
		app := strings.Join(d.Args(Request{Path: "/m/a.mkv", MaxHeight: 720, BitrateK: 4000, SrcHeight: 1080, Container: "matroska", Subtitles: []string{"ass"}, FontsApart: apart}), " ")
		if !strings.Contains(app, "-max_interleave_delta 1000000 ") {
			t.Errorf("the app's conversion (fonts apart %v) must not wait 10 s for a quiet subtitle track: %s", apart, app)
		}
		if i, j := strings.Index(app, "-max_interleave_delta"), strings.Index(app, "-f matroska pipe:1"); i < 0 || j < i {
			t.Errorf("max_interleave_delta is an option of the output: it goes before it: %s", app)
		}
	}
	for _, mp4 := range []bool{false, true} {
		web := strings.Join(d.Args(Request{Path: "/m/a.mkv", MaxHeight: 720, BitrateK: 4000, SrcHeight: 1080, Web: true, MP4: mp4, WebAudio: &WebAudioTrack{Index: 1, Codec: "aac", Channels: 2}}), " ")
		if strings.Contains(web, "max_interleave_delta") {
			t.Errorf("a web stream (mp4 %v) carries no subtitles and keeps ffmpeg's interleaving: %s", mp4, web)
		}
	}
	remux := strings.Join(RemuxArgs(RemuxRequest{Path: "/m/a.mkv", AudioIndex: 1, Codec: "aac", Channels: 2, VideoCodec: "h264"}), " ")
	if strings.Contains(remux, "max_interleave_delta") {
		t.Errorf("a remux carries no subtitles and keeps ffmpeg's interleaving: %s", remux)
	}
}
