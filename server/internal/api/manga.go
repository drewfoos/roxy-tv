package api

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io/fs"
	"log/slog"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"github.com/go-chi/chi/v5"

	"github.com/roxy-media/roxy/server/internal/library"
	"github.com/roxy-media/roxy/server/internal/manga"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/safe"
	"github.com/roxy-media/roxy/server/internal/safefs"
	"github.com/roxy-media/roxy/server/internal/store"
)

// Manga: docs/api/manga.md.

// mangaScanEvery is how often the manga folders are looked at again.
const mangaScanEvery = 10 * time.Minute

// mangaContinueMax is how many volumes the front page offers to go on with.
const mangaContinueMax = 20

// GET /v1/manga -> {continue, series}: the whole library for the profile, by title.
func (s *Server) mangaHome(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	shelf, err := s.store.MangaShelfOf(r.Context(), p.ScopeID, "")
	if err != nil {
		serverError(w, r, err)
		return
	}
	series := shelf.Series
	for i := range series {
		series[i].Overview = "" // (the series' own page has it)
	}
	writeTagged(w, r, map[string]any{"continue": shelf.Continue(mangaContinueMax), "series": append([]model.MangaSeries{}, series...)})
}

// GET /v1/manga/shelf -> {series: [{id, title, volumes, backs}]}: every volume, as the books of a
// shelf. Of a series' editions it is the one being read, else the first.
func (s *Server) mangaShelf(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	shelf, err := s.store.MangaShelfOf(r.Context(), p.ScopeID, "")
	if err != nil {
		serverError(w, r, err)
		return
	}
	type run struct {
		ID      string              `json:"id"`
		Title   string              `json:"title"`
		Volumes []model.MangaVolume `json:"volumes"`
		Backs   []string            `json:"backs,omitempty"`
	}
	out := make([]run, 0, len(shelf.Series))
	for _, m := range shelf.Series {
		volumes := shelf.Reading(m.ID).Volumes
		out = append(out, run{m.ID, m.Title, append([]model.MangaVolume{}, volumes...), manga.Backs(volumes)})
	}
	writeTagged(w, r, map[string]any{"series": out})
}

// GET /v1/manga/series/{id} -> {series, editions, continue, choices, anime}
func (s *Server) mangaSeries(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	shelf, m := s.mangaShelfOne(w, r, p, chi.URLParam(r, "id"))
	if m == nil {
		return
	}
	choices, err := s.store.MangaChoicesOf(r.Context(), p.ScopeID, m.ID)
	if err != nil {
		serverError(w, r, err)
		return
	}
	anime, err := s.store.AnimeByAniList(r.Context(), m.Anime)
	if err != nil {
		serverError(w, r, err)
		return
	}
	for i, e := range shelf.Editions[m.ID] {
		shelf.Editions[m.ID][i].Backs = manga.Backs(e.Volumes)
	}
	out := map[string]any{"series": m, "editions": shelf.Editions[m.ID], "choices": choices, "anime": append([]model.MangaAnime{}, anime...)}
	if c, ok := shelf.GoOn(*m); ok {
		out["continue"] = map[string]any{"volume": c.Volume, "next": c.Next}
	}
	writeTagged(w, r, out)
}

// mangaShelfOne reads one series for the profile; nil when the answer was given already.
func (s *Server) mangaShelfOne(w http.ResponseWriter, r *http.Request, p *model.Principal, id string) (*store.MangaShelf, *model.MangaSeries) {
	if id == "" {
		writeError(w, 404, "series not found")
		return nil, nil
	}
	shelf, err := s.store.MangaShelfOf(r.Context(), p.ScopeID, id)
	if err != nil {
		serverError(w, r, err)
		return nil, nil
	}
	if len(shelf.Series) == 0 {
		writeError(w, 404, "series not found")
		return nil, nil
	}
	return shelf, &shelf.Series[0]
}

