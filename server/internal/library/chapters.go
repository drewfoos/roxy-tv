package library

import (
	"context"
	"log/slog"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"

	"github.com/roxy-media/roxy/server/internal/ffmpeg"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/probe"
	"github.com/roxy-media/roxy/server/internal/safe"
)

// A file's chapters, offered to the viewer (interop PLAY-11): a list in the player and
// marks on its seek bar, with next and previous chapter. The probe has always read them,
// for the skip markers (segmentsFromChapters); since this they are kept with the source
// as well, and sent with one item or one source.

const (
	// MaxChapters is how many of a file's chapters are kept: real files have a few to a
	// few dozen. A list longer than this is cut (its first ones kept).
	MaxChapters = 500
	// MaxChapterTitle is the longest chapter title kept, in bytes (a cut never splits a
	// character).
	MaxChapterTitle = 200
)

// ViewerChapters is a file's chapter list as the viewer is offered it, from what the probe
// read (durationMs: the file's length, 0 when not known):
//   - a chapter that plays from another file (Matroska segment linking: an opening kept
//     once for a season) is not in this file and is left out: the file plays without it,
//     by design;
//   - one that starts at or after the file's end cannot be reached and is left out, one
//     that starts before 0 starts at 0;
//   - in order of their starts, one chapter a start (the first of those that share one);
//   - the titles as plain text (ViewerChapterTitle);
//   - at most MaxChapters;
//   - a list of fewer than two is none: one chapter is the whole file, nothing to move to.
func ViewerChapters(chapters []probe.Chapter, durationMs int64) []model.Chapter {
	var out []model.Chapter
	for _, c := range chapters {
		if c.Linked {
			continue
		}
		start := max(c.StartMs, 0)
		if durationMs > 0 && start >= durationMs {
			continue
		}
		out = append(out, model.Chapter{StartMs: start, Title: ViewerChapterTitle(c.Title)})
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].StartMs < out[j].StartMs })
	kept := out[:0]
	for _, c := range out {
		if n := len(kept); n > 0 && kept[n-1].StartMs == c.StartMs {
			continue
		}
		kept = append(kept, c)
	}
	if len(kept) > MaxChapters {
		kept = kept[:MaxChapters]
	}
	if len(kept) < 2 {
		return nil
	}
	return kept
}

// ViewerChapterTitle is a chapter's title as it is kept and shown: the file's own text,
// so valid UTF-8, no control character (a line break or a tab is a space; others go),
// no direction override that would turn the text around it, runs of spaces as one, no
// space at its ends, at most MaxChapterTitle bytes.
func ViewerChapterTitle(s string) string {
	if !utf8.ValidString(s) {
		s = strings.ToValidUTF8(s, "")
	}
	s = strings.Map(func(r rune) rune {
		switch {
		case r == '\n' || r == '\r' || r == '\t' || r == '\u2028' || r == '\u2029':
			return ' '
		case unicode.IsControl(r) || r == utf8.RuneError:
			return -1
		case r >= '\u202a' && r <= '\u202e', r >= '\u2066' && r <= '\u2069':
			return -1 // embeddings, overrides and isolates
		}
		return r
	}, s)
	s = strings.Join(strings.Fields(s), " ")
	if len(s) > MaxChapterTitle {
		n := MaxChapterTitle
		for n > 0 && !utf8.RuneStart(s[n]) {
			n--
		}
		s = strings.TrimSpace(s[:n])
	}
	return s
}

// chaptersOfFile reads only a file's chapter list (probe.Chapters); a test stands in.
var chaptersOfFile = probe.Chapters

// chapterPause is the rest between two files read for their chapters: the reading goes
// on with the room left by everything else.
var chapterPause = 100 * time.Millisecond

// ReadOlderChapters reads the chapters of every file whose chapters are not kept: a file
// the library read before chapters were kept, or read again since by an older build
// (which leaves them as they were: store.SourcesWithoutChapters). Each file is opened by
// ffprobe for its chapter list alone, at the background's priority, and nothing else of
// it is read again (no full probe of the library). A file that is not there (a drive not
// mounted) or cannot be read is left for the next start. It returns how many files were
// read and how many were not.
func (l *Library) ReadOlderChapters(ctx context.Context) (read, failed int, err error) {
	n, err := l.store.CountSourcesWithoutChapters(ctx)
	if err != nil || n == 0 {
		return 0, 0, err
	}
	slog.Info("chapters: reading the chapter lists of files read before they were kept", "files", n)
	bg := ffmpeg.Background(ctx)
	after, withChapters := "", 0
	for { // safe: pages through the files; each one is read under safe.DoErr
		next, err := l.store.SourcesWithoutChapters(ctx, after, 50)
		if err != nil {
			return read, failed, err
		}
		if len(next) == 0 {
			break
		}
		for _, src := range next {
			after = src.SourceID
			var kept []model.Chapter
			var stored error // the database's: that stops the pass
			err := safe.DoErr("chapters: a file's chapter list", filepath.Base(src.Path), func() error {
				if _, err := os.Stat(src.Path); err != nil {
					return err
				}
				chapters, err := chaptersOfFile(bg, l.ff, src.Path)
				if err != nil {
					return err
				}
				kept = ViewerChapters(chapters, src.DurationMs)
				// Written only if the file was not read again meanwhile (a scan, an
				// import): that read kept its own chapters.
				_, stored = l.store.SetChapters(ctx, src.SourceID, src.ProbedAt, kept)
				return stored
			})
			switch {
			case ctx.Err() != nil:
				return read, failed, ctx.Err()
			case stored != nil:
				return read, failed, stored
			case err != nil:
				failed++
				slog.Debug("chapters: a file's chapters could not be read", "file", filepath.Base(src.Path), "err", err)
				continue
			}
			read++
			if len(kept) > 0 {
				withChapters++
			}
			select {
			case <-ctx.Done():
				return read, failed, ctx.Err()
			case <-time.After(chapterPause):
			}
		}
	}
	slog.Info("chapters: chapter lists read", "files", read, "with chapters", withChapters, "not read", failed)
	return read, failed, nil
}
