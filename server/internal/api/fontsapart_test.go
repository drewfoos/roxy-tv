package api

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/ffmpeg"
	"github.com/roxy-media/roxy/server/internal/model"
)

// A Matroska file's fonts apart (fontsapart.go): the stream with its attachments a Void a
// player steps over, and the fonts named by their content for the app to keep.

// ebmlElement writes an EBML element with an 8-byte size.
func ebmlElement(id []byte, data []byte) []byte {
	size := make([]byte, 8)
	binary.BigEndian.PutUint64(size, uint64(len(data)))
	size[0] = 0x01
	return append(append(append([]byte{}, id...), size...), data...)
}

// mkvWithFonts is a small Matroska file whose attachments hold 4000 bytes, and where they
// begin.
func mkvWithFonts() ([]byte, int) {
	header := ebmlElement([]byte{0x1A, 0x45, 0xDF, 0xA3}, []byte{0x42, 0x86, 0x81, 0x01})
	info := ebmlElement([]byte{0x15, 0x49, 0xA9, 0x66}, []byte("info"))
	attach := ebmlElement([]byte{0x19, 0x41, 0xA4, 0x69}, ebmlElement([]byte{0x61, 0xA7}, bytes.Repeat([]byte{0xAB}, 4000)))
	cluster := ebmlElement([]byte{0x1F, 0x43, 0xB6, 0x75}, []byte("frames"))
	body := append(append(append([]byte{}, info...), attach...), cluster...)
	file := append(header, ebmlElement([]byte{0x18, 0x53, 0x80, 0x67}, body)...)
	return file, len(header) + 12 + len(info)
}

// videoSource stores a source whose file holds data, under name, in the fixture's media folder.
func videoSource(t *testing.T, s *Server, video, id, name, container string, data []byte, atts []model.Attachment) {
	t.Helper()
	ctx := context.Background()
	lib, err := s.store.ListLibraries(ctx)
	if err != nil || len(lib) == 0 {
		t.Fatalf("libraries: %v", err)
	}
	path := filepath.Join(filepath.Dir(video), name)
	if err := os.WriteFile(path, data, 0o644); err != nil {
		t.Fatal(err)
	}
	item := &model.Item{ID: "item-" + id, GUID: "g-" + id, LibraryID: lib[0].ID, Type: model.TypeMovie, Title: "Film " + id}
	if err := s.store.UpsertItem(ctx, item); err != nil {
		t.Fatal(err)
	}
	src := &model.MediaSource{
		ID: id, ItemID: item.ID, Name: name, Container: container, IsPrimary: true,
		Parts:       []model.MediaPart{{ID: "part-" + id, SourceID: id, Path: path}},
		Attachments: atts,
	}
	if err := s.store.ReplaceSource(ctx, src, "{}"); err != nil {
		t.Fatal(err)
	}
}

func getWith(h http.Handler, path string, header map[string]string) *httptest.ResponseRecorder {
	req := httptest.NewRequest("GET", path, nil)
	req.Header.Set("Authorization", "Bearer test-token")
	for k, v := range header {
		req.Header.Set(k, v)
	}
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	return rec
}

func TestTheStreamWithItsFontsApart(t *testing.T) {
	s, h, video := streamFixture(t)
	file, attachAt := mkvWithFonts()
	videoSource(t, s, video, "fa1", "fa1.mkv", "matroska,webm", file, nil)

	plain := get(h, "/v1/stream/fa1")
	if plain.Code != 200 || !bytes.Equal(plain.Body.Bytes(), file) || strings.Contains(plain.Header().Get("ETag"), "apart") {
		t.Fatalf("asked for as it is: %d, %d bytes, ETag %s", plain.Code, plain.Body.Len(), plain.Header().Get("ETag"))
	}
	apart := get(h, "/v1/stream/fa1?attachments=apart")
	if apart.Code != 200 || apart.Body.Len() != len(file) {
		t.Fatalf("apart: %d, %d bytes of %d", apart.Code, apart.Body.Len(), len(file))
	}
	if got := apart.Body.Bytes()[attachAt]; got != 0xEC {
		t.Errorf("the attachments' place begins with %#x, not a Void", got)
	}
	if et := apart.Header().Get("ETag"); !strings.Contains(et, `-apart-`) || et == plain.Header().Get("ETag") {
		t.Errorf("the view's ETag %s is the file's", et)
	}
	// A range from the middle of it: the view's bytes there.
	part := getWith(h, "/v1/stream/fa1?attachments=apart", map[string]string{"Range": "bytes=" + itoa(int64(attachAt)) + "-" + itoa(int64(attachAt+20))})
	if part.Code != http.StatusPartialContent || !bytes.Equal(part.Body.Bytes(), apart.Body.Bytes()[attachAt:attachAt+21]) {
		t.Errorf("a range of the view: %d, % x", part.Code, part.Body.Bytes())
	}
}

