package library

import (
	"path/filepath"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// A fansub folder or a BD batch keeps its specials, recaps, ranges and creditless openings
// loose beside the episodes: they stay with their show (a special of season 0, an episode,
// or an extra), as Plex and Jellyfin keep them; never a film of their own. In a folder named
// with a year, "- OVA", "- SP01", "- 12.5" and "- 01-02" were films "Show A - OVA" etc. in
// the series library; without a year, unnumbered episodes of season 1. "- 01 - 02" was
// episode 1 with its range lost.
func TestLooseAnimeSpecialsStayWithTheirShow(t *testing.T) {
	l, _, lib, ctx := testLibrary(t)
	type want struct {
		season, episode, end int // 0 episode: none; 0 end: one episode
		title                string
	}
	for _, show := range []string{"Show A (2019)", "Show F"} {
		name := show
		if show == "Show A (2019)" {
			name = "Show A"
		}
		for file, w := range map[string]want{
			"[Grp] " + name + " - 01 [1080p].mkv":    {1, 1, 0, ""},
			"[Grp] " + name + " - 01-02 [1080p].mkv": {1, 1, 2, ""},
			"[Grp] " + name + " - 12.5 [1080p].mkv":  {0, 0, 0, "12.5"},
			"[Grp] " + name + " - OVA [1080p].mkv":   {0, 0, 0, "OVA"},
			"[Grp] " + name + " - OVA2 [1080p].mkv":  {0, 2, 0, ""},
			"[Grp] " + name + " - OAD 3 [1080p].mkv": {0, 3, 0, ""},
			"[Grp] " + name + " - SP01 [1080p].mkv":  {0, 1, 0, ""},
		} {
			rel := show + "/" + file
			touch(t, lib.Root, rel)
			it, err := l.resolveItem(ctx, lib, filepath.Join(lib.Root, filepath.FromSlash(rel)))
			if err != nil {
				t.Fatal(err)
			}
			if it.Type != model.TypeEpisode || num(it.SeasonAired) != w.season || num(it.IndexAired) != w.episode || num(it.IndexAiredEnd) != w.end {
				t.Errorf("%s: %s %q S%v E%v-%v, want an episode S%d E%d-%d", rel, it.Type, it.Title, deref(it.SeasonAired), deref(it.IndexAired), deref(it.IndexAiredEnd), w.season, w.episode, w.end)
			}
			if w.title != "" && it.Title != w.title {
				t.Errorf("%s: titled %q, want %q", rel, it.Title, w.title)
			}
		}
	}
	// The BD batch's folders: SPs are specials, NC and Menus extras, and the loose
	// creditless opening an extra too.
	for rel, w := range map[string]want{
		"[Grp] Show B (BD 1080p)/SPs/[Grp] Show B - SP01 (BD 1080p).mkv": {0, 1, 0, ""},
		"[Grp] Show B (BD 1080p)/[Grp] Show B - 01 - 02 (BD 1080p).mkv":  {1, 1, 2, "Episode 1"},
		"Show A (2019)/Season 01/[Grp] Show A - OVA [1080p].mkv":         {1, 0, 0, ""}, // its folder says season 1
	} {
		touch(t, lib.Root, rel)
		it, err := l.resolveItem(ctx, lib, filepath.Join(lib.Root, filepath.FromSlash(rel)))
		if err != nil {
			t.Fatal(err)
		}
		if it.Type != model.TypeEpisode || num(it.SeasonAired) != w.season || num(it.IndexAired) != w.episode || num(it.IndexAiredEnd) != w.end {
			t.Errorf("%s: %s %q S%v E%v-%v, want an episode S%d E%d-%d", rel, it.Type, it.Title, deref(it.SeasonAired), deref(it.IndexAired), deref(it.IndexAiredEnd), w.season, w.episode, w.end)
		}
		if w.title != "" && it.Title != w.title {
			t.Errorf("%s: titled %q, want %q", rel, it.Title, w.title)
		}
	}
	for rel, kind := range map[string]string{
		"[Grp] Show B (BD 1080p)/NC/[Grp] Show B - NCED1 (BD 1080p).mkv":     "extra",
		"[Grp] Show B (BD 1080p)/Menus/[Grp] Show B - Menu01 (BD 1080p).mkv": "extra",
		"Show E (2019)/[Grp] Show E - NCOP [1080p].mkv":                      "extra",
		"Show E (2019)/[Grp] Show E - NCED 2 [1080p].mkv":                    "extra",
		"Show E (2019)/[Grp] Show E - Menu [1080p].mkv":                      "extra",
		"Show E (2019)/[Grp] Show E - PV1 [1080p].mkv":                       "trailer",
	} {
		if k, owner, _, ok := ExtraOf(rel); !ok || k != kind || owner != filepath.Dir(rel) && owner != filepath.Dir(filepath.Dir(rel)) {
			t.Errorf("%s: extra %v of kind %q under %q, want a %s", rel, ok, k, owner, kind)
		}
	}
	// What stays as it was: an episode a guide calls so, and films beside a show.
	for _, rel := range []string{
		"Show/Season 01/Show - S01E13 - Menu.mkv",
		"Show/Season 01/Show - S01E02 - OP.mkv",
		"Show/[Grp] Show - 05 [1080p].mkv",
	} {
		if _, _, _, ok := ExtraOf(rel); ok {
			t.Errorf("%s: taken for an extra", rel)
		}
	}
	for _, rel := range []string{
		"Show A (2019)/Show A - The Movie (2020).mkv",
		"Your Name (2016)/Your Name.mkv",
		"Show A (2019)/[Grp] Show A (2019) [1080p].mkv",
	} {
		touch(t, lib.Root, rel)
		it, err := l.resolveItem(ctx, lib, filepath.Join(lib.Root, filepath.FromSlash(rel)))
		if err != nil {
			t.Fatal(err)
		}
		if it.Type != model.TypeMovie {
			t.Errorf("%s: %s, want a film", rel, it.Type)
		}
	}
}

// A file's absolute range as Plex reads it: "- 01-02", "- 01 - 02"; bounded as SxxExx
// chains are, and never from a year or a title's number.
func TestAbsoluteRanges(t *testing.T) {
	for name, w := range map[string][2]int{
		"[Grp] Show - 01-02 [1080p].mkv":     {1, 2},
		"[Grp] Show - 01 - 02 [1080p].mkv":   {1, 2},
		"[Grp] Show - 12v2-13v2 [1080p].mkv": {12, 13},
		"Show - 01-02.mkv":                   {1, 2},
		"[Grp] Show - 05 - 2019 [1080p].mkv": {5, 0},
		"[Grp] Show - 05-03 [1080p].mkv":     {5, 0},
		"[Grp] Show - 01-99 [1080p].mkv":     {1, 0},
		"Show - 013 - Title [1080p].mkv":     {13, 0},
		"[Grp] Show - 07 [1080p].mkv":        {7, 0},
	} {
		p := ParseEpisodeFile(name)
		end := 0
		if p.EpisodeEnd != nil {
			end = *p.EpisodeEnd
		}
		if p.Absolute == nil || *p.Absolute != w[0] || end != w[1] || p.Episode != nil {
			t.Errorf("%s: absolute %v to %v (episode %v), want %d to %d", name, deref(p.Absolute), end, deref(p.Episode), w[0], w[1])
		}
	}
}
