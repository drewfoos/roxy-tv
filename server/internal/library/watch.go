package library

import (
	"context"
	"errors"
	"io/fs"
	"log/slog"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"syscall"
	"time"

	"github.com/fsnotify/fsnotify"

	"github.com/roxy-media/roxy/server/internal/safe"
)

// watchQuiet is how long a library must be still after a change before it is rescanned:
// a file being copied keeps changing, and must not be ingested half written.
var watchQuiet = 30 * time.Second

// watchMaxDelay is the longest a change waits for the folders to go quiet: one file being
// written for hours (a download, a recording) kept resetting the quiet period, so nothing
// copied anywhere else was scanned meanwhile.
var watchMaxDelay = 5 * time.Minute

// watchRefresh is how often the watcher re-reads the library list: libraries added since,
// or whose folder was missing (a drive not mounted yet), start being watched; removed ones
// stop; a folder that is now a different directory at the same path (a drive unmounted
// and mounted again, a folder deleted and made again) is watched afresh.
var watchRefresh = time.Minute

// watchRelevant are the files whose arrival, change or removal a scan cares about: the
// media, its subtitles, the .nfo files and pictures beside it (read by the metadata pass of
// the scan's sweep: a poster replaced beside the media waited for the 12-hourly scan, as
// .nfo files did before they were here), and the ignore rules.
func watchRelevant(name string) bool {
	ext := strings.ToLower(filepath.Ext(name))
	return videoExts[ext] || subtitleExts[ext] || ext == ".nfo" || artExts[ext] || ext == ".ignore" || ext == ".roxyignore" || ext == plexIgnore || isIgnoreFile(name)
}

// artExts are the pictures read beside the media (metadata's local artwork).
var artExts = map[string]bool{".jpg": true, ".jpeg": true, ".png": true, ".webp": true, ".tbn": true}

// isIgnoreFile reports whether name is an .ignore, .roxyignore or .plexignore file.
func isIgnoreFile(name string) bool {
	b := filepath.Base(name)
	return strings.EqualFold(b, ".ignore") || strings.EqualFold(b, ".roxyignore") || strings.EqualFold(b, plexIgnore)
}

// folderWatcher is the system's watcher, which also says each folder whose watch Watch
// takes off (to removed, when set: see Library.watchRemoved), and refuses the watches a
// test says to (addFails: see Library.watchAddFails).
type folderWatcher struct {
	*fsnotify.Watcher
	removed  func(dir string)
	addFails func(dir string) error
}

func (w folderWatcher) Add(dir string) error {
	if w.addFails != nil {
		if err := w.addFails(dir); err != nil {
			return err
		}
	}
	return w.Watcher.Add(dir)
}

func (w folderWatcher) Remove(dir string) error {
	err := w.Watcher.Remove(dir)
	if w.removed != nil {
		w.removed(dir)
	}
	return err
}

// UnwatchedFolders is how many library folders the watcher could not watch when it last
// looked (the system's limit of watched folders reached, a folder that cannot be
// entered): changes in them are found only by a scan. The log says which and why.
func (l *Library) UnwatchedFolders() int { return int(l.unwatched.Load()) }

