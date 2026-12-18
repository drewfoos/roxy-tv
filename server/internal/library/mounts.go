package library

import (
	"context"
	"os"
	"path/filepath"
	"sort"
	"strconv"

	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/rootid"
)

// deviceOf says which drive a folder is on (rootid.Device); tests replace it.
var deviceOf = rootid.Device

// mountsAway finds the folders inside a library where another drive is mounted and
// returns those of them where the drive is not there now, and a save that writes the
// folders down. dirs is every folder the scan's walk went into. The caller saves only
// when the scan goes on: a scan of the folder standing in for the library's own drive
// would forget every mount it does not hold.
//
// A drive mounted on a folder INSIDE a library ("TV/Archive") that is away leaves an
// empty folder among the others, with no error: its files were removed without a word,
// and when the library's own folder held nothing else, the walk found no media in the
// very directory scanned before, which reads as "really emptied". An empty folder alone
// says nothing (a show deleted by hand leaves one too), so what is gone by is what was
// seen: a folder that was on another drive than the folder it is in, and is now an empty
// folder on that folder's own drive, is a drive that is away. Its files are kept as they
// are until it is back, holds something else, or is removed. (The music scan does the
// same: music/mounts.go.)
func (l *Library) mountsAway(ctx context.Context, lib model.Library, dirs map[string]bool) (away []string, save func() error, err error) {
	save = func() error { return nil }
	device := deviceOf
	root := filepath.Clean(lib.Root)
	if _, ok := device(root); !ok {
		return nil, save, nil
	}
	key := "library.mounts." + strconv.FormatInt(lib.ID, 10)
	var known []string // as written down: paths inside the library's folder
	if _, err := l.store.GetSetting(ctx, key, &known); err != nil {
		return nil, save, err
	}
	devices := map[string]uint64{}
	on := func(dir string) (uint64, bool) {
		if d, ok := devices[dir]; ok {
			return d, true
		}
		d, ok := device(dir)
		if ok {
			devices[dir] = d
		}
		return d, ok
	}
	mounted := func(dir string) bool {
		here, ok := on(dir)
		above, ok2 := on(filepath.Dir(dir))
		return ok && ok2 && here != above
	}
	now := map[string]bool{}
	for dir := range dirs {
		if dir != root && mounted(dir) {
			if rel, err := filepath.Rel(root, dir); err == nil {
				now[rel] = true
			}
		}
	}
	for _, rel := range known {
		dir := filepath.Join(root, rel)
		if now[rel] || !inside(dir, root) {
			continue
		}
		entries, err := os.ReadDir(dir)
		switch {
		case os.IsNotExist(err):
			// The folder itself is gone: nothing is mounted there any more.
		case err != nil || mounted(dir):
			now[rel] = true // it cannot be looked into (the walk said so), or was not walked
		case len(entries) == 0:
			now[rel] = true
			away = append(away, dir)
		}
		// (It holds something, on the library folder's own drive: a folder like any other.)
	}
	next := make([]string, 0, len(now))
	for rel := range now {
		next = append(next, rel)
	}
	sort.Strings(next)
	sort.Strings(known)
	same := len(next) == len(known)
	for i := 0; same && i < len(next); i++ {
		same = next[i] == known[i]
	}
	if !same {
		save = func() error { return l.store.SetSetting(ctx, key, next) }
	}
	sort.Strings(away)
	return away, save, nil
}

// inside reports whether path is dir or lies under it.
func inside(path, dir string) bool {
	rel, err := filepath.Rel(dir, path)
	return err == nil && rel != ".." && !filepath.IsAbs(rel) && (len(rel) < 3 || rel[:3] != ".."+string(filepath.Separator))
}
