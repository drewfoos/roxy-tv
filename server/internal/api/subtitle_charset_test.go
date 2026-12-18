package api

import (
	"context"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"testing/iotest"
	"unicode/utf16"

	"github.com/go-chi/chi/v5"

	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/safefs"
	"github.com/roxy-media/roxy/server/internal/store"
)

func utf16le(s string, mark bool) string {
	var b []byte
	if mark {
		b = append(b, 0xFF, 0xFE)
	}
	for _, u := range utf16.Encode([]rune(s)) {
		b = append(b, byte(u), byte(u>>8))
	}
	return string(b)
}

// Subtitle text reaches every client as UTF-8, whatever the file is in: it is sent as
// charset=utf-8, the web reads it as UTF-8 whatever it is, and the app's mpv knows no other.
// A sidecar of Windows-1252 came out with U+FFFD for every accent and curly quote, one of
// UTF-16 as garbage between NULs. A file that is UTF-8 already is sent byte for byte.
func TestSubtitlesAreSentAsUTF8(t *testing.T) {
	base := t.TempDir()
	data := filepath.Join(base, "config")
	media := filepath.Join(base, "media")
	cacheDir := filepath.Join(data, "cache", "subtitles", "src1")
	for _, d := range []string{media, cacheDir} {
		if err := os.MkdirAll(d, 0o755); err != nil {
			t.Fatal(err)
		}
	}
	const line = "Café “quoted” — don’t"
	srt := func(text string) string { return "1\n00:00:01,000 --> 00:00:02,000\n" + text + "\n" }
	// A UTF-8 file longer than one read, with a character across the reads' border.
	long := srt(strings.Repeat("a", 64<<10-1-len(srt(""))+1) + "é" + line)
	files := map[string]string{
		"ep.cp1252.srt":  srt("Caf\xe9 \x93quoted\x94 \x97 don\x92t"),
		"ep.u16.srt":     utf16le(srt(line), true),
		"ep.u16bare.srt": utf16le(srt(line), false),
		"ep.utf8.srt":    srt(line),
		"ep.long.srt":    long,
		"ep.mark.srt":    "\xef\xbb\xbf" + srt(line),
	}
	video := filepath.Join(media, "ep.mkv")
	if err := os.WriteFile(video, []byte("not really a video"), 0o644); err != nil {
		t.Fatal(err)
	}
	var streams []model.MediaStream
	index := map[string]int{}
	n := 10
	for name, body := range files {
		p := filepath.Join(media, name)
		if err := os.WriteFile(p, []byte(body), 0o644); err != nil {
			t.Fatal(err)
		}
		index[name] = n
		streams = append(streams, model.MediaStream{SourceID: "src1", Index: n, Type: model.StreamSubtitle, Codec: "subrip", IsTextFormat: true, IsExternal: true, ExternalPath: p})
		n++
	}
	// A track inside the video whose copy (in the cache) is Windows-1252 too.
	streams = append(streams, model.MediaStream{SourceID: "src1", Index: 3, Type: model.StreamSubtitle, Codec: "subrip", IsTextFormat: true})
	if err := os.WriteFile(filepath.Join(cacheDir, "3.srt"), []byte(srt("Caf\xe9 \x93quoted\x94 \x97 don\x92t")), 0o644); err != nil {
		t.Fatal(err)
	}
	safefs.Init(data)
	safefs.SetMediaRoots([]string{media})
	t.Cleanup(func() { safefs.SetMediaRoots(nil) })
	st, err := store.Open(filepath.Join(data, "roxy.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
	ctx := context.Background()
	lib := &model.Library{Name: "Anime", Kind: model.KindSeries, Root: media}
	if err := st.CreateLibrary(ctx, lib); err != nil {
		t.Fatal(err)
	}
	item := &model.Item{ID: "item1", GUID: "g1", LibraryID: lib.ID, Type: model.TypeMovie, Title: "Show"}
	if err := st.UpsertItem(ctx, item); err != nil {
		t.Fatal(err)
	}
	src := &model.MediaSource{ID: "src1", ItemID: item.ID, Name: "ep.mkv", Container: "mkv", IsPrimary: true,
		Parts: []model.MediaPart{{ID: "part1", SourceID: "src1", Path: video}}, Streams: streams}
	if err := st.ReplaceSource(ctx, src, "{}"); err != nil {
		t.Fatal(err)
	}
	s := &Server{cfg: &config.Config{DataDir: data}, store: st}
	r := chi.NewRouter()
	r.Get("/v1/sources/{id}/subtitles/{index}", s.getSubtitle)
	path := func(i int) string { return "/v1/sources/src1/subtitles/" + strconv.Itoa(i) }

	for name, want := range map[string]string{
		"ep.cp1252.srt":  srt(line),
		"ep.u16.srt":     srt(line),
		"ep.u16bare.srt": srt(line),
		"ep.utf8.srt":    files["ep.utf8.srt"],
		"ep.long.srt":    long,
		"ep.mark.srt":    files["ep.mark.srt"],
	} {
		rec := get(r, path(index[name]))
		if rec.Code != 200 || rec.Body.String() != want {
			t.Errorf("%s: %d %q, want %q", name, rec.Code, clip(rec.Body.String()), clip(want))
		}
	}
	if rec := get(r, path(3)); rec.Code != 200 || rec.Body.String() != srt(line) {
		t.Errorf("an extracted copy: %d %q", rec.Code, rec.Body.String())
	}
	// A part of it, as a player may ask: of the text as sent.
	req := httptest.NewRequest(http.MethodGet, path(index["ep.cp1252.srt"]), nil)
	req.Header.Set("Range", "bytes=30-")
	rec := httptest.NewRecorder()
	r.ServeHTTP(rec, req)
	if rec.Code != http.StatusPartialContent || rec.Body.String() != srt(line)[30:] {
		t.Errorf("a range: %d %q", rec.Code, rec.Body.String())
	}
}

func clip(s string) string {
	if len(s) > 80 {
		return s[:40] + "…" + s[len(s)-40:]
	}
	return s
}

// Whether a file is UTF-8 is read in parts, and a character may be cut by the end of one:
// it is no fault of the text.
func TestUTF8IsToldAcrossReads(t *testing.T) {
	for text, want := range map[string]bool{
		"Café “quoted” — don’t 日本語 😀": true,
		"Caf\xe9":       false,
		"\xff\xfe1\x00": false,
		"a\x00b":        false,
		"Café \xe2\x80": false, // cut short at the very end
		"":              true,
	} {
		if got := isUTF8Text(iotest.OneByteReader(strings.NewReader(text))); got != want {
			t.Errorf("%q read a byte at a time: %v, want %v", text, got, want)
		}
		if got := isUTF8Text(strings.NewReader(text)); got != want {
			t.Errorf("%q: %v, want %v", text, got, want)
		}
	}
}
