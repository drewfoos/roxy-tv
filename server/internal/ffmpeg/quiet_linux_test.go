package ffmpeg

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

// fakeFFmpeg writes a stand-in ffmpeg running script.
func fakeFFmpeg(t *testing.T, script string) *FFmpeg {
	t.Helper()
	p := filepath.Join(t.TempDir(), "ffmpeg")
	if err := os.WriteFile(p, []byte("#!/bin/sh\n"+script), 0o755); err != nil {
		t.Fatal(err)
	}
	return &FFmpeg{FFmpeg: p, FFprobe: p}
}

func shortenQuiet(t *testing.T, to time.Duration) {
	t.Helper()
	old := QuietLimit
	QuietLimit = to
	t.Cleanup(func() { QuietLimit = old })
}

// A background run that makes no progress (no processor time: stuck on a drive that
// stopped answering, in a GPU's driver) is stopped and said to have been stopped, not
// left holding its place among the background runs for half an hour.
func TestABackgroundRunThatMakesNoProgressIsStopped(t *testing.T) {
	shortenQuiet(t, 400*time.Millisecond)
	ff := fakeFFmpeg(t, "exec sleep 60\n")
	began := time.Now()
	_, err := ff.Run(Background(context.Background()), "", "-i", "/media/stuck.mkv", "-f", "null", "-")
	if err == nil {
		t.Fatal("a run that never moved ended well")
	}
	if took := time.Since(began); took > 10*time.Second {
		t.Fatalf("stopped after %v", took)
	}
	if !errors.Is(err, ErrStopped) || !strings.Contains(err.Error(), "no progress") {
		t.Errorf("the error does not say it was stopped for making no progress: %v", err)
	}
	// The other ways a background run is made watch the same.
	began = time.Now()
	if err := ff.RunLinesLow(context.Background(), func([]byte) {}, "-i", "/media/stuck.flac"); !errors.Is(err, ErrStopped) {
		t.Errorf("RunLinesLow: %v", err)
	}
	if _, err := ff.RunCombined(Background(context.Background()), "-i", "/media/stuck.mkv"); !errors.Is(err, ErrStopped) {
		t.Errorf("RunCombined: %v", err)
	}
	if took := time.Since(began); took > 10*time.Second {
		t.Errorf("stopped after %v", took)
	}
}

// A run that works is never taken for one that does not, however long it takes; and a
// run somebody waits for is not watched (it has limits of its own).
func TestABackgroundRunThatWorksIsNotStopped(t *testing.T) {
	shortenQuiet(t, 300*time.Millisecond)
	busy := fakeFFmpeg(t, "i=0; while [ $i -lt 2000000 ]; do i=$((i+1)); done\n")
	began := time.Now()
	if _, err := busy.Run(Background(context.Background()), "", "-i", "/media/a.mkv"); err != nil {
		t.Fatalf("a busy run was stopped: %v", err)
	}
	if time.Since(began) < 600*time.Millisecond {
		t.Skip("the busy stand-in ended too soon to say anything on this machine")
	}
	sleepy := fakeFFmpeg(t, "sleep 1\n")
	if _, err := sleepy.Run(context.Background(), "", "-i", "/media/a.mkv"); err != nil {
		t.Errorf("a run somebody waits for was stopped: %v", err)
	}
}
