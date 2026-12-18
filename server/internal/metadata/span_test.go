package metadata

import "testing"

// A file's episodes run to a stored end: one wider than any file holds (an .nfo's, from
// before its numbers were bounded) made the joined title make room for that many titles,
// which for 2^62 is a crash and for two billion is gigabytes. Such a span is not joined.
func TestAnEpisodeSpanWiderThanAnyFileIsNotJoined(t *testing.T) {
	hit := &EpisodeResult{Season: 1, Episode: 1, Title: "One"}
	byPref := []*Result{{Provider: "tmdb", ID: "1"}}
	toProvider := func(*Result) (int, int, bool) { return 1, 0, true }
	fetch := func(*Result, int) *Season {
		return &Season{Number: 1, Episodes: []EpisodeResult{{Season: 1, Episode: 1, Title: "One"}, {Season: 1, Episode: 2, Title: "Two"}}}
	}
	if got := joinedTitle(hit, 1, byPref, toProvider, fetch); got == "" {
		t.Fatalf("a span of 1 is joined, got nothing")
	}
	for _, span := range []int{maxEpisodeSpan + 1, 2_000_000_000, 1 << 62, -3} {
		func() {
			defer func() {
				if r := recover(); r != nil {
					t.Errorf("span %d: %v", span, r)
				}
			}()
			if got := joinedTitle(hit, span, byPref, toProvider, fetch); got != "" {
				t.Errorf("span %d joined as %q", span, got)
			}
		}()
	}
}
