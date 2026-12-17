package music

import (
	"context"
	"errors"
	"testing"

	"github.com/roxy-media/roxy/server/internal/room"
)

// No song is converted into the cache on a disk that is nearly full: the conversions'
// own budget holds the cache's size, not what else is on its disk.
func TestNoSongIsConvertedOnANearlyFullDisk(t *testing.T) {
	old := room.Floor
	room.Floor = 1 << 62
	t.Cleanup(func() { room.Floor = old })
	tc := NewTranscoder(nil, t.TempDir(), 1<<30)
	_, err := tc.File(context.Background(), "someone", Source{TrackID: "t1", Path: "/music/a.flac", Size: 10, Mtime: 1}, AudioFormat{Codec: "opus", BitrateK: 128})
	if !errors.Is(err, room.ErrFull) {
		t.Errorf("a conversion on a full disk: %v", err)
	}
}
