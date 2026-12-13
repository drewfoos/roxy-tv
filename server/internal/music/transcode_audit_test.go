package music

import (
	"context"
	"fmt"
	"os"
	"path/filepath"
	"runtime"
	"testing"
	"time"
)

// What an audit found in the converting of songs (2026-12-13).

// A conversion whose asker left before its turn is dropped from the queue. What was to
// run it still waited for a place, outside every count: with the places held by two long
// conversions, each request that was made and left at once left one more waiting.
func TestADroppedConversionStopsWaiting(t *testing.T) {
	l := newTestLib(t)
	dir := filepath.Join(filepath.Dir(l.root), "data", "cache", "music", "converted")
	tc := NewTranscoder(l.svc.ff, dir, 1<<30)
	// Every place is taken by a conversion that is held.
	var held []string
	for i := 0; i < cap(tc.slots); i++ {
		p := l.put(fmt.Sprintf("hold%d.flac", i), song{tags: tags("title", fmt.Sprintf("H%d", i), "artist", "A")})
		os.WriteFile(p+".hold", nil, 0o644)
		held = append(held, p)
		go tc.File(l.ctx, "someone", Source{TrackID: fmt.Sprintf("h%d", i), Path: p, Size: 1, Mtime: 1}, AudioFormat{"opus", 96})
	}
	t.Cleanup(func() {
		for _, p := range held {
			os.Remove(p + ".hold")
		}
		for i := 0; i < 200 && tc.Pending() > 0; i++ {
			time.Sleep(10 * time.Millisecond)
		}
	})
	for i := 0; i < 200; i++ {
		started := 0
		for _, p := range held {
			if _, err := os.Stat(p + ".started"); err == nil {
				started++
			}
		}
		if started == len(held) {
			break
		}
		time.Sleep(10 * time.Millisecond)
	}
	q := l.put("q.flac", song{tags: tags("title", "Q", "artist", "A")})
	before := runtime.NumGoroutine()
	for i := 0; i < 300; i++ {
		ctx, cancel := context.WithCancel(l.ctx)
		cancel()
		tc.File(ctx, "x", Source{TrackID: fmt.Sprintf("q%d", i), Path: q, Size: 1, Mtime: 1}, AudioFormat{"opus", 96})
	}
	// Those that were dropped have ended (a moment for them to be seen ending).
	var after int
	for i := 0; i < 100; i++ {
		if after = runtime.NumGoroutine(); after <= before+10 {
			break
		}
		time.Sleep(10 * time.Millisecond)
	}
	if after > before+10 {
		t.Errorf("300 conversions asked for and left: %d more are waiting for a place (%d before, %d after)", after-before, before, after)
	}
	if got := tc.Pending(); got != len(held) {
		t.Errorf("pending: %d, want the %d that run", got, len(held))
	}
}

// More than two channels become stereo, also when the library does not know how many a
// file has (nothing was said then, and six channels came out as six).
func TestChannelsNotKnownStillComeOutAsStereoAtMost(t *testing.T) {
	has := func(args []string, flag, value string) bool {
		for i := 0; i+1 < len(args); i++ {
			if args[i] == flag && args[i+1] == value {
				return true
			}
		}
		return false
	}
	for _, codec := range []string{"opus", "mp3", "aac", "flac"} {
		f := AudioFormat{codec, 128}
		if a := f.args("/m/in.flac", "/c/out", 48000, 0); !has(a, "-af", "aformat=channel_layouts=mono|stereo") {
			t.Errorf("%s, channels not known: %q", codec, a)
		}
		if a := f.args("/m/in.flac", "/c/out", 48000, 6); !has(a, "-ac", "2") {
			t.Errorf("%s, six channels: %q", codec, a)
		}
		// One or two channels are left as they are.
		for _, n := range []int{1, 2} {
			a := f.args("/m/in.flac", "/c/out", 48000, n)
			if has(a, "-ac", "2") || has(a, "-af", "aformat=channel_layouts=mono|stereo") {
				t.Errorf("%s, %d channels: %q", codec, n, a)
			}
		}
	}
}
