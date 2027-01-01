package manga

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"image"
	"image/draw"
	_ "image/gif"
	"image/jpeg"
	_ "image/png"
	"io"
	"io/fs"
	"log/slog"
	"math"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"

	_ "golang.org/x/image/webp"

	"github.com/roxy-media/roxy/server/internal/imaging"
	"github.com/roxy-media/roxy/server/internal/metadata"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/music"
	"github.com/roxy-media/roxy/server/internal/safe"
	"github.com/roxy-media/roxy/server/internal/safefs"
	"github.com/roxy-media/roxy/server/internal/store"
)

// readRule names how an archive is read (its pages' order and sizes, chapters, cover). A
// volume read by an older rule is read again: raise it when the reading changes.
const readRule = 1

// missingKept is how long a volume whose file is gone is kept, hidden.
var missingKept = 90 * 24 * time.Hour

// Details is where a series' description and pictures come from (AniList).
type Details interface {
	Manga(ctx context.Context, title string, year int) (*metadata.Manga, error)
	Picture(ctx context.Context, address string) ([]byte, error)
}

// Service reads the manga folders and hands out pages.
type Service struct {
	store   *store.Store
	art     *music.ArtStore // covers, each under the hash of its bytes
	details Details         // nil: none are looked up

	// Workers is how many volumes are read at once.
	Workers int

	open    opened
	reading chan struct{} // pages being unpacked for readers
	making  chan struct{} // small copies of pages being made
	backs   chan struct{} // a sheet of books' backs being made

	mu       sync.Mutex
	scanning bool
	again    bool
	status   Status
	unread   map[string]unreadFile
}

type unreadFile struct {
	size, mtime int64
	why         string
}

// Status says what the scanner is doing and what its last pass found.
type Status struct {
	Scanning   bool           `json:"scanning"`
	StartedAt  *time.Time     `json:"startedAt,omitempty"`
	FinishedAt *time.Time     `json:"finishedAt,omitempty"`
	Done       int            `json:"done"`
	Total      int            `json:"total"`
	Folders    []FolderResult `json:"folders"`
	Error      string         `json:"error,omitempty"`
}

// FolderResult is what one pass did in one folder.
type FolderResult struct {
	FolderID int64 `json:"folderId"`
	Files    int   `json:"files"`
	Added    int   `json:"added"`
	Updated  int   `json:"updated"`
	Moved    int   `json:"moved"`
	Missing  int   `json:"missing"`
	Failed   int   `json:"failed"`
	// LeftAlone says why nothing was changed: the folder could not be read, or held
	// nothing at all, which is what a drive that is not there looks like.
	LeftAlone string   `json:"leftAlone,omitempty"`
	Problems  []string `json:"problems,omitempty"`
}

// New makes the service. Covers are kept under artDir (inside the data folder).
func New(st *store.Store, artDir string, details Details) *Service {
	return &Service{store: st, art: music.NewArtStore(artDir), details: details, Workers: 4, reading: make(chan struct{}, 6), making: make(chan struct{}, 2), backs: make(chan struct{}, 1), unread: map[string]unreadFile{}}
}

// Art is where the covers are kept.
func (s *Service) Art() *music.ArtStore { return s.art }

// Status reports the scanner's state.
func (s *Service) Status() Status {
	s.mu.Lock()
	defer s.mu.Unlock()
	st := s.status
	st.Folders = append([]FolderResult{}, s.status.Folders...)
	return st
}

// Page reads one page of a volume for a reader.
func (s *Service) Page(ctx context.Context, f *store.MangaVolumeFile, i int) ([]byte, error) {
	select {
	case s.reading <- struct{}{}:
		defer func() { <-s.reading }()
	case <-ctx.Done():
		return nil, ctx.Err()
	}
	a, err := s.open.get(f.Path, f.Size, f.Mtime)
	if err != nil {
		return nil, err
	}
	return a.ReadPage(ctx, i)
}

