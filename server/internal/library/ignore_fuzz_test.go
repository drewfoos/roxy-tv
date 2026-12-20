package library

import (
	"strings"
	"testing"
)

// An ignore file comes with the library (an .ignore, a .plexignore): whatever it holds, it
// is read without a panic and matched against any path, a .plexignore never leaves out its
// whole folder, and one with no pattern in it leaves out nothing.
func FuzzIgnoreRules(f *testing.F) {
	for _, s := range []string{"Plexignored (2000)/*", "# comment\n*sample*\r\nSpecials/*\n", "", "!keep.mkv", "**/Recap*.mkv\n/Season 03\nBonus/", "[", "a/**/b"} {
		f.Add(s, "Show/Season 01/Recap 2.mkv", false)
	}
	f.Fuzz(func(t *testing.T, body, rel string, dir bool) {
		for _, plex := range []bool{false, true} {
			r := parseIgnore([]byte(body), plex)
			ignored, decided := r.match(rel, dir)
			if plex && r.all {
				t.Fatalf("%q: a .plexignore that leaves out its whole folder", body)
			}
			if plex && len(r.rules) == 0 && (ignored || decided) {
				t.Fatalf("%q: a .plexignore of no pattern left out %q", body, rel)
			}
			if plex {
				for _, rule := range r.rules {
					if rule.negate {
						t.Fatalf("%q: a negation in a .plexignore", body)
					}
				}
			}
			if !plex && strings.TrimSpace(body) == "" && !r.all {
				t.Fatalf("an empty .ignore does not leave out its folder")
			}
		}
	})
}
