package manga

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"image"
	"image/color"
	"image/draw"
	"image/jpeg"
	"log/slog"
	"os"
	"path/filepath"
	"strings"
	"time"

	"github.com/roxy-media/roxy/server/internal/imaging"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/music"
	"github.com/roxy-media/roxy/server/internal/room"
	"github.com/roxy-media/roxy/server/internal/safefs"
)

// The backs of a shelf's books, many on one picture. A shelf shows every volume of the
// library at once and of each only a slice of its cover: a picture apiece was 236 requests
// (six at a time over HTTP/1.1), each for a whole cover of which a quarter was seen, and
// the first to open the page waited for every small copy to be made, two at a time.
//
// A sheet is one row of cells, a cell a book, named by a hash of its covers: another cover
// is another name, so a browser keeps a sheet for good. They are made after every scan.
const (
	BackWidth  = 64  // a cell, in CSS pixels: a little wider than the thickest book
	BackHeight = 240 // as high as a book stands on a desktop
	BackCells  = 40  // books on a sheet; a longer run has several
	backRule   = "1" // raise when a sheet is drawn differently
	backFrom   = 320 // the copies of covers the slices are cut from, which a book pulled out shows
)

// ErrNoBacks: no run of books has a sheet by that name.
var ErrNoBacks = errors.New("no such sheet")

// Backs names the sheets of a run of volumes, in order; none for a run without a cover.
func Backs(volumes []model.MangaVolume) []string {
	var out []string
	some := false
	for i := 0; i < len(volumes); i += BackCells {
		part := volumes[i:min(i+BackCells, len(volumes))]
		h := sha256.New()
		fmt.Fprintf(h, "backs %s\n", backRule)
		for _, v := range part {
			some = some || v.Cover != ""
			fmt.Fprintln(h, v.Cover)
		}
		out = append(out, hex.EncodeToString(h.Sum(nil)[:20]))
	}
	if !some {
		return nil
	}
	return out
}

func (s *Service) backsDir() string { return filepath.Join(filepath.Dir(s.art.Dir()), "backs") }

func (s *Service) backsFile(name string, scale int) string {
	return filepath.Join(s.backsDir(), fmt.Sprintf("%s.%dx.jpg", name, scale))
}

// BacksFile is where a sheet is, at one or two pixels for each CSS pixel; made now when a
// scan has not come to it yet.
func (s *Service) BacksFile(ctx context.Context, name string, scale int) (string, error) {
	if !music.ValidArtHash(name) {
		return "", ErrNoBacks
	}
	file := s.backsFile(name, scale)
	if there(file) {
		return file, nil
	}
	shelf, err := s.store.MangaShelfOf(ctx, "", "")
	if err != nil {
		return "", err
	}
	for _, eds := range shelf.Editions {
		for _, e := range eds {
			for i, n := range Backs(e.Volumes) {
				if n == name {
					return file, s.makeBacks(ctx, name, e.Volumes[i*BackCells:min((i+1)*BackCells, len(e.Volumes))])
				}
			}
		}
	}
	return "", ErrNoBacks
}

func there(file string) bool {
	fi, err := os.Stat(file)
	return err == nil && fi.Size() > 0
}

// makeBacks draws a sheet at both sizes. One is made at a time: they are asked for together.
func (s *Service) makeBacks(ctx context.Context, name string, volumes []model.MangaVolume) error {
	select {
	case s.backs <- struct{}{}:
		defer func() { <-s.backs }()
	case <-ctx.Done():
		return ctx.Err()
	}
	if there(s.backsFile(name, 1)) && there(s.backsFile(name, 2)) {
		return nil // (whoever was before made it)
	}
	if err := room.Check(s.art.Dir()); err != nil {
		return err
	}
	const w, h = 2 * BackWidth, 2 * BackHeight
	sheet := image.NewRGBA(image.Rect(0, 0, w*len(volumes), h))
	draw.Draw(sheet, sheet.Bounds(), image.NewUniform(color.RGBA{0x2a, 0x2a, 0x33, 0xff}), image.Point{}, draw.Src)
	for i, v := range volumes {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		if v.Cover == "" {
			continue
		}
		img, err := s.smallCover(v.Cover)
		if err != nil {
			slog.Debug("manga: a book has no back", "volume", v.ID, "err", err)
			continue
		}
		backOf(sheet, image.Rect(i*w, 0, (i+1)*w, h), img)
	}
	if err := safefs.MkdirAll(s.backsDir(), 0o755); err != nil {
		return err
	}
	for scale, img := range map[int]image.Image{2: sheet, 1: imaging.Resize(sheet, w*len(volumes)/2)} {
		var buf bytes.Buffer
		if err := jpeg.Encode(&buf, img, &jpeg.Options{Quality: 80}); err != nil {
			return err
		}
		if err := safefs.WriteFileAtomic(s.backsFile(name, scale), buf.Bytes(), 0o644); err != nil {
			return err
		}
	}
	return nil
}

