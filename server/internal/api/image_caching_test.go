package api

import (
	"context"
	"image/color"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"testing"

	"github.com/go-chi/chi/v5"

	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/safefs"
	"github.com/roxy-media/roxy/server/internal/store"
)

// A picture asked for at the address the lists give (its version tag, ?v=, the time it
// was fetched) names those very bytes: it is kept for good. Kept a day, every picture was
// asked for again after one by the phones, the TV and the browser. Another tag, or none,
// is kept a day as before.
func TestAVersionedPictureIsKeptForGood(t *testing.T) {
	ctx := context.Background()
	data := t.TempDir()
	safefs.Init(data)
	st, err := store.Open(filepath.Join(data, "roxy.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
	cfg := &config.Config{DataDir: data}
	lib := &model.Library{Name: "Anime", Kind: model.KindSeries, Root: t.TempDir()}
	if err := st.CreateLibrary(ctx, lib); err != nil {
		t.Fatal(err)
	}
	if err := st.UpsertItem(ctx, &model.Item{ID: "s1", GUID: "g-s1", LibraryID: lib.ID, Type: model.TypeSeries, Title: "Show"}); err != nil {
		t.Fatal(err)
	}
	dir := filepath.Join(cfg.ImagesDir(), "s1")
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	path := filepath.Join(dir, "poster.jpg")
	if err := os.WriteFile(path, colourJPEG(t, 400, 600, color.RGBA{10, 20, 30, 255}), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := st.SetItemImage(ctx, store.ItemImage{ItemID: "s1", Type: "poster", Path: path, Width: 400, Height: 600}); err != nil {
		t.Fatal(err)
	}
	s := &Server{store: st, cfg: cfg}
	r := chi.NewRouter()
	r.Get("/v1/items/{id}/images/{type}", s.getItemImage)
	caching := func(query string) string {
		t.Helper()
		rec := httptest.NewRecorder()
		r.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/v1/items/s1/images/poster"+query, nil))
		if rec.Code != 200 {
			t.Fatalf("%s: %d", query, rec.Code)
		}
		return rec.Header().Get("Cache-Control")
	}
	// The address the lists give for it (the store's ImageURLAt), as a client asks it.
	it, err := st.GetItem(ctx, "s1")
	if err != nil || it == nil || it.Images["poster"] == "" {
		t.Fatalf("the item's poster address: %v, %+v", err, it)
	}
	u, err := url.Parse(it.Images["poster"])
	if err != nil || u.Query().Get("v") == "" {
		t.Fatalf("the poster's address has no version tag: %q", it.Images["poster"])
	}
	tag := u.Query().Get("v")
	stamp, _ := strconv.ParseInt(tag, 36, 64)
	for query, want := range map[string]string{
		"?v=" + tag:            "private, max-age=31536000, immutable",
		"?v=" + tag + "&w=320": "private, max-age=31536000, immutable",
		"?v=" + strconv.FormatInt(stamp-3600, 36): "private, max-age=86400",
		"": "private, max-age=86400",
	} {
		if got := caching(query); got != want {
			t.Errorf("%q: Cache-Control %q, want %q", query, got, want)
		}
	}
}
