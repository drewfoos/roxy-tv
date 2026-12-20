package api

import (
	"bytes"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
)

// madeUpVBR is an MP3 of n frames whose bitrate changes from frame to frame (headers real,
// sound not), a Xing frame first: the kind whose seeks the Xing table puts off.
func madeUpVBR(n int) []byte {
	frame := func(idx int) []byte {
		h := uint32(0xFFFB0000) | uint32(idx)<<12 // MPEG-1 layer III, 44.1 kHz, stereo
		bitrate := []int{32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320}[idx-1] * 1000
		b := bytes.Repeat([]byte{0x55}, 144*bitrate/44100)
		b[0], b[1], b[2], b[3] = byte(h>>24), byte(h>>16), byte(h>>8), byte(h)
		return b
	}
	var f bytes.Buffer
	xing := frame(9)
	copy(xing[36:], "Xing")
	f.Write(xing)
	for i := 0; i < n; i++ {
		f.Write(frame(1 + (i*7)%14))
	}
	return f.Bytes()
}

// ?seek=frames: an MP3 is sent with a seek table of its own in front (an ID3 tag the
// player reads first), the file's own bytes after it; ranges and HEAD as for the file; a
// validator of its own. Anything else (another kind of song, a conversion, a download)
// is what it was.
func TestAnMP3IsSentWithASeekTableWhenAskedFor(t *testing.T) {
	w := newMusicWorld(t)
	w.song("A/vbr.mp3", nil, "title", "Varying", "artist", "A")
	file := madeUpVBR(400)
	if err := os.WriteFile(filepath.Join(w.root, "A", "vbr.mp3"), file, 0o644); err != nil {
		t.Fatal(err)
	}
	w.song("A/other.flac", nil, "title", "Other", "artist", "A")
	if rec := w.do("POST", "/v1/music/folders", w.adminTok, map[string]string{"path": w.root}); rec.Code != 201 {
		t.Fatalf("%d %s", rec.Code, rec.Body.String())
	}
	w.scanned()
	var list musicList
	w.get("/v1/music/tracks?sort=title", w.aliceTok, 200, &list)
	ids := map[string]string{}
	for _, tr := range list.Tracks {
		ids[tr.Title] = tr.ID
	}
	stream := "/v1/music/tracks/" + ids["Varying"] + "/stream"

	plain := w.do("GET", stream, w.aliceTok, nil)
	if plain.Code != 200 || !bytes.Equal(plain.Body.Bytes(), file) {
		t.Fatalf("the file as it is: %d, %d bytes", plain.Code, plain.Body.Len())
	}
	view := w.do("GET", stream+"?seek=frames", w.aliceTok, nil)
	got := view.Body.Bytes()
	if view.Code != 200 || len(got) <= len(file) || !bytes.HasPrefix(got, []byte("ID3\x04")) || !bytes.Equal(got[len(got)-len(file):], file) {
		t.Fatalf("the view: %d, %d bytes, begins % x", view.Code, len(got), got[:min(len(got), 10)])
	}
	head := got[:len(got)-len(file)]
	if string(head[10:14]) != "MLLT" {
		t.Fatalf("the tag in front holds %q", head[10:14])
	}
	if view.Header().Get("Content-Type") != "audio/mpeg" || view.Header().Get("ETag") == plain.Header().Get("ETag") || !strings.Contains(view.Header().Get("ETag"), "frames") {
		t.Errorf("the view's headers: %v (the file's ETag %s)", view.Header(), plain.Header().Get("ETag"))
	}
	// A range of it is a range of the view (across the join of the two as well).
	at := len(head) - 5
	part := w.do("GET", stream+"?seek=frames", w.aliceTok, nil, func(r *http.Request) { r.Header.Set("Range", "bytes="+strconv.Itoa(at)+"-"+strconv.Itoa(at+99)) })
	if part.Code != 206 || !bytes.Equal(part.Body.Bytes(), got[at:at+100]) {
		t.Errorf("a range across the join: %d, %d bytes", part.Code, part.Body.Len())
	}
	// "The rest of the same" is asked for by the view's own validator.
	again := w.do("GET", stream+"?seek=frames", w.aliceTok, nil, func(r *http.Request) {
		r.Header.Set("Range", "bytes=1000-1099")
		r.Header.Set("If-Range", view.Header().Get("ETag"))
	})
	if again.Code != 206 || !bytes.Equal(again.Body.Bytes(), got[1000:1100]) {
		t.Errorf("If-Range with the view's validator: %d", again.Code)
	}
	if rec := w.do("HEAD", stream+"?seek=frames", w.aliceTok, nil); rec.Code != 200 || rec.Header().Get("Content-Length") != strconv.Itoa(len(got)) {
		t.Errorf("HEAD of the view: %d, length %q of %d", rec.Code, rec.Header().Get("Content-Length"), len(got))
	}
	// A download is the file as it is.
	if rec := w.do("GET", "/v1/music/tracks/"+ids["Varying"]+"/download?seek=frames", w.aliceTok, nil); !bytes.Equal(rec.Body.Bytes(), file) {
		t.Errorf("a download came with the table: %d bytes", rec.Body.Len())
	}
	// Another kind of song is sent as it is.
	other := "/v1/music/tracks/" + ids["Other"] + "/stream"
	if a, b := w.do("GET", other, w.aliceTok, nil), w.do("GET", other+"?seek=frames", w.aliceTok, nil); !bytes.Equal(a.Body.Bytes(), b.Body.Bytes()) || a.Header().Get("ETag") != b.Header().Get("ETag") {
		t.Errorf("a FLAC asked for with seek=frames was not sent as it is")
	}
}
