package probe

import (
	"bytes"
	"encoding/binary"
	"testing"
)

func box(name string, size uint32, body []byte) []byte {
	b := binary.BigEndian.AppendUint32(nil, size)
	return append(append(b, name...), body...)
}

// An MP4 whose last box says it is longer than what is left of the file is cut; one whose
// boxes end with the file, or whose last box runs "to the end" (size 0), is whole.
func TestAnMP4CutShortIsTold(t *testing.T) {
	ftyp := box("ftyp", 16, []byte("isom\x00\x00\x02\x00"))
	moov := box("moov", 16, make([]byte, 8))
	whole := bytes.Join([][]byte{ftyp, moov, box("mdat", 108, make([]byte, 100))}, nil)
	if _, cut := mp4Cut(bytes.NewReader(whole), int64(len(whole))); cut {
		t.Error("a whole MP4 was taken for one cut short")
	}
	short := whole[:len(whole)-40]
	end, cut := mp4Cut(bytes.NewReader(short), int64(len(short)))
	if !cut || end != int64(len(whole)) {
		t.Errorf("an MP4 cut by 40 bytes: cut %v, would end at %d (want %d)", cut, end, len(whole))
	}
	open := bytes.Join([][]byte{ftyp, moov, box("mdat", 0, make([]byte, 30))}, nil)
	if _, cut := mp4Cut(bytes.NewReader(open), int64(len(open))); cut {
		t.Error("an mdat that runs to the end was taken for one cut short")
	}
}

// What a file holds is read however it is made: nothing panics, and a length is never
// below nothing.
func FuzzCutFile(f *testing.F) {
	f.Add([]byte("\x1a\x45\xdf\xa3\x84B\x82\x84\x18\x53\x80\x67\x88\x1f\x43\xb6\x75\x88\xe7\x81\x05\xa3\x84\x81\x00\x10\x80"))
	f.Add(box("ftyp", 16, []byte("isom\x00\x00\x02\x00")))
	f.Fuzz(func(t *testing.T, b []byte) {
		if _, ms := matroskaCut(bytes.NewReader(b), int64(len(b))); ms < 0 {
			t.Fatalf("plays %d ms", ms)
		}
		mp4Cut(bytes.NewReader(b), int64(len(b)))
	})
}
