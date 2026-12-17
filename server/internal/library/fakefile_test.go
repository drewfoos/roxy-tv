package library

import (
	"context"
	"errors"
	"io/fs"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/fakefile"
	"github.com/roxy-media/roxy/server/internal/store"
)

// aProgram is the start of a Windows program: "MZ", its own header's place at 0x3C, and
// that header ("PE") at 0x40.
var aProgram = "MZ\x90\x00" + strings.Repeat("\x00", 0x3c-4) + "\x40\x00\x00\x00" +
	"PE\x00\x00\x4c\x01 This program cannot be run in DOS mode."

// A program given a film's name (a fake download) is never a film, even when a prober
// would have taken it for one; the scan names it among its problems and adds the rest.
func TestAFakeNamedAsVideoIsNeverAFilm(t *testing.T) {
	if len(aProgram) < 0x44 || aProgram[0x40:0x44] != "PE\x00\x00" {
		t.Fatal("the stand-in program is not shaped as one")
	}
	ctx := context.Background()
	l, st, lib, root, _ := fakeProbeLib(t)
	fake := filepath.Join(root, "Fake (2026)", "Fake (2026).mkv")
	if err := os.MkdirAll(filepath.Dir(fake), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(fake, []byte(aProgram), 0o644); err != nil {
		t.Fatal(err)
	}
	writeProbe(t, fake, fakeStream{"video", "h264", ""})

	err := l.AddFile(ctx, lib, fake)
	if !errors.Is(err, fakefile.ErrNotMedia) {
		t.Fatalf("added a program named as a film: %v", err)
	}
	if part, _ := st.GetPartByPath(ctx, fake); part != nil {
		t.Fatalf("the program has a record: %+v", part)
	}

	err = l.Scan(ctx, lib)
	if err == nil || !strings.Contains(err.Error(), "Fake (2026).mkv (not media: it is a Windows program)") {
		t.Fatalf("the scan's problems: %v", err)
	}
	if part, _ := st.GetPartByPath(ctx, fake); part != nil {
		t.Fatal("the scan added the program")
	}
	other := filepath.Join(root, "Other (2001)", "Other (2001).mkv")
	if part, _ := st.GetPartByPath(ctx, other); part == nil {
		t.Fatal("the real film beside it was not added")
	}
}

// replaceWith writes content over the file at path, an hour later than it was.
func replaceWith(t *testing.T, path, content string) {
	t.Helper()
	fi, err := os.Stat(path)
	if err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, []byte(content), 0o644); err != nil {
		t.Fatal(err)
	}
	later := fi.ModTime().Add(time.Hour)
	if err := os.Chtimes(path, later, later); err != nil {
		t.Fatal(err)
	}
}

func departuresOf(t *testing.T, st *store.Store, path string) int {
	t.Helper()
	var n int
	if err := st.DB().QueryRowContext(context.Background(), `SELECT count(*) FROM departures WHERE path = ?`, path).Scan(&n); err != nil {
		t.Fatal(err)
	}
	return n
}

