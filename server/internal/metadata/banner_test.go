package metadata

import (
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

// A title's banner was its best voted textless backdrop, whatever its size: 1280 px for
// some, drawn 2150 px wide on a wide monitor, with a 4K one a vote below it.
func TestTheBannerIsAWideBackdrop(t *testing.T) {
	for _, c := range []struct {
		widths []int
		want   int
	}{
		{[]int{1280, 1920, 3840, 3840}, 2},    // wide enough, not the first that is wider
		{[]int{2560, 3840}, 0},                // the best voted is wide enough
		{[]int{1280, 1431, 1920}, 2},          // none is: 1080p before less
		{[]int{1920, 1920}, 0},                // no gain, no change
		{[]int{1920, 1, 1, 1, 1, 1, 3840}, 0}, // too far down
		{[]int{0, 0}, 0},                      // unknown
		{nil, 0},
	} {
		if got := BannerPick(c.widths); got != c.want {
			t.Errorf("%v: %d, want %d", c.widths, got, c.want)
		}
	}
	r := &Result{Images: map[string]string{}}
	NewTMDB("k").setImages(r, "/p.jpg", "/own.jpg", &tmdbImages{Backdrops: []tmdbImage{
		{FilePath: "/words.jpg", Lang: "en", Width: 3840}, {FilePath: "/small.jpg", Width: 1280}, {FilePath: "/wide.jpg", Lang: "xx", Width: 3840}}})
	orig := "https://image.tmdb.org/t/p/original"
	if got := strings.Join(r.imageChoices("backdrop"), " "); got != orig+"/wide.jpg "+orig+"/small.jpg "+orig+"/own.jpg" {
		t.Errorf("choices %s", got)
	}
}

// A narrow backdrop kept from before gives way to the wider one that is chosen now, once;
// a chosen one that is no wider, or one an admin picked, changes nothing.
func TestANarrowBackdropGivesWayToAWiderOne(t *testing.T) {
	h := newPictureHost(t, map[string][]byte{
		"/small.jpg": jpegSized(t, 1280, 720), "/wide.jpg": jpegSized(t, BannerWidth+60, 1440), "/other.jpg": jpegSized(t, 1280, 720)}, nil)
	f := imageFixture(t, false, h)
	kept := func() string {
		img, err := f.st.GetItemImage(f.ctx, "series", "backdrop")
		if err != nil || img == nil {
			t.Fatalf("no backdrop: %v", err)
		}
		return strings.TrimPrefix(img.SourceURL, h.srv.URL)
	}
	fetch := func(paths ...string) {
		for i := range paths {
			paths[i] = h.url(paths[i])
		}
		f.svc.fetchImageFrom(f.ctx, "series", "backdrop", paths)
	}
	fetch("/small.jpg")
	fetch("/other.jpg", "/small.jpg")
	if kept() != "/small.jpg" {
		t.Errorf("no wider: kept %s, want the one that was there", kept())
	}
	fetch("/wide.jpg", "/small.jpg")
	if kept() != "/wide.jpg" {
		t.Errorf("kept %s, want the wider", kept())
	}
	n := h.times("/wide.jpg")
	fetch("/wide.jpg", "/small.jpg")
	fetch("/small.jpg", "/wide.jpg")
	if h.times("/wide.jpg") != n || kept() != "/wide.jpg" {
		t.Errorf("fetched again, or gave way to a narrower: %s", kept())
	}
	if err := f.svc.SetImage(f.ctx, "series", "backdrop", h.url("/small.jpg")); err != nil {
		t.Fatal(err)
	}
	fetch("/wide.jpg", "/small.jpg")
	if kept() != "/small.jpg" {
		t.Errorf("an admin's choice was replaced by %s", kept())
	}
}

// A title looked up before is looked up once more for it, not a week later.
func TestATitleWithANarrowBackdropIsLookedUpOnceMore(t *testing.T) {
	f := newFixture(t, false)
	before, after := widerBackdropsSince.Add(-time.Hour), widerBackdropsSince.Add(time.Hour)
	it := func(at time.Time) *model.Item {
		return &model.Item{ID: "series", Type: model.TypeSeries, ProviderIDs: map[string]string{"tmdb": "2"}, MetadataRefreshedAt: &at}
	}
	set := func(width int, locked bool) {
		t.Helper()
		if err := f.st.SetItemImage(f.ctx, store.ItemImage{ItemID: "series", Type: "backdrop", Path: "/x.jpg", Width: width, Height: 720, SourceURL: "https://image.tmdb.org/t/p/original/x.jpg", Locked: locked}); err != nil {
			t.Fatal(err)
		}
	}
	set(1280, false)
	if !f.svc.narrowBackdrop(f.ctx, it(before)) {
		t.Error("a narrow one from before is not looked up again")
	}
	if f.svc.narrowBackdrop(f.ctx, it(after)) {
		t.Error("looked up again and again")
	}
	set(1280, true)
	if f.svc.narrowBackdrop(f.ctx, it(before)) {
		t.Error("an admin's choice is looked up again")
	}
	set(3840, false)
	if f.svc.narrowBackdrop(f.ctx, it(before)) {
		t.Error("a wide one is looked up again")
	}
}
