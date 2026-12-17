package trickplay

import (
	"context"
	"errors"
	"image/color"
	"math"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/room"
)

// How many tiles a video gets goes by its length, but the length and the pictures' times
// are the file's own word: one that said it lasted 10^12 seconds was given a list of 10^11
// tiles, and the server died of it.
func TestTileCountHasBounds(t *testing.T) {
	at := func(times ...float64) []frame {
		fs := make([]frame, len(times))
		for i, s := range times {
			fs[i] = frame{at: s}
		}
		return fs
	}
	for _, c := range []struct {
		name     string
		duration int64
		frames   []frame
		want     int
	}{
		{"a 24-minute episode", 24 * 60_000, at(0, 600, 1435), 144},
		{"its length not known: as far as its pictures go", 0, at(0, 600, 1435), 144},
		{"a last keyframe a little before the end", 24 * 60_000, at(0, 1300), 144},
		{"a length that says for ever", 1e15, at(0, 5, 10), 2 + pastLastPicture},
		{"the longest length there is", math.MaxInt64, at(0, 10), 2 + pastLastPicture},
		{"a picture at the end of time", 0, at(0, math.Inf(1)), maxTiles},
		{"a picture at no time", 0, at(0, math.NaN(), 10), 2},
		{"a long film", 4 * 3600_000, at(0, 14390), 1440},
		{"no longer than 48 hours", 100 * 3600_000, at(0, 100*3600), maxTiles},
	} {
		if got := tileCount(c.duration, c.frames); got != c.want {
			t.Errorf("%s: %d tiles, want %d", c.name, got, c.want)
		}
	}
	if maxTiles != 17280 {
		t.Errorf("maxTiles %d, want 48 hours of tiles", maxTiles)
	}
}

// A picture larger than a tile may be is refused before a sheet of a hundred of them is
// made (a file whose pixels said they were 200 times as tall as wide made tiles of
// 320x32000, and a sheet of 4 GB).
func TestWriteSheetsRefusesATileLargerThanATile(t *testing.T) {
	cfg, _ := setup(t)
	dir := filepath.Join(cfg.TrickplayDir(), "work")
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	tall, ok := filepath.Join(dir, "tall.jpg"), filepath.Join(dir, "ok.jpg")
	writeColour(t, tall, color.White, 32, maxTileSide+2)
	writeColour(t, ok, color.White, 32, maxTileSide)
	if _, _, _, err := writeSheets(dir, []frame{{tall, 0}}, []int{0}); !errors.Is(err, errTileTooLarge) {
		t.Errorf("a tile 32x%d: %v", maxTileSide+2, err)
	}
	if _, h, _, err := writeSheets(dir, []frame{{ok, 0}}, []int{0}); err != nil || h != maxTileSide {
		t.Errorf("the tallest tile there may be: %d %v", h, err)
	}
}

// With ffmpeg: a video whose pixels say they are 200 times as tall as wide is made into
// tiles no more than twice as tall as wide; one that says it lasts for ever has as many
// tiles as its pictures reach.
func TestPreviewsOfAFileThatLiesAboutItselfAreBounded(t *testing.T) {
	ff := needFFmpeg(t)
	cfg, media := setup(t)
	tall := filepath.Join(media, "Tall.mkv")
	if out, err := exec.Command(ff.FFmpeg, "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc=duration=12:size=320x320:rate=10",
		"-vf", "setsar=1/200", "-c:v", "libx264", "-preset", "ultrafast", "-f", "matroska", tall).CombinedOutput(); err != nil {
		t.Fatalf("making the video: %v %s", err, out)
	}
	s, id := service(t, cfg, ff, tall, 12_000)
	if err := s.generate(context.Background(), id); err != nil {
		t.Fatal(err)
	}
	if m := s.Manifest(id); m == nil || m.Width != TileWidth || m.Height != maxTileSide {
		t.Errorf("a video of pixels 200 times as tall: %+v, want tiles of %dx%d", m, TileWidth, maxTileSide)
	}

	cfg, media = setup(t)
	endless := filepath.Join(media, "Endless.mkv")
	if out, err := exec.Command(ff.FFmpeg, "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc=duration=12:size=320x180:rate=10",
		"-c:v", "libx264", "-preset", "ultrafast", "-f", "matroska", endless).CombinedOutput(); err != nil {
		t.Fatalf("making the video: %v %s", err, out)
	}
	s, id = service(t, cfg, ff, endless, 1e15)
	if err := s.generate(context.Background(), id); err != nil {
		t.Fatal(err)
	}
	if m := s.Manifest(id); m == nil || m.Count > 2+pastLastPicture || m.Sheets != 1 {
		t.Errorf("a video that says it lasts for ever: %+v", m)
	}
}

// Previews are work nobody waits for: their ffmpeg runs at a low priority, among the
// background runs (ffmpeg.Background), so a film being played gets the processors first.
func TestPreviewsAreMadeInTheBackground(t *testing.T) {
	cfg, media := setup(t)
	video := filepath.Join(media, "Film.mkv")
	if err := os.WriteFile(video, []byte("a film"), 0o644); err != nil {
		t.Fatal(err)
	}
	nice := filepath.Join(t.TempDir(), "nice")
	s, id := service(t, cfg, fakeFFmpeg(t, "sleep 0.2; cut -d' ' -f19 /proc/$$/stat >> "+nice+"; exit 1"), video, 30_000)
	s.work(context.Background(), id)
	b, err := os.ReadFile(nice)
	if err != nil {
		t.Fatal(err)
	}
	for _, n := range strings.Fields(string(b)) {
		if n != "10" {
			t.Errorf("a preview's ffmpeg ran at nice %s, want 10", n)
		}
	}
}

// No previews are made on a disk that is nearly full (the cache shares it with the
// database), and that is not the file's doing: it is not written down as the file's
// failure, and the previews are made once there is room.
func TestNoPreviewsAreMadeOnANearlyFullDisk(t *testing.T) {
	old := room.Floor
	room.Floor = 1 << 62
	t.Cleanup(func() { room.Floor = old })
	cfg, media := setup(t)
	video := filepath.Join(media, "Film.mkv")
	if err := os.WriteFile(video, []byte("a film"), 0o644); err != nil {
		t.Fatal(err)
	}
	ran := filepath.Join(t.TempDir(), "ran")
	s, id := service(t, cfg, fakeFFmpeg(t, "touch "+ran+"; exit 1"), video, 30_000)
	s.attempt(context.Background(), id)
	if _, err := os.Stat(ran); err == nil {
		t.Error("ffmpeg was started on a full disk")
	}
	// Tried again later (an hour's wait, as any failed try), but never written down as the
	// file's own failure, which only a file's doing is (sourceError).
	if _, err := os.Stat(s.failurePath(id)); err == nil {
		t.Error("a full disk was noted as the file's failure")
	}
}
