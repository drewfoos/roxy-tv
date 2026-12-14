package music

import (
	"context"
	"os"
	"path/filepath"
	"sort"
	"strconv"

	"github.com/roxy-media/roxy/server/internal/model"
)

// mountsAway finds the folders inside a music folder where another drive is mounted,
// writes them down, and returns those of them where the drive is not there now.
//
// A music folder whose drive is away holds no music at all, and is left as it is (see
// scanFolder). A drive mounted on a folder INSIDE the music folder ("Music/Archive") that
// is away leaves an empty folder among the others, with no error: its songs were "gone",
// hidden, and dropped a month later with their plays and playlist places. An empty folder
// alone says nothing (an album deleted by hand leaves one too), so what is gone by is
// what was seen: a folder that was on another drive than the folder it is in, and is now
// an empty folder on that folder's own drive, is a drive that is away. Its songs are kept
// as they are until it is back, holds something else, or is removed.
func (s *Service) mountsAway(ctx context.Context, folder model.MusicFolder, dirNames map[string][]string) ([]string, error) {
	device := s.device
	if device == nil {
		device = deviceOf
	}
	root := filepath.Clean(folder.Root)
	if _, ok := device(root); !ok {
		return nil, nil
	}
	key := "music.mounts." + strconv.FormatInt(folder.ID, 10)
	var known []string // as written down: paths inside the music folder
	if _, err := s.store.GetSetting(ctx, key, &known); err != nil {
		return nil, err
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
	for dir := range dirNames {
		if dir != root && mounted(dir) {
			if rel, err := filepath.Rel(root, dir); err == nil {
				now[rel] = true
			}
		}
	}
	var away []string
	for _, rel := range known {
		dir := filepath.Join(root, rel)
		if now[rel] || !within(dir, root) {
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
		// (It holds something, on the music folder's own drive: a folder like any other.)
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
		if err := s.store.SetSetting(ctx, key, next); err != nil {
			return nil, err
		}
	}
	sort.Strings(away)
	return away, nil
}
