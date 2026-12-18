package trickplay

import (
	"context"
	"encoding/json"
	"fmt"
	"image/color"
	"os"
	"path/filepath"
	"sync/atomic"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/model"
)

// currentSheets gives a source sheets this generator made.
func currentSheets(t *testing.T, cfg *config.Config, id string) {
	t.Helper()
	dir := filepath.Join(cfg.TrickplayDir(), id)
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	writeColour(t, filepath.Join(dir, "sheet_001.jpg"), color.White, TileWidth*Columns, 180*Rows)
	b, _ := json.Marshal(Manifest{Version: manifestVersion, IntervalMs: IntervalMs, Width: TileWidth, Height: 180, Columns: Columns, Rows: Rows, Count: 3, Sheets: 1, Generated: "2026-12-01T08:00:00Z"})
	if err := os.WriteFile(filepath.Join(dir, "manifest.json"), b, 0o644); err != nil {
		t.Fatal(err)
	}
}

// sources gives the test's film n more sources (files), each with current sheets, and
// lists every source's id.
func sources(t *testing.T, s *Service, cfg *config.Config, media string, first string, n int) []string {
	t.Helper()
	ids := []string{first}
	currentSheets(t, cfg, first)
	for i := 0; i < n; i++ {
		id := fmt.Sprintf("src%02d", i)
		if err := s.store.ReplaceSource(context.Background(), &model.MediaSource{ID: id, ItemID: "film", DurationMs: 30_000,
			Parts: []model.MediaPart{{ID: "part-" + id, Path: filepath.Join(media, id+".mkv")}}}, "{}"); err != nil {
			t.Fatal(err)
		}
		currentSheets(t, cfg, id)
		ids = append(ids, id)
	}
	return ids
}

// Library > Refresh > Trickplay of more sources than the queue holds removed every
// source's sheets first and queued as many as fitted: the rest had no previews and were
// not queued, until the next restart. Now every one is queued, and a source's sheets go
// only when its turn comes.
func TestRegenerateRemovesNothingItCannotQueue(t *testing.T) {
	cfg, media := setup(t)
	video := filepath.Join(media, "Film.mkv")
	if err := os.WriteFile(video, []byte("a video"), 0o644); err != nil {
		t.Fatal(err)
	}
	s, first := service(t, cfg, fakeFFmpeg(t, "exit 1"), video, 30_000)
	s.queue, s.redo = make(chan string, 2), make(chan string, 2) // a queue smaller than the library
	ids := sources(t, s, cfg, media, first, 5)
	for _, id := range ids {
		s.Regenerate(id) // api/manage.go, for every source of the titles chosen
	}
	for _, id := range ids {
		if _, err := os.Stat(s.SheetPath(id, 0)); err != nil {
			t.Errorf("%s: its sheets were removed before its turn: %v", id, err)
		}
		if !s.Pending(id) {
			t.Errorf("%s: not queued", id)
		}
	}
	ctx := context.Background()
	taken := map[string]bool{}
	for range ids {
		within, cancel := context.WithTimeout(ctx, 2*time.Second) // (a source dropped is never handed out)
		id, ok := s.next(within)
		cancel()
		if !ok || taken[id] {
			t.Fatalf("next = %q, %v (taken so far %v)", id, ok, taken)
		}
		taken[id] = true
		if len(taken) == 1 {
			s.work(ctx, id) // its turn: the old sheets go (and ffmpeg fails here)
			if _, err := os.Stat(s.SheetPath(id, 0)); err == nil {
				t.Errorf("%s: the old sheets were kept though it was asked to be made again", id)
			}
			for _, other := range ids {
				if _, err := os.Stat(s.SheetPath(other, 0)); other != id && err != nil {
					t.Errorf("%s: its sheets went with another's turn", other)
				}
			}
		}
	}
	if len(taken) != len(ids) {
		t.Errorf("%d of %d sources were handed to the worker", len(taken), len(ids))
	}
}

// Sources asked for past the queue's room are not dropped by Enqueue either.
func TestEnqueueDropsNothing(t *testing.T) {
	cfg, media := setup(t)
	video := filepath.Join(media, "Film.mkv")
	if err := os.WriteFile(video, []byte("a video"), 0o644); err != nil {
		t.Fatal(err)
	}
	s, first := service(t, cfg, fakeFFmpeg(t, "exit 1"), video, 30_000)
	s.queue = make(chan string, 2)
	ids := sources(t, s, cfg, media, first, 5)
	for _, id := range ids {
		safeRemoveSheets(t, cfg, id)
		if !s.Enqueue(id) {
			t.Errorf("%s was not queued", id)
		}
	}
	for i := range ids {
		within, cancel := context.WithTimeout(context.Background(), 2*time.Second)
		id, ok := s.next(within)
		cancel()
		if !ok || id != ids[i] {
			t.Fatalf("next = %q, want %q: not in order, or lost", id, ids[i])
		}
	}
}