// Small makes a copy of a page no wider than width; the page itself where a copy would be
// no smaller: a page is often packed better than it could be again.
func (s *Service) Small(ctx context.Context, page []byte, width int) ([]byte, error) {
	select {
	case s.making <- struct{}{}:
		defer func() { <-s.making }()
	case <-ctx.Done():
		return nil, ctx.Err()
	}
	c, _, err := imaging.CheckConfig(page)
	if err != nil {
		return nil, err
	}
	if c.Width <= width {
		return page, nil
	}
	img, _, err := imaging.Decode(page)
	if err != nil {
		return nil, err
	}
	quality := 78
	if width > smallToGlance { // to be read, on a slow line
		quality = 86
	}
	var buf bytes.Buffer
	if err := jpeg.Encode(&buf, imaging.Resize(img, width), &jpeg.Options{Quality: quality}); err != nil {
		return nil, err
	}
	if buf.Len() >= len(page) {
		return page, nil
	}
	return buf.Bytes(), nil
}

// smallToGlance is the widest copy that is looked at in passing: a slider's.
const smallToGlance = 480

// Run scans at once (now) and then every interval (again) until ctx ends.
func (s *Service) Run(ctx context.Context, interval time.Duration, now, again bool) {
	for first := true; ; first = false {
		if !first || now {
			_ = safe.Do("manga: a scan", nil, func() {
				if err := s.Scan(ctx); err != nil && ctx.Err() == nil {
					slog.Warn("manga: scan failed", "err", err)
				}
			})
		}
		if !again {
			return
		}
		select {
		case <-ctx.Done():
			return
		case <-time.After(interval):
		}
	}
}

// EnsureFolders makes a manga folder of every configured root (ROXY_MANGA_ROOTS) that is
// not one yet. One an admin removed in the app is not brought back.
func EnsureFolders(ctx context.Context, st *store.Store, roots []string) error {
	if len(roots) == 0 {
		return nil
	}
	removed, err := st.RemovedRoots(ctx)
	if err != nil {
		return err
	}
	folders, err := st.MangaFolders(ctx)
	if err != nil {
		return err
	}
next:
	for _, root := range roots {
		root = filepath.Clean(root)
		for _, f := range folders {
			if f.Root == root {
				continue next
			}
			if within(root, f.Root) || within(f.Root, root) {
				slog.Warn("manga: a folder of ROXY_MANGA_ROOTS was left out: it lies in, or around, another manga folder", "root", root, "other", f.Root)
				continue next
			}
		}
		if removed[root] {
			slog.Info("manga: a folder of ROXY_MANGA_ROOTS was removed in the app and is not made again", "root", root)
			continue
		}
		f := model.MangaFolder{Name: filepath.Base(root), Root: root}
		if err := st.CreateMangaFolder(ctx, &f); err != nil {
			return err
		}
		folders = append(folders, f)
		slog.Info("manga folder added from ROXY_MANGA_ROOTS", "name", f.Name, "root", root)
	}
	return nil
}

func within(inner, outer string) bool {
	return strings.HasPrefix(inner, strings.TrimSuffix(outer, "/")+"/")
}

// Scan reads every manga folder and then asks for the details of what is new. A call
// while a scan runs returns at once, and one more pass runs when it ends.
func (s *Service) Scan(ctx context.Context) error {
	s.mu.Lock()
	if s.scanning {
		s.again = true
		s.mu.Unlock()
		return nil
	}
	s.scanning = true
	s.mu.Unlock()
	var failed error
	for {
		started := time.Now()
		s.mu.Lock()
		s.status = Status{Scanning: true, StartedAt: &started}
		s.mu.Unlock()
		var results []FolderResult
		err := safe.DoErr("manga: a scan", nil, func() (err error) { results, err = s.scanAll(ctx); return err })
		failed = errors.Join(failed, err)
		s.mu.Lock()
		if s.again && ctx.Err() == nil {
			s.again = false
			s.mu.Unlock()
			continue
		}
		finished := time.Now()
		s.status = Status{StartedAt: &started, FinishedAt: &finished, Folders: results}
		if err != nil {
			s.status.Error = "The last scan did not finish. The server's log says why."
		}
		s.scanning, s.again = false, false
		s.mu.Unlock()
		return failed
	}
}

