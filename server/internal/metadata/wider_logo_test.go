package metadata

import (
	"bytes"
	"context"
	"image"
	"image/png"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

func pngSized(t *testing.T, w, h int) []byte {
	t.Helper()
	var buf bytes.Buffer
	if err := png.Encode(&buf, image.NewRGBA(image.Rect(0, 0, w, h))); err != nil {
		t.Fatal(err)
	}
	return buf.Bytes()
}

// A logo kept 500 px wide is drawn soft on a phone's title page: it is fetched again at
// the size taken now, once, and one the admin chose stays.
func TestALogoKeptSmallIsFetchedAgain(t *testing.T) {
	ctx := context.Background()
	h := newPictureHost(t, map[string][]byte{
		"/t/p/w500/a.png": pngSized(t, 500, 200),
		"/t/p/w780/a.png": pngSized(t, 780, 312),
		"/t/p/w500/b.png": pngSized(t, 500, 200),
		"/t/p/w780/b.png": pngSized(t, 780, 312),
	}, nil)
	f := imageFixture(t, false, h)
	logo := func(id string) store.ItemImage {
		t.Helper()
		img, err := f.st.GetItemImage(ctx, id, "logo")
		if err != nil || img == nil {
			t.Fatalf("%s has no logo (%v)", id, err)
		}
		return *img
	}
	for _, id := range []string{"film", "chosen"} {
		if err := f.st.UpsertItem(ctx, &model.Item{ID: id, GUID: id, LibraryID: f.lib.ID, Type: model.TypeMovie, Title: id}); err != nil {
			t.Fatal(err)
		}
	}
	f.svc.fetchImage(ctx, "film", "logo", h.url("/t/p/w500/a.png"))
	if err := f.svc.SetImage(ctx, "chosen", "logo", h.url("/t/p/w500/b.png")); err != nil {
		t.Fatal(err)
	}
	if !f.svc.WiderLogo(ctx, logo("film")) || logo("film").Width != 780 {
		t.Fatalf("the film's logo is %d px wide", logo("film").Width)
	}
	if f.svc.WiderLogo(ctx, logo("film")) || h.times("/t/p/w780/a.png") != 1 {
		t.Fatal("a logo of the size taken now was fetched again")
	}
	if f.svc.WiderLogo(ctx, logo("chosen")) || logo("chosen").Width != 500 {
		t.Fatal("the logo the admin chose was replaced")
	}
}
