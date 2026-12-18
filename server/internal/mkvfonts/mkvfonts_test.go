package mkvfonts

import (
	"bytes"
	"encoding/binary"
	"io"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// element writes an EBML element: its ID's bytes, its size as an 8-byte number (as many
// muxers write it) or in as few bytes as it needs, and its data.
func element(id []byte, data []byte, long bool) []byte {
	var size []byte
	if long {
		size = make([]byte, 8)
		binary.BigEndian.PutUint64(size, uint64(len(data)))
		size[0] = 0x01
	} else {
		n := len(data)
		switch {
		case n < 0x7F:
			size = []byte{0x80 | byte(n)}
		case n < 0x3FFF:
			size = []byte{0x40 | byte(n>>8), byte(n)}
		default:
			size = []byte{0x10 | byte(n>>24), byte(n >> 16), byte(n >> 8), byte(n)}
		}
	}
	return append(append(append([]byte{}, id...), size...), data...)
}

var (
	eEBML    = []byte{0x1A, 0x45, 0xDF, 0xA3}
	eSegment = []byte{0x18, 0x53, 0x80, 0x67}
	eSeekHd  = []byte{0x11, 0x4D, 0x9B, 0x74}
	eSeek    = []byte{0x4D, 0xBB}
	eSeekID  = []byte{0x53, 0xAB}
	eSeekPos = []byte{0x53, 0xAC}
	eInfo    = []byte{0x15, 0x49, 0xA9, 0x66}
	eTracks  = []byte{0x16, 0x54, 0xAE, 0x6B}
	eAttach  = []byte{0x19, 0x41, 0xA4, 0x69}
	eCluster = []byte{0x1F, 0x43, 0xB6, 0x75}
)

// sample is a small Matroska file: a SeekHead naming its Tracks and its Attachments, Info,
// Tracks, Attachments (a "font" of fontBytes) and a cluster; and where its parts are.
func sample(fontBytes int, long bool) (file []byte, attachAt, seekIDAt int, attachLen int) {
	font := bytes.Repeat([]byte{0xAB}, fontBytes)
	info := element(eInfo, []byte("info"), false)
	tracks := element(eTracks, []byte("tracks"), false)
	attach := element(eAttach, element([]byte{0x61, 0xA7}, font, long), long)
	cluster := element(eCluster, []byte("frames"), false)
	seekEntry := func(id []byte, pos int) []byte {
		p := make([]byte, 4)
		binary.BigEndian.PutUint32(p, uint32(pos))
		return element(eSeek, append(element(eSeekID, id, false), element(eSeekPos, p, false)...), false)
	}
	// The SeekHead's own length does not depend on the positions it holds (4 bytes each).
	headLen := len(element(eSeekHd, append(seekEntry(eTracks, 0), seekEntry(eAttach, 0)...), false))
	tracksPos := headLen + len(info)
	attachPos := tracksPos + len(tracks)
	head := element(eSeekHd, append(seekEntry(eTracks, tracksPos), seekEntry(eAttach, attachPos)...), false)
	body := append(append(append(append(append([]byte{}, head...), info...), tracks...), attach...), cluster...)
	ebml := element(eEBML, []byte{0x42, 0x86, 0x81, 0x01}, false)
	segment := element(eSegment, body, true)
	file = append(ebml, segment...)
	segStart := len(ebml) + 4 + 8
	seekIDAt = bytes.Index(file, append(append([]byte{}, eSeekID...), append([]byte{0x84}, eAttach...)...)) + 3
	return file, segStart + attachPos, seekIDAt, len(attach)
}

func viewOf(t *testing.T, file []byte, a Apart) []byte {
	t.Helper()
	out, err := io.ReadAll(NewView(bytes.NewReader(file), a))
	if err != nil {
		t.Fatal(err)
	}
	return out
}

func TestTheFontsBecomeAVoidOfTheSameLength(t *testing.T) {
	for _, long := range []bool{false, true} {
		file, attachAt, seekIDAt, attachLen := sample(5000, long)
		a, err := Find(bytes.NewReader(file), int64(len(file)))
		if err != nil {
			t.Fatal(err)
		}
		if a.Hidden < 5000 {
			t.Fatalf("hidden %d bytes, the font is 5000", a.Hidden)
		}
		v := viewOf(t, file, a)
		if len(v) != len(file) {
			t.Fatalf("the view is %d bytes, the file %d", len(v), len(file))
		}
		// What lies at the attachments' place is now a Void element covering all of them.
		if v[attachAt] != idVoid {
			t.Fatalf("the attachments' place begins with %#x, not a Void", v[attachAt])
		}
		size, data, err := readSize(bytes.NewReader(v), int64(attachAt+1))
		if err != nil || data+size != int64(attachAt+attachLen) {
			t.Errorf("the Void ends at %d, the attachments at %d (%v)", data+size, attachAt+attachLen, err)
		}
		// The SeekHead's entry for them names nothing; its entry for the tracks is as it was.
		if !bytes.Equal(v[seekIDAt:seekIDAt+4], []byte{0, 0, 0, 0}) {
			t.Errorf("the SeekHead still names the attachments: % x", v[seekIDAt:seekIDAt+4])
		}
		if !bytes.Contains(v, append(append([]byte{}, eSeekID...), append([]byte{0x84}, eTracks...)...)) {
			t.Errorf("the SeekHead's other entries changed")
		}
		// Nothing else changed: everything outside the patches is the file's own.
		changed := 0
		for i := range v {
			if v[i] != file[i] {
				changed++
			}
		}
		if changed > 16 {
			t.Errorf("%d bytes changed, a Void's head and a SeekID are at most 13", changed)
		}
	}
}

// Read in pieces from anywhere (a range request starts mid-file): the same bytes.
func TestTheViewReadsTheSameFromAnyPlace(t *testing.T) {
	file, _, _, _ := sample(3000, true)
	a, _ := Find(bytes.NewReader(file), int64(len(file)))
	whole := viewOf(t, file, a)
	for _, from := range []int{0, 1, 40, 60, 100, len(file) - 10} {
		for _, step := range []int{1, 3, 7, 4096} {
			v := NewView(bytes.NewReader(file), a)
			if _, err := v.Seek(int64(from), io.SeekStart); err != nil {
				t.Fatal(err)
			}
			var got []byte
			buf := make([]byte, step)
			for {
				n, err := v.Read(buf)
				got = append(got, buf[:n]...)
				if err != nil {
					break
				}
			}
			if !bytes.Equal(got, whole[from:]) {
				t.Fatalf("from %d in steps of %d: not the view's bytes", from, step)
			}
		}
	}
}

func TestAFileWithoutFontsOrNotMatroskaIsLeftAsItIs(t *testing.T) {
	ebml := element(eEBML, []byte{0x42, 0x86, 0x81, 0x01}, false)
	plain := append(ebml, element(eSegment, append(element(eInfo, []byte("i"), false), element(eCluster, []byte("f"), false)...), true)...)
	for name, file := range map[string][]byte{
		"no attachments": plain,
		"an MP4":         append([]byte{0, 0, 0, 0x18}, []byte("ftypmp42 and the rest of it")...),
		"nothing":        {},
	} {
		a, _ := Find(bytes.NewReader(file), int64(len(file)))
		if len(a.Patches) != 0 || a.Hidden != 0 {
			t.Errorf("%s: %+v", name, a)
		}
	}
}

// Real files, read only: what each would hide, against the bytes before its first cluster.
//
//	ROXY_MKV_FILES=<file of paths> go test ./internal/mkvfonts -run RealFiles -v
func TestRealFiles(t *testing.T) {
	list := os.Getenv("ROXY_MKV_FILES")
	if list == "" {
		t.Skip("ROXY_MKV_FILES names a file listing .mkv paths")
	}
	paths, err := os.ReadFile(list)
	if err != nil {
		t.Fatal(err)
	}
	var files, withFonts int
	var hidden int64
	for _, p := range strings.Split(strings.TrimSpace(string(paths)), "\n") {
		f, err := os.Open(p)
		if err != nil {
			t.Fatal(err)
		}
		fi, _ := f.Stat()
		a, err := Find(f, fi.Size())
		f.Close()
		if err != nil {
			t.Errorf("%s: %v", filepath.Base(p), err)
			continue
		}
		files++
		if a.Hidden > 0 {
			withFonts++
			hidden += a.Hidden
		}
	}
	t.Logf("%d files, %d with fonts put apart, %.1f MB of fonts in all", files, withFonts, float64(hidden)/1e6)
}

// A file as it is served with its fonts apart, written to try a player on it.
//
//	ROXY_MKV_VIEW=<file>:<copy> go test ./internal/mkvfonts -run WriteAView -v
func TestWriteAView(t *testing.T) {
	spec := os.Getenv("ROXY_MKV_VIEW")
	src, dst, ok := strings.Cut(spec, ":")
	if !ok {
		t.Skip("ROXY_MKV_VIEW=<file>:<copy>")
	}
	in, err := os.Open(src)
	if err != nil {
		t.Fatal(err)
	}
	defer in.Close()
	fi, _ := in.Stat()
	a, err := Find(in, fi.Size())
	if err != nil {
		t.Fatal(err)
	}
	out, err := os.Create(dst)
	if err != nil {
		t.Fatal(err)
	}
	defer out.Close()
	if _, err := io.Copy(out, NewView(in, a)); err != nil {
		t.Fatal(err)
	}
	t.Logf("%d patches, %.1f MB of fonts put apart", len(a.Patches), float64(a.Hidden)/1e6)
}
