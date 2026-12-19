package probe

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/ffmpeg"
	"github.com/roxy-media/roxy/server/internal/room"
	"github.com/roxy-media/roxy/server/internal/safefs"
)

// batchFFmpeg is a stand-in ffmpeg that writes "track N" to the output of each "-map 0:N
// ... -f <format> <output>" it is given and notes each run (its maps) in runs. It fails
// any run that names stream bad, after writing its outputs. big names a stream whose
// output comes out at MaxTextSubtitle.
func batchFFmpeg(t *testing.T, runs string, bad, big string) *ffmpeg.FFmpeg {
	t.Helper()
	script := filepath.Join(t.TempDir(), "ffmpeg")
	src := `#!/bin/sh
maps=""; n=""
while [ $# -gt 0 ]; do
  case "$1" in
    -map) n="${2#0:}"; maps="$maps $n"; shift;;
    -f) if [ -n "$n" ]; then
          if [ "$n" = "` + big + `" ]; then truncate -s ` + "33554432" + ` "$3"; else printf 'track %s' "$n" > "$3"; fi
          n=""
        fi
        shift;;
  esac
  shift
done
echo "run$maps" >> '` + runs + `'
[ -n "` + bad + `" ] && case " $maps " in *" ` + bad + ` "*) echo "cannot write stream ` + bad + `" >&2; exit 1;; esac
exit 0
`
	if err := os.WriteFile(script, []byte(src), 0o755); err != nil {
		t.Fatal(err)
	}
	return &ffmpeg.FFmpeg{FFmpeg: script}
}

func runLines(t *testing.T, runs string) []string {
	b, _ := os.ReadFile(runs)
	s := strings.TrimSpace(string(b))
	if s == "" {
		return nil
	}
	return strings.Split(s, "\n")
}

// A file's tracks come out of one ffmpeg run, each into its own copy.
func TestTextTracksOfAFileInOneRun(t *testing.T) {
	data := t.TempDir()
	safefs.Init(data)
	runs := filepath.Join(t.TempDir(), "runs")
	dir := filepath.Join(data, "cache", "subtitles", "src1")
	tracks := []TextTrack{{Index: 2, Codec: "ass", Dst: filepath.Join(dir, "2.ass")}, {Index: 3, Codec: "subrip", Dst: filepath.Join(dir, "3.srt")}, {Index: 5, Codec: "mov_text", Dst: filepath.Join(dir, "5.srt")}}
	errs := EnsureTextSubtitles(context.Background(), batchFFmpeg(t, runs, "", ""), "/media/x.mkv", tracks)
	for i, err := range errs {
		if err != nil {
			t.Fatalf("track %d: %v", tracks[i].Index, err)
		}
	}
	if got := runLines(t, runs); len(got) != 1 || got[0] != "run 2 3 5" {
		t.Fatalf("ffmpeg runs %q, want one for all three tracks", got)
	}
	for _, tr := range tracks {
		if b, err := os.ReadFile(tr.Dst); err != nil || string(b) != "track "+strconv.Itoa(tr.Index) {
			t.Errorf("%s = %q, %v", tr.Dst, b, err)
		}
	}
	left, _ := os.ReadDir(dir)
	if len(left) != 3 {
		t.Errorf("want only the three copies in the cache folder, got %v", left)
	}
	// Asked again: nothing to do.
	if errs := EnsureTextSubtitles(context.Background(), batchFFmpeg(t, runs, "", ""), "/media/x.mkv", tracks); errs[0] != nil || len(runLines(t, runs)) != 1 {
		t.Fatalf("a second asking ran ffmpeg again: %v, %q", errs, runLines(t, runs))
	}
}

// A run that fails keeps nothing of it (an output may be cut short), and each of its
// tracks is tried again by itself: a track ffmpeg cannot write costs only itself.
func TestATrackThatCannotBeWrittenCostsOnlyItself(t *testing.T) {
	data := t.TempDir()
	safefs.Init(data)
	runs := filepath.Join(t.TempDir(), "runs")
	dir := filepath.Join(data, "cache", "subtitles", "src1")
	tracks := []TextTrack{{Index: 2, Codec: "ass", Dst: filepath.Join(dir, "2.ass")}, {Index: 5, Codec: "ass", Dst: filepath.Join(dir, "5.ass")}, {Index: 7, Codec: "subrip", Dst: filepath.Join(dir, "7.srt")}}
	errs := EnsureTextSubtitles(context.Background(), batchFFmpeg(t, runs, "5", ""), "/media/x.mkv", tracks)
	if errs[0] != nil || errs[1] == nil || errs[2] != nil {
		t.Fatalf("answers %v, want only track 5 failed", errs)
	}
	if got := runLines(t, runs); len(got) != 4 || got[0] != "run 2 5 7" {
		t.Fatalf("ffmpeg runs %q, want the three together and then each alone", got)
	}
	if _, err := os.Stat(tracks[1].Dst); err == nil {
		t.Error("the track that failed has a copy")
	}
	for _, i := range []int{0, 2} {
		if b, err := os.ReadFile(tracks[i].Dst); err != nil || string(b) != "track "+strconv.Itoa(tracks[i].Index) {
			t.Errorf("%s = %q, %v", tracks[i].Dst, b, err)
		}
	}
	left, _ := os.ReadDir(dir)
	if len(left) != 2 {
		t.Errorf("temporary files left behind: %v", left)
	}
}

