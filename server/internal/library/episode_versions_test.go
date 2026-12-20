package library

import (
	"path/filepath"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// Versions of an episode as Jellyfin names them ("S01E01 - 1080p", "- 720p", "- Extended"):
// each labelled by what follows its number, and the episode titled as an episode, not by
// a version's word. The labels were each file's height ("1080p" twice), and the episode was
// called "Extended" (or "pt2") after whichever file was saved last.
func TestEpisodeVersionsKeepTheirLabels(t *testing.T) {
	l, _, lib, ctx := testLibrary(t)
	tall := []model.MediaStream{{Type: model.StreamVideo, Width: 1920, Height: 1080}}
	ids := map[string]bool{}
	for file, label := range map[string]string{
		"Series Name S01E01 - 1080p.mkv":          "1080p",
		"Series Name S01E01 - 720p.mkv":           "720p",
		"Series Name S01E01 - Extended.mkv":       "Extended",
		"Series Name S01E01 - Director's Cut.mkv": "Director's Cut",
	} {
		rel := "Series Name (2010)/Season 01/" + file
		touch(t, lib.Root, rel)
		p := filepath.Join(lib.Root, filepath.FromSlash(rel))
		if got := versionLabel(p, tall); got != label {
			t.Errorf("%s: labelled %q, want %q", file, got, label)
		}
		it, err := l.resolveItem(ctx, lib, p)
		if err != nil {
			t.Fatal(err)
		}
		ids[it.ID] = true
		if it.Title != "Episode 1" {
			t.Errorf("%s: titled %q, want Episode 1", file, it.Title)
		}
	}
	if len(ids) != 1 {
		t.Errorf("the versions are %d episodes", len(ids))
	}
	// A title after the number is the episode's, and a file named so is labelled as before.
	for file, want := range map[string][2]string{
		"Show - S01E02 - The Extended Family.mkv":                    {"The Extended Family", "1080p"},
		"Show - S01E03 - 1080.mkv":                                   {"Episode 3", "1080p"},
		"Show (2020) - S03E03 - 4-5-1 (1080p BluRay x265 Ghost).mkv": {"4-5", "1080p"},
	} {
		rel := "Show/Season 01/" + file
		touch(t, lib.Root, rel)
		p := filepath.Join(lib.Root, filepath.FromSlash(rel))
		it, err := l.resolveItem(ctx, lib, p)
		if err != nil {
			t.Fatal(err)
		}
		if it.Title != want[0] || versionLabel(p, tall) != want[1] {
			t.Errorf("%s: titled %q labelled %q, want %q %q", file, it.Title, versionLabel(p, tall), want[0], want[1])
		}
	}
}
