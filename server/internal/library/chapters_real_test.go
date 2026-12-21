package library

import (
	"context"
	"os"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/ffmpeg"
	"github.com/roxy-media/roxy/server/internal/safefs"
	"github.com/roxy-media/roxy/server/internal/store"
)

// TestChaptersOfARealLibrary reads the chapters of every file of a copy of a real database
// the way a server upgraded to keeping them does at its first start (ReadOlderChapters,
// with the real ffprobe and the library's files read where they are), and says what it
// cost and what it found. It writes to the database it is given, so give it a copy; the
// media are only read (mount them read-only):
//
//	ROXY_CHAPTERS_COPY=/tmp/roxy-copy.db [ROXY_CHAPTERS_SHOW=<words of file names>,…] \
//	  go test ./internal/library -run ChaptersOfARealLibrary -v
//
// ROXY_CHAPTERS_SHOW lists the chapters of the files whose names hold those words.
func TestChaptersOfARealLibrary(t *testing.T) {
	path := os.Getenv("ROXY_CHAPTERS_COPY")
	if path == "" {
		t.Skip()
	}
	ctx := context.Background()
	st, err := store.Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	ff, err := ffmpeg.New("", "")
	if err != nil {
		t.Fatal(err)
	}
	data := t.TempDir()
	safefs.Init(data)
	libs, err := st.ListLibraries(ctx)
	if err != nil {
		t.Fatal(err)
	}
	var roots []string
	for _, lib := range libs {
		roots = append(roots, lib.Root)
	}
	safefs.SetMediaRoots(roots)
	old := chapterPause
	chapterPause = 0
	defer func() { chapterPause = old }()

	l := New(st, ff, &config.Config{DataDir: data})
	began := time.Now()
	read, failed, err := l.ReadOlderChapters(ctx)
	took := time.Since(began)
	if err != nil {
		t.Fatal(err)
	}
	t.Logf("%d files read, %d not, in %s (%.0f ms a file)", read, failed, took.Round(time.Second), float64(took.Milliseconds())/float64(max(read+failed, 1)))

	var files, chapters, untitled, numbered, notLatin int
	if err := st.DB().QueryRowContext(ctx, `SELECT COUNT(DISTINCT source_id), COUNT(*),
		COALESCE(SUM(title = ''), 0), COALESCE(SUM(title LIKE 'Chapter %' OR title GLOB '[0-9][0-9]:[0-9][0-9]:*'), 0),
		COALESCE(SUM(length(CAST(title AS BLOB)) > length(title)), 0) FROM media_chapters`).Scan(&files, &chapters, &untitled, &numbered, &notLatin); err != nil {
		t.Fatal(err)
	}
	t.Logf("%d files with chapters, %d chapters: %d untitled, %d titled by number or time, %d with letters beyond ASCII", files, chapters, untitled, numbered, notLatin)

	for _, words := range strings.Split(os.Getenv("ROXY_CHAPTERS_SHOW"), ",") {
		if words = strings.TrimSpace(words); words == "" {
			continue
		}
		rows, err := st.DB().QueryContext(ctx, `SELECT mp.path, c.start_ms, c.title FROM media_chapters c
			JOIN media_parts mp ON mp.source_id = c.source_id WHERE mp.path LIKE '%' || ? || '%' ORDER BY mp.path, c.chapter_index`, words)
		if err != nil {
			t.Fatal(err)
		}
		last := ""
		for rows.Next() {
			var p, title string
			var ms int64
			if err := rows.Scan(&p, &ms, &title); err != nil {
				t.Fatal(err)
			}
			if p != last {
				t.Logf("%s", p)
				last = p
			}
			t.Logf("    %10.3f  %q", float64(ms)/1000, title)
		}
		if err := rows.Close(); err != nil {
			t.Fatal(err)
		}
	}
}