func (s *Service) scanAll(ctx context.Context) ([]FolderResult, error) {
	folders, err := s.store.MangaFolders(ctx)
	if err != nil {
		return nil, err
	}
	var results []FolderResult
	var failed error
	whole := true
	for _, f := range folders {
		started := time.Now()
		res, err := s.scanFolder(ctx, f)
		results = append(results, res)
		if err != nil {
			failed, whole = errors.Join(failed, fmt.Errorf("%s: %w", f.Name, err)), false
			continue
		}
		if res.LeftAlone != "" {
			whole = false
			slog.Warn("manga: folder left as it is", "folder", f.Name, "root", f.Root, "why", res.LeftAlone)
		} else if res.Added+res.Updated+res.Moved+res.Missing > 0 {
			slog.Info("manga: scanned", "folder", f.Name, "files", res.Files, "added", res.Added, "updated", res.Updated, "moved", res.Moved, "missing", res.Missing, "failed", res.Failed, "took", time.Since(started).Round(time.Millisecond))
		}
	}
	if failed != nil || ctx.Err() != nil {
		return results, errors.Join(failed, ctx.Err())
	}
	if whole { // (a drive that is away is not the time to forget anything)
		if err := s.store.TidyManga(ctx, time.Now().Add(-missingKept)); err != nil {
			return results, err
		}
	}
	if err := s.askDetails(ctx); err != nil {
		return results, err
	}
	if whole {
		if keep, err := s.store.MangaArtInUse(ctx); err == nil {
			var held *music.SweepHeld
			if _, err := s.art.Sweep(keep, false); err != nil && !errors.As(err, &held) {
				slog.Warn("manga: pictures not cleaned up", "err", err)
			}
		}
	}
	if err := s.makeAllBacks(ctx); err != nil && ctx.Err() == nil {
		slog.Warn("manga: the shelf's books could not all be drawn", "err", err) // (tried again when they are asked for)
	}
	return results, nil
}

type diskFile struct {
	path        string
	series      string // the series' folder, or for a file beside them its own name's series
	edition     string // below it
	name        string
	size, mtime int64
}

// walk lists the archives under root. unread are folders that could not be read: what is
// known of them stays as it is.
func walk(ctx context.Context, root string) (files []diskFile, unread []string, err error) {
	err = filepath.WalkDir(root, func(p string, d fs.DirEntry, err error) error {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		if err != nil {
			if p == root {
				return err
			}
			slog.Warn("manga: cannot read a folder", "dir", p, "err", err)
			unread = append(unread, p)
			return fs.SkipDir
		}
		if p != root && strings.HasPrefix(d.Name(), ".") {
			if d.IsDir() {
				return fs.SkipDir
			}
			return nil
		}
		if !d.Type().IsRegular() || !IsArchive(d.Name()) {
			return nil
		}
		fi, err := d.Info()
		if err != nil {
			unread = append(unread, p)
			return nil
		}
		rel, err := filepath.Rel(root, p)
		if err != nil {
			return err
		}
		parts := strings.Split(filepath.ToSlash(rel), "/")
		f := diskFile{path: p, name: d.Name(), size: fi.Size(), mtime: fi.ModTime().UnixNano()}
		if len(parts) == 1 {
			// Beside the series' folders: its series is what its name begins with.
			if f.series = parseVolume(f.name).Series; f.series == "" {
				f.series, _ = seriesName(strings.TrimSuffix(f.name, filepath.Ext(f.name)))
			}
		} else {
			f.series, f.edition = parts[0], strings.Join(parts[1:len(parts)-1], "/")
		}
		files = append(files, f)
		return nil
	})
	sort.Slice(files, func(i, j int) bool { return naturalLess(files[i].path, files[j].path) })
	return files, unread, err
}

