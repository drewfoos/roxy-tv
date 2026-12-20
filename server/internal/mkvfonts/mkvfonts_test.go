package mkvfonts

import (
	"bytes"
	"encoding/binary"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"time"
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

// Real files, read only: what the view of each would hide.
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
	var files, withFonts, withTags, views int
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
		if a.Tags > 0 {
			withTags++
		}
		if len(a.Patches) > 0 {
			views++
		}
	}
	t.Logf("%d files, %d with fonts put apart (%.1f MB of fonts in all), %d with Tags after the clusters named nothing, %d served as a view", files, withFonts, float64(hidden)/1e6, withTags, views)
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

// The layouts of a library's files, read only: by the program that wrote each (its Info's
// MuxingApp), how many carry attachments, how many of those lie after the first cluster,
// and how many this does not read (sent as they are).
//
//	ROXY_MKV_FILES=<file of paths> go test ./internal/mkvfonts -run LayoutsOfALibrary -v
func TestLayoutsOfALibrary(t *testing.T) {
	list := os.Getenv("ROXY_MKV_FILES")
	if list == "" {
		t.Skip("ROXY_MKV_FILES names a file listing .mkv paths")
	}
	paths, err := os.ReadFile(list)
	if err != nil {
		t.Fatal(err)
	}
	type row struct{ files, attached, late, refused int }
	rows := map[string]*row{}
	seenKind := map[string]bool{}
	var examples []string
	for _, p := range strings.Split(strings.TrimSpace(string(paths)), "\n") {
		f, err := os.Open(p)
		if err != nil {
			continue
		}
		fi, _ := f.Stat()
		app := muxingApp(f)
		a, findErr := Find(f, fi.Size())
		late := false
		for _, pt := range a.Patches {
			if len(pt.Data) > 4 && pt.Offset > firstCluster(f) {
				late = true
			}
		}
		attached := hasAttachments(f)
		f.Close()
		kind := fmt.Sprintf("%s attachments=%v late=%v", app, attached, late)
		if !seenKind[kind] && os.Getenv("ROXY_MKV_EXAMPLES") != "" {
			seenKind[kind] = true
			t.Logf("example %s: %s", kind, p)
		}
		r := rows[app]
		if r == nil {
			r = &row{}
			rows[app] = r
		}
		r.files++
		if attached {
			r.attached++
			if late {
				r.late++
			}
			if findErr != nil || a.Hidden == 0 {
				r.refused++
				examples = append(examples, p)
			}
		}
	}
	for app, r := range rows {
		t.Logf("%-40s files %5d, with attachments %5d, after the first cluster %4d, not read %3d", app, r.files, r.attached, r.late, r.refused)
	}
	for _, e := range examples {
		t.Logf("attachments not put apart: %s", e)
	}
}

// muxingApp is the Info element's MuxingApp, its version left off ("" when not found).
func muxingApp(r io.ReaderAt) string {
	info := level1(r, 0x1549A966)
	if info == nil {
		return "(no Info)"
	}
	for at := info[0]; at < info[1]; {
		id, a, err := readID(r, at)
		if err != nil {
			break
		}
		n, a, err := readSize(r, a)
		if err != nil || n < 0 || n > 4096 {
			break
		}
		if id == 0x4D80 {
			buf := make([]byte, n)
			r.ReadAt(buf, a)
			name := strings.TrimRight(string(buf), "\x00")
			if i := strings.IndexAny(name, " "); i > 0 {
				name = name[:i]
			}
			return name
		}
		at = a + n
	}
	return "(none)"
}

// level1 is where the data of the first top-level element with this ID lies, before the
// first cluster (nil: none).
func level1(r io.ReaderAt, want uint32) []int64 {
	_, at, err := readID(r, 0)
	if err != nil {
		return nil
	}
	n, at, _ := readSize(r, at)
	at += n
	if _, at, err = readID(r, at); err != nil {
		return nil
	}
	_, at, _ = readSize(r, at)
	for i := 0; i < maxLevel1; i++ {
		id, a, err := readID(r, at)
		if err != nil {
			return nil
		}
		n, a, err := readSize(r, a)
		if err != nil || n < 0 || id == idCluster {
			return nil
		}
		if id == want {
			return []int64{a, a + n}
		}
		at = a + n
	}
	return nil
}

func firstCluster(r io.ReaderAt) int64 {
	_, at, _ := readID(r, 0)
	n, at, _ := readSize(r, at)
	at += n
	_, at, _ = readID(r, at)
	_, at, _ = readSize(r, at)
	for i := 0; i < maxLevel1; i++ {
		id, a, err := readID(r, at)
		if err != nil {
			return 1 << 62
		}
		if id == idCluster {
			return at
		}
		n, a, err := readSize(r, a)
		if err != nil || n < 0 {
			return 1 << 62
		}
		at = a + n
	}
	return 1 << 62
}

// hasAttachments says whether a SeekHead or the head names attachments.
func hasAttachments(r io.ReaderAt) bool {
	if level1(r, idAttachments) != nil {
		return true
	}
	sh := level1(r, idSeekHead)
	if sh == nil {
		return false
	}
	buf := make([]byte, min(sh[1]-sh[0], 64<<10))
	r.ReadAt(buf, sh[0])
	return bytes.Contains(buf, []byte{0x19, 0x41, 0xA4, 0x69})
}

// Files served as a player meets them, to try players and probes on: /plain/<n> as they
// are and /apart/<n> with their fonts apart, with ranges, for ROXY_MKV_SERVE_FOR seconds.
//
//	ROXY_MKV_SERVE=<file of paths> ROXY_MKV_SERVE_ADDR=127.0.0.1:18333 ROXY_MKV_SERVE_FOR=900 go test ./internal/mkvfonts -run ServeFiles -v -timeout 0
func TestServeFiles(t *testing.T) {
	list := os.Getenv("ROXY_MKV_SERVE")
	if list == "" {
		t.Skip("ROXY_MKV_SERVE names a file listing .mkv paths")
	}
	raw, err := os.ReadFile(list)
	if err != nil {
		t.Fatal(err)
	}
	paths := strings.Split(strings.TrimSpace(string(raw)), "\n")
	mux := http.NewServeMux()
	for i, p := range paths {
		for _, apart := range []bool{false, true} {
			name := fmt.Sprintf("/plain/%d", i)
			if apart {
				name = fmt.Sprintf("/apart/%d", i)
			}
			p, apart := p, apart
			mux.HandleFunc(name, func(w http.ResponseWriter, r *http.Request) {
				f, err := os.Open(p)
				if err != nil {
					http.Error(w, err.Error(), 404)
					return
				}
				defer f.Close()
				fi, _ := f.Stat()
				var body io.ReadSeeker = f
				if apart {
					a, _ := Find(f, fi.Size())
					body = NewView(f, a)
				}
				http.ServeContent(w, r, "f.mkv", fi.ModTime(), body)
			})
		}
	}
	srv := &http.Server{Addr: os.Getenv("ROXY_MKV_SERVE_ADDR"), Handler: mux}
	go srv.ListenAndServe()
	secs, _ := strconv.Atoi(os.Getenv("ROXY_MKV_SERVE_FOR"))
	time.Sleep(time.Duration(max(secs, 1)) * time.Second)
	srv.Close()
}
