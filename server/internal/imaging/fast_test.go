package imaging

import (
	"bytes"
	"image"
	"image/color"
	"image/jpeg"
	"testing"
)

// Read from its bytes a picture comes out as it does pixel by pixel, whatever it is kept
// as and wherever it is cut out of.
func TestResizeOfEveryKindIsTheSame(t *testing.T) {
	at := func(x, y int) color.RGBA {
		return color.RGBA{uint8(60 + x/2), uint8(60 + y/2), uint8(90 + (x+y)/4), 255}
	}
	whole := image.Rect(0, 0, 211, 173)
	rgba, gray := image.NewRGBA(whole), image.NewGray(whole)
	kinds := map[string]interface {
		image.Image
		SubImage(image.Rectangle) image.Image
	}{"rgba": rgba, "gray": gray}
	for _, r := range []image.YCbCrSubsampleRatio{image.YCbCrSubsampleRatio444, image.YCbCrSubsampleRatio422, image.YCbCrSubsampleRatio420, image.YCbCrSubsampleRatio440, image.YCbCrSubsampleRatio411} {
		kinds[r.String()] = image.NewYCbCr(whole, r)
	}
	for y := range whole.Dy() {
		for x := range whole.Dx() {
			c := at(x, y)
			rgba.SetRGBA(x, y, c)
			gray.Set(x, y, c)
			for _, k := range kinds {
				if yc, ok := k.(*image.YCbCr); ok {
					yy, cb, cr := color.RGBToYCbCr(c.R, c.G, c.B)
					yc.Y[yc.YOffset(x, y)], yc.Cb[yc.COffset(x, y)], yc.Cr[yc.COffset(x, y)] = yy, cb, cr
				}
			}
		}
	}
	for name, k := range kinds {
		for _, part := range []image.Rectangle{whole, image.Rect(13, 7, 150, 160)} {
			img := k.SubImage(part)
			got := Resize(img, 40).(*image.RGBA)
			want := image.NewRGBA(got.Rect)
			resizeAny(want, img)
			for i := range got.Pix {
				if d := int(got.Pix[i]) - int(want.Pix[i]); d < -3 || d > 3 {
					t.Fatalf("%s %v: byte %d is %d, not %d", name, part, i, got.Pix[i], want.Pix[i])
				}
			}
		}
	}
}

func BenchmarkSmallPage(b *testing.B) {
	src := image.NewYCbCr(image.Rect(0, 0, 2130, 3056), image.YCbCrSubsampleRatio420)
	for i := range src.Y {
		src.Y[i] = uint8(i*7 ^ i>>5)
	}
	var buf bytes.Buffer
	_ = jpeg.Encode(&buf, src, nil)
	b.Run("decode", func(b *testing.B) {
		for b.Loop() {
			_, _, _ = Decode(buf.Bytes())
		}
	})
	img, _, _ := Decode(buf.Bytes())
	b.Run("resize", func(b *testing.B) {
		for b.Loop() {
			Resize(img, 240)
		}
	})
}