// mkvWithTrailingTags is a small Matroska file as mkvmerge lays it out, with no fonts: a
// SeekHead naming its Info, its Cues and its Tags, the last two after the cluster. Returned
// with where the SeekHead's four bytes naming the Tags are, and (fonts) the same file with
// attachments ahead of the cluster.
func mkvWithTrailingTags(fonts bool) ([]byte, int) {
	short := func(id []byte, data []byte) []byte {
		return append(append(append([]byte{}, id...), 0x80|byte(len(data))), data...)
	}
	entry := func(id []byte, pos int) []byte {
		p := make([]byte, 4)
		binary.BigEndian.PutUint32(p, uint32(pos))
		return short([]byte{0x4D, 0xBB}, append(short([]byte{0x53, 0xAB}, id), short([]byte{0x53, 0xAC}, p)...))
	}
	idInfo, idCues, idTags := []byte{0x15, 0x49, 0xA9, 0x66}, []byte{0x1C, 0x53, 0xBB, 0x6B}, []byte{0x12, 0x54, 0xC3, 0x67}
	info := ebmlElement(idInfo, []byte("info"))
	var attach []byte
	if fonts {
		attach = ebmlElement([]byte{0x19, 0x41, 0xA4, 0x69}, ebmlElement([]byte{0x61, 0xA7}, bytes.Repeat([]byte{0xAB}, 4000)))
	}
	cluster := ebmlElement([]byte{0x1F, 0x43, 0xB6, 0x75}, []byte("frames"))
	cues := ebmlElement(idCues, []byte("cues"))
	tags := ebmlElement(idTags, []byte("statistics"))
	head := func(infoAt, cuesAt, tagsAt int) []byte {
		return short([]byte{0x11, 0x4D, 0x9B, 0x74}, append(append(entry(idInfo, infoAt), entry(idCues, cuesAt)...), entry(idTags, tagsAt)...))
	}
	n := len(head(0, 0, 0))
	cuesAt := n + len(info) + len(attach) + len(cluster)
	sh := head(n, cuesAt, cuesAt+len(cues))
	body := append(append(append(append(append(append([]byte{}, sh...), info...), attach...), cluster...), cues...), tags...)
	header := ebmlElement([]byte{0x1A, 0x45, 0xDF, 0xA3}, []byte{0x42, 0x86, 0x81, 0x01})
	file := append(header, ebmlElement([]byte{0x18, 0x53, 0x80, 0x67}, body)...)
	return file, bytes.Index(file, append([]byte{0x53, 0xAB, 0x84}, idTags...)) + 3
}

// Any Matroska file may be asked for as a player reads it in one pass, fonts or no fonts:
// 86% of the files here have mkvmerge's Tags after their clusters, named in the SeekHead,
// and every player went to the end of the file and back for them before the first
// picture. The view names them nothing; every other byte is the file's.
func TestAFileWithNoFontsIsGivenWithItsTrailingTagsNamedNothing(t *testing.T) {
	s, h, video := streamFixture(t)
	file, tagsID := mkvWithTrailingTags(false)
	videoSource(t, s, video, "tt1", "tt1.mkv", "matroska,webm", file, nil)

	plain := get(h, "/v1/stream/tt1")
	if plain.Code != 200 || !bytes.Equal(plain.Body.Bytes(), file) {
		t.Fatalf("asked for as it is: %d, the file's bytes: %v", plain.Code, bytes.Equal(plain.Body.Bytes(), file))
	}
	view := get(h, "/v1/stream/tt1?attachments=apart")
	if view.Code != 200 || view.Body.Len() != len(file) {
		t.Fatalf("the view: %d, %d bytes of %d", view.Code, view.Body.Len(), len(file))
	}
	got := view.Body.Bytes()
	if !bytes.Equal(got[tagsID:tagsID+4], []byte{0, 0, 0, 0}) {
		t.Errorf("the SeekHead still names the Tags: % x", got[tagsID:tagsID+4])
	}
	want := append([]byte(nil), file...)
	copy(want[tagsID:], []byte{0, 0, 0, 0})
	if !bytes.Equal(got, want) {
		t.Errorf("the view differs from the file in more than the Tags' name")
	}
	if et := view.Header().Get("ETag"); et == plain.Header().Get("ETag") || !strings.Contains(et, "-apart-") {
		t.Errorf("the view's ETag %s, the file's %s: a client would join the bytes of one to the other", et, plain.Header().Get("ETag"))
	}
	// A range of it, as a player asks: the view's bytes there.
	part := getWith(h, "/v1/stream/tt1?attachments=apart", map[string]string{"Range": "bytes=" + itoa(int64(tagsID-2)) + "-" + itoa(int64(tagsID+8))})
	if part.Code != http.StatusPartialContent || !bytes.Equal(part.Body.Bytes(), want[tagsID-2:tagsID+9]) {
		t.Errorf("a range of the view: %d, % x", part.Code, part.Body.Bytes())
	}
}

