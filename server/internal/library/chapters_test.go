package library

import (
	"context"
	"encoding/json"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
	"unicode/utf8"

	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/probe"
	"github.com/roxy-media/roxy/server/internal/store"
)

// A file's chapters as the viewer is offered them: its own, in order, reachable, titled
// with plain text of a bounded length, and only when there are two or more.
func TestViewerChapters(t *testing.T) {
	ch := func(start int64, title string) probe.Chapter { return probe.Chapter{StartMs: start, Title: title} }
	want := func(start int64, title string) model.Chapter { return model.Chapter{StartMs: start, Title: title} }
	for _, c := range []struct {
		name     string
		in       []probe.Chapter
		duration int64
		want     []model.Chapter
	}{
		{"a film's chapters as they are", []probe.Chapter{ch(0, "Opening"), ch(90_000, "Part A"), ch(700_000, "Part B")}, 1_400_000,
			[]model.Chapter{want(0, "Opening"), want(90_000, "Part A"), want(700_000, "Part B")}},
		{"a title in Japanese and chapters with none", []probe.Chapter{ch(0, ""), ch(60_000, "アバン"), ch(120_000, "")}, 0,
			[]model.Chapter{want(0, ""), want(60_000, "アバン"), want(120_000, "")}},
		{"one chapter is the whole file: none", []probe.Chapter{ch(0, "Chapter 1")}, 1_000_000, nil},
		{"no chapters", nil, 1_000_000, nil},
		{"a chapter that plays another file is left out", []probe.Chapter{ch(0, "Cold open"), {StartMs: 56_000, EndMs: 56_000, Title: "OP", Linked: true}, ch(56_000, "Part A"), ch(600_000, "Part B")}, 1_400_000,
			[]model.Chapter{want(0, "Cold open"), want(56_000, "Part A"), want(600_000, "Part B")}},
		{"in order of their starts, one a start", []probe.Chapter{ch(300_000, "C"), ch(0, "A"), ch(100_000, "B"), ch(100_000, "B again")}, 0,
			[]model.Chapter{want(0, "A"), want(100_000, "B"), want(300_000, "C")}},
		{"one past the end cannot be reached; one before 0 starts at 0", []probe.Chapter{ch(-500, "A"), ch(50_000, "B"), ch(100_000, "C"), ch(150_000, "D")}, 100_000,
			[]model.Chapter{want(0, "A"), want(50_000, "B")}},
	} {
		if got := ViewerChapters(c.in, c.duration); !reflect.DeepEqual(got, c.want) {
			t.Errorf("%s: %+v\nwant %+v", c.name, got, c.want)
		}
	}

	// At most MaxChapters, the first ones.
	var many []probe.Chapter
	for i := range MaxChapters + 20 {
		many = append(many, ch(int64(i)*1000, ""))
	}
	if got := ViewerChapters(many, 0); len(got) != MaxChapters || got[len(got)-1].StartMs != int64(MaxChapters-1)*1000 {
		t.Errorf("%d chapters kept of %d, the last at %d", len(got), len(many), got[len(got)-1].StartMs)
	}

	// A title is the file's own text: kept as plain text.
	for in, out := range map[string]string{
		"Part A":                       "Part A",
		"  Part\tA\r\nand B  ":         "Part A and B",
		"Bell\x07 and\x00 null":        "Bell and null",
		"Next\u0085line\u2028here":     "Nextline here",
		"\u202eevil\u202c name":        "evil name",
		"\u2067isolated\u2069":         "isolated",
		"bad \xff\xfe bytes":           "bad bytes",
		"第1話「出会い」":                     "第1話「出会い」",
		"emoji 👨\u200d👩\u200d👧 family": "emoji 👨\u200d👩\u200d👧 family",
		"<b>not</b> markup & <script>": "<b>not</b> markup & <script>", // text, shown as text by the clients
	} {
		if got := ViewerChapterTitle(in); got != out {
			t.Errorf("title %q: %q, want %q", in, got, out)
		}
	}
	long := strings.Repeat("話", 100) // 300 bytes
	if got := ViewerChapterTitle(long); len(got) > MaxChapterTitle || !utf8.ValidString(got) || !strings.HasPrefix(long, got) || len(got) < MaxChapterTitle-3 {
		t.Errorf("a long title: %d bytes %q", len(got), got)
	}
}

// writeChapterProbe writes the fake ffprobe's answer for path (see fakeProbeLib): one
// video stream, a length, and the chapters given as (start ms, title).
func writeChapterProbe(t *testing.T, path string, durationSec string, chapters ...probe.Chapter) {
	t.Helper()
	var cs []map[string]any
	for i, c := range chapters {
		cs = append(cs, map[string]any{"id": i + 1, "start_time": msText(c.StartMs), "end_time": msText(c.EndMs), "tags": map[string]string{"title": c.Title}})
	}
	b, _ := json.Marshal(map[string]any{
		"format":   map[string]string{"format_name": "mov,mp4,m4a,3gp,3g2,mj2", "duration": durationSec},
		"streams":  []map[string]any{{"index": 0, "codec_type": "video", "codec_name": "h264"}},
		"chapters": cs,
	})
	if err := os.WriteFile(path+".json", b, 0o644); err != nil {
		t.Fatal(err)
	}
}

func msText(ms int64) string {
	b, _ := json.Marshal(float64(ms) / 1000)
	return string(b)
}

func chaptersOf(t *testing.T, st *store.Store, sourceID string) []model.Chapter {
	t.Helper()
	srcs := []model.MediaSource{{ID: sourceID}}
	if err := st.AddChapters(context.Background(), srcs); err != nil {
		t.Fatal(err)
	}
	return srcs[0].Chapters
}

