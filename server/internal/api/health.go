package api

import (
	"context"
	"errors"
	"io"
	"log/slog"
	"net/http"
	"os"
	"strings"
	"sync"
	"time"

	"github.com/roxy-media/roxy/server/internal/room"
	"github.com/roxy-media/roxy/server/internal/safe"
	"github.com/roxy-media/roxy/server/internal/store"
)

// The health check. GET /healthz is the process answering at all (Docker's health check
// asks it; its answer keeps its shape for good). GET /healthz?deep=1 says whether the
// server can do its work: 200 {"status":"ok"}, or 503 {"status":"failing","problems":
// [...]} with a short word for each thing wrong, never a path:
//
//   - database: it does not take a write now (Store.Writable), or its statements met
//     trouble lately (pages that do not read, errors from the disk, a database that
//     cannot be written);
//   - disk: the data folder's disk (or the cache's) has less room than diskFloor (and,
//     for the data folder, room for a copy of the database: an upgrade makes one), or
//     the database's writes fail for a full disk;
//   - library: a library's folder cannot be read, or the last scan found it empty while
//     its files are recorded and left it alone (an unmounted drive), or a music folder
//     was left alone for the same reasons;
//   - migration: an upgrade of the database was begun and is not done.
//
// /healthz said "ok" with the disk full, every write failing, the database malformed and
// the media drive gone: the monitor watching it saw nothing. It is public (a monitor
// signs in nowhere) and answers in a few milliseconds.

// diskFloor is the least room the data folder's disk may have.
var diskFloor int64 = 1 << 30

// healthWait bounds each part of a look that waits on something else: the database's
// write lock, a library's folder.
var healthWait = 2 * time.Second

// The words a problem is said with.
const (
	problemDatabase  = "database"
	problemDisk      = "disk"
	problemLibrary   = "library"
	problemMigration = "migration"
)

// health runs one look at a time: callers that come while one runs share its answer.
type health struct {
	mu      sync.Mutex
	running chan struct{} // closed when the look under way is done
	last    []string      // what that look found
	said    string        // what the log was last told, to say it again only when it changes
	roots   *rootsLook    // the look at the libraries' folders under way, if one is
}

func (s *Server) healthz(w http.ResponseWriter, r *http.Request) {
	if r.URL.Query().Get("deep") != "1" {
		writeJSON(w, http.StatusOK, map[string]any{"status": "ok", "uptime": time.Since(s.start).String()})
		return
	}
	problems := s.healthLook(r.Context())
	if r.Context().Err() != nil {
		return // (the asker left while a look it shared ran)
	}
	if len(problems) == 0 {
		writeJSON(w, http.StatusOK, map[string]any{"status": "ok"})
		return
	}
	writeJSON(w, http.StatusServiceUnavailable, map[string]any{"status": "failing", "problems": problems})
}

// healthLook is the deep look's problems, sharing a look already under way.
func (s *Server) healthLook(ctx context.Context) []string {
	h := &s.health
	h.mu.Lock()
	if h.running != nil {
		running := h.running
		h.mu.Unlock()
		select {
		case <-running:
		case <-ctx.Done():
			return nil
		}
		h.mu.Lock()
		defer h.mu.Unlock()
		return append([]string(nil), h.last...)
	}
	running := make(chan struct{})
	h.running = running
	h.mu.Unlock()

	// (Not the caller's context: a look shared by others goes on if its first asker leaves.)
	problems := s.lookAtHealth(context.Background())

	h.mu.Lock()
	h.last, h.running = problems, nil
	said := strings.Join(problems, ",")
	if said != h.said {
		if said == "" {
			slog.Info("health: nothing wrong any more", "was", h.said)
		} else {
			slog.Warn("health: the server cannot do all its work", "problems", said)
		}
		h.said = said
	}
	h.mu.Unlock()
	close(running)
	return append([]string(nil), problems...)
}

// lookAtHealth looks at everything the deep check names, in its order.
func (s *Server) lookAtHealth(ctx context.Context) []string {
	problems := []string{}
	diskOK := s.diskHealthy()
	dbOK, full := s.databaseHealthy(ctx, diskOK)
	if !dbOK && !full {
		problems = append(problems, problemDatabase)
	}
	if !diskOK || full {
		problems = append(problems, problemDisk)
	}
	// (A database that fails only for a full disk still answers reads.)
	if !s.librariesHealthy(ctx, dbOK || full) {
		problems = append(problems, problemLibrary)
	}
	if s.store.UpgradeUnfinished() {
		problems = append(problems, problemMigration)
	}
	return problems
}