// A track at the size cap is a planted bomb and is not kept; the others of its run are.
func TestATrackAtTheCapIsNotKeptButTheOthersAre(t *testing.T) {
	data := t.TempDir()
	safefs.Init(data)
	runs := filepath.Join(t.TempDir(), "runs")
	dir := filepath.Join(data, "cache", "subtitles", "src1")
	tracks := []TextTrack{{Index: 2, Codec: "ass", Dst: filepath.Join(dir, "2.ass")}, {Index: 3, Codec: "ass", Dst: filepath.Join(dir, "3.ass")}}
	errs := EnsureTextSubtitles(context.Background(), batchFFmpeg(t, runs, "", "3"), "/media/x.mkv", tracks)
	if errs[0] != nil || errs[1] == nil {
		t.Fatalf("answers %v, want track 3 refused", errs)
	}
	if _, err := os.Stat(tracks[1].Dst); err == nil {
		t.Error("the track at the cap was kept")
	}
	if _, err := os.Stat(tracks[0].Dst); err != nil {
		t.Errorf("the other track was not kept: %v", err)
	}
}

// Two askings for tracks they share, in another order, wait for each other (one lock per
// copy, taken in one order) and run ffmpeg once between them.
func TestOverlappingAskingsRunOnce(t *testing.T) {
	data := t.TempDir()
	safefs.Init(data)
	runs := filepath.Join(t.TempDir(), "runs")
	dir := filepath.Join(data, "cache", "subtitles", "src1")
	a, b := TextTrack{Index: 2, Codec: "ass", Dst: filepath.Join(dir, "2.ass")}, TextTrack{Index: 3, Codec: "subrip", Dst: filepath.Join(dir, "3.srt")}
	ff := batchFFmpeg(t, runs, "", "")
	var wg sync.WaitGroup
	errs := make([][]error, 8)
	for i := range errs {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			tracks := []TextTrack{a, b}
			if i%2 == 1 {
				tracks = []TextTrack{b, a, b}
			}
			errs[i] = EnsureTextSubtitles(context.Background(), ff, "/media/x.mkv", tracks)
		}(i)
	}
	done := make(chan struct{})
	go func() { wg.Wait(); close(done) }()
	select {
	case <-done:
	case <-time.After(20 * time.Second):
		t.Fatal("the askings held each other")
	}
	for i, e := range errs {
		for _, err := range e {
			if err != nil {
				t.Fatalf("asking %d: %v", i, err)
			}
		}
	}
	if got := runLines(t, runs); len(got) != 1 {
		t.Fatalf("ffmpeg runs %q, want one", got)
	}
}

// Nothing is started on a nearly full disk, and the asking ends with its request.
func TestABatchKeepsTheGuards(t *testing.T) {
	data := t.TempDir()
	safefs.Init(data)
	runs := filepath.Join(t.TempDir(), "runs")
	dir := filepath.Join(data, "cache", "subtitles", "src1")
	tracks := []TextTrack{{Index: 2, Codec: "ass", Dst: filepath.Join(dir, "2.ass")}, {Index: 3, Codec: "ass", Dst: filepath.Join(dir, "3.ass")}}
	ff := batchFFmpeg(t, runs, "", "")

	old, oldWaited := room.Floor, room.WaitedFloor
	room.Floor, room.WaitedFloor = 1<<62, 1<<62 // full for a player too
	errs := EnsureTextSubtitles(context.Background(), ff, "/media/x.mkv", tracks)
	room.Floor, room.WaitedFloor = old, oldWaited
	if !errors.Is(errs[0], room.ErrFull) || !errors.Is(errs[1], room.ErrFull) {
		t.Errorf("on a full disk: %v", errs)
	}

	for i := 0; i < cap(extractSlots); i++ {
		extractSlots <- struct{}{}
	}
	ctx, cancel := context.WithTimeout(context.Background(), 200*time.Millisecond)
	errs = EnsureTextSubtitles(ctx, ff, "/media/x.mkv", tracks)
	cancel()
	for len(extractSlots) > 0 {
		<-extractSlots
	}
	if !errors.Is(errs[0], context.DeadlineExceeded) || !errors.Is(errs[1], context.DeadlineExceeded) {
		t.Errorf("with every slot taken: %v", errs)
	}
	if got := runLines(t, runs); len(got) != 0 {
		t.Errorf("ffmpeg ran: %q", got)
	}
}