// smallCover reads the small copy of a cover, made and kept if there is none.
func (s *Service) smallCover(hash string) (image.Image, error) {
	if !music.ValidArtHash(hash) {
		return nil, ErrNoBacks
	}
	small := music.CopyPath(s.art.Path(hash), backFrom)
	if data, err := os.ReadFile(small); err == nil {
		if img, _, err := imaging.Decode(data); err == nil {
			return img, nil
		}
	}
	data, err := os.ReadFile(s.art.Path(hash))
	if err != nil {
		return nil, err
	}
	img, _, err := imaging.Decode(data)
	if err != nil {
		return nil, err
	}
	if img.Bounds().Dx() <= backFrom {
		return img, nil
	}
	img = imaging.Resize(img, backFrom)
	var buf bytes.Buffer
	if err := jpeg.Encode(&buf, img, &jpeg.Options{Quality: 85}); err != nil {
		return nil, err
	}
	return img, safefs.WriteFileAtomic(small, buf.Bytes(), 0o644)
}

// backOf draws a slice of a cover into a cell, as high as the cover: from a third of the
// way across, where a cover most often has its people.
func backOf(sheet *image.RGBA, cell image.Rectangle, cover image.Image) {
	b := cover.Bounds()
	scale := float64(b.Dy()) / float64(cell.Dy())
	wide := float64(cell.Dx()) * scale
	left := max(0, (float64(b.Dx())-wide)*0.3)
	for y := range cell.Dy() {
		sy := (float64(y)+0.5)*scale - 0.5
		for x := range cell.Dx() {
			sheet.SetRGBA(cell.Min.X+x, cell.Min.Y+y, between(cover, left+(float64(x)+0.5)*scale-0.5, sy))
		}
	}
}

// between is the colour at a place between four pixels.
func between(img image.Image, x, y float64) color.RGBA {
	b := img.Bounds()
	x, y = min(max(x, 0), float64(b.Dx()-1)), min(max(y, 0), float64(b.Dy()-1))
	x0, y0 := int(x), int(y)
	x1, y1 := min(x0+1, b.Dx()-1), min(y0+1, b.Dy()-1)
	fx, fy := x-float64(x0), y-float64(y0)
	var out [3]float64
	for _, p := range [4]struct {
		x, y int
		k    float64
	}{{x0, y0, (1 - fx) * (1 - fy)}, {x1, y0, fx * (1 - fy)}, {x0, y1, (1 - fx) * fy}, {x1, y1, fx * fy}} {
		r, g, bl, _ := img.At(b.Min.X+p.x, b.Min.Y+p.y).RGBA()
		out[0] += float64(r>>8) * p.k
		out[1] += float64(g>>8) * p.k
		out[2] += float64(bl>>8) * p.k
	}
	return color.RGBA{uint8(out[0] + 0.5), uint8(out[1] + 0.5), uint8(out[2] + 0.5), 0xff}
}

// makeAllBacks makes the sheets that are missing and drops those of no run any more.
func (s *Service) makeAllBacks(ctx context.Context) error {
	shelf, err := s.store.MangaShelfOf(ctx, "", "")
	if err != nil {
		return err
	}
	started, made := time.Now(), 0
	keep := map[string]bool{}
	for _, eds := range shelf.Editions {
		for _, e := range eds {
			for i, name := range Backs(e.Volumes) {
				keep[name] = true
				if there(s.backsFile(name, 1)) && there(s.backsFile(name, 2)) {
					continue
				}
				if err := s.makeBacks(ctx, name, e.Volumes[i*BackCells:min((i+1)*BackCells, len(e.Volumes))]); err != nil {
					return err
				}
				made++
			}
		}
	}
	if made > 0 {
		slog.Info("manga: the shelf's books drawn", "sheets", made, "took", time.Since(started).Round(time.Millisecond))
	}
	old, err := os.ReadDir(s.backsDir())
	if err != nil {
		return nil //nolint:nilerr // (none was ever made)
	}
	for _, f := range old {
		if name, _, _ := strings.Cut(f.Name(), "."); music.ValidArtHash(name) && !keep[name] {
			_ = os.Remove(filepath.Join(s.backsDir(), f.Name()))
		}
	}
	return nil
}
