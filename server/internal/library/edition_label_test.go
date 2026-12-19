package library

import (
	"path/filepath"
	"testing"
)

// The edition a file names in Plex's form ("{edition-Director's Cut}", Kodi 22's version
// name) is the version's label: the label was the braces and all.
func TestTheEditionLabelIsItsName(t *testing.T) {
	for name, want := range map[string]string{
		"Film2 (2011)/Film2 (2011) {edition-Director's Cut}.mkv":   "Director's Cut",
		"Film2 (2011)/Film2 (2011) - 2160p {edition-Extended}.mkv": "2160p Extended",
		"Film2 (2011)/Film2 (2011) - 2160p.mkv":                    "2160p",
		"Film2 (2011)/Film2 (2011) - Director's  Cut.mkv":          "Director's  Cut", // as it was
	} {
		if got := versionLabel(filepath.Join("/m", name), nil); got != want {
			t.Errorf("%s: %q, want %q", name, got, want)
		}
	}
	root := t.TempDir()
	touch(t, root, "Film2 (2011)/Film2 (2011).mkv", "Film2 (2011)/Film2 (2011) {edition-Director's Cut}.mkv")
	if a, b := identity(t, root, "Film2 (2011)/Film2 (2011).mkv"), identity(t, root, "Film2 (2011)/Film2 (2011) {edition-Director's Cut}.mkv"); a.guid != b.guid {
		t.Error("an edition is not a version of its film")
	}
}