// A film the library has, whose file is replaced by a program under the same name, leaves
// the library at the next scan (as a deleted file does, its departure noted so that a real
// copy coming back takes its history), and comes back with a real file. Before, the scan
// failed to read it again and kept the old record: the film stayed, and played the program.
func TestAFilmReplacedByAFakeLeavesTheLibrary(t *testing.T) {
	ctx := context.Background()
	l, st, lib, root, _ := fakeProbeLib(t)
	film := filepath.Join(root, "Film (2001)", "Film (2001).mkv")
	if err := os.MkdirAll(filepath.Dir(film), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(film, []byte("\x1a\x45\xdf\xa3 a film"), 0o644); err != nil {
		t.Fatal(err)
	}
	writeProbe(t, film, fakeStream{"video", "h264", ""})
	if err := l.Scan(ctx, lib); err != nil {
		t.Fatal(err)
	}
	item, _ := st.ItemForPath(ctx, film)
	if item == nil {
		t.Fatal("the film was not added")
	}

	replaceWith(t, film, aProgram)
	err := l.Scan(ctx, lib)
	if err == nil || !strings.Contains(err.Error(), "Film (2001).mkv (not media: it is a Windows program)") {
		t.Fatalf("the scan's problems: %v", err)
	}
	if part, _ := st.GetPartByPath(ctx, film); part != nil {
		t.Fatal("the film's record stayed with a program in its place")
	}
	if left, _ := st.GetItem(ctx, item.ID); left != nil {
		t.Fatalf("the film stayed: %+v", left)
	}
	if departuresOf(t, st, film) != 1 {
		t.Error("its departure was not noted")
	}

	replaceWith(t, film, "\x1a\x45\xdf\xa3 the film again")
	if err := l.Scan(ctx, lib); err != nil {
		t.Fatal(err)
	}
	if item, _ := st.ItemForPath(ctx, film); item == nil {
		t.Fatal("the film did not come back with a real file")
	}
}

// The same through an import's webhook (a file added by its path, outside a scan): the
// record goes and the item with it.
func TestAFilmReplacedByAFakeLeavesTheLibraryOnImport(t *testing.T) {
	ctx := context.Background()
	l, st, lib, root, _ := fakeProbeLib(t)
	film := filepath.Join(root, "Film (2001)", "Film (2001).mkv")
	if err := os.MkdirAll(filepath.Dir(film), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(film, []byte("\x1a\x45\xdf\xa3 a film"), 0o644); err != nil {
		t.Fatal(err)
	}
	writeProbe(t, film, fakeStream{"video", "h264", ""})
	if err := l.AddFile(ctx, lib, film); err != nil {
		t.Fatal(err)
	}
	item, _ := st.ItemForPath(ctx, film)
	if item == nil {
		t.Fatal("the film was not added")
	}
	replaceWith(t, film, aProgram)
	if err := l.AddFile(ctx, lib, film); !errors.Is(err, fakefile.ErrNotMedia) {
		t.Fatalf("a program in the film's place: %v", err)
	}
	if part, _ := st.GetPartByPath(ctx, film); part != nil {
		t.Fatal("the film's record stayed with a program in its place")
	}
	if left, _ := st.GetItem(ctx, item.ID); left != nil {
		t.Fatalf("the film stayed: %+v", left)
	}
}

// A pipe named as a subtitle beside a film, or as a folder's .ignore, does not hold the
// scan (both were opened by their names, which waits on a pipe for good): the film is
// added without it.
func TestPipesBesideTheMediaDoNotHoldTheScan(t *testing.T) {
	ctx := context.Background()
	l, st, lib, root, _ := fakeProbeLib(t)
	film := filepath.Join(root, "Film (2001)", "Film (2001).mkv")
	if err := os.MkdirAll(filepath.Dir(film), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(film, []byte("\x1a\x45\xdf\xa3 a film"), 0o644); err != nil {
		t.Fatal(err)
	}
	writeProbe(t, film, fakeStream{"video", "h264", ""})
	for _, p := range []string{filepath.Join(filepath.Dir(film), "Film (2001).en.srt"), filepath.Join(filepath.Dir(film), ".ignore")} {
		if err := syscall.Mkfifo(p, 0o644); err != nil {
			t.Skip("no named pipes here:", err)
		}
	}
	done := make(chan error, 1)
	go func() { done <- l.Scan(ctx, lib) }()
	select {
	case err := <-done:
		if err != nil {
			t.Fatal(err)
		}
	case <-time.After(10 * time.Second):
		t.Fatal("the scan was held by a pipe beside the media")
	}
	src := sourceFor(t, st, film)
	for _, s := range src.Streams {
		if s.ExternalPath != "" {
			t.Errorf("a pipe was taken for a subtitle: %+v", s)
		}
	}
}

// A file of more text subtitle tracks than any release carries is not read whole once a
// track on import: maxSniffed of them are extracted, the rest when they are asked for.
func TestManySubtitleTracksAreNotEachReadOnImport(t *testing.T) {
	ctx := context.Background()
	l, _, lib, root, cfg := fakeProbeLib(t)
	film := filepath.Join(root, "Many (2001)", "Many (2001).mkv")
	if err := os.MkdirAll(filepath.Dir(film), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(film, []byte("\x1a\x45\xdf\xa3 many tracks"), 0o644); err != nil {
		t.Fatal(err)
	}
	streams := []fakeStream{{"video", "h264", ""}}
	for n := 1; n <= maxSniffed+20; n++ {
		streams = append(streams, fakeStream{"subtitle", "subrip", "eng"})
		os.WriteFile(film+".s"+strconv.Itoa(n), []byte("1\n00:00:01,000 --> 00:00:02,000\nhello there\n"), 0o644)
	}
	writeProbe(t, film, streams...)
	if err := l.AddFile(ctx, lib, film); err != nil {
		t.Fatal(err)
	}
	var made int
	filepath.WalkDir(cfg.SubtitlesDir(), func(p string, d fs.DirEntry, err error) error {
		if err == nil && !d.IsDir() {
			made++
		}
		return nil
	})
	if made != maxSniffed {
		t.Errorf("%d tracks extracted on import, want %d", made, maxSniffed)
	}
}

// A file is added by one at a time: a scan and an import's webhook that come to the same
// file at once take turns, and the second looks at the file as it is by then. (A scan that
// found a fake could otherwise take out the record an import had just written for the real
// file put in its place.)
func TestAFileIsAddedByOneAtATime(t *testing.T) {
	ctx := context.Background()
	l, _, lib, root, _ := fakeProbeLib(t)
	bin := filepath.Dir(l.ff.FFprobe)
	if err := os.WriteFile(l.ff.FFprobe, []byte(`#!/bin/sh
while [ $# -gt 0 ]; do if [ "$1" = "-i" ]; then in="$2"; fi; shift; done
echo x >> "`+bin+`/probes"
while [ -f "$in.hold" ]; do sleep 0.02; done
cat "$in.json"
`), 0o755); err != nil {
		t.Fatal(err)
	}
	probes := func() int {
		b, _ := os.ReadFile(filepath.Join(bin, "probes"))
		return strings.Count(string(b), "x")
	}
	film := filepath.Join(root, "Film (2001)", "Film (2001).mkv")
	if err := os.MkdirAll(filepath.Dir(film), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(film, []byte("\x1a\x45\xdf\xa3 a film"), 0o644); err != nil {
		t.Fatal(err)
	}
	writeProbe(t, film, fakeStream{"video", "h264", ""})
	if err := os.WriteFile(film+".hold", nil, 0o644); err != nil {
		t.Fatal(err)
	}
	done := make(chan error, 2)
	go func() { done <- l.AddFile(ctx, lib, film) }()
	for began := time.Now(); probes() < 1; time.Sleep(10 * time.Millisecond) {
		if time.Since(began) > 10*time.Second {
			t.Fatal("the first addition never looked at the file")
		}
	}
	go func() { done <- l.AddFile(ctx, lib, film) }()
	time.Sleep(300 * time.Millisecond)
	if n := probes(); n != 1 {
		t.Errorf("the second addition looked at the file while the first was still at it (%d looks)", n)
	}
	os.Remove(film + ".hold")
	for range 2 {
		select {
		case err := <-done:
			if err != nil {
				t.Fatal(err)
			}
		case <-time.After(10 * time.Second):
			t.Fatal("an addition never ended")
		}
	}
	if n := probes(); n != 2 {
		t.Errorf("%d looks at the file, want one each", n)
	}
	if len(l.adding.held) != 0 {
		t.Errorf("a file is still held after both: %v", l.adding.held)
	}
}