// The view of a file with fonts hides both; its name is not that of a view that hides the
// fonts alone (what a server from before this sent under the same address).
func TestTheViewIsNamedByWhatItHides(t *testing.T) {
	s, h, video := streamFixture(t)
	both, tagsID := mkvWithTrailingTags(true)
	videoSource(t, s, video, "tt2", "tt2.mkv", "matroska,webm", both, nil)
	view := get(h, "/v1/stream/tt2?attachments=apart")
	got := view.Body.Bytes()
	if view.Code != 200 || len(got) != len(both) || !bytes.Equal(got[tagsID:tagsID+4], []byte{0, 0, 0, 0}) || !bytes.Contains(got, []byte{0xEC}) {
		t.Fatalf("the view of a file with fonts and trailing Tags: %d, %d bytes", view.Code, len(got))
	}
	if bytes.Contains(got, bytes.Repeat([]byte{0xAB}, 4000)) && got[bytes.Index(both, []byte{0x19, 0x41, 0xA4, 0x69})] != 0xEC {
		t.Errorf("the fonts are not a Void in the view")
	}
	fontsOnly, _ := mkvWithFonts()
	videoSource(t, s, video, "tt3", "tt3.mkv", "matroska,webm", fontsOnly, nil)
	other := get(h, "/v1/stream/tt3?attachments=apart")
	a, b := view.Header().Get("ETag"), other.Header().Get("ETag")
	tail := func(et string) string { return et[strings.LastIndex(et, "-")+1:] }
	if tail(a) == tail(b) || !strings.Contains(a, "-apart-") || !strings.Contains(b, "-apart-") {
		t.Errorf("two views that hide different bytes are named %s and %s", a, b)
	}
}

// A Matroska file with nothing to hide, asked for as the view, is the file, under the
// file's own name: every stream may be asked for this way.
func TestAMatroskaFileWithNothingToHideIsServedAsItIs(t *testing.T) {
	s, h, video := streamFixture(t)
	header := ebmlElement([]byte{0x1A, 0x45, 0xDF, 0xA3}, []byte{0x42, 0x86, 0x81, 0x01})
	body := append(ebmlElement([]byte{0x15, 0x49, 0xA9, 0x66}, []byte("info")), ebmlElement([]byte{0x1F, 0x43, 0xB6, 0x75}, []byte("frames"))...)
	file := append(header, ebmlElement([]byte{0x18, 0x53, 0x80, 0x67}, body)...)
	videoSource(t, s, video, "tt4", "tt4.mkv", "matroska,webm", file, nil)
	plain, view := get(h, "/v1/stream/tt4"), get(h, "/v1/stream/tt4?attachments=apart")
	if view.Code != 200 || !bytes.Equal(view.Body.Bytes(), file) || view.Header().Get("ETag") != plain.Header().Get("ETag") {
		t.Errorf("%d, the file's bytes: %v, ETag %s (the file's: %s)", view.Code, bytes.Equal(view.Body.Bytes(), file), view.Header().Get("ETag"), plain.Header().Get("ETag"))
	}
}

func TestAFileThatIsNotMatroskaIsServedAsItIs(t *testing.T) {
	s, h, video := streamFixture(t)
	file, _ := mkvWithFonts()
	videoSource(t, s, video, "fa2", "fa2.mp4", "mov,mp4,m4a,3gp,3g2,mj2", file, nil)
	rec := get(h, "/v1/stream/fa2?attachments=apart")
	if rec.Code != 200 || !bytes.Equal(rec.Body.Bytes(), file) {
		t.Errorf("an MP4 asked for apart: %d, changed: %v", rec.Code, !bytes.Equal(rec.Body.Bytes(), file))
	}
}

