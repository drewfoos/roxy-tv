package manga

import (
	"context"
	"fmt"
	"image"
	"image/color"
	"os"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

func TestBacksAreNamedByTheirCovers(t *testing.T) {
	run := func(n int, cover string) []model.MangaVolume {
		out := make([]model.MangaVolume, n)
		for i := range out {
			if cover != "" {
				out[i].Cover = fmt.Sprintf("%s%d", cover, i)
			}
		}
		return out
	}
	if got := len(Backs(run(BackCells*2+1, "a"))); got != 3 {
		t.Errorf("%d sheets", got)
	}
	if Backs(run(3, "")) != nil || Backs(nil) != nil {
		t.Error("no cover, no sheet")
	}
	a, b := Backs(run(BackCells+1, "a")), Backs(run(BackCells+2, "a"))
	if a[0] != b[0] || a[1] == b[1] {
		t.Error("another volume changes the sheet it is on, and no other")
	}
}

// Made by the scan, made again when one is gone, and dropped when its run is another.
func TestTheScanDrawsTheBacks(t *testing.T) {
	w := newWorld(t)
	w.volume("Akira/Akira v01.cbz", 3, 60, 90)
	w.scan()
	names := func() []string {
		for _, eds := range w.shelf().Editions {
			return Backs(eds[0].Volumes)
		}
		return nil
	}
	first := names()
	if len(first) != 1 || !there(w.svc.backsFile(first[0], 1)) || !there(w.svc.backsFile(first[0], 2)) {
		t.Fatalf("not drawn: %v", first)
	}
	if err := os.Remove(w.svc.backsFile(first[0], 2)); err != nil {
		t.Fatal(err)
	}
	if f, err := w.svc.BacksFile(context.Background(), first[0], 2); err != nil || !there(f) {
		t.Errorf("not drawn again: %v", err)
	}
	w.volume("Akira/Akira v02.cbz", 4, 70, 90)
	w.scan()
	if there(w.svc.backsFile(first[0], 1)) || !there(w.svc.backsFile(names()[0], 1)) {
		t.Error("the old sheet stays, or there is no new one")
	}
}

// A cell is the slice of the cover, in its colours.
func TestABackIsASliceOfItsCover(t *testing.T) {
	cover := image.NewRGBA(image.Rect(0, 0, 320, 480))
	for y := range 480 {
		for x := range 320 {
			cover.SetRGBA(x, y, color.RGBA{uint8(x / 2), uint8(y / 2), 0, 255})
		}
	}
	sheet := image.NewRGBA(image.Rect(0, 0, 256, 480))
	backOf(sheet, image.Rect(128, 0, 256, 480), cover)
	left, right := sheet.RGBAAt(128, 240), sheet.RGBAAt(255, 240)
	if left.R < 26 || left.R > 31 || right.R < 90 || right.R > 95 || left.G < 118 || left.G > 122 {
		t.Errorf("%v %v", left, right)
	}
	if (sheet.RGBAAt(127, 10) != color.RGBA{}) {
		t.Error("it ran into the next cell")
	}
}
