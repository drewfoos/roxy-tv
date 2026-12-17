//go:build linux

package ffmpeg

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"
	"testing"
	"time"
)

// Work nobody waits for (measuring a library's loudness) runs at a low priority, so a
// film being converted for somebody watching gets the processors first; an ordinary run
// keeps the server's own.
func TestRunLinesLowGivesWay(t *testing.T) {
	// A stand-in ffmpeg that says how "nice" it is, a moment after it started.
	fake := filepath.Join(t.TempDir(), "ffmpeg")
	if err := os.WriteFile(fake, []byte("#!/bin/sh\nsleep 0.2\ncut -d' ' -f19 /proc/$$/stat\n"), 0o755); err != nil {
		t.Fatal(err)
	}
	f := &FFmpeg{FFmpeg: fake}
	nice := func(run func(context.Context, func([]byte), ...string) error) int {
		t.Helper()
		var got string
		if err := run(context.Background(), func(b []byte) {
			if s := strings.TrimSpace(string(b)); s != "" {
				got = s
			}
		}); err != nil {
			t.Fatal(err)
		}
		n, err := strconv.Atoi(got)
		if err != nil {
			t.Fatalf("the stand-in printed %q", got)
		}
		return n
	}
	own, err := syscall.Getpriority(syscall.PRIO_PROCESS, 0)
	if err != nil {
		t.Fatal(err)
	}
	own = 20 - own // the system call counts from the other end
	if got := nice(f.RunLines); got != own {
		t.Errorf("an ordinary run is at nice %d, want the server's own %d", got, own)
	}
	if got := nice(f.RunLinesLow); got != 10 {
		t.Errorf("a run nobody waits for is at nice %d, want 10", got)
	}
}

// Background runs (a library's previews, intro detection, stills, loudness) take turns for
// BackgroundSlots places all together, at a low priority; what is played waits for none of
// them.
func TestBackgroundRunsTakeTurnsAndPlayingWaitsForNone(t *testing.T) {
	old := BackgroundSlots
	BackgroundSlots = 2
	t.Cleanup(func() { BackgroundSlots = old })
	dir := t.TempDir()
	fake := filepath.Join(dir, "ffmpeg")
	// Notes how many runs are going as it starts, and its niceness once it has been set.
	if err := os.WriteFile(fake, []byte(`#!/bin/sh
d=$(dirname "$0")
touch "$d/run.$$"
ls "$d" | grep -c '^run\.' >> "$d/at-once"
sleep 0.3
cut -d' ' -f19 /proc/$$/stat >> "$d/nice"
rm "$d/run.$$"
`), 0o755); err != nil {
		t.Fatal(err)
	}
	f := &FFmpeg{FFmpeg: fake}
	done := make(chan error, 5)
	for range 5 {
		go func() { _, err := f.Run(Background(context.Background()), ""); done <- err }()
	}
	time.Sleep(100 * time.Millisecond)
	began := time.Now()
	if _, err := f.Run(context.Background(), ""); err != nil {
		t.Fatal(err)
	}
	if took := time.Since(began); took > 700*time.Millisecond {
		t.Errorf("an ordinary run waited %s behind the background", took)
	}
	for range 5 {
		if err := <-done; err != nil {
			t.Fatal(err)
		}
	}
	atOnce, _ := os.ReadFile(filepath.Join(dir, "at-once"))
	most := 0
	for _, l := range strings.Fields(string(atOnce)) {
		if n, _ := strconv.Atoi(l); n > most {
			most = n
		}
	}
	// The ordinary run makes one more beside the two background places.
	if most > BackgroundSlots+1 || most < BackgroundSlots {
		t.Errorf("at most %d runs at once, want the %d background places and the ordinary one", most, BackgroundSlots)
	}
	nice, _ := os.ReadFile(filepath.Join(dir, "nice"))
	lows, own := 0, 0
	for _, n := range strings.Fields(string(nice)) {
		if n == "10" {
			lows++
		} else {
			own++
		}
	}
	if lows != 5 || own != 1 {
		t.Errorf("niceness of the runs %q: want the five background ones at 10, the ordinary one not", nice)
	}

	// A background run whose caller left while it waited for a place does not run.
	hold := make(chan struct{})
	for range BackgroundSlots {
		go func() { _, _ = f.Run(Background(context.Background()), ""); hold <- struct{}{} }()
	}
	time.Sleep(50 * time.Millisecond)
	ctx, cancel := context.WithTimeout(Background(context.Background()), 50*time.Millisecond)
	defer cancel()
	if _, err := f.Run(ctx, ""); !errors.Is(err, ErrStopped) {
		t.Errorf("a run whose caller left while it waited: %v", err)
	}
	for range BackgroundSlots {
		<-hold
	}
}