// The fonts of a file, named by their content and size: what the app keeps once for every
// file that carries them. An attachment that is not a font is not named.
func TestAFilesFontsAreNamedByTheirContent(t *testing.T) {
	s, h, video := streamFixture(t)
	script := filepath.Join(t.TempDir(), "ffmpeg")
	// Writes a font's start for every attachment but 6, which is a picture.
	body := `#!/bin/sh
while [ $# -gt 0 ]; do
	case "$1" in -dump_attachment:*)
		n="${1#-dump_attachment:}"
		shift
		if [ "$n" = 6 ]; then printf '\211PNG picture' > "$1"; else printf 'OTTOfont-%s' "$n" > "$1"; fi
	esac
	shift
done
`
	if err := os.WriteFile(script, []byte(body), 0o755); err != nil {
		t.Fatal(err)
	}
	s.ff = &ffmpeg.FFmpeg{FFmpeg: script}
	file, _ := mkvWithFonts()
	videoSource(t, s, video, "fa3", "fa3.mkv", "matroska,webm", file, []model.Attachment{
		{SourceID: "fa3", Index: 3, Filename: "A.ttf", Mime: "font/ttf"},
		{SourceID: "fa3", Index: 4, Filename: "../B.otf", Mime: "font/otf"},
		{SourceID: "fa3", Index: 6, Filename: "cover.png", Mime: "image/png"},
	})
	rec := get(h, "/v1/sources/fa3/fonts")
	if rec.Code != 200 {
		t.Fatalf("fonts: %d %s", rec.Code, rec.Body.String())
	}
	if strings.Contains(rec.Body.String(), s.cfg.AttachmentsDir()) {
		t.Errorf("the answer names a server path: %s", rec.Body.String())
	}
	var got struct {
		Fonts []fontFile `json:"fonts"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &got); err != nil {
		t.Fatal(err)
	}
	if len(got.Fonts) != 2 {
		t.Fatalf("named %d attachments, want the 2 fonts: %+v", len(got.Fonts), got.Fonts)
	}
	for _, f := range got.Fonts {
		want := "OTTOfont-" + itoa(int64(f.Index))
		sum := sha256.Sum256([]byte(want))
		if f.SHA256 != hex.EncodeToString(sum[:]) || f.Size != int64(len(want)) {
			t.Errorf("font %d: %+v, want the hash and size of %q", f.Index, f, want)
		}
		if strings.Contains(f.Filename, "/") {
			t.Errorf("font %d is named %q", f.Index, f.Filename)
		}
	}
	// What it names is what the attachment's own address serves.
	if a := get(h, "/v1/sources/fa3/attachments/3"); a.Code != 200 || a.Body.String() != "OTTOfont-3" {
		t.Errorf("attachment 3: %d %q", a.Code, a.Body.String())
	}
}

// The fixture's own file: a page tagged as an attachment and a "font" that is the database,
// outside the attachments, are not named; its two fonts are.
func TestOnlyRealFontsInTheAttachmentsAreNamed(t *testing.T) {
	_, h, _ := streamFixture(t)
	rec := get(h, "/v1/sources/src1/fonts")
	var got struct {
		Fonts []fontFile `json:"fonts"`
	}
	if rec.Code != 200 || json.Unmarshal(rec.Body.Bytes(), &got) != nil {
		t.Fatalf("fonts: %d %s", rec.Code, rec.Body.String())
	}
	var idx []int
	for _, f := range got.Fonts {
		idx = append(idx, f.Index)
	}
	if len(idx) != 2 || idx[0] != 4 || idx[1] != 8 {
		t.Errorf("named attachments %v, want the fonts 4 and 8", idx)
	}
}

// What a file's head says is remembered by its path, size and time; a file put in its place
// with the same size and time (a copy that keeps dates) is not the file it was. Its bytes
// are sent as they are, not with the patches of the other one written over them.
func TestAFileReplacedWithTheSameSizeAndTimeIsReadAgain(t *testing.T) {
	s, h, video := streamFixture(t)
	file, attachAt := mkvWithFonts()
	videoSource(t, s, video, "fa4", "fa4.mkv", "matroska,webm", file, nil)
	if got := get(h, "/v1/stream/fa4?attachments=apart").Body.Bytes()[attachAt]; got != 0xEC {
		t.Fatalf("first: %#x, not a Void", got)
	}
	path := filepath.Join(filepath.Dir(video), "fa4.mkv")
	fi, err := os.Stat(path)
	if err != nil {
		t.Fatal(err)
	}
	other := bytes.Repeat([]byte{0x42}, len(file)) // not Matroska at all, the same length
	if err := os.WriteFile(path, other, 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.Chtimes(path, fi.ModTime(), fi.ModTime()); err != nil {
		t.Fatal(err)
	}
	if got := get(h, "/v1/stream/fa4?attachments=apart").Body.Bytes(); !bytes.Equal(got, other) {
		t.Errorf("the file put in its place was sent with the old one's patches over it")
	}
}