func (s *Service) scanFolder(ctx context.Context, folder model.MangaFolder) (FolderResult, error) {
	res := FolderResult{FolderID: folder.ID}
	files, unread, err := walk(ctx, folder.Root)
	if ctx.Err() != nil {
		return res, ctx.Err()
	}
	if err != nil {
		res.LeftAlone = "the folder cannot be read"
		return res, nil
	}
	res.Files = len(files)
	known, err := s.store.MangaFiles(ctx, folder.ID)
	if err != nil {
		return res, err
	}
	present := 0
	for _, k := range known {
		if !k.Missing {
			present++
		}
	}
	if len(files) == 0 && present > 0 {
		res.LeftAlone = "nothing is in it, as when its drive is not there"
		return res, nil
	}
	byPath, onDisk := map[string]store.MangaFile{}, map[string]bool{}
	for _, k := range known {
		byPath[k.Path] = k
	}
	for _, f := range files {
		onDisk[f.path] = true
	}
	// Volumes whose file is not where it was: one of the new files may be it, moved.
	gone := map[string][]store.MangaFile{} // by what they hold
	for _, k := range known {
		if !onDisk[k.Path] {
			gone[k.Identity] = append(gone[k.Identity], k)
		}
	}
	places := map[string]string{} // series and edition folders already made sure of
	var todo []store.MangaFile
	for _, f := range files {
		if err := ctx.Err(); err != nil {
			return res, err
		}
		title, year := seriesName(f.series)
		key := f.series + "\x1f" + f.edition
		k, had := byPath[f.path]
		why, failed := s.failedBefore(f)
		if failed {
			res.fail(f, errors.New(why))
			continue
		}
		editionID, ok := places[key]
		if !ok {
			name, kind := editionOf(f.edition)
			editionID, err = s.store.MangaSeriesPlace(ctx, folder.ID,
				store.MangaSeriesRow{ID: idOf("series", folder.Root, f.series), Dir: f.series, Name: title, Sort: sortTitle(title), Year: year},
				model.MangaEdition{ID: idOf("edition", folder.Root, f.series, f.edition), Name: name, Kind: kind}, f.edition)
			if err != nil {
				return res, err
			}
			places[key] = editionID
		}
		v := parseVolume(f.name, title)
		want := store.MangaFile{EditionID: editionID, Path: f.path, Size: f.size, Mtime: f.mtime, ReadRule: readRule,
			Row: store.MangaVolumeRow{Unit: v.Unit, Number: v.Number, NumberEnd: v.NumberEnd, ChapterFrom: v.ChapterFrom, ChapterTo: v.ChapterTo, Title: v.Title}}
		// (A backup has no pictures: after a restore the covers are made again.)
		lost := k.Cover != "" && !s.art.Has(k.Cover)
		if had && k.Size == f.size && k.Mtime == f.mtime && k.ReadRule == readRule && !lost {
			want.ID, want.Identity = k.ID, k.Identity
			if k.Missing || k.EditionID != editionID || !k.Row.Same(want.Row) {
				if err := s.store.PlaceMangaVolume(ctx, want); err != nil {
					return res, err
				}
				res.Updated++
			}
			continue
		}
		if had {
			want.ID = k.ID
		}
		todo = append(todo, want)
	}
	s.mu.Lock()
	s.status.Total += len(todo)
	s.mu.Unlock()
	taken := map[string]bool{} // ids given out in this pass
	var mu sync.Mutex          // res, gone, taken, first
	var first error
	work := make(chan store.MangaFile)
	var wg sync.WaitGroup
	for range max(1, s.Workers) {
		wg.Add(1)
		safe.Go("manga: reading volumes", func() {
			defer wg.Done()
			for f := range work {
				err := safe.DoErr("manga: a volume", f.Path, func() error { return s.readVolume(ctx, f, &mu, &res, gone, taken) })
				s.mu.Lock()
				s.status.Done++
				s.mu.Unlock()
				if err != nil {
					mu.Lock()
					first = errors.Join(first, err)
					mu.Unlock()
				}
			}
		})
	}
	for _, f := range todo {
		if ctx.Err() != nil {
			break
		}
		work <- f
	}
	close(work)
	wg.Wait()
	if err := errors.Join(first, ctx.Err()); err != nil {
		return res, err
	}
	var missing []string
	for _, same := range gone {
		for _, k := range same {
			if !k.Missing && !underAny(k.Path, unread) {
				missing = append(missing, k.ID)
			}
		}
	}
	res.Missing = len(missing)
	return res, s.store.MangaVolumesMissing(ctx, missing)
}

