package api

import (
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"sync"

	"github.com/go-chi/chi/v5"
	"github.com/roxy-media/roxy/server/internal/mkvfonts"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/probe"
	"github.com/roxy-media/roxy/server/internal/safefs"
)

// A Matroska file as a player reads it in one pass (mkvfonts): /v1/stream/{id}?attachments=apart
// serves it with its attachments a Void element a player steps over and with the Tags
// after its clusters named nothing in its SeekHead, and /v1/sources/{id}/fonts names its
// fonts by their content, so a client fetches each font once for every file that carries
// it (the app hands them to its player as a folder, the web to its subtitle renderer). A
// third of the anime here carries more than 5 MB of fonts ahead of its first frame (54 MB
// at most), read at every start before the first picture; 86% of the Matroska files have
// Tags after the clusters, which sent every player to the end of the file and back at
// every open. Any Matroska file may be asked for this way, with fonts or without.

// apartParam is the stream's query that asks for the view.
const apartParam = "attachments"

// fontsApart remembers what each file's head says (by its path, size and time).
var fontsApart = &apartCache{seen: map[string]mkvfonts.Apart{}}

type apartCache struct {
	mu    sync.Mutex
	seen  map[string]mkvfonts.Apart
	order []string
}

const apartKept = 512

// find is what makes the opened file the view (nothing when it has neither fonts nor Tags
// after its clusters, or is not Matroska). The file's head is read once while the file
// stays the same.
func (c *apartCache) find(path string, fi os.FileInfo, f io.ReaderAt) mkvfonts.Apart {
	key := fmt.Sprintf("%s\x00%d\x00%d", path, fi.Size(), fi.ModTime().UnixNano())
	c.mu.Lock()
	a, ok := c.seen[key]
	c.mu.Unlock()
	// Remembered, and the file still holds what it did where the patches go (a few bytes
	// read): a file put in its place with the same size and time is read again.
	if ok && a.Holds(f) {
		return a
	}
	a, err := mkvfonts.Find(f, fi.Size())
	if err != nil {
		a = mkvfonts.Apart{}
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	if _, ok := c.seen[key]; ok {
		c.seen[key] = a
	} else {
		c.seen[key] = a
		c.order = append(c.order, key)
		for len(c.order) > apartKept {
			delete(c.seen, c.order[0])
			c.order = c.order[1:]
		}
	}
	return a
}

// matroska says whether a file is one mkvfonts reads (by the container the scan named, or
// its name).
func matroska(container, path string) bool {
	c := strings.ToLower(container)
	if strings.Contains(c, "matroska") || strings.Contains(c, "webm") || c == "mkv" {
		return true
	}
	switch strings.ToLower(filepath.Ext(path)) {
	case ".mkv", ".mka", ".mks", ".webm":
		return true
	}
	return false
}

// apartView is what the stream sends for this request: the file, or (asked for, and it
// has attachments or Tags after its clusters) the view of it, and the ETag that names
// what is sent. The view's ETag names its patches: a view that hides other bytes (the
// one of a server from before the Tags were hidden) is another thing to a client that
// kept part of it.
func apartView(r *http.Request, src *model.MediaSource, path string, fi os.FileInfo, f *os.File) (io.ReadSeeker, string) {
	etag := fmt.Sprintf(`"%x-%x"`, fi.ModTime().UnixNano(), fi.Size())
	if r.URL.Query().Get(apartParam) != "apart" || !matroska(src.Container, path) {
		return f, etag
	}
	a := fontsApart.find(path, fi, f)
	if len(a.Patches) == 0 {
		return f, etag
	}
	return mkvfonts.NewView(f, a), fmt.Sprintf(`"%x-%x-apart-%s"`, fi.ModTime().UnixNano(), fi.Size(), a.Name())
}

// extractAttachments makes sure a source's attachments are extracted to the attachment
// cache and returns them with where they are. false: the answer was written (an error).
func (s *Server) extractAttachments(w http.ResponseWriter, r *http.Request, src *model.MediaSource) ([]model.Attachment, bool) {
	atts := src.Attachments
	if extractedCount(atts) == len(atts) {
		return atts, true
	}
	// Extract lazily as a fallback; ingest should already have done this.
	if len(src.Parts) == 0 {
		writeError(w, 404, "source has no file")
		return nil, false
	}
	video, ok := mediaFile(w, r, src.Parts[0].Path)
	if !ok {
		return nil, false
	}
	dir := filepath.Join(s.cfg.AttachmentsDir(), src.ID)
	known := extractedCount(atts)
	if err := probe.EnsureAttachments(r.Context(), s.ff, video, dir, atts); err != nil {
		// Some of the fonts came out and others did not: the ones that did are
		// recorded and served; only a request for one of the others fails.
		var missing *probe.MissingAttachments
		if !errors.As(err, &missing) {
			serverError(w, r, err)
			return nil, false
		}
		slog.Warn("attachments not extracted", "source", src.ID, "err", err)
	}
	// Recorded, so the next request finds the fonts without coming through here.
	// (Nothing new to record when this was one more request for a font that
	// does not come out of the file.)
	if extractedCount(atts) != known {
		if err := s.store.SetAttachmentsExtracted(r.Context(), src.ID, atts); err != nil {
			slog.Warn("recording extracted attachments", "source", src.ID, "err", err)
		}
	}
	return atts, true
}

// openExtracted opens an extracted attachment, only from the attachment cache.
func (s *Server) openExtracted(a model.Attachment) (*os.File, os.FileInfo, error) {
	if a.ExtractedPath == "" {
		return nil, nil, os.ErrNotExist
	}
	extracted, err := safefs.ResolveUnder(a.ExtractedPath, s.cfg.AttachmentsDir())
	if err == nil {
		err = safefs.Check(a.ExtractedPath)
	}
	if err != nil {
		return nil, nil, err
	}
	f, err := os.Open(extracted)
	if err != nil {
		return nil, nil, err
	}
	fi, err := f.Stat()
	if err != nil || fi.IsDir() {
		f.Close()
		return nil, nil, os.ErrNotExist
	}
	return f, fi, nil
}

// fontHashes remembers each extracted font's SHA-256 (by its path, size and time).
var fontHashes = struct {
	sync.Mutex
	seen map[string]string
}{seen: map[string]string{}}

// fontFile is a font as /v1/sources/{id}/fonts names it.
type fontFile struct {
	Index    int    `json:"index"`
	Filename string `json:"filename"`
	Size     int64  `json:"size"`
	SHA256   string `json:"sha256"`
}

// GET /v1/sources/{id}/fonts -> {"fonts": [{index, filename, size, sha256}]}: the source's
// attachments that are fonts (the same ones /v1/sources/{id}/attachments/{index} serves),
// by their content. Whatever else a file carries is not named.
func (s *Server) sourceFonts(w http.ResponseWriter, r *http.Request) {
	src, err := s.store.GetSource(r.Context(), chi.URLParam(r, "id"))
	if err != nil || src == nil {
		writeErrorCode(w, 404, codeFileGone, "This video is no longer in the library.")
		return
	}
	atts, ok := s.extractAttachments(w, r, src)
	if !ok {
		return
	}
	out := []fontFile{}
	for _, a := range atts {
		f, fi, err := s.openExtracted(a)
		if err != nil {
			continue
		}
		if fontStart(f) {
			if sum, err := fontHash(f, fi, a.ExtractedPath); err == nil {
				out = append(out, fontFile{Index: a.Index, Filename: safeAttachmentName(a.Filename), Size: fi.Size(), SHA256: sum})
			}
		}
		f.Close()
	}
	writeJSON(w, http.StatusOK, map[string]any{"fonts": out})
}

func fontHash(f *os.File, fi os.FileInfo, path string) (string, error) {
	key := fmt.Sprintf("%s\x00%d\x00%d", path, fi.Size(), fi.ModTime().UnixNano())
	fontHashes.Lock()
	sum, ok := fontHashes.seen[key]
	fontHashes.Unlock()
	if ok {
		return sum, nil
	}
	h := sha256.New()
	if _, err := io.Copy(h, io.NewSectionReader(f, 0, fi.Size())); err != nil {
		return "", err
	}
	sum = hex.EncodeToString(h.Sum(nil))
	fontHashes.Lock()
	if len(fontHashes.seen) >= 50_000 { // a library's fonts many times over: begun again
		fontHashes.seen = map[string]string{}
	}
	fontHashes.seen[key] = sum
	fontHashes.Unlock()
	return sum, nil
}
