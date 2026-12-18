package music

import (
	"bytes"
	"image"
	"image/jpeg"
	"io"
	"os"

	"github.com/roxy-media/roxy/server/internal/imaging"
)

// A square cover set in the middle of a wider picture, with a flat colour down each side,
// is what YouTube's song thumbnails are (1280 x 720, the album's cover in the middle), so
// it is the cover of every song downloaded from there with its thumbnail: 465 of the 944
// songs here (2026-12-17). Every tile crops a cover to a square, and asked for it by the
// square's width: the picture came 1.78 times too narrow for the part shown. A system's
// media controls and a car show it whole, bars and all. The square is what is kept.

// paddedFlat is how far a pixel of a side may be from that side's colour (of 255, in each
// of red, green and blue), and paddedOdd how many of a thousand may be further: the bars
// are flat, but the picture was a JPEG once and may be again.
const (
	paddedFlat = 10
	paddedOdd  = 5
)

// paddedEdge is how many pixels next to the square are not looked at: a JPEG's blocks
// carry a little of the cover over its edge.
const paddedEdge = 8

// squareOfPadded returns the square of a padded cover (as a JPEG) and true; for any other
// picture, nil and false. A picture is a padded cover when it is wider than tall, the
// parts beside a square in its middle are each at least a twentieth of its width, and
// both are one flat colour, the same on each side.
func squareOfPadded(data []byte) ([]byte, bool) {
	cfg, _, err := imaging.CheckConfig(data)
	if err != nil || cfg.Height < 32 || cfg.Width <= cfg.Height {
		return nil, false
	}
	side := cfg.Height
	band := (cfg.Width - side) / 2
	if band*20 < cfg.Width || band <= paddedEdge*2 {
		return nil, false
	}
	img, _, err := imaging.Decode(data) // refuses decompression bombs
	if err != nil {
		return nil, false
	}
	b := img.Bounds()
	left, okL := flatColour(img, image.Rect(b.Min.X, b.Min.Y, b.Min.X+band-paddedEdge, b.Max.Y))
	right, okR := flatColour(img, image.Rect(b.Max.X-band+paddedEdge, b.Min.Y, b.Max.X, b.Max.Y))
	if !okL || !okR || !near(left, right) {
		return nil, false
	}
	sub, ok := img.(interface {
		SubImage(image.Rectangle) image.Image
	})
	if !ok {
		return nil, false
	}
	// The square in the middle: (Width - Height) / 2 from the left, the whole height.
	x := b.Min.X + (b.Dx()-b.Dy())/2
	var buf bytes.Buffer
	if err := jpeg.Encode(&buf, sub.SubImage(image.Rect(x, b.Min.Y, x+b.Dy(), b.Max.Y)), &jpeg.Options{Quality: 90}); err != nil {
		return nil, false
	}
	return buf.Bytes(), true
}

type rgb [3]int

func near(a, b rgb) bool {
	for i := range a {
		if d := a[i] - b[i]; d > paddedFlat || d < -paddedFlat {
			return false
		}
	}
	return true
}

// flatColour says whether a part of a picture is one colour (looked at every third pixel
// each way), and which.
func flatColour(img image.Image, r image.Rectangle) (rgb, bool) {
	var px []rgb
	var sum rgb
	for y := r.Min.Y; y < r.Max.Y; y += 3 {
		for x := r.Min.X; x < r.Max.X; x += 3 {
			cr, cg, cb, _ := img.At(x, y).RGBA()
			p := rgb{int(cr >> 8), int(cg >> 8), int(cb >> 8)}
			px = append(px, p)
			for i := range sum {
				sum[i] += p[i]
			}
		}
	}
	if len(px) == 0 {
		return rgb{}, false
	}
	var mean rgb
	for i := range mean {
		mean[i] = sum[i] / len(px)
	}
	odd := 0
	for _, p := range px {
		if !near(p, mean) {
			odd++
		}
	}
	return mean, odd*1000 <= paddedOdd*len(px)
}

// coverPadded says whether the picture with this hash is a square cover padded to a wider
// picture (squareOfPadded), which a song read again keeps as its square. Each picture is
// looked at once while the server runs, and only one wider than tall is decoded.
func (s *Service) coverPadded(hash string) bool {
	if !ValidArtHash(hash) {
		return false
	}
	s.paddedMu.Lock()
	known, asked := s.padded[hash]
	s.paddedMu.Unlock()
	if asked {
		return known
	}
	padded := false
	if data, err := readStored(s.art.Path(hash)); err == nil {
		_, padded = squareOfPadded(data)
	}
	s.paddedMu.Lock()
	if s.padded == nil || len(s.padded) >= maxMemo {
		s.padded = map[string]bool{}
	}
	s.padded[hash] = padded
	s.paddedMu.Unlock()
	return padded
}

// readStored reads a picture of the store when it is wider than tall, nil else: its head
// alone is read first (a scan looks at every song's picture; only a wider one needs more).
func readStored(path string) ([]byte, error) {
	f, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	head := make([]byte, 64<<10)
	n, _ := io.ReadFull(f, head)
	if cfg, _, err := imaging.CheckConfig(head[:n]); err == nil && cfg.Width <= cfg.Height {
		return nil, nil
	}
	rest, err := io.ReadAll(io.LimitReader(f, maxArtBytes))
	if err != nil {
		return nil, err
	}
	return append(head[:n], rest...), nil
}