func underAny(p string, dirs []string) bool {
	for _, d := range dirs {
		if p == d || within(p, d) {
			return true
		}
	}
	return false
}

func (r *FolderResult) fail(f diskFile, err error) {
	r.Failed++
	if len(r.Problems) < 20 {
		r.Problems = append(r.Problems, f.name+": "+err.Error())
	}
}

func (s *Service) failedBefore(f diskFile) (string, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	u, ok := s.unread[f.path]
	if !ok || u.size != f.size || u.mtime != f.mtime {
		return "", false
	}
	return u.why, true
}

// readVolume reads a new or changed volume and writes it down. A volume that cannot be
// read is said and left out; only the store's errors are returned.
func (s *Service) readVolume(ctx context.Context, f store.MangaFile, mu *sync.Mutex, res *FolderResult, gone map[string][]store.MangaFile, taken map[string]bool) error {
	fail := func(err error) error {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		slog.Warn("manga: a volume could not be read", "file", f.Path, "err", err)
		s.mu.Lock()
		s.unread[f.Path] = unreadFile{f.Size, f.Mtime, problem(err)}
		s.mu.Unlock()
		mu.Lock()
		res.fail(diskFile{name: filepath.Base(f.Path)}, errors.New(problem(err)))
		mu.Unlock()
		return nil
	}
	identity, err := identityOf(f.Path)
	if err != nil {
		return fail(err)
	}
	f.Identity = identity
	known := f.ID != ""
	if !known {
		mu.Lock()
		if left := gone[identity]; len(left) > 0 {
			was := left[0]
			gone[identity] = left[1:]
			f.ID = was.ID
			mu.Unlock()
			if was.ReadRule == readRule {
				if err := s.store.PlaceMangaVolume(ctx, f); err != nil {
					return err
				}
				mu.Lock()
				res.Moved++
				mu.Unlock()
				return nil
			}
			mu.Lock()
		} else {
			// The id is made of the file's bytes: a folder taken out of the library and
			// added again has the same volumes, and what was read of them.
			f.ID = idOf("volume", identity)
			used := taken[f.ID]
			if !used {
				if used, err = s.store.MangaVolumeTaken(ctx, f.ID); err != nil {
					mu.Unlock()
					return err
				}
			}
			if used { // the same file twice
				f.ID = idOf("volume", identity, f.Path)
			}
			taken[f.ID] = true
		}
		mu.Unlock()
	}
	r, err := s.readArchive(ctx, f.Path)
	if err != nil {
		return fail(err)
	}
	r.File = f
	if err := s.store.SaveMangaVolume(ctx, *r); err != nil {
		return err
	}
	mu.Lock()
	defer mu.Unlock()
	if known {
		res.Updated++
	} else {
		res.Added++
	}
	return nil
}

// problem words what is wrong with a file for whoever looks after the library.
func problem(err error) string {
	switch {
	case errors.Is(err, ErrNotAnArchive), errors.Is(err, ErrNoPages), errors.Is(err, errEncrypted), errors.Is(err, errTooMany):
		return err.Error()
	case errors.Is(err, os.ErrPermission):
		return "the server may not read it"
	}
	return "it is damaged"
}

func identityOf(path string) (string, error) {
	f, fi, err := safefs.OpenMedia(path)
	if err != nil {
		return "", err
	}
	defer f.Close()
	h := sha256.New()
	fmt.Fprintf(h, "%d\n", fi.Size())
	const part = 256 << 10
	if _, err := io.CopyN(h, f, part); err != nil && err != io.EOF {
		return "", err
	}
	if fi.Size() > 2*part {
		if _, err := f.Seek(-part, io.SeekEnd); err != nil {
			return "", err
		}
		if _, err := io.Copy(h, io.LimitReader(f, part)); err != nil {
			return "", err
		}
	}
	return hex.EncodeToString(h.Sum(nil)[:20]), nil
}