// PATCH /v1/manga/series/{id}/choices {mode?, direction?, shifted?, editionId?, favorite?}
// -> the choices as they are now. "" takes a choice back.
func (s *Server) mangaChoices(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	var b struct {
		Mode      *string `json:"mode"`
		Direction *string `json:"direction"`
		Shifted   *bool   `json:"shifted"`
		EditionID *string `json:"editionId"`
		Favorite  *bool   `json:"favorite"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&b); err != nil {
		writeError(w, 400, "invalid request body")
		return
	}
	shelf, m := s.mangaShelfOne(w, r, p, chi.URLParam(r, "id"))
	if m == nil {
		return
	}
	c, err := s.store.MangaChoicesOf(r.Context(), p.ScopeID, m.ID)
	if err != nil {
		serverError(w, r, err)
		return
	}
	if b.Mode != nil {
		switch *b.Mode {
		case "", "single", "double", "strip":
			c.Mode = *b.Mode
		default:
			writeError(w, 400, "mode is single, double or strip")
			return
		}
	}
	if b.Direction != nil {
		switch *b.Direction {
		case "", "rtl", "ltr":
			c.Direction = *b.Direction
		default:
			writeError(w, 400, "direction is rtl or ltr")
			return
		}
	}
	if b.EditionID != nil {
		ok := *b.EditionID == ""
		for _, e := range shelf.Editions[m.ID] {
			ok = ok || e.ID == *b.EditionID
		}
		if !ok {
			writeError(w, 400, "the series has no such edition")
			return
		}
		c.EditionID = *b.EditionID
	}
	if b.Shifted != nil {
		c.Shifted = *b.Shifted
	}
	if b.Favorite != nil {
		c.Favorite = *b.Favorite
	}
	if err := s.store.SaveMangaChoices(r.Context(), p.ScopeID, m.ID, c); err != nil {
		serverError(w, r, err)
		return
	}
	writeJSON(w, 200, c)
}

// GET /v1/manga/volumes/{id} -> what a reader needs of a volume: its pages' sizes, its
// chapters, how the profile reads the series, and the volumes on either side of it.
func (s *Server) mangaVolume(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	id := chi.URLParam(r, "id")
	in, err := s.store.GetMangaVolumeInside(r.Context(), id)
	if err != nil {
		serverError(w, r, err)
		return
	}
	if in == nil {
		writeError(w, 404, "volume not found")
		return
	}
	shelf, m := s.mangaShelfOne(w, r, p, in.SeriesID)
	if m == nil {
		return
	}
	choices, err := s.store.MangaChoicesOf(r.Context(), p.ScopeID, m.ID)
	if err != nil {
		serverError(w, r, err)
		return
	}
	pages := make([][2]int, len(in.Pages))
	for i, one := range in.Pages {
		pages[i] = [2]int{one.Width, one.Height}
	}
	m.Overview = ""
	out := map[string]any{"series": m, "pages": pages, "chapters": append([]model.MangaChapter{}, in.Chapters...), "choices": choices, "version": mangaVersion(in.Size, in.Mtime)}
	for _, e := range shelf.Editions[m.ID] {
		for i, v := range e.Volumes {
			if v.ID != id {
				continue
			}
			out["volume"], out["edition"] = v, map[string]any{"id": e.ID, "name": e.Name, "kind": e.Kind, "of": len(shelf.Editions[m.ID])}
			if i > 0 {
				out["previous"] = e.Volumes[i-1]
			}
			if i+1 < len(e.Volumes) {
				out["next"] = e.Volumes[i+1]
			}
		}
	}
	if out["volume"] == nil {
		writeError(w, 404, "volume not found") // gone between the two reads
		return
	}
	writeTagged(w, r, out)
}

// mangaVersion names a volume's file as it is: a page's address holds it, so what the
// address shows never changes.
func mangaVersion(size, mtime int64) string {
	return strconv.FormatInt(size, 36) + "-" + strconv.FormatInt(mtime, 36)
}

// GET /v1/manga/volumes/{id}/pages/{n}[?v=<version>][&w=<px>]: page n (from 0) as its
// archive holds it, or with w a small copy of it (at most mangaSmallMax wide: a reader's
// page slider, and its pages on a slow line). With the volume's version in the address it may be kept for good.
func (s *Server) mangaPage(w http.ResponseWriter, r *http.Request) {
	n, err := strconv.Atoi(chi.URLParam(r, "n"))
	if err != nil || n < 0 {
		writeError(w, 404, "page not found")
		return
	}
	f, err := s.store.GetMangaVolumeFile(r.Context(), chi.URLParam(r, "id"))
	if err != nil {
		serverError(w, r, err)
		return
	}
	if f == nil || n >= f.Pages {
		writeError(w, 404, "page not found")
		return
	}
	width := 0
	if v := r.URL.Query().Get("w"); v != "" {
		if width, _ = strconv.Atoi(v); width <= 0 || width > mangaSmallMax {
			writeError(w, 400, "a small page is at most "+strconv.Itoa(mangaSmallMax)+" pixels wide")
			return
		}
		width = snapWidth(width)
	}
	tag := `"` + mangaVersion(f.Size, f.Mtime) + "-" + strconv.Itoa(n) + "-" + strconv.Itoa(width) + `"`
	h := w.Header()
	h.Set("ETag", tag)
	if r.URL.Query().Get("v") == mangaVersion(f.Size, f.Mtime) {
		h.Set("Cache-Control", "private, max-age=31536000, immutable") // signed-in only: no shared cache
	} else {
		h.Set("Cache-Control", "private, no-cache")
	}
	if tagMatches(r.Header.Get("If-None-Match"), tag) {
		w.WriteHeader(http.StatusNotModified)
		return
	}
	data, err := s.manga.Page(r.Context(), f, n)
	if err != nil {
		h.Del("ETag")
		h.Set("Cache-Control", "no-store")
		if r.Context().Err() != nil {
			return // nobody waits for it any more
		}
		if errors.Is(err, fs.ErrNotExist) || errors.Is(err, fs.ErrPermission) || errors.Is(err, safefs.ErrEscapes) {
			refuseFile(w, r, f.Path, err)
			return
		}
		slog.Warn("manga: a page could not be read", "file", f.Path, "page", n+1, "err", err)
		writeError(w, http.StatusUnprocessableEntity, "This page is damaged.")
		return
	}
	kind := pictureKind(data)
	if kind == "" {
		// What an archive calls a page may be anything: only a picture is sent as one.
		h.Del("ETag")
		h.Set("Cache-Control", "no-store")
		writeError(w, http.StatusUnprocessableEntity, "This page is not a picture.")
		return
	}
	if width > 0 {
		// Made for each asking and kept by the browser: one of a few hundred pages somebody
		// slid past is not worth a file.
		small, err := s.manga.Small(r.Context(), data, width)
		if err != nil {
			h.Del("ETag")
			h.Set("Cache-Control", "no-store")
			if r.Context().Err() == nil {
				writeError(w, http.StatusUnprocessableEntity, "This page cannot be made smaller.")
			}
			return
		}
		data, kind = small, pictureKind(small)
	}
	h.Set("Content-Type", kind)
	h.Set("Content-Security-Policy", "default-src 'none'; sandbox")
	http.ServeContent(w, r, "", time.Time{}, bytes.NewReader(data))
}

// mangaSmallMax is the widest copy of a page: over a slow line one is read at the width it
// is drawn at.
const mangaSmallMax = 1920

// pictureKind is the type of a picture a browser draws, by its bytes; "" for anything else.
func pictureKind(data []byte) string {
	if len(data) > 12 && string(data[4:8]) == "ftyp" && (string(data[8:12]) == "avif" || string(data[8:12]) == "avis") {
		return "image/avif"
	}
	switch t := http.DetectContentType(data[:min(len(data), 512)]); t {
	case "image/jpeg", "image/png", "image/webp", "image/gif":
		return t
	}
	return ""
}

// PUT /v1/manga/volumes/{id}/progress {page, finished?, readAt?} -> {saved}. readAt is
// when it was read, for a reader that tells it later; an older word than the one the
// server has changes nothing.
func (s *Server) mangaProgress(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	var b struct {
		Page     int       `json:"page"`
		Finished bool      `json:"finished"`
		ReadAt   time.Time `json:"readAt"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&b); err != nil {
		writeError(w, 400, "invalid request body")
		return
	}
	id := chi.URLParam(r, "id")
	f, err := s.store.GetMangaVolumeFile(r.Context(), id)
	if err != nil {
		serverError(w, r, err)
		return
	}
	if f == nil {
		writeError(w, 404, "volume not found")
		return
	}
	if b.Page < 0 || b.Page >= f.Pages {
		writeError(w, 400, "the volume has no such page")
		return
	}
	now := time.Now()
	if b.ReadAt.IsZero() || b.ReadAt.After(now) {
		b.ReadAt = now // (a clock that is ahead would shut out every later word)
	}
	saved, err := s.store.SaveMangaProgress(r.Context(), p.ScopeID, id, model.MangaProgress{Page: b.Page, Finished: b.Finished || b.Page == f.Pages-1, ReadAt: b.ReadAt})
	if err != nil {
		serverError(w, r, err)
		return
	}
	writeJSON(w, 200, map[string]any{"saved": saved})
}

