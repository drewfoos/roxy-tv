package music

import (
	"context"
	"path/filepath"
	"sort"
	"strings"
)

// Albums kept apart by their MusicBrainz release group.
//
// An album is its album artist and its title (AlbumKey), so two albums of one title by
// one artist (Weezer's "Weezer"s, Peter Gabriel's first four) were one, their songs
// interleaved and their track numbers colliding. Songs tagged with different release
// groups under one such key are kept apart, each group an album of its own. The ids only
// ever separate: one album from two places, one with ids and one without (a release from
// the music manager and the same album fetched elsewhere), stays one, and the releases
// of one group (a standard and a deluxe edition) are one album. A song without a group
// is on the album of the group whose songs are beside it, when it is one group.

// releaseGroupMark stands between an album's key and its release group. Fold never gives
// keySep, so nothing else in a key is it.
const releaseGroupMark = keySep + "mb "

// plainAlbumKey is an album's key without its release group.
func plainAlbumKey(key string) string {
	if i := strings.LastIndex(key, releaseGroupMark); i >= 0 {
		return key[:i]
	}
	return key
}

// releaseGroups is what is known of the release groups under each album key: each
// group's songs' folders.
type releaseGroups map[string]map[string]map[string]bool

func (g releaseGroups) add(plain, group, dir string) {
	group = strings.ToLower(strings.TrimSpace(group))
	if group == "" {
		return
	}
	if g[plain] == nil {
		g[plain] = map[string]map[string]bool{}
	}
	if g[plain][group] == nil {
		g[plain][group] = map[string]bool{}
	}
	g[plain][group][dir] = true
}

// key is the album key of a song with this album key, release group ("" none) and folder.
func (g releaseGroups) key(plain, group, dir string) string {
	groups := g[plain]
	if len(groups) < 2 {
		return plain
	}
	if group = strings.ToLower(strings.TrimSpace(group)); group != "" {
		return plain + releaseGroupMark + group
	}
	beside := ""
	for id, dirs := range groups {
		if dirs[dir] {
			if beside != "" {
				return plain // the songs of two groups beside it: which is not known
			}
			beside = id
		}
	}
	if beside == "" {
		return plain
	}
	return plain + releaseGroupMark + beside
}

// releaseGroupsApart puts each song still on an album that holds two release groups on
// its own group's album. moved: any song was.
func (s *Service) releaseGroupsApart(ctx context.Context, g releaseGroups) (moved bool, err error) {
	var split []string
	for plain, groups := range g {
		if len(groups) >= 2 {
			split = append(split, plain)
		}
	}
	sort.Strings(split)
	for _, plain := range split {
		from := keyID("album", plain)
		songs, err := s.store.MusicAlbumSongs(ctx, from)
		if err != nil {
			return moved, err
		}
		to := map[string][]string{}
		for _, song := range songs {
			if key := g.key(plain, song.ReleaseGroup, filepath.Dir(song.Path)); key != plain {
				to[key] = append(to[key], song.ID)
			}
		}
		keys := make([]string, 0, len(to))
		for key := range to {
			keys = append(keys, key)
		}
		sort.Strings(keys)
		for _, key := range keys {
			if err := s.store.MoveMusicTracksToAlbum(ctx, from, key, keyID("album", key), to[key]); err != nil {
				return moved, err
			}
			moved = true
		}
	}
	return moved, nil
}
