package api

import (
	"bytes"
	"context"
	"image"
	"image/color"
	"image/png"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/go-chi/chi/v5"

	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/safefs"
	"github.com/roxy-media/roxy/server/internal/store"
)

// An item's pictures are made smaller as music covers are: each copy once however many
// ask for it, a few at a time, and a picture that does not decode is sent as it is and
// not decoded again until it is replaced. Every request that found no copy decoded the
// original for itself, and one that did not decode answered 500 at every request.
func TestItemPictureCopiesAreMadeOnceAndABrokenOneIsSentAsItIs(t *testing.T) {
	ctx := context.Background()
	data := t.TempDir()
	safefs.Init(data)
	st, err := store.Open(filepath.Join(data, "roxy.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
	cfg := &config.Config{DataDir: data}
	lib := &model.Library{Name: "Movies", Kind: model.KindMovies, Root: t.TempDir()}
	if err := st.CreateLibrary(ctx, lib); err != nil {
		t.Fatal(err)
	}
	dir := filepath.Join(cfg.ImagesDir(), "film")
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := st.UpsertItem(ctx, &model.Item{ID: "film", GUID: "g-film", LibraryID: lib.ID, Type: model.TypeMovie, Title: "Film"}); err != nil {
		t.Fatal(err)
	}
	put := func(typ, name string, b []byte, w, h int) string {
		t.Helper()
		p := filepath.Join(dir, name)
		if err := os.WriteFile(p, b, 0o644); err != nil {
			t.Fatal(err)
		}
		if err := st.SetItemImage(ctx, store.ItemImage{ItemID: "film", Type: typ, Path: p, Width: w, Height: h, SourceURL: "https://images.example/" + name}); err != nil {
			t.Fatal(err)
		}
		return p
	}
	var decodes atomic.Int64
	coverResizing = func() { decodes.Add(1); time.Sleep(30 * time.Millisecond) }
	t.Cleanup(func() { coverResizing = nil })
	itemPictures = newCoverResizer(2)
	s := &Server{store: st, cfg: cfg}
	r := chi.NewRouter()
	r.Get("/v1/items/{id}/images/{type}", s.getItemImage)
	get := func(path string) *httptest.ResponseRecorder {
		rec := httptest.NewRecorder()
		r.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, path, nil))
		return rec
	}

	// Thirty requests for one copy of a poster: one decode, every one gets the copy.
	put("poster", "poster.jpg", jpegOf(t, 900, 1350), 900, 1350)
	var wg sync.WaitGroup
	var small atomic.Int64
	for i := 0; i < 30; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			rec := get("/v1/items/film/images/poster?w=320")
			if cfg, _, err := image.DecodeConfig(bytes.NewReader(rec.Body.Bytes())); rec.Code == 200 && err == nil && cfg.Width == 320 {
				small.Add(1)
			}
		}()
	}
	wg.Wait()
	if decodes.Load() != 1 || small.Load() != 30 {
		t.Errorf("thirty requests for one copy: %d decodes, %d got a 320 px picture; want 1 and 30", decodes.Load(), small.Load())
	}

	// A backdrop whose header reads and whose body does not: sent as it is, decoded once.
	whole := jpegOf(t, 1280, 720)
	broken := put("backdrop", "backdrop.jpg", whole[:len(whole)/3], 1280, 720)
	decodes.Store(0)
	for i := 0; i < 10; i++ {
		rec := get("/v1/items/film/images/backdrop?w=640")
		if rec.Code != 200 || !bytes.Equal(rec.Body.Bytes(), whole[:len(whole)/3]) {
			t.Fatalf("a picture that does not decode: status %d, %d bytes; want it sent as it is", rec.Code, rec.Body.Len())
		}
	}
	if decodes.Load() != 1 {
		t.Errorf("a picture that does not decode was decoded %d times in ten requests, want once", decodes.Load())
	}
	// Replaced (a refresh writes a good one in its place): looked at anew.
	if err := os.WriteFile(broken, whole, 0o644); err != nil {
		t.Fatal(err)
	}
	later := time.Now().Add(time.Second)
	if err := os.Chtimes(broken, later, later); err != nil {
		t.Fatal(err)
	}
	rec := get("/v1/items/film/images/backdrop?w=640")
	if cfg, _, err := image.DecodeConfig(bytes.NewReader(rec.Body.Bytes())); rec.Code != 200 || err != nil || cfg.Width != 640 {
		t.Errorf("the replaced picture: status %d, %+v %v; want a 640 px copy", rec.Code, cfg, err)
	}

	// A logo (PNG, its width not known) no wider than asked: the logo itself, transparent.
	logo := detailed(200, 80) // a picture's detail: its JPEG would be the lighter
	for x := 0; x < 200; x++ {
		logo.Set(x, 0, color.RGBA{0, 0, 0, 0})
	}
	var lb bytes.Buffer
	if err := png.Encode(&lb, logo); err != nil {
		t.Fatal(err)
	}
	put("logo", "logo.png", lb.Bytes(), 0, 0)
	rec = get("/v1/items/film/images/logo?w=320")
	if rec.Code != 200 || !bytes.Equal(rec.Body.Bytes(), lb.Bytes()) || rec.Header().Get("Content-Type") != "image/png" {
		t.Errorf("a 200 px logo asked for at 320: status %d, %s, %d bytes; want the logo as it is", rec.Code, rec.Header().Get("Content-Type"), rec.Body.Len())
	}
}