// POST /v1/manga/read {volumes: [id], read} -> 204: marks volumes read, or not read.
func (s *Server) mangaRead(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	var b struct {
		Volumes []string `json:"volumes"`
		Read    bool     `json:"read"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 256<<10)).Decode(&b); err != nil || len(b.Volumes) == 0 || len(b.Volumes) > 2000 {
		writeError(w, 400, "name the volumes (at most 2,000)")
		return
	}
	mark := s.store.ForgetMangaProgress
	if b.Read {
		mark = s.store.FinishManga
	}
	if err := mark(r.Context(), p.ScopeID, b.Volumes); err != nil {
		serverError(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// GET /v1/manga/art/{hash}[?w=<px>]: a cover or a banner, as /v1/music/art/{hash}.
func (s *Server) mangaArt(w http.ResponseWriter, r *http.Request) {
	sendArt(w, r, s.manga.Art(), s.coverAsked(mangaCoverAsk))
}

// GET /v1/manga/backs/{name}?x=1|2: the backs of up to 40 books on one picture, side by
// side (manga.Backs). Its name goes by its covers, so it never changes.
func (s *Server) mangaBacks(w http.ResponseWriter, r *http.Request) {
	scale := 1
	if r.URL.Query().Get("x") == "2" {
		scale = 2
	}
	file, err := s.manga.BacksFile(r.Context(), chi.URLParam(r, "name"), scale)
	if errors.Is(err, manga.ErrNoBacks) {
		writeError(w, 404, "no such picture")
		return
	}
	if err != nil {
		serverError(w, r, err)
		return
	}
	f, err := os.Open(file)
	if err != nil {
		serverError(w, r, err)
		return
	}
	defer f.Close()
	fi, err := f.Stat()
	if err != nil {
		serverError(w, r, err)
		return
	}
	w.Header().Set("Content-Type", "image/jpeg")
	w.Header().Set("Cache-Control", "private, max-age=31536000, immutable") // signed-in only: no shared cache
	http.ServeContent(w, r, "", fi.ModTime(), f)
}

// ---- manga folders (admin) ----

// GET /v1/manga/folders -> {folders: [{id, name, root, reachable, volumes}], scan}
func (s *Server) mangaFolders(w http.ResponseWriter, r *http.Request) {
	if !s.requireAdmin(w, r) {
		return
	}
	folders, err := s.store.MangaFolders(r.Context())
	if err != nil {
		serverError(w, r, err)
		return
	}
	counts, err := s.store.MangaFolderVolumeCounts(r.Context())
	if err != nil {
		serverError(w, r, err)
		return
	}
	type out struct {
		model.MangaFolder
		Reachable bool `json:"reachable"`
		Volumes   int  `json:"volumes"`
	}
	list := make([]out, 0, len(folders))
	for _, f := range folders {
		list = append(list, out{MangaFolder: f, Reachable: isDir(f.Root), Volumes: counts[f.ID]})
	}
	writeJSON(w, 200, map[string]any{"folders": list, "scan": s.manga.Status()})
}

// POST /v1/manga/folders {path, name} -> folder (and a scan starts)
func (s *Server) mangaAddFolder(w http.ResponseWriter, r *http.Request) {
	if !s.requireAdmin(w, r) {
		return
	}
	var b struct {
		Path string `json:"path"`
		Name string `json:"name"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 8192)).Decode(&b); err != nil {
		writeError(w, 400, "invalid request body")
		return
	}
	root, err := s.checkNewMangaRoot(r.Context(), b.Path)
	if err != nil {
		refuse(w, r, 400, err)
		return
	}
	f := &model.MangaFolder{Name: strings.TrimSpace(b.Name), Root: root}
	if f.Name == "" {
		f.Name = filepath.Base(root)
	}
	if err := s.store.CreateMangaFolder(r.Context(), f); err != nil {
		serverError(w, r, err)
		return
	}
	_ = s.store.SetRootRemoved(r.Context(), root, false)
	library.GuardMediaRoots(r.Context(), s.store, s.cfg.MediaRoots)
	slog.Info("manga folder added", "name", f.Name, "root", root)
	s.mangaScanNow()
	writeJSON(w, 201, f)
}