func idOf(parts ...string) string {
	sum := sha256.Sum256([]byte(strings.Join(parts, "\x1f")))
	return hex.EncodeToString(sum[:12])
}

// sortTitle is a title as lists are ordered by it.
func sortTitle(t string) string { return music.SortName(t) }

// readArchive reads what a volume holds: every page's size, the chapters, the cover.
func (s *Service) readArchive(ctx context.Context, path string) (*store.MangaRead, error) {
	a, err := OpenArchive(path)
	if err != nil {
		return nil, err
	}
	r := &store.MangaRead{Pages: make([]model.MangaPage, a.Pages())}
	names := make([]string, a.Pages())
	by := map[string]int{}
	tall, sized := 0, 0
	for i := range r.Pages {
		if err := ctx.Err(); err != nil {
			return nil, err
		}
		names[i] = a.Name(i)
		by[publisherIn(names[i])]++
		p := model.MangaPage{Name: names[i], Bytes: a.pages[i].size}
		if in, err := a.OpenPage(i); err == nil {
			if cfg, _, err := image.DecodeConfig(in); err == nil && cfg.Width > 0 && cfg.Height > 0 {
				p.Width, p.Height = cfg.Width, cfg.Height
				sized++
				if cfg.Height*10 > cfg.Width*22 {
					tall++
				}
			}
			_ = in.Close()
		}
		r.Pages[i] = p
	}
	if sized == 0 && !strings.EqualFold(filepath.Ext(names[0]), ".avif") {
		return nil, errors.New("none of its pages is a picture that can be read")
	}
	// One long strip cut in pieces: over a tenth of its pages more than 2.2 times as tall as
	// wide. (Measured over 236 volumes: at least 19% in every webtoon volume, none elsewhere.)
	r.Strip = tall*10 > sized
	for _, c := range chaptersOf(names) {
		r.Chapters = append(r.Chapters, model.MangaChapter(c))
	}
	for p, n := range by {
		if p != "" && n*2 > len(names) {
			r.Publisher = p
		}
	}
	if r.Strip {
		r.Cover = s.coverOfStrip(ctx, a, r.Pages)
	}
	if r.Cover == "" {
		r.Cover, r.CoverSure = s.coverOf(ctx, a, r.Pages)
	}
	return r, nil
}

// coverWidth is how wide a kept cover is at most: the largest a page draws one.
const coverWidth = 960

// coverOf keeps a volume's cover: the first of its first pages shaped like one, else the
// first page that can be read (a strip's is cut to a cover's shape).
func (s *Service) coverOf(ctx context.Context, a *Archive, pages []model.MangaPage) (hash string, sure bool) {
	n := min(len(pages), 6)
	order := make([]int, 0, n+1)
	for i := range n {
		if w, h := pages[i].Width, pages[i].Height; w > 0 && h*10 >= w*12 && h*10 <= w*18 {
			order = append(order, i)
			break
		}
	}
	for i := range min(len(pages), 20) { // (a strip's first pieces may be too tall to read)
		order = append(order, i)
	}
	for _, i := range order {
		data, err := a.ReadPage(ctx, i)
		if err != nil {
			continue
		}
		img, _, err := imaging.Decode(data)
		if err != nil {
			continue
		}
		if hash := s.keepCover(coverShape(img)); hash != "" {
			return hash, inColour(img)
		}
	}
	return "", false
}

