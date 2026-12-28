package api

import (
	"bytes"
	"encoding/json"
	"fmt"
	"image/jpeg"
	"image/png"
	"io"
	"log/slog"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"

	"github.com/go-chi/chi/v5"
	"github.com/roxy-media/roxy/server/internal/imaging"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/safefs"
	"github.com/roxy-media/roxy/server/internal/stills"
	"github.com/roxy-media/roxy/server/internal/store"
)

// GET /v1/items/{id}/images/{type}[?w=<px>[&h=<px>]]: a cached poster/backdrop/logo/thumb
// as JPEG. ?w= resizes (never enlarges) and caches the variant as <type>.w<px>.jpg; ?h=
// is the height of the box it is drawn in (copyFor).
func (s *Server) getItemImage(w http.ResponseWriter, r *http.Request) {
	id, typ := chi.URLParam(r, "id"), chi.URLParam(r, "type")
	if !model.IsImageType(typ) {
		writeError(w, 404, "unknown image type")
		return
	}
	img, err := s.store.GetItemImage(r.Context(), id, typ)
	if err != nil {
		serverError(w, r, err)
		return
	}
	if img == nil && typ == "thumb" {
		// An episode (or film) nobody has a still for gets a frame from its own file.
		img, err = stills.Grab(r.Context(), s.ff, s.store, s.cfg, id)
		if err != nil {
			slog.Warn("images: frame thumb failed", "item", id, "err", err)
		}
	}
	if img == nil {
		writeError(w, 404, "no image")
		return
	}
	s.writeImage(w, r, img, typ)
}

// writeImage serves a cached image file, resized when ?w= asks for a smaller one.
func (s *Server) writeImage(w http.ResponseWriter, r *http.Request, img *store.ItemImage, typ string) {
	path := img.Path
	width, _ := strconv.Atoi(r.URL.Query().Get("w"))
	if width > 0 {
		height, _ := strconv.Atoi(r.URL.Query().Get("h"))
		s.asked.note(img.ItemID, askedPicture{Type: typ, W: width, H: height})
		if variant, width := copyFor(img, typ, width, height); variant != "" {
			// Made as music covers are (coverResizer): each copy once however many ask
			// for it, two pictures at a time, and a picture that cannot be made smaller is
			// sent as it is, and not tried again until it is replaced. Every request that
			// found no copy decoded TMDB's original (up to 3840 px) for itself, a page of
			// new titles asks for dozens at once, and one that did not decode answered 500
			// at every request, for good.
			if variantFresh(variant, img.Path) || itemPictures.smaller(r.Context(), img.Path, variant, width) {
				path = variant
			}
		}
	}
	f, err := os.Open(path)
	if err != nil {
		writeError(w, 404, "image file missing")
		return
	}
	defer f.Close()
	fi, err := f.Stat()
	if err != nil {
		serverError(w, r, err)
		return
	}
	// The original keeps whatever the provider sent (sniffed); variants are named by format.
	ctype := "image/jpeg"
	if strings.HasSuffix(path, ".png") {
		ctype = "image/png"
	} else if path == img.Path {
		head := make([]byte, 512)
		if n, _ := f.Read(head); n > 0 {
			if t := http.DetectContentType(head[:n]); strings.HasPrefix(t, "image/") {
				ctype = t
			}
			_, _ = f.Seek(0, 0)
		}
	}
	w.Header().Set("Content-Type", ctype)
	w.Header().Set("Cache-Control", imageCaching(r, img)) // signed-in only: no shared cache
	http.ServeContent(w, r, "", fi.ModTime(), f)
}

// copyFor is the smaller copy of a picture that is sent for one drawn width across, and,
// where the box it is drawn in says its height too, no taller than that: a logo stands in
// a box by whichever side it fills, and a tall one asked for by the box's width alone came
// at several times the size it is drawn. "" when the picture itself is what is sent.
func copyFor(img *store.ItemImage, typ string, width, height int) (string, int) {
	if height > 0 && img.Width > 0 && img.Height > 0 {
		width = min(width, max((height*img.Width+img.Height-1)/img.Height, 1))
	}
	width = snapWidth(width) // a few fixed sizes, so ?w= cannot fill the disk with variants
	if img.Width != 0 && width >= img.Width {
		return "", 0
	}
	// Logos keep their transparency (PNG); photos are JPEG.
	ext := "jpg"
	if typ == "logo" {
		ext = "png"
	}
	return filepath.Join(filepath.Dir(img.Path), fmt.Sprintf("%s.w%d.%s", typ, width, ext)), width
}

