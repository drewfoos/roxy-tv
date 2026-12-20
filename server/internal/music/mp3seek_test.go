package music

import (
	"bytes"
	"errors"
	"io"
	"math/rand"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// A made-up MP3: frames whose headers are real and whose sound is not (the walk and the
// player's extractor read headers, never the sound).

// mp3Frame is a frame of MPEG-1 layer III at 44.1 kHz, stereo, of the bitrate at idx
// (1..14), its sound bytes all fill.
func mp3Frame(idx int, fill byte) []byte {
	h := uint32(0xFFFB0000) | uint32(idx)<<12 | 0<<10 // MPEG-1, layer III, no CRC, 44.1 kHz, no padding, stereo
	hd, _ := parseMP3Header(h)
	b := bytes.Repeat([]byte{fill}, hd.size)
	b[0], b[1], b[2], b[3] = byte(h>>24), byte(h>>16), byte(h>>8), byte(h)
	return b
}

// madeUpMP3 is an MP3 of n frames of varying bitrate: an ID3v2.3 tag in front, a Xing
// frame first, a run of junk after frame junkAfter (0: none), an ID3v1 tag at the end.
// It returns the file and the places of its frames of sound.
func madeUpMP3(n, junkAfter int, seed int64) ([]byte, []int64) {
	rnd := rand.New(rand.NewSource(seed))
	var f bytes.Buffer
	f.Write([]byte{'I', 'D', '3', 3, 0, 0, 0, 0, 2, 0x10}) // 256 + 16 bytes of tag
	f.Write(bytes.Repeat([]byte{0}, 0x110))
	xing := mp3Frame(9, 0)
	copy(xing[36:], "Xing")
	f.Write(xing)
	var places []int64
	for i := 0; i < n; i++ {
		places = append(places, int64(f.Len()))
		f.Write(mp3Frame(1+rnd.Intn(14), 0x55))
		if i+1 == junkAfter {
			f.Write(bytes.Repeat([]byte{0x00}, 37))
		}
	}
	f.WriteString("TAG")
	f.Write(bytes.Repeat([]byte{' '}, 125))
	return f.Bytes(), places
}

// mllt is the table as the player reads it (Id3Decoder.decodeMlltFrame, MlltSeeker.create):
// the place and the time (ms) of each reference, the first at firstFrame.
func mllt(t *testing.T, head []byte, firstFrame int64) (places, ms []int64) {
	t.Helper()
	if string(head[:3]) != "ID3" || head[3] != 4 {
		t.Fatalf("not an ID3v2.4 tag: % x", head[:6])
	}
	size := int(head[6])<<21 | int(head[7])<<14 | int(head[8])<<7 | int(head[9])
	if 10+size != len(head) {
		t.Fatalf("the tag says %d bytes and is %d", 10+size, len(head))
	}
	fr := head[10:]
	if string(fr[:4]) != "MLLT" {
		t.Fatalf("frame %q", fr[:4])
	}
	fsize := int(fr[4])<<21 | int(fr[5])<<14 | int(fr[6])<<7 | int(fr[7])
	body := fr[10 : 10+fsize]
	between := int64(body[2])<<16 | int64(body[3])<<8 | int64(body[4])
	betweenMs := int64(body[5])<<16 | int64(body[6])<<8 | int64(body[7])
	bb, bm := int(body[8]), int(body[9])
	refs := (8 * (fsize - 10)) / (bb + bm)
	bits := body[10:]
	pos := 0
	read := func(n int) int64 {
		var v int64
		for i := 0; i < n; i++ {
			v = v<<1 | int64(bits[pos/8]>>(7-pos%8)&1)
			pos++
		}
		return v
	}
	places, ms = []int64{firstFrame}, []int64{0}
	for i := 0; i < refs; i++ {
		places = append(places, places[i]+between+read(bb))
		ms = append(ms, ms[i]+betweenMs+read(bm))
	}
	return places, ms
}

// timeAt is the player's time for a place (MlltSeeker.getTimeUs, in ms).
func timeAt(places, ms []int64, at int64) int64 {
	i := 0
	for i+1 < len(places) && places[i+1] <= at {
		i++
	}
	if i+1 == len(places) {
		return ms[i]
	}
	return ms[i] + int64(float64(at-places[i])/float64(places[i+1]-places[i])*float64(ms[i+1]-ms[i]))
}

// placeAt is where the player reads from for a time (MlltSeeker.getSeekPoints).
func placeAt(places, ms []int64, t int64) int64 {
	i := 0
	for i+1 < len(ms) && ms[i+1] <= t {
		i++
	}
	if i+1 == len(ms) {
		return places[i]
	}
	return places[i] + int64(float64(t-ms[i])/float64(ms[i+1]-ms[i])*float64(places[i+1]-places[i]))
}

func frameMs(k int) int64 { return (int64(k)*1152*1000 + 22050) / 44100 }

// Every frame of sound is a reference of its own, at its true time: wherever a seek lands
// (on the next frame from where the table sends it), the time the player names is the
// frame's. The Xing frame is not a frame of sound, junk between frames is stepped over as
// the player steps over it, and the table ends where the last frame does.
func TestTheSeekTableNamesEveryFrameAtItsTrueTime(t *testing.T) {
	for _, junk := range []int{0, 123} {
		file, frames := madeUpMP3(800, junk, 7)
		head, err := MP3SeekHead(bytes.NewReader(file), int64(len(file)))
		if err != nil {
			t.Fatal(err)
		}
		// In the view the player is sent, the file comes after the head.
		shift := int64(len(head))
		places, ms := mllt(t, head, frames[0]+shift)
		if len(places) != len(frames)+1 {
			t.Fatalf("junk %d: %d references for %d frames (and the end)", junk, len(places), len(frames))
		}
		for k, at := range frames {
			if got := timeAt(places, ms, at+shift); got != frameMs(k) {
				t.Fatalf("junk %d: frame %d at %d ms, the table says %d", junk, k, frameMs(k), got)
			}
		}
		if end := ms[len(ms)-1]; end != frameMs(len(frames)) {
			t.Errorf("the table ends at %d ms, the sound at %d", end, frameMs(len(frames)))
		}
		// A seek: read from where the table sends it, on to the next frame.
		for _, want := range []int64{0, 1000, 5_123, 10_000, 15_555, frameMs(len(frames) - 2)} {
			from := placeAt(places, ms, want) - shift
			k := 0
			for k < len(frames) && frames[k] < from {
				k++
			}
			if got := timeAt(places, ms, frames[k]+shift); got != frameMs(k) || got-want > 27 || want-got > 27 {
				t.Errorf("junk %d: asked for %d ms, landed on frame %d (%d ms), named %d ms", junk, want, k, frameMs(k), got)
			}
		}
	}
}

// The player counts the references as the bits of the frame over the bits of one: a
// reference smaller than a byte would make an extra one of the last byte's spare bits.
func TestASeekTableOfEvenFramesHasNoReferenceItDidNotMean(t *testing.T) {
	var f bytes.Buffer
	var frames []int64
	for i := 0; i < 50; i++ { // constant bitrate: every step the same bytes, the time steps 26 or 27 ms
		frames = append(frames, int64(f.Len()))
		f.Write(mp3Frame(9, 0x55))
	}
	head, err := MP3SeekHead(bytes.NewReader(f.Bytes()), int64(f.Len()))
	if err != nil {
		t.Fatal(err)
	}
	if places, _ := mllt(t, head, 0); len(places) != len(frames)+1 {
		t.Fatalf("%d references for %d frames and the end", len(places), len(frames))
	}
}

// MPEG-2 layer III, mono: 576 samples a frame, the seek header further in.
func TestTheSeekTableOfMpeg2MonoFrames(t *testing.T) {
	var f bytes.Buffer
	frame := func(idx int) []byte {
		h := uint32(0xFFF30000) | uint32(idx)<<12 | 0<<10 | 3<<6 // MPEG-2, layer III, 22.05 kHz, mono
		hd, _ := parseMP3Header(h)
		b := bytes.Repeat([]byte{0x55}, hd.size)
		b[0], b[1], b[2], b[3] = byte(h>>24), byte(h>>16), byte(h>>8), byte(h)
		return b
	}
	info := frame(8)
	copy(info[13:], "Info")
	f.Write(info)
	var frames []int64
	for i := 0; i < 100; i++ {
		frames = append(frames, int64(f.Len()))
		f.Write(frame(1 + i%14))
	}
	head, err := MP3SeekHead(bytes.NewReader(f.Bytes()), int64(f.Len()))
	if err != nil {
		t.Fatal(err)
	}
	places, ms := mllt(t, head, frames[0])
	for k, at := range frames {
		if want := (int64(k)*576*1000 + 11025) / 22050; timeAt(places, ms, at) != want {
			t.Fatalf("frame %d: %d ms, the table says %d", k, want, timeAt(places, ms, at))
		}
	}
}

func TestNoSeekTableForWhatIsNotAnMP3(t *testing.T) {
	for name, b := range map[string][]byte{
		"empty":                           nil,
		"flac":                            append([]byte("fLaC\x00\x00\x00\x22"), bytes.Repeat([]byte{0x12}, 4000)...),
		"a tag":                           append([]byte{'I', 'D', '3', 3, 0, 0, 0, 0, 0, 10}, make([]byte, 10)...),
		"a seek header and nothing after": func() []byte { x := mp3Frame(9, 0); copy(x[36:], "Xing"); return x }(),
	} {
		if _, err := MP3SeekHead(bytes.NewReader(b), int64(len(b))); !errors.Is(err, ErrNoMP3Frames) {
			t.Errorf("%s: %v", name, err)
		}
	}
}

// What is sent is the head and then the file, read in any pieces and from any place.
func TestPrefixedReadsAsOneFile(t *testing.T) {
	head, file := []byte("HEAD-BYTES"), []byte("the bytes of the file itself")
	whole := append(append([]byte{}, head...), file...)
	p := NewPrefixed(head, bytes.NewReader(file), int64(len(file)))
	if n, _ := p.Seek(0, io.SeekEnd); n != int64(len(whole)) {
		t.Fatalf("size %d, want %d", n, len(whole))
	}
	for from := 0; from <= len(whole); from++ {
		for _, piece := range []int{1, 3, 7, 100} {
			if _, err := p.Seek(int64(from), io.SeekStart); err != nil {
				t.Fatal(err)
			}
			var got []byte
			buf := make([]byte, piece)
			for {
				n, err := p.Read(buf)
				got = append(got, buf[:n]...)
				if err == io.EOF {
					break
				}
				if err != nil {
					t.Fatal(err)
				}
			}
			if !bytes.Equal(got, whole[from:]) {
				t.Fatalf("from %d in pieces of %d: %q", from, piece, got)
			}
		}
	}
}

// A table is made once for a file, and the oldest go when more are kept than asked.
func TestSeekHeadsAreMadeOnceAFile(t *testing.T) {
	s := NewSeekHeads(2)
	made := 0
	mk := func() ([]byte, error) { made++; return []byte{byte(made)}, nil }
	s.Of("a", mk)
	s.Of("a", mk)
	if made != 1 {
		t.Fatalf("made %d times", made)
	}
	s.Of("b", mk)
	s.Of("c", mk)
	s.Of("a", mk)
	if made != 4 {
		t.Fatalf("the oldest was kept past the bound: made %d", made)
	}
	if got := s.Of("none", func() ([]byte, error) { return nil, ErrNoMP3Frames }); got != nil {
		t.Fatalf("a file with no table: %v", got)
	}
}

// What a file holds is not to be trusted: no panic, and a table that is made is one the
// player reads to the end of the file it was made for.
func FuzzMP3SeekHead(f *testing.F) {
	file, _ := madeUpMP3(40, 9, 1)
	f.Add(file)
	f.Add(file[:777])
	f.Add([]byte("ID3\x04\x00\x00\x7f\x7f\x7f\x7f"))
	f.Fuzz(func(t *testing.T, b []byte) {
		head, err := MP3SeekHead(bytes.NewReader(b), int64(len(b)))
		if err != nil {
			return
		}
		places, ms := mllt(t, head, 0)
		for i := 1; i < len(places); i++ {
			if places[i] <= places[i-1] || ms[i] < ms[i-1] {
				t.Fatalf("reference %d goes back: %d/%d after %d/%d", i, places[i], ms[i], places[i-1], ms[i-1])
			}
		}
		if places[len(places)-1] > int64(len(b)) {
			t.Fatalf("the table ends at %d, past the file's %d bytes", places[len(places)-1], len(b))
		}
	})
}

// The seek tags of real songs, for the app's player to be tried on (its test
// RealMp3SeekTest reads each song with its tag in front). Run by hand over a list of
// "<n>\t<path>" lines; each tag goes to <dir>/<n>.head, named by its number only:
//
//	ROXY_MP3_LIST=<list> ROXY_MP3_HEADS=<dir> go test ./internal/music -run SeekHeadsOfAList -v
func TestSeekHeadsOfAList(t *testing.T) {
	list, dir := os.Getenv("ROXY_MP3_LIST"), os.Getenv("ROXY_MP3_HEADS")
	if list == "" || dir == "" {
		t.Skip("ROXY_MP3_LIST and ROXY_MP3_HEADS name a list of songs and where their tags go")
	}
	b, err := os.ReadFile(list)
	if err != nil {
		t.Fatal(err)
	}
	made, none := 0, 0
	for _, line := range strings.Split(strings.TrimSpace(string(b)), "\n") {
		n, path, ok := strings.Cut(line, "\t")
		if !ok {
			continue
		}
		f, err := os.Open(path)
		if err != nil {
			t.Fatalf("%s: %v", n, err)
		}
		fi, _ := f.Stat()
		head, err := MP3SeekHead(f, fi.Size())
		f.Close()
		if err != nil {
			none++
			t.Logf("%s: no table (%v)", n, err)
			continue
		}
		if err := os.WriteFile(filepath.Join(dir, n+".head"), head, 0o600); err != nil {
			t.Fatal(err)
		}
		made++
	}
	t.Logf("%d tables made, %d files with none", made, none)
}