// Watch rescans when files change in a library folder, as Jellyfin's library monitor does:
// a file copied in by hand (or by anything that sends no webhook) shows up within a minute
// instead of at the next restart. Changes are gathered until the folders have been quiet
// for watchQuiet, then one scan runs. Folders the scanner skips are not watched. Returns
// when ctx ends; a watcher that cannot start is logged and the server goes on without it.
func (l *Library) Watch(ctx context.Context) {
	fw, err := fsnotify.NewWatcher()
	if err != nil {
		slog.Warn("watching library folders: not available", "err", err)
		return
	}
	w := folderWatcher{fw, l.watchRemoved, l.watchAddFails}
	defer w.Close()
	var scans sync.WaitGroup
	defer scans.Wait() // the scans it started end before it returns
	list := w.WatchList
	l.watchList.Store(&list)
	defer l.watchList.Store(nil)
	// The library folders being watched, with the directory each one was when its watch
	// was set up: a watch belongs to that directory, not to its path, so a drive mounted
	// again at the same path (or a folder made again) sends nothing until it is re-added.
	roots := map[string]fs.FileInfo{}
	// failed holds the folders whose watch the system refused, and why: the limit of watched
	// folders reached (ENOSPC), a folder that cannot be entered. They were dropped without
	// a word, and changes in them went unseen until a restart. Each refresh of the library
	// list tries them again; report says how many there are when that changes.
	failed := map[string]error{}
	reported := 0
	watch := func(p string) bool {
		if err := w.Add(p); err != nil {
			failed[p] = err
			return false
		}
		delete(failed, p)
		return true
	}
	forget := func(root string) {
		for p := range failed {
			if p == root || strings.HasPrefix(p, root+string(filepath.Separator)) {
				delete(failed, p)
			}
		}
	}
	report := func() {
		n := len(failed)
		l.unwatched.Store(int64(n))
		if n == reported {
			return
		}
		reported = n
		if n == 0 {
			slog.Info("every library folder is watched again")
			return
		}
		first := ""
		for p := range failed {
			if first == "" || p < first {
				first = p
			}
		}
		err := failed[first]
		if errors.Is(err, syscall.ENOSPC) {
			slog.Warn("library folders cannot be watched: the system's limit of watched folders is reached; changes in them are found only by a scan (raise fs.inotify.max_user_watches)", "folders", n, "first", first, "err", err)
			return
		}
		slog.Warn("library folders cannot be watched: changes in them are found only by a scan", "folders", n, "first", first, "err", err)
	}
	// unwatch removes the watches on a root and every folder below it.
	unwatch := func(root string) {
		forget(root)
		for _, p := range w.WatchList() {
			if p == root || strings.HasPrefix(p, root+string(filepath.Separator)) {
				_ = w.Remove(p)
			}
		}
	}
	// libRootOf is the library folder a path is in ("" if none).
	libRootOf := func(p string) string {
		for root := range roots {
			if p == root || strings.HasPrefix(p, root+string(filepath.Separator)) {
				return root
			}
		}
		return ""
	}
	// add watches dir and the folders below it, except those a scan skips: download
	// folders and the like, and what the library's .ignore rules leave out (their changes
	// are of no interest, and a busy one kept the quiet period from ever ending).
	// wanted lists the folders at or below dir that should be watched.
	wanted := func(dir, root string) []string {
		var out []string
		ignores := ignoreCache{}
		_ = filepath.WalkDir(dir, func(p string, d fs.DirEntry, err error) error {
			if err != nil || !d.IsDir() {
				return nil
			}
			// A subtitles folder ("Film/Subs"): its files are the videos' beside it, so it
			// is watched (only it: what is below it is not read).
			if IsSubtitlesFolder(root, p) {
				out = append(out, p)
				return filepath.SkipDir
			}
			if p != dir && SkipDirReasonUnder(root, p) != "" {
				return filepath.SkipDir
			}
			if root != "" && p != root && ignores.ignored(root, p, true) {
				return filepath.SkipDir
			}
			out = append(out, p)
			return nil
		})
		return out
	}
	// reconcile makes the watches at or below dir what the rules say now: it removes only
	// those no longer wanted and adds only those missing, so a folder that stays watched is
	// never without its watch (removing all and adding back left a moment when changes
	// anywhere below dir went unseen). Without drop it only adds: what the rules leave out
	// stays watched until a later call (see rulesChanged).
	reconcile := func(dir, root string, drop bool) {
		want := map[string]bool{}
		for _, p := range wanted(dir, root) {
			want[p] = true
		}
		have := map[string]bool{}
		for _, p := range w.WatchList() {
			if p == dir || strings.HasPrefix(p, dir+string(filepath.Separator)) {
				have[p] = true
				if drop && !want[p] {
					_ = w.Remove(p)
				}
			}
		}
		if drop {
			for p := range failed {
				if (p == dir || strings.HasPrefix(p, dir+string(filepath.Separator))) && !want[p] {
					delete(failed, p) // no longer wanted: not a folder missing its watch
				}
			}
		}
		for p := range want {
			if !have[p] {
				watch(p)
			}
		}
	}
	// rulesChanged are the folders whose .ignore changed since the last scan was started:
	// what their rules now leave out is still watched. It is dropped when the changes have
	// gone quiet, not when the file changes, because the file is read while it is being
	// written: made (or emptied) first and filled a moment later, as `echo rule > .ignore`
	// does it. Empty, it leaves out everything below its folder, so acting on that reading
	// took the watch off every folder there, the ones the finished rules keep among them,
	// until the next change to the file put them back: changes below them in between went
	// unseen. A watch too many only asks for a scan; a watch too few misses changes.
	rulesChanged := map[string]bool{}
	add := func(dir, root string) int {
		n := 0
		for _, p := range wanted(dir, root) {
			if watch(p) {
				n++
			}
		}
		return n
	}
	var timer *time.Timer
	var fire <-chan time.Time
	pending := false
	var pendingSince time.Time
	// poke: a change. Scan once things have been quiet for watchQuiet, but no later than
	// watchMaxDelay after the first change still waiting.
	poke := func() {
		if !pending {
			pending, pendingSince = true, time.Now()
		}
		wait := watchQuiet
		if left := time.Until(pendingSince.Add(watchMaxDelay)); left < wait {
			wait = max(left, 0)
		}
		if timer == nil {
			timer = time.NewTimer(wait)
			fire = timer.C
			return
		}
		if !timer.Stop() {
			select {
			case <-timer.C:
			default:
			}
		}
		timer.Reset(wait)
	}
	// sync brings the watched folders in line with the library list. A folder that could
	// not be watched (missing) is tried again next time. Returns whether any library
	// started being watched.
	sync := func(first bool) bool {
		libs, err := l.store.ListLibraries(ctx)
		if err != nil {
			slog.Warn("watching library folders", "err", err)
			return false
		}
		current := map[string]bool{}
		watched := map[string]bool{}
		for _, p := range w.WatchList() {
			watched[p] = true
		}
		added, folders := false, 0
		for _, lib := range libs {
			current[lib.Root] = true
			if was, ok := roots[lib.Root]; ok {
				now, err := statFile(lib.Root)
				if err == nil && os.SameFile(was, now) && watched[lib.Root] {
					continue // still the directory being watched
				}
				// Gone (an unmounted drive), or another directory at the same path, or
				// its watch dropped by the system: the old watches see nothing of what is
				// there now. Set up again below, or when the folder is back.
				delete(roots, lib.Root)
				unwatch(lib.Root)
				if err != nil {
					slog.Info("library folder unavailable: watching it again once it is back", "library", lib.Name, "err", err)
					continue
				}
				slog.Info("library folder is a different directory now (mounted again?): watching it afresh", "library", lib.Name)
			}
			fi, err := statFile(lib.Root)
			if err != nil {
				continue
			}
			if n := add(lib.Root, lib.Root); n > 0 {
				roots[lib.Root] = fi
				added = true
				folders += n
				if !first {
					slog.Info("watching a new library folder", "library", lib.Name, "folders", n)
				}
			}
		}
		for root := range roots {
			if current[root] {
				continue
			}
			delete(roots, root)
			unwatch(root)
			slog.Info("no longer watching a removed library folder", "root", root)
		}
		// Folders refused before are tried again (a limit raised since, a folder made
		// readable); one gone since is no longer missing a watch.
		for p := range failed {
			if root := libRootOf(p); root == "" {
				delete(failed, p)
			} else if fi, err := statFile(p); err != nil || !fi.IsDir() {
				delete(failed, p)
			} else {
				watch(p)
			}
		}
		report()
		if first {
			slog.Info("watching library folders", "libraries", len(roots), "folders", folders)
		}
		return added
	}
	sync(true)
	refresh := time.NewTicker(watchRefresh)
	defer refresh.Stop()
	for { // safe: events are only noted here; each scan they ask for runs under safe.Work
		select {
		case <-ctx.Done():
			return
		case <-refresh.C:
			// A library added (or its drive mounted, or mounted again) since: watched
			// from now on, and scanned once, in case files arrived before the watch was
			// in place.
			if sync(false) {
				poke()
			}
		case err, ok := <-w.Errors:
			if !ok {
				return
			}
			slog.Warn("watching library folders", "err", err)
			if errors.Is(err, fsnotify.ErrEventOverflow) {
				// Changes were lost (folders made among them, so not watched): watch every
				// library afresh and scan.
				for root := range roots {
					unwatch(root)
					delete(roots, root)
				}
				sync(false)
				poke()
			}
		case ev, ok := <-w.Events:
			if !ok {
				return
			}
			isDir := false
			// A folder renamed or removed: its watches (and those below it) go with its old
			// name. Kept, a folder renamed (a show's folder renamed by the arr app) went on
			// being watched under its old name: folders made in it later could not be found
			// under that name, were never watched, and nothing in them was noticed.
			if ev.Op&(fsnotify.Rename|fsnotify.Remove) != 0 {
				unwatch(ev.Name)
			}
			if ev.Op&fsnotify.Create != 0 {
				fi, err := statFile(ev.Name)
				switch {
				case err != nil:
					isDir = true // gone again, or unreadable: a scan will tell
				case fi.IsDir():
					isDir = true
					if root := libRootOf(ev.Name); SkipDirReasonUnder(root, ev.Name) == "" || IsSubtitlesFolder(root, ev.Name) {
						add(ev.Name, root) // a new folder (and anything already in it)
						report()
					}
				}
			}
			// An .ignore file added, changed or removed: the folders it rules on are watched
			// again under the rules as they are now, so a folder it no longer leaves out is
			// watched at once (and one it now leaves out is not, once the changes have gone
			// quiet: see rulesChanged). The watches were set up once, so a folder un-ignored
			// later was scanned but never watched: nothing copied into it was noticed.
			if isIgnoreFile(ev.Name) {
				if root := libRootOf(ev.Name); root != "" {
					dir := filepath.Dir(ev.Name)
					reconcile(dir, root, false)
					report()
					rulesChanged[dir] = true
				}
			}
			// A removed or renamed folder is no longer a name we can stat: count it too.
			if !isDir && !watchRelevant(ev.Name) && ev.Op&(fsnotify.Remove|fsnotify.Rename) == 0 {
				continue
			}
			poke()
		case <-fire:
			if !pending {
				continue
			}
			pending = false
			// Rules that changed have had the quiet period to be written in full, and the scan
			// about to start reads them as they are now: the watches follow the same reading.
			for dir := range rulesChanged {
				delete(rulesChanged, dir)
				if root := libRootOf(dir); root != "" { // "": its library is no longer watched
					reconcile(dir, root, true)
				}
			}
			report()
			slog.Info("library folders changed: scanning")
			// Beside the loop, which keeps reading events meanwhile: a long scan used to stop
			// them being read, until the kernel's queue overflowed. Requests made while a
			// scan runs are queued by ScanAll.
			scans.Add(1)
			safe.Work("library: a scan after folder changes", func() {
				defer scans.Done()
				if err := l.ScanAll(ctx, false); err != nil {
					slog.Warn("scan after folder changes", "err", err)
				}
			})
		}
	}
}
