package listen

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"io/fs"
	"log/slog"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/roxy-media/roxy/server/internal/fakefile"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/rootid"
	"github.com/roxy-media/roxy/server/internal/safe"
	"github.com/roxy-media/roxy/server/internal/store"
)

// The owner's own audiobooks: folders of them, read and never written to.

// missingKept is how long a book whose files are gone is kept, hidden.
const missingKept = 90 * 24 * time.Hour

// Status says what the reading of the folders is doing, and what its last one found.
type Status struct {
	Scanning   bool           `json:"scanning"`
	StartedAt  *time.Time     `json:"startedAt,omitempty"`
	FinishedAt *time.Time     `json:"finishedAt,omitempty"`
	Done       int            `json:"done"`
	Total      int            `json:"total"`
	Folders    []FolderResult `json:"folders"`
	Error      string         `json:"error,omitempty"`
}

// FolderResult is what one reading did in one folder.
type FolderResult struct {
	FolderID int64 `json:"folderId"`
	Files    int   `json:"files"`
	Added    int   `json:"added"`
	Updated  int   `json:"updated"`
	Moved    int   `json:"moved"`
	Missing  int   `json:"missing"`
	Failed   int   `json:"failed"`
	// LeftAlone says why nothing was changed: the folder could not be read, or held nothing
	// at all, which is what a drive that is not there looks like.
	LeftAlone string   `json:"leftAlone,omitempty"`
	Problems  []string `json:"problems,omitempty"`
}

type folders struct {
	mu       sync.Mutex
	scanning bool
	again    bool
	status   Status
	unread   map[string]unreadable
}

type unreadable struct {
	size, mtime int64
	why         string
}

// FoldersStatus reports it.
func (s *Service) FoldersStatus() Status {
	s.folders.mu.Lock()
	defer s.folders.mu.Unlock()
	st := s.folders.status
	st.Folders = append([]FolderResult{}, st.Folders...)
	return st
}

// EnsureFolders makes a folder of audiobooks of every configured root (ROXY_AUDIOBOOK_ROOTS)
// that is not one yet. One an admin removed in the app is not brought back.
func EnsureFolders(ctx context.Context, st *store.Store, roots []string) error {
	if len(roots) == 0 {
		return nil
	}
	removed, err := st.RemovedRoots(ctx)
	if err != nil {
		return err
	}
	have, err := st.ListenFolders(ctx)
	if err != nil {
		return err
	}
next:
	for _, root := range roots {
		root = filepath.Clean(root)
		for _, f := range have {
			if f.Root == root {
				continue next
			}
			if Within(root, f.Root) || Within(f.Root, root) {
				slog.Warn("audiobooks: a folder of ROXY_AUDIOBOOK_ROOTS was left out: it lies in, or around, another one", "root", root, "other", f.Root)
				continue next
			}
		}
		if removed[root] {
			slog.Info("audiobooks: a folder of ROXY_AUDIOBOOK_ROOTS was removed in the app and is not made again", "root", root)
			continue
		}
		f := model.ListenFolder{Root: root}
		if err := st.CreateListenFolder(ctx, &f); err != nil {
			return err
		}
		have = append(have, f)
		slog.Info("audiobook folder added from ROXY_AUDIOBOOK_ROOTS", "root", root)
	}
	return nil
}

// Within reports whether a folder lies inside another.
func Within(inner, outer string) bool {
	return strings.HasPrefix(inner, strings.TrimSuffix(outer, "/")+"/")
}