func (s *Server) checkNewMangaRoot(ctx context.Context, path string) (string, error) {
	folders, err := s.store.MangaFolders(ctx)
	if err != nil {
		return "", err
	}
	have := map[string]string{}
	for _, f := range folders {
		have[f.Root] = f.Name
	}
	return s.checkNewFolderOf(path, "/data/media/manga", "manga", have)
}

// checkNewFolderOf is whether a folder can be added to those there are of its kind (have: a
// root and its name), and the path it goes by.
func (s *Server) checkNewFolderOf(path, example, kind string, have map[string]string) (string, error) {
	path = strings.TrimSpace(path)
	if path == "" || !filepath.IsAbs(path) {
		return "", errors.New("pick a folder (a full path like " + example + ")")
	}
	root := filepath.Clean(path)
	st, err := os.Stat(root)
	if err != nil {
		return "", errors.New("the server can't see that folder: " + friendlyFSError(err))
	}
	if !st.IsDir() {
		return "", errors.New("that is a file, not a folder")
	}
	if _, err := os.ReadDir(root); err != nil {
		return "", errors.New("the server can't read that folder: " + friendlyFSError(err))
	}
	if err := notSystemFolder(root); err != nil {
		return "", err
	}
	if err := s.notOwnFolder(root); err != nil {
		return "", err
	}
	for other, name := range have {
		switch {
		case other == root:
			return "", errors.New("that folder is already the " + kind + " folder \"" + name + "\"")
		case within(root, other):
			return "", errors.New("that folder is inside the " + kind + " folder \"" + name + "\", which already reads it")
		case within(other, root):
			return "", errors.New("the " + kind + " folder \"" + name + "\" is inside that folder; remove it first or pick a different folder")
		}
	}
	return root, nil
}