// imageCaching is how long a client may keep a picture. An address with the picture's
// version tag (?v=, the time it was fetched: store.ImageURLAt) names those very bytes:
// another picture gets another address, so it is kept for good, as music covers are.
// Kept a day instead, the phones, the TV and the browser asked for every picture again
// after one. Without the tag, or with an older one, a day still.
func imageCaching(r *http.Request, img *store.ItemImage) string {
	if v := r.URL.Query().Get("v"); v != "" && !img.FetchedAt.IsZero() && v == strconv.FormatInt(img.FetchedAt.Unix(), 36) {
		return "private, max-age=31536000, immutable"
	}
	return "private, max-age=86400"
}

// itemPictures makes the smaller copies of items' pictures (posters, backdrops, logos, stills).
var itemPictures = newCoverResizer(2)

// variantFresh says whether a resized copy exists and was made from the original as it is
// now. Whatever replaces an image (a refresh, a hand-picked one, a frame from the file
// after a wrong match is undone) writes the original again, and a copy made from the one
// before would go on showing the old picture at that size.
func variantFresh(variant, original string) bool {
	v, err := os.Stat(variant)
	if err != nil {
		return false
	}
	o, err := os.Stat(original)
	return err != nil || !v.ModTime().Before(o.ModTime())
}

// snapWidth is imaging.SnapWidth: copies are made at a few fixed widths only.
func snapWidth(w int) int { return imaging.SnapWidth(w) }

// resizeToFile writes a resized copy; PNG (alpha kept) when dst ends in .png, else JPEG.
func resizeToFile(src, dst string, width int) error {
	data, err := os.ReadFile(src)
	if err != nil {
		return err
	}
	img, _, err := imaging.Decode(data) // refuses decompression bombs
	if err != nil {
		return err
	}
	var buf bytes.Buffer
	resized := imaging.Resize(img, width)
	if strings.HasSuffix(dst, ".png") {
		if err := png.Encode(&buf, resized); err != nil {
			return err
		}
	} else if err := jpeg.Encode(&buf, resized, &jpeg.Options{Quality: 85}); err != nil {
		return err
	}
	// A unique temp file per call: the first requests for a variant often arrive together
	// (a page of cards), and a shared dst+".tmp" let them truncate or rename away each
	// other's file, failing all but one with a 500.
	return safefs.WriteFileAtomic(dst, buf.Bytes(), 0o644)
}

// PUT /v1/items/{id}/images/{type} {url}: admin picks the art by hand (any https image,
// typically one of TMDB's alternatives). The choice is locked against refreshes. 204.
func (s *Server) putItemImage(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	if !p.IsAdmin {
		writeError(w, 403, "admin only")
		return
	}
	typ := chi.URLParam(r, "type")
	ok := false
	for _, t := range model.ImageTypes {
		ok = ok || t == typ
	}
	if !ok {
		writeError(w, 400, "unknown image type")
		return
	}
	it, err := s.store.GetItemOrMoved(r.Context(), chi.URLParam(r, "id"))
	if err != nil {
		serverError(w, r, err)
		return
	}
	if it == nil {
		writeError(w, 404, "item not found")
		return
	}
	if s.meta == nil {
		writeError(w, 503, "metadata service not running")
		return
	}
	var body struct {
		URL string `json:"url"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 4<<10)).Decode(&body); err != nil || !strings.HasPrefix(body.URL, "https://") {
		writeError(w, 400, "body must be {\"url\": \"https://...\"}")
		return
	}
	if err := s.meta.SetImage(r.Context(), it.ID, typ, body.URL); err != nil {
		refuse(w, r, 502, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// POST /v1/items/{id}/refresh: force a metadata lookup for the item (its series when
// it is a season or episode). 202.
func (s *Server) refreshItem(w http.ResponseWriter, r *http.Request) {
	if !s.requireAdmin(w, r) {
		return
	}
	it, err := s.store.GetItemOrMoved(r.Context(), chi.URLParam(r, "id"))
	if err != nil {
		serverError(w, r, err)
		return
	}
	if it == nil {
		writeError(w, 404, "item not found")
		return
	}
	if s.meta == nil {
		writeError(w, 503, "metadata service not running")
		return
	}
	s.meta.Refresh(it.ID)
	w.WriteHeader(http.StatusAccepted)
}