// inColour says whether a picture is a coloured one, as covers are and pages are not. It
// leans to no: some covers are pale, and for those another true one is shown if there is.
func inColour(img image.Image) bool {
	const across, down = 40, 60
	r, strong := img.Bounds(), 0
	for j := range down {
		for i := range across {
			cr, cg, cb, _ := img.At(r.Min.X+(2*i+1)*r.Dx()/(2*across), r.Min.Y+(2*j+1)*r.Dy()/(2*down)).RGBA()
			if max(cr, cg, cb)-min(cr, cg, cb) > 0xffff*35/100 {
				strong++
			}
		}
	}
	return strong*100 >= across*down*3 // (yellowed paper has none, Tokyo Ghoul's white covers have 4 in 100)
}

func (s *Service) keepCover(img image.Image) string {
	var buf bytes.Buffer
	err := jpeg.Encode(&buf, imaging.Resize(img, coverWidth), &jpeg.Options{Quality: 88})
	if err == nil {
		var hash string
		if hash, err = s.art.Put(buf.Bytes()); err == nil {
			return hash
		}
	}
	slog.Warn("manga: a cover could not be kept", "err", err)
	return ""
}

// coverOfStrip finds a strip's cover. The first piece of one is most often a title on
// black or an empty stretch, so a dozen pieces along the volume are looked at, and the
// stretch of the shape of a cover with the most to see in it is taken.
func (s *Service) coverOfStrip(ctx context.Context, a *Archive, pages []model.MangaPage) string {
	const looks = 12
	var best image.Image
	most := 0.0
	for k := range min(looks, len(pages)) {
		i := k * len(pages) / min(looks, len(pages))
		if pages[i].Height > imaging.MaxSide {
			continue
		}
		data, err := a.ReadPage(ctx, i)
		if err != nil {
			continue
		}
		img, _, err := imaging.Decode(data)
		if err != nil {
			continue
		}
		b := img.Bounds()
		w, h := b.Dx(), b.Dx()*3/2
		for y := b.Min.Y; y+h <= b.Max.Y; y += h / 2 {
			cut := image.Rect(b.Min.X, y, b.Min.X+w, y+h)
			if m := muchToSee(img, cut); m > most {
				most, best = m, cutOut(img, cut)
			}
		}
	}
	if best == nil {
		return ""
	}
	return s.keepCover(best)
}

// muchToSee rates a stretch of a picture: how far its brightness ranges, how much colour
// it has, and how little of it is one flat ground (a speech bubble on white, a caption on
// black).
func muchToSee(img image.Image, r image.Rectangle) float64 {
	const across, down = 24, 36
	var n, sum, squares, colour float64
	var bins [16]int
	for j := range down {
		for i := range across {
			cr, cg, cb, _ := img.At(r.Min.X+(2*i+1)*r.Dx()/(2*across), r.Min.Y+(2*j+1)*r.Dy()/(2*down)).RGBA()
			hi, lo := max(cr, cg, cb), min(cr, cg, cb)
			y := (0.3*float64(cr) + 0.59*float64(cg) + 0.11*float64(cb)) / 65535
			n, sum, squares, colour = n+1, sum+y, squares+y*y, colour+float64(hi-lo)/65535
			bins[min(15, int(y*16))]++
		}
	}
	flat := 0
	for _, b := range bins {
		flat = max(flat, b)
	}
	mean := sum / n
	return (math.Sqrt(max(0, squares/n-mean*mean)) + 0.8*colour/n) * (1 - float64(flat)/n)
}

// coverShape cuts what is far from a cover's shape to it: a strip to its top, a jacket
// scanned open to its left half (a book read from right to left has its front there).
func coverShape(img image.Image) image.Image {
	b := img.Bounds()
	w, h := b.Dx(), b.Dy()
	cut := b
	switch {
	case h*10 > w*18:
		cut.Max.Y = b.Min.Y + w*3/2
	case w > h:
		cut.Max.X = b.Min.X + min(w, h*2/3)
	default:
		return img
	}
	return cutOut(img, cut)
}

func cutOut(img image.Image, r image.Rectangle) image.Image {
	out := image.NewRGBA(image.Rect(0, 0, r.Dx(), r.Dy()))
	draw.Draw(out, out.Bounds(), img, r.Min, draw.Src)
	return out
}
