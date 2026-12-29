// Package imaging holds the small image helpers the server needs (poster resizing)
// without pulling in an image library.
package imaging

import (
	"image"
	"image/color"
)

// Resize scales img to width w (height follows the aspect ratio) with a box filter:
// each output pixel is the mean of the source pixels it covers. Images are never
// enlarged; a w at or above the source width returns the source unchanged.
//
// The kinds a picture nearly always is are read straight from their bytes: asked for one
// pixel at a time through image.Image, making a page small took longer than unpacking it.
func Resize(img image.Image, w int) image.Image {
	b := img.Bounds()
	sw, sh := b.Dx(), b.Dy()
	if w <= 0 || sw == 0 || sh == 0 || w >= sw {
		return img
	}
	h := (sh*w + sw/2) / sw
	if h < 1 {
		h = 1
	}
	dst := image.NewRGBA(image.Rect(0, 0, w, h))
	switch src := img.(type) {
	case *image.YCbCr:
		if resizeYCbCr(dst, src) {
			return dst
		}
	case *image.Gray:
		resizeGray(dst, src)
		return dst
	case *image.RGBA:
		resizeRGBA(dst, src)
		return dst
	}
	resizeAny(dst, img)
	return dst
}

func resizeAny(dst *image.RGBA, img image.Image) {
	b, w, h := img.Bounds(), dst.Rect.Dx(), dst.Rect.Dy()
	sw, sh := b.Dx(), b.Dy()
	for dy := 0; dy < h; dy++ {
		y0, y1 := dy*sh/h, (dy+1)*sh/h
		if y1 <= y0 {
			y1 = y0 + 1
		}
		for dx := 0; dx < w; dx++ {
			x0, x1 := dx*sw/w, (dx+1)*sw/w
			if x1 <= x0 {
				x1 = x0 + 1
			}
			var r, g, bl, a, n uint64
			for y := y0; y < y1; y++ {
				for x := x0; x < x1; x++ {
					cr, cg, cb, ca := img.At(b.Min.X+x, b.Min.Y+y).RGBA()
					r += uint64(cr)
					g += uint64(cg)
					bl += uint64(cb)
					a += uint64(ca)
					n++
				}
			}
			dst.SetRGBA(dx, dy, color.RGBA{uint8(r / n >> 8), uint8(g / n >> 8), uint8(bl / n >> 8), uint8(a / n >> 8)})
		}
	}
}

// cell is which source pixels, along one side of have, pixel i of want stands for.
func cell(i, have, want int) (from, to int) {
	from, to = i*have/want, (i+1)*have/want
	return from, max(to, from+1)
}

func resizeGray(dst *image.RGBA, src *image.Gray) {
	w, h, sw, sh := dst.Rect.Dx(), dst.Rect.Dy(), src.Rect.Dx(), src.Rect.Dy()
	for dy := range h {
		y0, y1 := cell(dy, sh, h)
		for dx := range w {
			x0, x1 := cell(dx, sw, w)
			var sum int
			for y := y0; y < y1; y++ {
				for _, v := range src.Pix[y*src.Stride+x0 : y*src.Stride+x1] {
					sum += int(v)
				}
			}
			v := uint8(sum / ((y1 - y0) * (x1 - x0)))
			dst.SetRGBA(dx, dy, color.RGBA{v, v, v, 255})
		}
	}
}

func resizeRGBA(dst, src *image.RGBA) {
	w, h, sw, sh := dst.Rect.Dx(), dst.Rect.Dy(), src.Rect.Dx(), src.Rect.Dy()
	for dy := range h {
		y0, y1 := cell(dy, sh, h)
		for dx := range w {
			x0, x1 := cell(dx, sw, w)
			var r, g, b, a int
			for y := y0; y < y1; y++ {
				row := src.Pix[y*src.Stride+4*x0 : y*src.Stride+4*x1]
				for i := 0; i+3 < len(row); i += 4 {
					r, g, b, a = r+int(row[i]), g+int(row[i+1]), b+int(row[i+2]), a+int(row[i+3])
				}
			}
			n := (y1 - y0) * (x1 - x0)
			dst.SetRGBA(dx, dy, color.RGBA{uint8(r / n), uint8(g / n), uint8(b / n), uint8(a / n)})
		}
	}
}

// resizeYCbCr takes the means of a JPEG's own three parts and turns those into a colour
// once for each pixel made. False: a rare way of keeping the colours, left to resizeAny.
func resizeYCbCr(dst *image.RGBA, src *image.YCbCr) bool {
	across, down := 1, 1 // luma pixels for one of colour
	switch src.SubsampleRatio {
	case image.YCbCrSubsampleRatio444:
	case image.YCbCrSubsampleRatio422:
		across = 2
	case image.YCbCrSubsampleRatio420:
		across, down = 2, 2
	case image.YCbCrSubsampleRatio440:
		down = 2
	default:
		return false
	}
	w, h, sw, sh := dst.Rect.Dx(), dst.Rect.Dy(), src.Rect.Dx(), src.Rect.Dy()
	left, top := src.Rect.Min.X, src.Rect.Min.Y
	for dy := range h {
		y0, y1 := cell(dy, sh, h)
		c0, c1 := (top+y0)/down-top/down, (top+y1-1)/down-top/down
		for dx := range w {
			x0, x1 := cell(dx, sw, w)
			var sum, cb, cr int
			for y := y0; y < y1; y++ {
				for _, v := range src.Y[y*src.YStride+x0 : y*src.YStride+x1] {
					sum += int(v)
				}
			}
			from, to := (left+x0)/across-left/across, (left+x1-1)/across-left/across+1
			for y := c0; y <= c1; y++ {
				blue, red := src.Cb[y*src.CStride+from:y*src.CStride+to], src.Cr[y*src.CStride+from:y*src.CStride+to]
				for i, v := range blue {
					cb += int(v)
					cr += int(red[i])
				}
			}
			n, k := (y1-y0)*(x1-x0), (c1-c0+1)*(to-from)
			r, g, b := color.YCbCrToRGB(uint8((sum+n/2)/n), uint8((cb+k/2)/k), uint8((cr+k/2)/k))
			dst.SetRGBA(dx, dy, color.RGBA{r, g, b, 255})
		}
	}
	return true
}
