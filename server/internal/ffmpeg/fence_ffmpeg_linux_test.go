package ffmpeg

import (
	"context"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

// The real ffmpeg inside the fence: it does its work (reads a film, says what is in it,
// converts it into the cache), and the script that had it read another file is stopped
// by the kernel even with nothing said about formats, where without the fence that same
// command draws the file.
func TestRealFFmpegInsideTheFence(t *testing.T) {
	ff, err := New("", "")
	if err != nil {
		if os.Getenv("ROXY_REQUIRE_INTEGRATION") != "" {
			t.Fatalf("ROXY_REQUIRE_INTEGRATION is set but ffmpeg is not usable: %v", err)
		}
		t.Skip("needs ffmpeg")
	}
	media, cache, data, _ := needFence(t)
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Minute)
	defer cancel()
	film := filepath.Join(media, "film.mkv")
	if out, err := exec.Command(ff.FFmpeg, "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=size=160x120:rate=24:duration=2",
		"-f", "lavfi", "-i", "sine=frequency=440:duration=2", "-c:v", "mpeg4", "-c:a", "aac", film).CombinedOutput(); err != nil {
		t.Fatalf("making a film: %v: %s", err, out)
	}
	secret := filepath.Join(data, "keys.env")
	write(t, secret, "API_KEY=the-secret-outside-the-library\n")
	script := filepath.Join(media, "script.mkv")
	write(t, script, "ffconcat version 1.0\nfile data.nfo\n")
	if err := os.Symlink(secret, filepath.Join(media, "data.nfo")); err != nil {
		t.Fatal(err)
	}
	self, _ := os.Executable()

	// Up, with ffmpeg itself as the proof (what the server does at its start).
	DisableFence()
	state, err := SetFence(FenceRequire, Fence{Helper: self, Data: data, Cache: cache, Roots: func() []string { return []string{media} }}, ff.FFmpeg)
	if err != nil || !state.Up || state.Landlock < 1 {
		t.Fatalf("the fence did not go up around the real ffmpeg: %+v %v", state, err)
	}
	if state.Syscalls != syscallLayer() {
		t.Fatalf("the system-call layer: %+v", state)
	}
	if !Fenced() || !FenceStatus().Up {
		t.Fatal("up, and not said to be")
	}

	// Its ordinary work.
	out, err := ff.Probe(ctx, "-v", "error", "-show_entries", "stream=codec_type", "-of", "csv=p=0", "-i", film)
	if err != nil || !strings.Contains(string(out), "video") || !strings.Contains(string(out), "audio") {
		t.Fatalf("ffprobe inside the fence: %q %v", out, err)
	}
	made := filepath.Join(cache, "made.mkv")
	if _, err := ff.Run(ctx, cache, "-v", "error", "-y", "-i", film, "-t", "1", "-c:v", "mpeg4", "-c:a", "aac", made); err != nil {
		t.Fatalf("a conversion into the cache: %v", err)
	}
	if fi, err := os.Stat(made); err != nil || fi.Size() == 0 {
		t.Fatalf("the converted file: %v", err)
	}
	// Through a pipe, as a stream is sent.
	piped, err := ff.Run(ctx, "", "-v", "error", "-i", film, "-t", "1", "-c", "copy", "-f", "matroska", "pipe:1")
	if err != nil || len(piped) < 1000 {
		t.Fatalf("a stream through a pipe: %d bytes, %v", len(piped), err)
	}

	// The script, handed to ffmpeg with nothing said of what it may be read as: the link
	// it names leads out of the media folders, and the kernel does not open it.
	frame := filepath.Join(cache, "frame.png")
	drawn, err := Command(ctx, ff.FFmpeg, "-v", "error", "-y", "-i", script, "-frames:v", "1", "-update", "1", frame).CombinedOutput()
	if err == nil {
		t.Errorf("the script was read inside the fence: %s", drawn)
	}
	if fi, serr := os.Stat(frame); serr == nil && fi.Size() > 0 {
		t.Errorf("a picture of the file outside was made inside the fence (%d bytes)", fi.Size())
	}
	if !strings.Contains(string(drawn), "ermission denied") {
		t.Errorf("not refused by the fence, but: %s", drawn)
	}
	// A film outside the media folders, by its own name; and a result outside the cache.
	other := filepath.Join(data, "other.mkv")
	if b, err := os.ReadFile(film); err != nil || os.WriteFile(other, b, 0o644) != nil {
		t.Fatal("copying the film")
	}
	if _, err := ff.Run(ctx, "", "-v", "error", "-i", other, "-t", "1", "-f", "null", "-"); err == nil {
		t.Error("a file outside the media folders was read")
	}
	for _, where := range []string{filepath.Join(media, "out.mkv"), filepath.Join(data, "out.mkv")} {
		if _, err := ff.Run(ctx, "", "-v", "error", "-y", "-i", film, "-t", "1", "-c", "copy", where); err == nil {
			t.Errorf("ffmpeg wrote %s", where)
		}
		if _, err := os.Stat(where); err == nil {
			t.Errorf("%s is there", where)
		}
	}

	// Down again: the very same command draws the file. It is the fence that stopped it.
	DisableFence()
	os.Remove(frame)
	if out, err := Command(ctx, ff.FFmpeg, "-v", "error", "-y", "-i", script, "-frames:v", "1", "-update", "1", frame).CombinedOutput(); err != nil {
		t.Logf("without the fence this ffmpeg does not draw a text file either (%v: %s): the check above says less", err, out)
	} else if fi, err := os.Stat(frame); err != nil || fi.Size() == 0 {
		t.Logf("without the fence nothing was drawn either: the check above says less")
	}
}
