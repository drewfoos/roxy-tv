package transcode

import (
	"context"
	"encoding/binary"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/ffmpeg"
)

// coverFirstMP4 writes a 160x120 MP4 (three seconds, H.264 and AAC) with a 400x400 cover
// picture that ffmpeg lists FIRST: the cover's box is put ahead of the tracks in the
// file's header, as other tools than ffmpeg write it. Stream 0 is then the cover
// (attached_pic), stream 1 the video.
func coverFirstMP4(t *testing.T, ff *ffmpeg.FFmpeg, dir string) string {
	t.Helper()
	video, cover, made := filepath.Join(dir, "video.mp4"), filepath.Join(dir, "cover.png"), filepath.Join(dir, "made.mp4")
	for _, args := range [][]string{
		{"-f", "lavfi", "-i", "testsrc2=s=160x120:r=24:d=3", "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000:d=3",
			"-c:v", "libx264", "-preset", "ultrafast", "-c:a", "aac", video},
		{"-f", "lavfi", "-i", "color=red:s=400x400", "-frames:v", "1", cover},
		{"-i", video, "-i", cover, "-map", "0", "-map", "1", "-c", "copy", "-disposition:v:1", "attached_pic", made},
	} {
		if out, err := exec.Command(ff.FFmpeg, append([]string{"-v", "error", "-y"}, args...)...).CombinedOutput(); err != nil {
			t.Fatalf("making the video: %v %s", err, out)
		}
	}
	b, err := os.ReadFile(made)
	if err != nil {
		t.Fatal(err)
	}
	type box struct {
		kind       string
		start, end int
	}
	boxes := func(from, to int) []box {
		var out []box
		for at := from; at+8 <= to; {
			size := int(binary.BigEndian.Uint32(b[at:]))
			if size < 8 || at+size > to {
				t.Fatalf("box at %d: size %d", at, size)
			}
			out = append(out, box{string(b[at+4 : at+8]), at, at + size})
			at += size
		}
		return out
	}
	moved := false
	for _, top := range boxes(0, len(b)) {
		if top.kind != "moov" {
			continue
		}
		// mvhd, then udta (the cover is in it), then the tracks: the same bytes in another
		// order, the same length, so the offsets into the data that follows stay right.
		var head, udta, rest []byte
		for _, c := range boxes(top.start+8, top.end) {
			switch c.kind {
			case "mvhd":
				head = append(head, b[c.start:c.end]...)
			case "udta":
				udta = append(udta, b[c.start:c.end]...)
			default:
				rest = append(rest, b[c.start:c.end]...)
			}
		}
		if len(udta) == 0 {
			t.Fatal("ffmpeg wrote no udta box for the cover")
		}
		copy(b[top.start+8:top.end], append(append(head, udta...), rest...))
		moved = true
	}
	if !moved {
		t.Fatal("no moov box")
	}
	path := filepath.Join(dir, "cover-first.mp4")
	if err := os.WriteFile(path, b, 0o644); err != nil {
		t.Fatal(err)
	}
	out, err := ff.Probe(context.Background(), "-v", "error", "-show_entries", "stream=index,codec_type,width:stream_disposition=attached_pic", "-of", "csv=p=0", path)
	if got := strings.Fields(string(out)); err != nil || len(got) != 3 || !strings.HasPrefix(got[0], "0,video,400,1") || !strings.HasPrefix(got[1], "1,video,160,0") {
		t.Fatalf("want the cover as stream 0 and the video as stream 1: %q %v", out, err)
	}
	return path
}

// videoSize is the first video stream of a file, as "WxH".
func videoSize(t *testing.T, ff *ffmpeg.FFmpeg, file string) string {
	t.Helper()
	out, err := ff.Probe(context.Background(), "-v", "error", "-select_streams", "v:0", "-show_entries", "stream=width,height", "-of", "csv=p=0:s=x", file)
	if err != nil {
		t.Fatal(err)
	}
	return strings.TrimRight(strings.TrimSpace(string(out)), "x")
}

// "The first video" is the first that is not a cover picture: the probe leaves covers
// out (attached_pic), and so must the conversions and the remux. They asked for 0:v:0,
// which counts the cover, and a file whose cover is listed before its video was
// converted as a still of its cover.
func TestAConversionIsOfTheVideoNotItsCover(t *testing.T) {
	ff := integrationFFmpeg(t)
	ctx := context.Background()
	dir := t.TempDir()
	in := coverFirstMP4(t, ff, dir)
	d := NewDetector(ff.FFmpeg, string(Software), "")
	for name, args := range map[string][]string{
		"conversion": d.Args(Request{Path: in, MaxHeight: 720, BitrateK: 2000, SrcWidth: 160, SrcHeight: 120, Container: "mp4"}),
		"web":        d.Args(Request{Path: in, MaxHeight: 720, BitrateK: 2000, SrcWidth: 160, SrcHeight: 120, Container: "mp4", Web: true}),
		"remux":      RemuxArgs(RemuxRequest{Path: in, AudioIndex: -1, Codec: "aac", Channels: 1}),
	} {
		out := filepath.Join(dir, name+".mkv")
		if _, err := ff.Run(ctx, "", toFile(args, out, 2)...); err != nil {
			t.Fatalf("%s: %v", name, err)
		}
		if got := videoSize(t, ff, out); got != "160x120" {
			t.Errorf("%s: the stream's picture is %s, want the video's 160x120 (not the 400x400 cover)", name, got)
		}
	}
	// Where the remux of a start begins is asked of the same stream.
	if got := strings.Join(RemuxStartArgs(in, 1), " "); !strings.Contains(got, "-map 0:V:0") {
		t.Errorf("remux start: %s", got)
	}
}
