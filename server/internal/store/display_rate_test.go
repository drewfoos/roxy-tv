package store

import (
	"encoding/json"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// A video's display rate, and whether its frames come at no one rate, are kept with its
// stream and sent with it (displayRate, variableRate): the app hints the display before
// the first frame by them.
func TestAVideosDisplayRateIsKept(t *testing.T) {
	s, lib, ctx := openTest(t)
	item := &model.Item{ID: "i", GUID: "g:i", LibraryID: lib.ID, Type: model.TypeMovie, Title: "Film"}
	if err := s.UpsertItem(ctx, item); err != nil {
		t.Fatal(err)
	}
	src := &model.MediaSource{ID: "s", ItemID: "i", Name: "Film.mkv", Container: "mkv", IsPrimary: true,
		Parts: []model.MediaPart{{ID: "p", SourceID: "s", Path: "/media/Film.mkv"}},
		Streams: []model.MediaStream{
			{SourceID: "s", Index: 0, Type: model.StreamVideo, Codec: "h264", FPS: 1000.0 / 42, DisplayFPS: 24000.0 / 1001},
			{SourceID: "s", Index: 1, Type: model.StreamVideo, Codec: "h264", FPS: 26.118, VariableRate: true},
			{SourceID: "s", Index: 2, Type: model.StreamVideo, Codec: "hevc", FPS: 25},
		}}
	if err := s.ReplaceSource(ctx, src, "{}"); err != nil {
		t.Fatal(err)
	}
	got, err := s.GetSource(ctx, "s")
	if err != nil || got == nil || len(got.Streams) != 3 {
		t.Fatalf("%v %+v", err, got)
	}
	for i, want := range []struct {
		display  float64
		variable bool
	}{{24000.0 / 1001, false}, {0, true}, {0, false}} {
		if st := got.Streams[i]; st.DisplayFPS != want.display || st.VariableRate != want.variable {
			t.Errorf("stream %d: %v %v, want %v %v", i, st.DisplayFPS, st.VariableRate, want.display, want.variable)
		}
	}
	b, _ := json.Marshal(got.Streams)
	if !strings.Contains(string(b), `"displayRate":23.976023976023978`) || !strings.Contains(string(b), `"variableRate":true`) {
		t.Errorf("sent as %s", b)
	}
}
