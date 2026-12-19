package probe

import (
	"context"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/safefs"
)

// The real ffmpeg writes every text track of a file in one run, each output its own track
// in its own format: an ASS track stays ASS byte for byte beside SubRip ones.
func TestTextTracksCopiedTogetherByRealFFmpeg(t *testing.T) {
	ff := needFFmpeg(t)
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Minute)
	defer cancel()
	dir := t.TempDir()
	ass := "[Script Info]\nScriptType: v4.00+\nPlayResX: 640\nPlayResY: 360\n\n[V4+ Styles]\n" +
		"Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding\n" +
		"Style: Default,Arial,20,&H00FFFFFF,&H000000FF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,2,0,2,10,10,10,1\n\n[Events]\n" +
		"Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n" +
		"Dialogue: 0,0:00:00.50,0:00:01.50,Default,,0,0,0,,{\\i1}A styled line{\\i0}\n"
	files := map[string]string{
		"a.ass":  ass,
		"en.srt": "1\n00:00:00,500 --> 00:00:01,500\nAn English line\n",
		"fr.srt": "1\n00:00:00,500 --> 00:00:01,500\nUne ligne en français\n",
	}
	for name, body := range files {
		if err := os.WriteFile(filepath.Join(dir, name), []byte(body), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	film := filepath.Join(dir, "film.mkv")
	mk := exec.CommandContext(ctx, ff.FFmpeg, "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=s=160x90:d=2:r=10",
		"-i", filepath.Join(dir, "a.ass"), "-i", filepath.Join(dir, "en.srt"), "-i", filepath.Join(dir, "fr.srt"),
		"-map", "0:v", "-map", "1:s", "-map", "2:s", "-map", "3:s", "-c:v", "mpeg4", "-c:s:0", "copy", "-c:s:1", "srt", "-c:s:2", "srt", film)
	if out, err := mk.CombinedOutput(); err != nil {
		t.Fatalf("making the film: %v: %s", err, out)
	}
	safefs.Init(filepath.Join(dir, "config"))
	cache := filepath.Join(dir, "config", "cache", "subtitles", "src")
	tracks := []TextTrack{{Index: 1, Codec: "ass", Dst: filepath.Join(cache, "1.ass")}, {Index: 2, Codec: "subrip", Dst: filepath.Join(cache, "2.srt")}, {Index: 3, Codec: "subrip", Dst: filepath.Join(cache, "3.srt")}}
	for i, err := range EnsureTextSubtitles(ctx, ff, film, tracks) {
		if err != nil {
			t.Fatalf("track %d: %v", tracks[i].Index, err)
		}
	}
	want := map[int]string{1: "{\\i1}A styled line{\\i0}", 2: "An English line", 3: "Une ligne en français"}
	for _, tr := range tracks {
		b, err := os.ReadFile(tr.Dst)
		if err != nil || !strings.Contains(string(b), want[tr.Index]) {
			t.Errorf("track %d: %q, %v", tr.Index, b, err)
		}
	}
	if b, _ := os.ReadFile(tracks[0].Dst); !strings.HasPrefix(string(b), "[Script Info]") {
		t.Errorf("the ASS track did not stay ASS: %q", b)
	}
}
