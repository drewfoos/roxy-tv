package manga

import (
	"context"
	"fmt"
	"io/fs"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/safefs"
)

// What a real manga folder is read as, printed: ROXY_MANGA_DIR=<folder> go test
// ./internal/manga -run RealFolder -v
func TestRealFolder(t *testing.T) {
	root := os.Getenv("ROXY_MANGA_DIR")
	if root == "" {
		t.Skip("ROXY_MANGA_DIR is not set")
	}
	safefs.SetMediaRoots([]string{root})
	defer safefs.SetMediaRoots(nil)
	say := func(f *float64) string {
		if f == nil {
			return "-"
		}
		return fmt.Sprint(*f)
	}
	_ = filepath.WalkDir(root, func(p string, d fs.DirEntry, err error) error {
		if err != nil || d.IsDir() || !IsArchive(p) {
			return nil
		}
		rel, _ := filepath.Rel(root, p)
		parts := strings.Split(rel, "/")
		title, year := seriesName(parts[0])
		ed, kind := editionOf(strings.Join(parts[1:max(1, len(parts)-1)], "/"))
		v := parseVolume(parts[len(parts)-1], title)
		a, err := OpenArchive(p)
		if err != nil {
			t.Errorf("%s: %v", rel, err)
			return nil
		}
		names := make([]string, a.Pages())
		for i := range names {
			names[i] = a.Name(i)
		}
		cs := chaptersOf(names)
		line := fmt.Sprintf("%s (%d) | %s %s | %s %s-%s ch %s-%s %q | %s | %dp, %d chapters", title, year, kind, ed, v.Unit, say(v.Number), say(v.NumberEnd), say(v.ChapterFrom), say(v.ChapterTo), v.Title, publisherIn(names[len(names)/2]), a.Pages(), len(cs))
		for i, c := range cs {
			if i < 3 || i == len(cs)-1 {
				line += fmt.Sprintf(" [%d %s: %s]", c.Page, c.Name, c.Title)
			}
		}
		fmt.Println(line)
		return nil
	})
}

// A whole scan of a real folder into a database of its own, printed with how long it took:
// ROXY_MANGA_DIR=<folder> go test ./internal/manga -run RealScan -v
func TestRealScan(t *testing.T) {
	root := os.Getenv("ROXY_MANGA_DIR")
	if root == "" {
		t.Skip("ROXY_MANGA_DIR is not set")
	}
	w := newWorld(t)
	safefs.SetMediaRoots([]string{root})
	ctx := context.Background()
	if err := EnsureFolders(ctx, w.st, []string{root}); err != nil {
		t.Fatal(err)
	}
	started := time.Now()
	if err := w.svc.Scan(ctx); err != nil {
		t.Fatal(err)
	}
	fmt.Printf("%v %+v\n", time.Since(started), w.svc.Status().Folders)
	l := w.shelf()
	for _, m := range l.Series {
		for _, e := range l.Editions[m.ID] {
			strips, bare := 0, 0
			for _, v := range e.Volumes {
				if v.Strip {
					strips++
				}
				if v.Cover == "" {
					bare++
				}
			}
			fmt.Printf("%s | %s %s | %d volumes, %d strips, %d without a cover, %s to %s\n", m.Title, e.Kind, e.Name, len(e.Volumes), strips, bare, e.Volumes[0].Name, e.Volumes[len(e.Volumes)-1].Name)
		}
	}
	started = time.Now()
	w.shelf()
	fmt.Println("the shelf:", time.Since(started))
	started = time.Now()
	if err := w.svc.Scan(ctx); err != nil {
		t.Fatal(err)
	}
	fmt.Println("a second scan:", time.Since(started))
}