// RunFolders reads the folders at once (now) and then every interval (again) until ctx ends.
func (s *Service) RunFolders(ctx context.Context, interval time.Duration, now, again bool) {
	for first := true; ; first = false { // safe: each reading is run through safe.DoErr
		if !first || now {
			if err := s.ScanFolders(ctx); err != nil && ctx.Err() == nil {
				slog.Warn("audiobooks: a folder was not read", "err", err)
			}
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

// ScanFolders reads every folder. A call while that goes on returns at once, and the folders
// are read once more when it ends.
func (s *Service) ScanFolders(ctx context.Context) error {
	w := &s.folders
	w.mu.Lock()
	if w.scanning {
		w.again = true
		w.mu.Unlock()
		return nil
	}
	w.scanning = true
	w.mu.Unlock()
	for {
		started := s.Now()
		w.mu.Lock()
		w.status = Status{Scanning: true, StartedAt: &started}
		w.mu.Unlock()
		var results []FolderResult
		err := safe.DoErr("audiobooks: reading the folders", nil, func() (err error) { results, err = s.scanFolders(ctx); return err })
		w.mu.Lock()
		if w.again && ctx.Err() == nil {
			w.again = false
			w.mu.Unlock()
			continue
		}
		finished := s.Now()
		w.status = Status{StartedAt: &started, FinishedAt: &finished, Folders: results}
		if err != nil {
			w.status.Error = "The last look at the folders did not finish. The server's log says why."
		}
		w.scanning, w.again = false, false
		w.mu.Unlock()
		return err
	}
}

func (s *Service) scanFolders(ctx context.Context) (results []FolderResult, failed error) {
	all, err := s.store.ListenFolders(ctx)
	if err != nil {
		return nil, err
	}
	whole := true
	for _, f := range all {
		started := s.Now()
		res, err := s.scanFolder(ctx, f)
		results = append(results, res)
		switch {
		case err != nil:
			failed, whole = errors.Join(failed, fmt.Errorf("%s: %w", f.Root, err)), false
		case res.LeftAlone != "":
			whole = false
			slog.Warn("audiobooks: folder left as it is", "root", f.Root, "why", res.LeftAlone)
		case res.Added+res.Updated+res.Moved+res.Missing > 0:
			slog.Info("audiobooks: folder read", "root", f.Root, "files", res.Files, "added", res.Added, "updated", res.Updated, "moved", res.Moved, "missing", res.Missing, "failed", res.Failed, "took", s.Now().Sub(started).Round(time.Millisecond))
		}
	}
	if failed == nil && whole { // (a drive that is away is not the time to forget anything)
		failed = s.store.ForgetMissingListenBooks(ctx, s.Now().Add(-missingKept))
	}
	return results, errors.Join(failed, ctx.Err())
}

// walk lists what can be heard under root, in the order of the names, and the pictures.
// unread are folders that could not be read: what is known of them stays as it is.
func walk(ctx context.Context, root string) (sound, pictures []onDisk, unread []string, err error) {
	err = filepath.WalkDir(root, func(p string, d fs.DirEntry, err error) error {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		rel, _ := filepath.Rel(root, p)
		rel = filepath.ToSlash(rel)
		if err != nil {
			if p == root {
				return err
			}
			slog.Warn("audiobooks: cannot read a folder", "dir", p, "err", err)
			unread = append(unread, rel)
			return fs.SkipDir
		}
		if p != root && strings.HasPrefix(d.Name(), ".") {
			if d.IsDir() {
				return fs.SkipDir
			}
			return nil
		}
		ext := strings.ToLower(filepath.Ext(d.Name()))
		if !d.Type().IsRegular() || soundTypes[ext] == "" && !pictureTypes[ext] {
			return nil
		}
		fi, err := d.Info()
		if err != nil {
			unread = append(unread, rel)
			return nil
		}
		f := onDisk{path: p, rel: rel, size: fi.Size(), mtime: fi.ModTime().UnixNano()}
		if pictureTypes[ext] {
			pictures = append(pictures, f)
		} else {
			sound = append(sound, f)
		}
		return nil
	})
	sortByName(sound)
	return sound, pictures, unread, err
}

func sortByName(files []onDisk) {
	slices.SortFunc(files, func(a, b onDisk) int { return natural(a.rel, b.rel) })
}

// identityOf says which book it is by its files' names and sizes, wherever they are.
func identityOf(files []onDisk) string {
	all := make([]string, len(files))
	for i, f := range files {
		all[i] = f.name() + "\x1f" + strconv.FormatInt(f.size, 10)
	}
	slices.Sort(all)
	sum := sha256.Sum256([]byte(strings.Join(all, "\n")))
	return hex.EncodeToString(sum[:16])
}

func (s *Service) scanFolder(ctx context.Context, folder model.ListenFolder) (FolderResult, error) {
	res := FolderResult{FolderID: folder.ID}
	sound, pictures, unread, err := walk(ctx, folder.Root)
	if ctx.Err() != nil {
		return res, ctx.Err()
	}
	if err != nil {
		res.LeftAlone = "the folder cannot be read"
		return res, nil
	}
	res.Files = len(sound)
	known, err := s.store.ListenFolderBooks(ctx, folder.ID)
	if err != nil {
		return res, err
	}
	which, err := rootid.Of(folder.Root)
	if err != nil {
		which = ""
	}
	if len(sound) == 0 && (which == "" || which != folder.Identity) &&
		slices.ContainsFunc(known, func(b store.ListenFolderBook) bool { return !b.Missing }) {
		res.LeftAlone = "nothing is in it, as when its drive is not there"
		return res, nil
	}
	if len(sound) > 0 && which != folder.Identity {
		if err := s.store.SetListenFolderIdentity(ctx, folder.ID, which); err != nil {
			return res, err
		}
	}
	// What could not be read the last time is not tried again until it changes.
	sound = slices.DeleteFunc(sound, func(f onDisk) bool {
		why, bad := s.unreadBefore(f)
		if bad {
			res.fail(f, why)
		}
		return bad
	})
	shelf := shelve(sound, pictures)
	byPlace, here := map[string]store.ListenFolderBook{}, map[string]bool{}
	for _, k := range known {
		byPlace[k.Place] = k
	}
	for _, b := range shelf {
		here[b.place] = true
	}
	// Books that are not where they were: one of the new ones may be one of them, moved.
	gone := map[string][]string{}
	for _, k := range known {
		if !here[k.Place] {
			gone[k.Identity] = append(gone[k.Identity], k.ID)
		}
	}
	taken := map[string]bool{}
	for _, k := range known {
		taken[k.ID] = here[k.Place]
	}
	var todo []onShelf
	var back []string
	for _, b := range shelf {
		k, had := byPlace[b.place]
		if !had || !sameFiles(k.Files, b.files) {
			todo = append(todo, b)
		} else if k.Missing {
			back = append(back, k.ID)
		}
	}
	res.Updated = len(back)
	if err := s.store.ListenBooksMissing(ctx, back, time.Time{}); err != nil {
		return res, err
	}
	s.folders.count(0, len(todo))
	moved := map[string]bool{}
	for _, b := range todo {
		if ctx.Err() != nil {
			return res, ctx.Err()
		}
		book, err := s.readShelved(ctx, b, &res)
		s.folders.count(1, 0)
		if err != nil {
			return res, err
		}
		if book == nil {
			continue
		}
		k, had := byPlace[b.place]
		switch same := gone[book.Identity]; {
		case had:
			book.Item.ID = k.ID
			res.Updated++
		case len(same) > 0:
			book.Item.ID, gone[book.Identity] = same[0], same[1:]
			moved[same[0]] = true
			res.Moved++
		default:
			// (Made of what it holds: taken out with its folder and added again, it is the same one.
			// A second copy of it is another book.)
			if book.Item.ID = id("b", "own", book.Identity); taken[book.Item.ID] {
				book.Item.ID = id("b", "own", book.Identity, folder.Root, b.place)
			}
			res.Added++
		}
		taken[book.Item.ID] = true
		book.FolderID = folder.ID
		for i, f := range book.Files {
			rel, _ := filepath.Rel(folder.Root, f.Path)
			book.Files[i].ID = id("f", book.Item.ID, rel)
		}
		if err := s.store.SaveListenBook(ctx, *book); err != nil {
			return res, err
		}
	}
	var missing []string
	for _, k := range known {
		if !here[k.Place] && !k.Missing && !moved[k.ID] && !slices.ContainsFunc(unread, func(dir string) bool { return k.Place == dir || Within(k.Place, dir) || Within(dir, k.Place) }) {
			missing = append(missing, k.ID)
		}
	}
	res.Missing = len(missing)
	return res, s.store.ListenBooksMissing(ctx, missing, s.Now())
}

func (w *folders) count(done, total int) {
	w.mu.Lock()
	defer w.mu.Unlock()
	w.status.Done += done
	w.status.Total += total
}

func sameFiles(have []model.ListenFile, now []onDisk) bool {
	if len(have) != len(now) {
		return false
	}
	at := map[string]model.ListenFile{}
	for _, f := range have {
		at[f.Path] = f
	}
	for _, f := range now {
		if k := at[f.path]; k.Path == "" || k.Size != f.size || k.Mtime != f.mtime {
			return false
		}
	}
	return true
}

// readShelved reads a book's files, a few at once. One that cannot be read is said and left
// out; nil when that is all of them. Only the store's errors and ctx's are returned.
func (s *Service) readShelved(ctx context.Context, b onShelf, res *FolderResult) (*store.ListenBook, error) {
	read, bad := make([]*probed, len(b.files)), make([]error, len(b.files))
	var wg sync.WaitGroup
	lanes := make(chan struct{}, 4)
	for i, f := range b.files {
		lanes <- struct{}{}
		wg.Add(1)
		safe.Go("audiobooks: a file", func() {
			defer func() { <-lanes; wg.Done() }()
			bad[i] = safe.DoErr("audiobooks: a file", f.path, func() (err error) {
				if err = fakefile.Check(f.path); err == nil {
					read[i], err = s.cuts.look(ctx, f.path)
				}
				return err
			})
		})
	}
	wg.Wait()
	if ctx.Err() != nil {
		return nil, ctx.Err()
	}
	var files []onDisk
	var good []*probed
	for i, f := range b.files {
		if read[i] == nil {
			why := "it cannot be played"
			if errors.Is(bad[i], fakefile.ErrNotMedia) {
				why = "it is not what its name says"
			}
			slog.Warn("audiobooks: a file was left out", "file", f.path, "err", bad[i])
			s.noteUnread(f, why)
			res.fail(f, why)
			continue
		}
		files, good = append(files, f), append(good, read[i])
	}
	if len(files) == 0 {
		return nil, nil
	}
	b.partly, b.files = len(files) < len(b.files), files
	inOrder(b.files, good)
	book := told(b, good)
	book.Identity = identityOf(b.files)
	return &book, nil
}

func (r *FolderResult) fail(f onDisk, why string) {
	r.Failed++
	if len(r.Problems) < 20 {
		r.Problems = append(r.Problems, f.rel+": "+why)
	}
}

func (s *Service) unreadBefore(f onDisk) (string, bool) {
	s.folders.mu.Lock()
	defer s.folders.mu.Unlock()
	u, ok := s.folders.unread[f.path]
	return u.why, ok && u.size == f.size && u.mtime == f.mtime
}

func (s *Service) noteUnread(f onDisk, why string) {
	s.folders.mu.Lock()
	defer s.folders.mu.Unlock()
	if s.folders.unread == nil || len(s.folders.unread) > 10000 {
		s.folders.unread = map[string]unreadable{}
	}
	s.folders.unread[f.path] = unreadable{f.size, f.mtime, why}
}
