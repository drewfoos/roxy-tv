package store

import (
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// A video's field order is kept with its stream: a conversion and a picture of an
// interlaced video are deinterlaced by it, long after the probe.
func TestAVideosFieldOrderIsKept(t *testing.T) {
	s, lib, ctx := openTest(t)
	item := &model.Item{ID: "i", GUID: "g:i", LibraryID: lib.ID, Type: model.TypeMovie, Title: "DVD"}
	if err := s.UpsertItem(ctx, item); err != nil {
		t.Fatal(err)
	}
	src := &model.MediaSource{ID: "s", ItemID: "i", Name: "DVD.mkv", Container: "mkv", IsPrimary: true,
		Parts: []model.MediaPart{{ID: "p", SourceID: "s", Path: "/media/DVD.mkv"}},
		Streams: []model.MediaStream{
			{SourceID: "s", Index: 0, Type: model.StreamVideo, Codec: "mpeg2video", FieldOrder: "tt"},
			{SourceID: "s", Index: 1, Type: model.StreamVideo, Codec: "h264", FieldOrder: "progressive"},
			{SourceID: "s", Index: 2, Type: model.StreamVideo, Codec: "hevc"},
		}}
	if err := s.ReplaceSource(ctx, src, "{}"); err != nil {
		t.Fatal(err)
	}
	got, err := s.GetSource(ctx, "s")
	if err != nil || got == nil || len(got.Streams) != 3 {
		t.Fatalf("%v %+v", err, got)
	}
	for i, want := range []string{"tt", "progressive", ""} {
		if got.Streams[i].FieldOrder != want {
			t.Errorf("stream %d: field order %q, want %q", i, got.Streams[i].FieldOrder, want)
		}
	}
	if !got.Streams[0].Interlaced() || got.Streams[1].Interlaced() || got.Streams[2].Interlaced() {
		t.Errorf("interlaced: %v %v %v, want true false false", got.Streams[0].Interlaced(), got.Streams[1].Interlaced(), got.Streams[2].Interlaced())
	}
}
