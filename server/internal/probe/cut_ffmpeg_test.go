package probe

import (
	"context"
	"encoding/json"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"testing"
	"time"
)

// A file cut short (55% of its bytes) says so, and how far it plays: within a second of
// the last picture ffmpeg reads of it. The same file whole says nothing.
func TestACutFileSaysItIsCut(t *testing.T) {
	ff := needFFmpeg(t)
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Minute)
	defer cancel()
	dir := t.TempDir()
	for _, c := range []struct {
		name string
		args []string
	}{
		{"film.mkv", nil},
		{"film.mp4", []string{"-movflags", "+faststart"}},
	} {
		whole := filepath.Join(dir, "whole-"+c.name)
		args := append([]string{"-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=s=160x90:r=24:d=60", "-f", "lavfi", "-i", "sine=d=60",
			"-c:v", "libx264", "-preset", "ultrafast", "-g", "24", "-c:a", "aac", "-b:a", "64k"}, c.args...)
		if out, err := exec.CommandContext(ctx, ff.FFmpeg, append(args, whole)...).CombinedOutput(); err != nil {
			t.Fatalf("making %s: %v: %s", c.name, err, out)
		}
		b, err := os.ReadFile(whole)
		if err != nil {
			t.Fatal(err)
		}
		cut := filepath.Join(dir, "cut-"+c.name)
		if err := os.WriteFile(cut, b[:len(b)*55/100], 0o644); err != nil {
			t.Fatal(err)
		}
		res, err := File(ctx, ff, whole)
		if err != nil {
			t.Fatal(err)
		}
		if res.Incomplete || res.PlayableMs != 0 {
			t.Errorf("%s whole: incomplete %v, plays %d ms", c.name, res.Incomplete, res.PlayableMs)
		}
		res, err = File(ctx, ff, cut)
		if err != nil {
			t.Fatal(err)
		}
		want := lastPictureMs(t, ff.FFprobe, cut)
		if !res.Incomplete || res.PlayableMs < want-1000 || res.PlayableMs > want+1000 || res.DurationMs < 59000 {
			t.Errorf("%s cut: incomplete %v, plays %d ms (its last picture is at %d ms), header %d ms", c.name, res.Incomplete, res.PlayableMs, want, res.DurationMs)
		}
	}
}

// lastPictureMs is the time of the last video packet ffprobe reads of a file, read through.
func lastPictureMs(t *testing.T, ffprobe, path string) int64 {
	t.Helper()
	out, _ := exec.Command(ffprobe, "-v", "quiet", "-print_format", "json", "-select_streams", "V:0", "-show_entries", "packet=pts_time", "-i", path).Output()
	var raw struct {
		Packets []struct {
			PTS string `json:"pts_time"`
		} `json:"packets"`
	}
	if err := json.Unmarshal(out, &raw); err != nil || len(raw.Packets) == 0 {
		t.Fatalf("reading %s's packets: %v", path, err)
	}
	last := 0.0
	for _, p := range raw.Packets {
		if v, err := strconv.ParseFloat(p.PTS, 64); err == nil && v > last {
			last = v
		}
	}
	return int64(last * 1000)
}
