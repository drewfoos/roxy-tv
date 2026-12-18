package api

import (
	"context"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/go-chi/chi/v5"

	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/ffmpeg"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/safefs"
	"github.com/roxy-media/roxy/server/internal/store"
)

// A player that asks for one embedded text track not copied out yet gets the file's other
// text tracks copied out in the same read of the file: ffmpeg reads the whole file for any
// one track, and the next track chosen (or the next start that picks another) read it
// again. A track already copied is not copied again.
func TestAskingForOneTrackCopiesTheOthersInTheSameRead(t *testing.T) {
	base := t.TempDir()
	data := filepath.Join(base, "config")
	media := filepath.Join(base, "media")
	for _, d := range []string{media, data} {
		if err := os.MkdirAll(d, 0o755); err != nil {
			t.Fatal(err)
		}
	}
	video := filepath.Join(media, "ep.mkv")
	if err := os.WriteFile(video, []byte("not really a video"), 0o644); err != nil {
		t.Fatal(err)
	}
	runs := filepath.Join(base, "runs")
	fake := filepath.Join(base, "ffmpeg")
	script := `#!/bin/sh
maps=""; n=""
while [ $# -gt 0 ]; do
  case "$1" in
    -map) n="${2#0:}"; maps="$maps $n"; shift;;
    -f) if [ -n "$n" ]; then printf 'track %s' "$n" > "$3"; n=""; fi; shift;;
  esac
  shift
done
echo "run$maps" >> '` + runs + `'
`
	if err := os.WriteFile(fake, []byte(script), 0o755); err != nil {
		t.Fatal(err)
	}
	safefs.Init(data)
	safefs.SetMediaRoots([]string{media})
	t.Cleanup(func() { safefs.SetMediaRoots(nil) })
	st, err := store.Open(filepath.Join(data, "roxy.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
	ctx := context.Background()
	lib := &model.Library{Name: "Anime", Kind: model.KindSeries, Root: media}
	if err := st.CreateLibrary(ctx, lib); err != nil {
		t.Fatal(err)
	}
	item := &model.Item{ID: "item1", GUID: "g1", LibraryID: lib.ID, Type: model.TypeMovie, Title: "Show"}
	if err := st.UpsertItem(ctx, item); err != nil {
		t.Fatal(err)
	}
	sub := func(index int, codec string) model.MediaStream {
		return model.MediaStream{SourceID: "src1", Index: index, Type: model.StreamSubtitle, Codec: codec, IsTextFormat: model.IsTextSubtitleCodec(codec)}
	}
	src := &model.MediaSource{
		ID: "src1", ItemID: item.ID, Name: "ep.mkv", Container: "mkv", IsPrimary: true,
		Parts:   []model.MediaPart{{ID: "part1", SourceID: "src1", Path: video}},
		Streams: []model.MediaStream{{SourceID: "src1", Index: 0, Type: model.StreamVideo, Codec: "h264"}, sub(2, "ass"), sub(3, "subrip"), sub(4, "mov_text"), sub(5, "hdmv_pgs_subtitle")},
	}
	if err := st.ReplaceSource(ctx, src, "{}"); err != nil {
		t.Fatal(err)
	}
	s := &Server{cfg: &config.Config{DataDir: data}, store: st, ff: &ffmpeg.FFmpeg{FFmpeg: fake}}
	r := chi.NewRouter()
	r.Get("/v1/sources/{id}/subtitles/{index}", s.getSubtitle)

	rec := get(r, "/v1/sources/src1/subtitles/3")
	if rec.Code != 200 || rec.Body.String() != "track 3" {
		t.Fatalf("track 3: %d %q", rec.Code, rec.Body.String())
	}
	b, _ := os.ReadFile(runs)
	if got := strings.TrimSpace(string(b)); got != "run 3 2 4" {
		t.Fatalf("ffmpeg runs %q, want one run for track 3 and the other text tracks", got)
	}
	for _, index := range []string{"2", "4"} {
		rec := get(r, "/v1/sources/src1/subtitles/"+index)
		if rec.Code != 200 || rec.Body.String() != "track "+index {
			t.Fatalf("track %s: %d %q", index, rec.Code, rec.Body.String())
		}
	}
	b, _ = os.ReadFile(runs)
	if n := strings.Count(string(b), "run"); n != 1 {
		t.Fatalf("ffmpeg ran %d times (%q), want once", n, b)
	}
}
