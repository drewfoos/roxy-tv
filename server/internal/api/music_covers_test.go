package api

import (
	"bytes"
	"context"
	"image"
	"image/color"
	"image/png"
	"os"
	"path/filepath"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/safefs"
)

func pngOf(t *testing.T, w, h int) []byte {
	t.Helper()
	img := image.NewRGBA(image.Rect(0, 0, w, h))
	for i := 0; i < w*h; i += 7 {
		img.Set(i%w, i/w, color.RGBA{uint8(i), uint8(i >> 3), 90, 255})
	}
	var buf bytes.Buffer
	if err := png.Encode(&buf, img); err != nil {
		t.Fatal(err)
	}
	return buf.Bytes()
}

// A smaller copy of a cover is made once however many ask for it together, a few pictures
// at a time, and never again for a picture that cannot be made smaller. Before, every
// request that found no copy decoded the picture for itself (a large cover is hundreds of
// megabytes while that happens, and a page asks for all its covers at once), and a cover
// that did not decode was decoded again at every request, for good.
func TestCoverCopiesAreMadeOnceAndAFewAtATime(t *testing.T) {
	dir := t.TempDir()
	safefs.Init(dir) // copies are written through it
	var decodes, active, most atomic.Int64
	coverResizing = func() {
		decodes.Add(1)
		n := active.Add(1)
		for {
			m := most.Load()
			if n <= m || most.CompareAndSwap(m, n) {
				break
			}
		}
		time.Sleep(40 * time.Millisecond)
		active.Add(-1)
	}
	t.Cleanup(func() { coverResizing = nil })
	c := newCoverResizer(2)
	ctx := context.Background()

	// Forty requests for one copy: one decode, and all of them get the copy.
	one := filepath.Join(dir, "one")
	if err := os.WriteFile(one, pngOf(t, 900, 900), 0o644); err != nil {
		t.Fatal(err)
	}
	var wg sync.WaitGroup
	var got atomic.Int64
	for i := 0; i < 40; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			if c.smaller(ctx, one, one+".w160.jpg", 160) {
				got.Add(1)
			}
		}()
	}
	wg.Wait()
	if decodes.Load() != 1 || got.Load() != 40 {
		t.Errorf("forty requests for one copy: %d decodes, %d got it; want 1 and 40", decodes.Load(), got.Load())
	}
	if st, err := os.Stat(one + ".w160.jpg"); err != nil || st.Size() == 0 {
		t.Errorf("the copy was not written: %v", err)
	}

	// Twelve different pictures at once: never more than two being decoded.
	decodes.Store(0)
	for i := 0; i < 12; i++ {
		p := filepath.Join(dir, "many"+string(rune('a'+i)))
		if err := os.WriteFile(p, pngOf(t, 400, 400), 0o644); err != nil {
			t.Fatal(err)
		}
		wg.Add(1)
		go func() { defer wg.Done(); c.smaller(ctx, p, p+".w160.jpg", 160) }()
	}
	wg.Wait()
	if decodes.Load() != 12 || most.Load() > 2 {
		t.Errorf("twelve pictures: %d decodes, %d at once at most; want 12 and no more than 2", decodes.Load(), most.Load())
	}

	// A picture whose header is a picture's and whose body is not: tried once, then left.
	decodes.Store(0)
	broken := filepath.Join(dir, "broken")
	whole := pngOf(t, 700, 700)
	if err := os.WriteFile(broken, whole[:len(whole)/3], 0o644); err != nil {
		t.Fatal(err)
	}
	for i := 0; i < 25; i++ {
		if c.smaller(ctx, broken, broken+".w160.jpg", 160) {
			t.Fatal("a picture that does not decode gave a copy")
		}
	}
	if decodes.Load() != 1 {
		t.Errorf("a picture that does not decode was decoded %d times in 25 requests, want once", decodes.Load())
	}

	// A picture no wider than what is asked for: no copy, no decode, nothing written.
	decodes.Store(0)
	small := filepath.Join(dir, "small")
	if err := os.WriteFile(small, pngOf(t, 150, 150), 0o644); err != nil {
		t.Fatal(err)
	}
	for _, w := range []int{160, 320, 3840} {
		variant := small + ".w" + string(rune('0'+w%10)) + ".jpg"
		if c.smaller(ctx, small, variant, w) {
			t.Errorf("a 150 px picture got a %d px copy", w)
		}
		if _, err := os.Stat(variant); err == nil {
			t.Errorf("a copy no smaller than the picture was written (%d px)", w)
		}
	}
	if decodes.Load() != 0 {
		t.Errorf("a picture that needs no copy was decoded %d times", decodes.Load())
	}

	// Somebody who stops waiting is let go, and the copy is still made for the next.
	gone, cancel := context.WithCancel(ctx)
	cancel()
	late := filepath.Join(dir, "late")
	if err := os.WriteFile(late, pngOf(t, 500, 500), 0o644); err != nil {
		t.Fatal(err)
	}
	full := newCoverResizer(1)
	full.slots <- struct{}{} // the one place is taken
	if full.smaller(gone, late, late+".w160.jpg", 160) {
		t.Error("a request that had gone away got a copy")
	}
	<-full.slots
	if !full.smaller(ctx, late, late+".w160.jpg", 160) {
		t.Error("the next request for it did not get the copy")
	}
}
