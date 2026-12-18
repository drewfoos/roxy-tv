package library

import (
	"context"
	"path/filepath"
	"sync"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

// A full scan runs by itself once none has run for fullScanEvery, as a safety net under
// the watcher (a network share sends no events, a folder may not be watchable): a film
// copied in with no watcher and no webhook was found only at the next restart. Nothing
// else called a full scan of the video libraries.
func TestPeriodicScanFindsWhatNothingReported(t *testing.T) {
	during(t, &fullScanEvery, 300*time.Millisecond)
	during(t, &fullScanCheck, 20*time.Millisecond)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	l, st, lib, root, _ := moveFixture(t, model.KindMovies)
	if err := l.Scan(ctx, lib); err != nil {
		t.Fatal(err)
	}
	done := make(chan struct{})
	go func() { defer close(done); l.ScanPeriodically(ctx) }()
	defer func() { cancel(); <-done }()
	film := filepath.Join(root, "Unseen (2024)", "Unseen (2024).mkv")
	writeSized(t, film, 60)
	for deadline := time.Now().Add(10 * time.Second); time.Now().Before(deadline); time.Sleep(20 * time.Millisecond) {
		if part, _ := st.GetPartByPath(ctx, film); part != nil {
			return
		}
	}
	t.Fatal("a film nobody reported was never found")
}

// The periodic scan is work nobody waits for: it is skipped while a scan runs (never
// queued behind it), its own pass runs at a low priority (quietly: ffmpeg.Background),
// and a scan asked for while it runs (the watcher's) is queued as before and runs at
// the ordinary priority.
func TestPeriodicScanGivesWay(t *testing.T) {
	during(t, &fullScanEvery, 150*time.Millisecond)
	during(t, &fullScanCheck, 10*time.Millisecond)
	l, _, _, _, _ := moveFixture(t, model.KindMovies)
	var mu sync.Mutex
	var passes []bool // one per library pass: was it quiet?
	hold, hold2 := make(chan struct{}), make(chan struct{})
	l.scanOne = func(ctx context.Context, _ model.Library, _ bool) error {
		mu.Lock()
		passes = append(passes, scanIsQuiet(ctx))
		n := len(passes)
		mu.Unlock()
		if wait := map[int]chan struct{}{1: hold, 2: hold2}[n]; wait != nil {
			select {
			case <-wait:
			case <-ctx.Done(): // the test failed and is ending
			}
		}
		return nil
	}
	seen := func() []bool {
		mu.Lock()
		defer mu.Unlock()
		return append([]bool(nil), passes...)
	}
	waitFor := func(what string, n int) {
		t.Helper()
		for deadline := time.Now().Add(10 * time.Second); time.Now().Before(deadline); time.Sleep(5 * time.Millisecond) {
			if len(seen()) >= n {
				return
			}
		}
		t.Fatalf("timed out waiting for %s: passes %v", what, seen())
	}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	// An ordinary scan held for longer than fullScanEvery: the periodic one waits for it
	// and is not queued behind it.
	scanned := make(chan error, 1)
	go func() { scanned <- l.ScanAll(ctx, false) }()
	waitFor("the ordinary scan", 1)
	done := make(chan struct{})
	go func() { defer close(done); l.ScanPeriodically(ctx) }()
	defer func() { cancel(); <-done }()
	time.Sleep(400 * time.Millisecond)
	if got := seen(); len(got) != 1 {
		t.Fatalf("a periodic scan started beside a running one: %v", got)
	}
	close(hold)
	if err := <-scanned; err != nil {
		t.Fatal(err)
	}
	if got := seen(); len(got) != 1 || got[0] {
		t.Fatalf("passes after the ordinary scan: %v, want one ordinary pass (nothing queued)", got)
	}

	// Then the periodic one, quiet; a scan asked for meanwhile runs after it, not quiet.
	waitFor("the periodic scan", 2)
	if err := l.ScanAll(ctx, false); err != nil { // queued: returns at once
		t.Fatal(err)
	}
	close(hold2)
	waitFor("the queued scan", 3)
	if got := seen(); !got[1] || got[2] {
		t.Fatalf("passes %v: want the periodic one quiet and the one asked for meanwhile not", got)
	}
}

// during gives one of the package's variables a value for the length of a test, put back
// after everything the test started has ended (called before it starts anything).
func during[T any](t *testing.T, at *T, v T) {
	t.Helper()
	was := *at
	*at = v
	t.Cleanup(func() { *at = was })
}