// DELETE /v1/manga/folders/{id} -> 204. The files stay on disk, and what was read of them
// is kept for when the folder is added again.
func (s *Server) mangaRemoveFolder(w http.ResponseWriter, r *http.Request) {
	if !s.requireAdmin(w, r) {
		return
	}
	id, err := strconv.ParseInt(chi.URLParam(r, "id"), 10, 64)
	if err != nil {
		writeError(w, 404, "folder not found")
		return
	}
	f, err := s.store.GetMangaFolder(r.Context(), id)
	if err != nil {
		serverError(w, r, err)
		return
	}
	if f == nil {
		writeError(w, 404, "folder not found")
		return
	}
	if err := s.store.DeleteMangaFolder(r.Context(), id); err != nil {
		serverError(w, r, err)
		return
	}
	// Remembered, so that ROXY_MANGA_ROOTS does not bring it back at the next start.
	_ = s.store.SetRootRemoved(r.Context(), f.Root, true)
	library.GuardMediaRoots(r.Context(), s.store, s.cfg.MediaRoots)
	slog.Info("manga folder removed (files untouched)", "name", f.Name, "root", f.Root)
	w.WriteHeader(http.StatusNoContent)
}

// POST /v1/manga/scan -> 202: look at the manga folders now. GET -> what the scanner does.
func (s *Server) mangaScan(w http.ResponseWriter, r *http.Request) {
	if !s.requireAdmin(w, r) {
		return
	}
	if r.Method == http.MethodGet {
		writeJSON(w, 200, s.manga.Status())
		return
	}
	s.mangaScanNow()
	w.WriteHeader(http.StatusAccepted)
}

func (s *Server) mangaScanNow() {
	startingUp.Add(1)
	safe.Work("manga scan", func() {
		defer startingUp.Done()
		if err := s.manga.Scan(s.life()); err != nil {
			slog.Warn("manga: scan failed", "err", err)
		}
	})
}