// databaseHealthy: the database takes a write now (Store.Writable: a small one,
// committed), and its statements met no trouble lately. full: what fails, fails for a
// full disk (the store says so of a write; trouble of a full database is the disk's when
// the disk is short of room as well).
func (s *Server) databaseHealthy(ctx context.Context, diskOK bool) (ok, full bool) {
	if kind := s.store.Trouble(); kind != "" {
		slog.Debug("health: the database's statements met trouble", "kind", kind)
		return false, kind == "full" && !diskOK
	}
	ctx, cancel := context.WithTimeout(ctx, healthWait)
	defer cancel()
	if err := s.store.Writable(ctx); err != nil {
		slog.Debug("health: the database cannot be written", "err", err)
		return false, errors.Is(err, store.ErrDiskFull)
	}
	return true, false
}

// diskHealthy: the data folder's disk has diskFloor and a copy of the database to spare,
// and the cache's disk diskFloor.
func (s *Server) diskHealthy() bool {
	var dbBytes int64
	if fi, err := os.Stat(s.cfg.DBPath()); err == nil {
		dbBytes = fi.Size()
	}
	if free, known := room.Free(s.cfg.DataDir); known && free < diskFloor+dbBytes {
		return false
	}
	if free, known := room.Free(s.cfg.CacheDir()); known && free < diskFloor {
		return false
	}
	return true
}

// librariesHealthy: every library's and music folder's root can be read, no library was
// left alone by its last scan as empty, and no music folder was left alone. The roots are
// read from the database only when it answers (dbOK): a database that does not is its
// own problem, not the libraries'.
func (s *Server) librariesHealthy(ctx context.Context, dbOK bool) bool {
	if len(s.lib.EmptyRefused()) > 0 {
		return false
	}
	if s.music != nil {
		for _, f := range s.music.Status().Folders {
			if f.LeftAlone != "" {
				return false
			}
		}
	}
	if !dbOK {
		return true // (not known)
	}
	ctx, cancel := context.WithTimeout(ctx, healthWait)
	defer cancel()
	var roots []string
	libs, err := s.store.ListLibraries(ctx)
	if err != nil {
		return false
	}
	for _, l := range libs {
		roots = append(roots, l.Root)
	}
	folders, err := s.store.MusicFolders(ctx)
	if err != nil {
		return false
	}
	for _, f := range folders {
		roots = append(roots, f.Root)
	}
	return s.health.rootsReadable(roots, healthWait)
}

// rootsLook is one look at the roots: ok is set before done is closed.
type rootsLook struct {
	done chan struct{}
	ok   bool
}

// rootsReadable reads the start of every root's listing, within wait in all: a drive that
// is not there, a folder that is not one, and a disk that answers with errors (or not at
// all) fail it. A look that outlasts wait is left to finish on its own; one asked for
// while it runs waits for it instead of starting another, so a drive that hangs holds
// one look, not one a minute.
func (h *health) rootsReadable(roots []string, wait time.Duration) bool {
	h.mu.Lock()
	look := h.roots
	if look == nil {
		look = &rootsLook{done: make(chan struct{})}
		h.roots = look
		safe.Go("health: the libraries' folders", func() {
			ok := false
			defer func() { // (also after a panic: a look left open would hold every later one)
				h.mu.Lock()
				look.ok = ok
				h.roots = nil
				h.mu.Unlock()
				close(look.done)
			}()
			ok = allReadable(roots)
		})
	}
	h.mu.Unlock()
	select {
	case <-look.done:
		h.mu.Lock()
		defer h.mu.Unlock()
		return look.ok
	case <-time.After(wait):
		return false
	}
}

// allReadable: every root can be read (rootReadable).
func allReadable(roots []string) bool {
	for _, root := range roots {
		if !rootReadable(root) {
			return false
		}
	}
	return true
}

func rootReadable(root string) bool {
	f, err := os.Open(root)
	if err != nil {
		return false
	}
	defer f.Close()
	if fi, err := f.Stat(); err != nil || !fi.IsDir() {
		return false
	}
	if _, err := f.Readdirnames(1); err != nil && !errors.Is(err, io.EOF) {
		return false
	}
	return true
}