// A file added to the library is kept with its chapters, and a file read before chapters
// were kept (or read again since by an older build) has them read at the next start,
// from its chapter list alone: nothing else of it is read again.
func TestChaptersAreKeptAndReadForOlderFiles(t *testing.T) {
	ctx := context.Background()
	l, st, lib, root, _ := fakeProbeLib(t)
	add := func(name string, chapters ...probe.Chapter) (path, sourceID string) {
		t.Helper()
		path = filepath.Join(root, name, name+".mp4")
		if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(path, []byte("a film"), 0o644); err != nil {
			t.Fatal(err)
		}
		writeChapterProbe(t, path, "1400", chapters...)
		if err := l.AddFile(ctx, lib, path); err != nil {
			t.Fatal(err)
		}
		return path, stableID("source", path)
	}
	filmChapters := []probe.Chapter{{StartMs: 0, EndMs: 90_000, Title: "Prologue"}, {StartMs: 90_000, EndMs: 700_000, Title: "第一章"}, {StartMs: 700_000, EndMs: 1_400_000}}
	want := []model.Chapter{{StartMs: 0, Title: "Prologue"}, {StartMs: 90_000, Title: "第一章"}, {StartMs: 700_000, Title: ""}}
	film, filmID := add("Film (2001)", filmChapters...)
	_, plainID := add("Plain (2002)")

	if got := chaptersOf(t, st, filmID); !reflect.DeepEqual(got, want) {
		t.Fatalf("a film added with its chapters: %+v\nwant %+v", got, want)
	}
	if got := chaptersOf(t, st, plainID); got != nil {
		t.Fatalf("a film with no chapters: %+v", got)
	}
	if n, err := st.CountSourcesWithoutChapters(ctx); err != nil || n != 0 {
		t.Fatalf("after the files were added, %d sources without chapters (%v)", n, err)
	}

	// As a database from before chapters were kept has them: none, and not known.
	if _, err := st.DB().ExecContext(ctx, `DELETE FROM media_chapters`); err != nil {
		t.Fatal(err)
	}
	if _, err := st.DB().ExecContext(ctx, `UPDATE media_sources SET chapters_at = NULL`); err != nil {
		t.Fatal(err)
	}
	if n, _ := st.CountSourcesWithoutChapters(ctx); n != 2 {
		t.Fatalf("%d sources without chapters, want both", n)
	}
	probedAt := func(id string) string {
		var at string
		if err := st.DB().QueryRowContext(ctx, `SELECT probed_at FROM media_sources WHERE id = ?`, id).Scan(&at); err != nil {
			t.Fatal(err)
		}
		return at
	}
	before := probedAt(filmID)
	oldPause := chapterPause
	chapterPause = 0
	t.Cleanup(func() { chapterPause = oldPause })
	read, failed, err := l.ReadOlderChapters(ctx)
	if err != nil || read != 2 || failed != 0 {
		t.Fatalf("read %d, not read %d, err %v; want both read", read, failed, err)
	}
	if got := chaptersOf(t, st, filmID); !reflect.DeepEqual(got, want) {
		t.Fatalf("an older film's chapters, read at the start: %+v\nwant %+v", got, want)
	}
	if probedAt(filmID) != before {
		t.Fatal("the file was probed again: only its chapters were to be read")
	}
	if n, _ := st.CountSourcesWithoutChapters(ctx); n != 0 {
		t.Fatalf("%d sources still without chapters", n)
	}
	if read, _, _ := l.ReadOlderChapters(ctx); read != 0 {
		t.Fatalf("a second start read %d files again", read)
	}

	// Read again by an older build (which keeps no chapters: it sets probed_at alone). What
	// is kept is the file as it was then: not sent, and read again at the next start.
	writeChapterProbe(t, film, "1400", probe.Chapter{StartMs: 0, Title: "New one"}, probe.Chapter{StartMs: 5000, Title: "New two"})
	if _, err := st.DB().ExecContext(ctx, `UPDATE media_sources SET probed_at = '2099-01-01T00:00:00.000Z' WHERE id = ?`, filmID); err != nil {
		t.Fatal(err)
	}
	if got := chaptersOf(t, st, filmID); got != nil {
		t.Fatalf("chapters of a file read again by an older build were still sent: %+v", got)
	}
	if read, _, err := l.ReadOlderChapters(ctx); read != 1 || err != nil {
		t.Fatalf("read %d (%v); want the film read again", read, err)
	}
	if got := chaptersOf(t, st, filmID); !reflect.DeepEqual(got, []model.Chapter{{StartMs: 0, Title: "New one"}, {StartMs: 5000, Title: "New two"}}) {
		t.Fatalf("after the older build's read: %+v", got)
	}

	// A file that is not there (a drive not mounted) is left for the next start.
	if _, err := st.DB().ExecContext(ctx, `UPDATE media_sources SET chapters_at = NULL WHERE id = ?`, filmID); err != nil {
		t.Fatal(err)
	}
	if err := os.Rename(film, film+".away"); err != nil {
		t.Fatal(err)
	}
	if read, failed, err := l.ReadOlderChapters(ctx); read != 0 || failed != 1 || err != nil {
		t.Fatalf("a missing file: read %d, not read %d, %v", read, failed, err)
	}
	if n, _ := st.CountSourcesWithoutChapters(ctx); n != 1 {
		t.Fatalf("a missing file's chapters counted as known (%d without)", n)
	}
}
