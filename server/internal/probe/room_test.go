package probe

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"testing"

	"github.com/roxy-media/roxy/server/internal/ffmpeg"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/room"
	"github.com/roxy-media/roxy/server/internal/safefs"
)

// Nothing the server extracts by itself (an import's) goes into the cache on a disk that
// is nearly full: the cache shares it with the database. No ffmpeg is started for it.
func TestNothingIsExtractedOnANearlyFullDisk(t *testing.T) {
	old := room.Floor
	room.Floor = 1 << 62
	t.Cleanup(func() { room.Floor = old })
	dir := t.TempDir()
	ran := filepath.Join(dir, "ran")
	fake := filepath.Join(dir, "ffmpeg")
	if err := os.WriteFile(fake, []byte("#!/bin/sh\ntouch "+ran+"\n"), 0o755); err != nil {
		t.Fatal(err)
	}
	ff := &ffmpeg.FFmpeg{FFmpeg: fake, FFprobe: fake}
	ctx := context.Background()
	if err := EnsureTextSubtitle(room.ByItself(ctx), ff, "/media/ep.mkv", 2, "subrip", filepath.Join(dir, "subs", "2.srt")); !errors.Is(err, room.ErrFull) {
		t.Errorf("a subtitle: %v", err)
	}
	if err := ExtractAttachments(ctx, ff, "/media/ep.mkv", filepath.Join(dir, "fonts"), []model.Attachment{{Index: 3, Filename: "a.ttf"}}); !errors.Is(err, room.ErrFull) {
		t.Errorf("fonts: %v", err)
	}
	if _, err := os.Stat(ran); err == nil {
		t.Error("ffmpeg was started")
	}
}

// A subtitle or a font a player asked for is made down to the small floor: under the 5 GB
// left alone for the server's own work, a player had no subtitles at all (the web player
// reads only these). What an import extracts by itself is still held to the whole floor,
// and a disk with less than the small floor refuses the player too.
func TestASubtitleAPlayerAsksForIsMadeBelowTheFloor(t *testing.T) {
	oldFloor, oldWaited := room.Floor, room.WaitedFloor
	t.Cleanup(func() { room.Floor, room.WaitedFloor = oldFloor, oldWaited })
	room.Floor, room.WaitedFloor = 1<<62, 1
	data := t.TempDir()
	safefs.Init(data)
	runs := filepath.Join(t.TempDir(), "runs")
	ff := batchFFmpeg(t, runs, "", "")
	dir := filepath.Join(data, "cache", "subtitles", "src1")
	ctx := context.Background()
	if err := EnsureTextSubtitles(room.ByItself(ctx), ff, "/media/x.mkv", []TextTrack{{Index: 2, Codec: "subrip", Dst: filepath.Join(dir, "2.srt")}})[0]; !errors.Is(err, room.ErrFull) {
		t.Errorf("an import's extraction below the floor: %v", err)
	}
	if err := EnsureTextSubtitles(ctx, ff, "/media/x.mkv", []TextTrack{{Index: 2, Codec: "subrip", Dst: filepath.Join(dir, "2.srt")}})[0]; err != nil {
		t.Errorf("a subtitle a player asked for: %v", err)
	}
	if err := EnsureAttachments(ctx, ff, "/media/x.mkv", filepath.Join(data, "cache", "fonts", "src1"), []model.Attachment{{Index: 3, Filename: "a.ttf"}}); errors.Is(err, room.ErrFull) {
		t.Errorf("fonts a player asked for: %v", err)
	}
	room.WaitedFloor = 1 << 62
	if err := EnsureTextSubtitles(ctx, ff, "/media/x.mkv", []TextTrack{{Index: 3, Codec: "subrip", Dst: filepath.Join(dir, "3.srt")}})[0]; !errors.Is(err, room.ErrFull) {
		t.Errorf("a subtitle a player asked for on a disk with less than the small floor: %v", err)
	}
}
