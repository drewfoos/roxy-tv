package api

import (
	"bytes"
	"context"
	"image"
	"image/color"
	"image/jpeg"
	"image/png"
	"math/rand"
	"os"
	"path/filepath"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/safefs"
)

// detailed: a picture like a photograph (smooth shading with a little grain), as a cover is:
// one colour, or a regular pattern, packs smaller as a PNG than as a JPEG.
func detailed(w, h int) *image.RGBA {
	img := image.NewRGBA(image.Rect(0, 0, w, h))
	rng := rand.New(rand.NewSource(1))
	for y := 0; y < h; y++ {
		for x := 0; x < w; x++ {
			g := func(base int) uint8 { return uint8(max(0, min(255, base+rng.Intn(17)-8))) }
			img.Set(x, y, color.RGBA{g(x * 200 / w), g(y * 200 / h), g(120 + (x+y)*60/(w+h)), 255})
		}
	}
	return img
}

func jpegOf(t *testing.T, w, h int) []byte {
	t.Helper()
	var buf bytes.Buffer
	if err := jpeg.Encode(&buf, detailed(w, h), &jpeg.Options{Quality: 90}); err != nil {
		t.Fatal(err)
	}
	return buf.Bytes()
}

// A PNG cover no wider than what is asked for (most covers are 1280 px PNGs: 510 KB
// where the same picture as a JPEG is 103 KB; a banner or a large screen asked for them
// whole) is copied once as a JPEG at its own size, when that is the lighter.
func TestAPNGCoverIsSentAsALighterJPEG(t *testing.T) {
	dir := t.TempDir()
	safefs.Init(dir)
	c := newCoverResizer(2)
	ctx := context.Background()
	var b bytes.Buffer
	if err := png.Encode(&b, detailed(640, 640)); err != nil {
		t.Fatal(err)
	}
	cover := filepath.Join(dir, "cover")
	if err := os.WriteFile(cover, b.Bytes(), 0o644); err != nil {
		t.Fatal(err)
	}
	variant := cover + ".w960.jpg"
	if !c.smaller(ctx, cover, variant, 960) {
		t.Fatal("a 640 px PNG asked for at 960 px: no lighter copy")
	}
	data, err := os.ReadFile(variant)
	if err != nil {
		t.Fatal(err)
	}
	img, format, err := image.Decode(bytes.NewReader(data))
	if err != nil || format != "jpeg" || img.Bounds().Dx() != 640 {
		t.Fatalf("the copy: %v, %s, %v; want a 640 px JPEG", err, format, img)
	}
	if len(data)*2 > b.Len() {
		t.Errorf("the copy is %d bytes of the PNG's %d", len(data), b.Len())
	}
	// A PNG that is lighter than its JPEG (a small flat picture: a JPEG's tables alone
	// outweigh it) is sent as it is.
	var flat bytes.Buffer
	if err := png.Encode(&flat, image.NewRGBA(image.Rect(0, 0, 64, 64))); err != nil {
		t.Fatal(err)
	}
	plain := filepath.Join(dir, "plain")
	if err := os.WriteFile(plain, flat.Bytes(), 0o644); err != nil {
		t.Fatal(err)
	}
	if c.smaller(ctx, plain, plain+".w320.jpg", 320) {
		t.Error("a PNG lighter than its JPEG got a copy")
	}
}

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

	// A JPEG no wider than what is asked for: no copy, no decode, nothing written.
	decodes.Store(0)
	small := filepath.Join(dir, "small")
	if err := os.WriteFile(small, jpegOf(t, 150, 150), 0o644); err != nil {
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
