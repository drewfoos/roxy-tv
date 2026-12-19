package music

import (
	"bytes"
	"context"
	"encoding/binary"
	"encoding/json"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
	"unicode"
	"unicode/utf8"
)

// With the real ffprobe: lists in ID3v2.4, APEv2 and MP4, and a FLAC tagged in ID3v2,
// read as the files say. Each file is made by ffmpeg without tags, and its tag written
// here byte by byte as Picard and the others write it.
func TestRealListsCreditEveryArtist(t *testing.T) {
	ff := needFFmpeg(t)
	dir := t.TempDir()
	ctx := context.Background()
	bare := func(name string, args ...string) []byte {
		p := filepath.Join(dir, "bare-"+name)
		makeAudio(t, ff, p, "", append([]string{"-map_metadata", "-1", "-fflags", "+bitexact"}, args...)...)
		b, err := os.ReadFile(p)
		if err != nil {
			t.Fatal(err)
		}
		return b
	}
	write := func(name string, b []byte) string {
		p := filepath.Join(dir, name)
		if err := os.WriteFile(p, b, 0o644); err != nil {
			t.Fatal(err)
		}
		return p
	}
	both := []string{"Artist A", "Artist B"}
	mp3 := bare("x.mp3", "-c:a", "libmp3lame", "-write_id3v2", "0")

	// ID3v2.4, Picard's way: TPE1 as it is shown, TXXX:ARTISTS each artist.
	picard := write("picard.mp3", append(id3Tag(4, id3Frame(4, "TIT2", id3Text("Song")), id3Frame(4, "TPE1", id3Text("Artist A & Artist B")),
		id3Frame(4, "TXXX", id3Text("ARTISTS", "Artist A", "Artist B"))), mp3...))
	info, err := ReadFile(ctx, ff, picard)
	if err != nil {
		t.Fatal(err)
	}
	if !reflect.DeepEqual(info.Artists, both) || info.Title != "Song" {
		t.Errorf("ID3v2.4 TXXX:ARTISTS: artists %q title %q, want both", info.Artists, info.Title)
	}
	// TPE1 of two values: upstream ffmpeg keeps the first, and every second artist would
	// be gone.
	tpe1 := write("tpe1.mp3", append(id3Tag(4, id3Frame(4, "TPE1", id3Text(both...))), mp3...))
	if info, err = ReadFile(ctx, ff, tpe1); err != nil {
		t.Fatal(err)
	}
	if !reflect.DeepEqual(info.Artists, both) {
		t.Errorf("ID3v2.4 TPE1 of two: artists %q, want both", info.Artists)
	}
	// What this ffprobe makes of the TXXX list by itself. When it reads it whole, Roxy's
	// own reader is no longer needed for it: this says so, so that it is looked at.
	raw, err := ff.Probe(ctx, append([]string{"-v", "error", "-print_format", "json", "-show_format"}, songInput(picard)...)...)
	if err != nil {
		t.Fatal(err)
	}
	var probed struct {
		Format struct {
			Tags map[string]string `json:"tags"`
		} `json:"format"`
	}
	if err := json.Unmarshal(raw, &probed); err != nil {
		t.Fatal(err)
	}
	var whole bool
	for k, v := range probed.Format.Tags {
		if !utf8.ValidString(k) || strings.IndexFunc(k, unicode.IsControl) >= 0 {
			t.Logf("this ffprobe gives a key of junk, %q = %q (read past by Roxy)", k, v)
		}
		if strings.EqualFold(k, "ARTISTS") && strings.Contains(v, "Artist A") && strings.Contains(v, "Artist B") {
			whole = true
		}
	}
	if whole {
		t.Errorf("this ffprobe reads an ID3v2.4 TXXX list whole (%q): the image's did not (its first value, the others under keys of junk). "+
			"Roxy's own reader (owntags.go) may no longer be needed for ID3: look before taking it out", probed.Format.Tags)
	}

	// A FLAC with an ID3v2 tag at its head and ffmpeg's own Vorbis comment (ENCODER).
	flac := write("id3.flac", append(id3Tag(4, id3Frame(4, "TIT2", id3Text("Flac Song")), id3Frame(4, "TPE1", id3Text("Flac Artist")),
		id3Frame(4, "TALB", id3Text("Flac Album"))), bare("x.flac", "-c:a", "flac", "-metadata", "DATE=2020")...))
	if info, err = ReadFile(ctx, ff, flac); err != nil {
		t.Fatal(err)
	}
	if info.Title != "Flac Song" || info.Artist != "Flac Artist" || info.Album != "Flac Album" || info.Year != 2020 {
		t.Errorf("a FLAC tagged in ID3v2 with a Vorbis comment of its own: %q by %q on %q (%d)", info.Title, info.Artist, info.Album, info.Year)
	}

	// WavPack with an APEv2 tag of lists.
	wv := write("ape.wv", append(bare("x.wv", "-c:a", "wavpack"), apeTag([2]string{"Artist", "Artist A\x00Artist B"}, [2]string{"Title", "Wv Song"})...))
	if info, err = ReadFile(ctx, ff, wv); err != nil {
		t.Fatal(err)
	}
	if !reflect.DeepEqual(info.Artists, both) || info.Title != "Wv Song" {
		t.Errorf("APEv2 Artist of two: artists %q title %q, want both", info.Artists, info.Title)
	}

	// An M4A whose item list is given a freeform ARTISTS of two values.
	m4a := withMP4Item(t, bare("x.m4a", "-c:a", "aac", "-metadata", "artist=Artist A & Artist B"),
		mp4BoxOf("----", mp4BoxOf("mean", append(make([]byte, 4), "com.apple.iTunes"...)), mp4BoxOf("name", append(make([]byte, 4), "ARTISTS"...)),
			mp4Data("Artist A"), mp4Data("Artist B")))
	if info, err = ReadFile(ctx, ff, write("list.m4a", m4a)); err != nil {
		t.Fatal(err)
	}
	if !reflect.DeepEqual(info.Artists, both) {
		t.Errorf("MP4 ----:ARTISTS of two: artists %q, want both", info.Artists)
	}
}

// withMP4Item puts an item at the end of an MP4's item list (moov/udta/meta/ilst), the
// boxes around it grown to hold it. The moov must be the file's last box (ffmpeg writes
// it last), so that nothing the file points at moves.
func withMP4Item(t *testing.T, file, item []byte) []byte {
	t.Helper()
	r := bytes.NewReader(file)
	var path []int64 // where each box around the list begins
	off, end := int64(0), int64(len(file))
	for _, want := range []string{"moov", "udta", "meta", "ilst"} {
		for {
			name, data, boxEnd, ok := mp4Box(r, off, end)
			if !ok {
				t.Fatalf("no %s in the M4A ffmpeg made", want)
			}
			if name == want {
				if want == "moov" && boxEnd != int64(len(file)) {
					t.Fatal("the moov is not the file's last box")
				}
				path = append(path, off)
				off, end = data, boxEnd
				if want == "meta" {
					off += 4 // a full box
				}
				break
			}
			off = boxEnd
		}
	}
	out := append(append(append([]byte{}, file[:end]...), item...), file[end:]...)
	for _, at := range path {
		binary.BigEndian.PutUint32(out[at:], binary.BigEndian.Uint32(out[at:])+uint32(len(item)))
	}
	return out
}
