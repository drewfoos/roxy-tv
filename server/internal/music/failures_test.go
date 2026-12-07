package music

import (
	"context"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"sync/atomic"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/safefs"
)

// What failed is remembered for a while and then let go, and the memory has an end.
func TestFailuresAreRememberedForAWhile(t *testing.T) {
	now := time.Unix(1_800_000_000, 0)
	f := newFailures(time.Hour, 8)
	f.now = func() time.Time { return now }
	if f.has("a") {
		t.Fatal("remembered before it happened")
	}
	f.add("a")
	if !f.has("a") || f.has("b") {
		t.Fatal("a failure: remembered for itself and nothing else")
	}
	now = now.Add(59 * time.Minute)
	if !f.has("a") {
		t.Fatal("forgotten before its time")
	}
	now = now.Add(2 * time.Minute)
	if f.has("a") || f.len() != 0 {
		t.Fatalf("still remembered after its time (%d kept)", f.len())
	}
	// Never more than its size, and the newest is always in.
	for i := 0; i < 100; i++ {
		key := fmt.Sprint("k", i)
		f.add(key)
		if !f.has(key) || f.len() > 8 {
			t.Fatalf("after %d failures: %d kept, the newest remembered: %v", i+1, f.len(), f.has(key))
		}
	}
}

// A file whose shape cannot be drawn is not read again at every look at the song: it was,
// an ffmpeg run each time. The file changed is another file; and after a while it is
// tried again by itself.
func TestAFileWithNoShapeIsNotReadAgain(t *testing.T) {
	data := t.TempDir()
	safefs.Init(data)
	var reads atomic.Int32
	w := NewWavesWith(filepath.Join(data, "cache", "music", "wave"), func(ctx context.Context, path string, bucket int) ([]float64, error) {
		reads.Add(1)
		if path == "/m/broken.mp3" {
			return nil, errors.New("not a sound file")
		}
		if path == "/m/empty.mp3" {
			return nil, nil // read, and nothing in it
		}
		return []float64{-6, -26}, nil
	})
	ctx := context.Background()
	for _, path := range []string{"/m/broken.mp3", "/m/empty.mp3"} {
		reads.Store(0)
		for i := 0; i < 6; i++ {
			if _, err := w.Of(ctx, "song-9", path, 100, 7, 200000); !errors.Is(err, ErrNoWave) {
				t.Fatalf("%s: %v", path, err)
			}
		}
		if n := reads.Load(); n != 1 {
			t.Errorf("%s was read %d times in six looks, want once", path, n)
		}
		// The file replaced (another size, another time): read.
		if _, err := w.Of(ctx, "song-9", path, 101, 8, 200000); !errors.Is(err, ErrNoWave) || reads.Load() != 2 {
			t.Errorf("%s, changed: %v after %d reads", path, err, reads.Load())
		}
		w.failed = newFailures(rememberFailures, 4096) // the next file starts clean
	}
	// A song that has a shape is not touched by any of it.
	if b, err := w.Of(ctx, "song-1", "/m/a.mp3", 100, 7, 200000); err != nil || len(b) != WaveBuckets {
		t.Fatalf("a good file: %d %v", len(b), err)
	}
	// After a while the file is tried again.
	reads.Store(0)
	_, _ = w.Of(ctx, "song-9", "/m/broken.mp3", 100, 7, 200000)
	w.failed.now = func() time.Time { return time.Now().Add(rememberFailures + time.Minute) }
	_, _ = w.Of(ctx, "song-9", "/m/broken.mp3", 100, 7, 200000)
	if n := reads.Load(); n != 2 {
		t.Errorf("after a while: %d reads, want it tried again", n)
	}
}

// A file that cannot be read as a song has no record, so every pass took it for new and
// read it again: an ffprobe run and a warning every ten minutes, for good. It is read
// once; each pass still says it is there and why; and it is read again when it changes,
// when a pass is told to read everything, or when it is gone and back.
func TestAFileThatCannotBeReadIsNotReadAgainEveryPass(t *testing.T) {
	l := newTestLib(t)
	l.put("A/good.mp3", song{tags: tags("title", "Good", "artist", "A")})
	bad := l.put("A/broken.mp3", song{noProbe: true})
	res := l.scan(false)
	if res.Added != 1 || res.Failed != 1 || len(res.Problems) != 1 {
		t.Fatalf("the first pass: %+v", res)
	}
	why := res.Problems[0]

	// The same file made readable without touching it (what ffprobe says of it is kept
	// beside it in this test): a pass that read it again would now add it.
	body, _ := os.ReadFile(bad)
	fi, _ := os.Stat(bad)
	l.put("A/broken.mp3", song{tags: tags("title", "Readable Now", "artist", "A"), contents: string(body)})
	os.Chtimes(bad, fi.ModTime(), fi.ModTime())
	for i := 0; i < 3; i++ {
		res = l.scan(false)
		if res.Added != 0 || res.Failed != 1 || len(res.Problems) != 1 || res.Problems[0] != why {
			t.Fatalf("pass %d: the file was read again, or is no longer said to be there: %+v", i+2, res)
		}
	}
	if len(l.tracks()) != 1 {
		t.Fatalf("songs: %v", titles(l.tracks()))
	}
	// A pass told to read everything reads it.
	if res = l.scan(true); res.Failed != 0 || len(l.tracks()) != 2 {
		t.Fatalf("a full pass: %+v, songs %v", res, titles(l.tracks()))
	}

	// One that changes is read again.
	l.put("A/other.mp3", song{noProbe: true})
	if res = l.scan(false); res.Failed != 1 {
		t.Fatalf("another unreadable file: %+v", res)
	}
	l.put("A/other.mp3", song{tags: tags("title", "Other", "artist", "A")}) // new contents: another size
	if res = l.scan(false); res.Failed != 0 || res.Added != 1 {
		t.Fatalf("the file, changed: %+v", res)
	}
	// One that goes is forgotten: back as the very same file, it is read.
	third := l.put("A/third.mp3", song{noProbe: true})
	l.scan(false)
	body, _ = os.ReadFile(third)
	fi, _ = os.Stat(third)
	os.Remove(third)
	if res = l.scan(false); res.Failed != 0 {
		t.Fatalf("a file that is gone is still said to be unreadable: %+v", res)
	}
	l.put("A/third.mp3", song{tags: tags("title", "Third", "artist", "A"), contents: string(body)})
	os.Chtimes(third, fi.ModTime(), fi.ModTime())
	if res = l.scan(false); res.Added != 1 || res.Failed != 0 {
		t.Fatalf("gone and back: %+v", res)
	}
}
