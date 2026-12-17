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
)

// Nothing is extracted into the cache on a disk that is nearly full: the cache shares it
// with the database. No ffmpeg is started for it.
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
	if err := EnsureTextSubtitle(ctx, ff, "/media/ep.mkv", 2, "subrip", filepath.Join(dir, "subs", "2.srt")); !errors.Is(err, room.ErrFull) {
		t.Errorf("a subtitle: %v", err)
	}
	if err := ExtractAttachments(ctx, ff, "/media/ep.mkv", filepath.Join(dir, "fonts"), []model.Attachment{{Index: 3, Filename: "a.ttf"}}); !errors.Is(err, room.ErrFull) {
		t.Errorf("fonts: %v", err)
	}
	if _, err := os.Stat(ran); err == nil {
		t.Error("ffmpeg was started")
	}
}
