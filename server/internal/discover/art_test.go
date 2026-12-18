package discover

import "testing"

// A title's backdrop and logo on Discover are pictures with no words on them, which TMDB
// marks "xx" ("No Language") as well as with no language: an "xx" one was passed over.
func TestPickArtTakesXXAsNoWords(t *testing.T) {
	list := []tmdbArt{{FilePath: "/en.jpg", Lang: "en"}, {FilePath: "/xx.jpg", Lang: "xx"}, {FilePath: "/none.jpg"}}
	if got := pickArt(list, ""); got != "/xx.jpg" {
		t.Errorf("no words: %q, want the best-voted of the two without (/xx.jpg)", got)
	}
	if got := pickArt(list, "en"); got != "/en.jpg" {
		t.Errorf("English: %q", got)
	}
	if got := pickArt([]tmdbArt{{FilePath: "/xx.svg", Lang: "xx"}, {FilePath: "/ja.png", Lang: "ja"}}, ""); got != "" {
		t.Errorf("an SVG or a picture with words was taken: %q", got)
	}
}
