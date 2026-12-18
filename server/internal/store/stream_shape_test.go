package store

import (
	"context"
	"path/filepath"
	"testing"
	"time"

	"github.com/google/uuid"

	"github.com/roxy-media/roxy/server/internal/model"
)

// A video stream's shape as shown and its "Dolby Vision only" are kept with the source: the
// phone's player box and the web's choice of a conversion go by them.
func TestStreamShapeAndDolbyVisionOnlyAreKept(t *testing.T) {
	s, err := Open(filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { s.Close() })
	ctx := context.Background()
	lib := &model.Library{Name: "L", Kind: model.KindMovies, Root: t.TempDir()}
	if err := s.CreateLibrary(ctx, lib); err != nil {
		t.Fatal(err)
	}
	it := &model.Item{ID: uuid.NewString(), GUID: "test:shape", LibraryID: lib.ID, Type: model.TypeMovie, Title: "Pilot"}
	if err := s.UpsertItem(ctx, it); err != nil {
		t.Fatal(err)
	}
	src := &model.MediaSource{ID: uuid.NewString(), ItemID: it.ID, Name: "v", Container: "mkv", Size: 100, IsPrimary: true,
		Parts: []model.MediaPart{{ID: uuid.NewString(), Path: "/m/pilot.mkv", Size: 100, ModTime: time.Now()}},
		Streams: []model.MediaStream{
			{Index: 0, Type: model.StreamVideo, Codec: "mpeg2video", Width: 720, Height: 480, DisplayWidth: 655, DisplayHeight: 480},
			{Index: 1, Type: model.StreamVideo, Codec: "hevc", Width: 3840, Height: 2160, DisplayWidth: 3840, DisplayHeight: 2160, RangeType: model.RangeDV, DVProfile: 5, DVOnly: true},
			{Index: 2, Type: model.StreamVideo, Codec: "hevc", Width: 3840, Height: 2160, RangeType: model.RangeDV, DVProfile: 8},
		},
	}
	if err := s.ReplaceSource(ctx, src, "{}"); err != nil {
		t.Fatal(err)
	}
	got, err := s.GetSource(ctx, src.ID)
	if err != nil || got == nil {
		t.Fatal(got, err)
	}
	for i, want := range src.Streams {
		st := got.Streams[i]
		if st.DisplayWidth != want.DisplayWidth || st.DisplayHeight != want.DisplayHeight || st.DVOnly != want.DVOnly {
			t.Errorf("stream %d: shown %dx%d, Dolby Vision only %v; want %dx%d, %v", i, st.DisplayWidth, st.DisplayHeight, st.DVOnly, want.DisplayWidth, want.DisplayHeight, want.DVOnly)
		}
	}
}