func safeRemoveSheets(t *testing.T, cfg *config.Config, id string) {
	t.Helper()
	if err := os.RemoveAll(filepath.Join(cfg.TrickplayDir(), id)); err != nil {
		t.Fatal(err)
	}
}

// Previews are swept for after scans, as the sweep's comment always said: only the start
// swept, so a source missing its previews (sheets lost, a failure an hour before) waited
// for the next restart. A sweep that began after the scan ended is not made again.
func TestScansSweepForMissingPreviews(t *testing.T) {
	old := scanLookEvery
	scanLookEvery = 20 * time.Millisecond
	t.Cleanup(func() { scanLookEvery = old })
	cfg, media := setup(t)
	video := filepath.Join(media, "Film.mkv")
	if err := os.WriteFile(video, []byte("a video"), 0o644); err != nil {
		t.Fatal(err)
	}
	s, id := service(t, cfg, fakeFFmpeg(t, "exit 1"), video, 30_000)
	s.SweepMissing(context.Background()) // the start's
	<-s.queue
	s.mu.Lock()
	delete(s.pending, id) // made and lost since (or dropped before)
	s.mu.Unlock()

	var scanned atomic.Int64 // when the last scan ended (unix nanos); 0: none yet
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go s.SweepAfterScans(ctx, func() time.Time {
		if n := scanned.Load(); n != 0 {
			return time.Unix(0, n)
		}
		return time.Time{}
	})
	time.Sleep(100 * time.Millisecond)
	if len(s.queue) != 0 {
		t.Fatal("swept with no scan over")
	}
	scanned.Store(time.Now().UnixNano()) // a scan ends
	deadline := time.Now().Add(5 * time.Second)
	for len(s.queue) == 0 {
		if time.Now().After(deadline) {
			t.Fatal("the source missing its previews was not queued after the scan")
		}
		time.Sleep(10 * time.Millisecond)
	}
	<-s.queue
	s.mu.Lock()
	delete(s.pending, id)
	s.mu.Unlock()
	time.Sleep(100 * time.Millisecond)
	if len(s.queue) != 0 {
		t.Error("swept again for the same scan")
	}
}

// A source whose previews panic the generator is noted failed for good (until the file
// or the generator changes), and the worker goes on with the next. The panic ended the
// server, and the start's sweep met the same file again: a loop of starts and crashes.
func TestAPreviewThatPanicsIsNotedFailed(t *testing.T) {
	cfg, media := setup(t)
	video := filepath.Join(media, "Film.mkv")
	if err := os.WriteFile(video, []byte("a video"), 0o644); err != nil {
		t.Fatal(err)
	}
	s, bad := service(t, cfg, fakeFFmpeg(t, "exit 1"), video, 30_000)
	good := "other"
	if err := s.store.ReplaceSource(context.Background(), &model.MediaSource{ID: good, ItemID: "film", DurationMs: 30_000,
		Parts: []model.MediaPart{{ID: "part-other", Path: filepath.Join(media, "Other.mkv")}}}, "{}"); err != nil {
		t.Fatal(err)
	}
	var reached atomic.Value
	testHookAttempt = func(id string) {
		if id == bad {
			panic("a tile count out of range")
		}
		reached.Store(id)
	}
	t.Cleanup(func() { testHookAttempt = nil })
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	s.Start(ctx)
	s.Enqueue(bad)
	s.Enqueue(good)
	deadline := time.Now().Add(5 * time.Second)
	for reached.Load() != good || s.Pending(bad) || s.Pending(good) {
		if time.Now().After(deadline) {
			t.Fatalf("the worker did not go on past the source that panicked (reached %v)", reached.Load())
		}
		time.Sleep(10 * time.Millisecond)
	}
	if !s.Failed(bad) || !s.failedBefore(bad) {
		t.Error("the source that panicked is not noted failed for good")
	}
	if s.Enqueue(bad) {
		t.Error("the source that panicked is queued again (the next start's sweep would meet it again)")
	}
}
