package listen

import (
	"net/url"
	"os"
	"path/filepath"
	"testing"
)

// Real feeds lie outside the repository: LISTEN_FEEDS=<folder> go test -run TestRealFeeds -v
func TestRealFeeds(t *testing.T) {
	dir := os.Getenv("LISTEN_FEEDS")
	if dir == "" {
		t.Skip("LISTEN_FEEDS is not set")
	}
	files, _ := filepath.Glob(filepath.Join(dir, "*.xml"))
	for _, p := range files {
		in, err := os.Open(p)
		if err != nil {
			t.Fatal(err)
		}
		base, _ := url.Parse("https://feeds.example/x")
		f, err := ParseFeed(in, base)
		_ = in.Close()
		if err != nil {
			t.Errorf("%s: %v", filepath.Base(p), err)
			continue
		}
		n := map[string]int{}
		for _, e := range f.Episodes {
			if e.Published.IsZero() {
				n["no date"]++
			}
			if e.DurationMs == 0 {
				n["no length"]++
			}
			if e.Image != "" {
				n["picture"]++
			}
			if e.ChaptersURL != "" || len(e.Chapters) > 0 {
				n["chapters"]++
			}
			if e.Kind != "full" {
				n[e.Kind]++
			}
			if e.Season > 0 {
				n["season"]++
			}
			b := Notes(e.Notes, e.DurationMs)
			if len(b) == 0 {
				n["no notes"]++
			}
			if len(TidyChapters(ChaptersInNotes(b), e.DurationMs)) > 0 {
				n["chapters in notes"]++
			}
		}
		t.Logf("%-28s %5d  %q by %q lang=%s serial=%v img=%v moved=%q  %v", filepath.Base(p), len(f.Episodes), f.Title, f.Author, f.Language, f.Serial, f.Image != "", f.NewAddress, n)
		if len(f.Episodes) > 0 {
			e := f.Episodes[0]
			b := Notes(e.Notes, e.DurationMs)
			t.Logf("      %s | %q s%d e%s %s %dms | %d blocks", e.Published.Format("2006-01-02 15:04"), e.Title, e.Season, e.Number, e.Kind, e.DurationMs, len(b))
		}
	}
}
