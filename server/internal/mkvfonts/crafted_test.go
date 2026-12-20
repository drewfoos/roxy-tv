package mkvfonts

import (
	"bytes"
	"encoding/binary"
	"io"
	"sort"
	"sync/atomic"
	"testing"
)

// Files made to mislead the reader: it reads the head of every Matroska file a client asks
// for apart, and a library's files come from anywhere. Whatever the bytes, it ends after a
// bounded number of reads, never panics, and changes nothing outside the file or twice.

// countingReader counts the reads made of a file.
type countingReader struct {
	r     io.ReaderAt
	reads atomic.Int64
}

func (c *countingReader) ReadAt(p []byte, off int64) (int, error) {
	c.reads.Add(1)
	return c.r.ReadAt(p, off)
}

// maxReads is what reading a head may take, at most: a real one takes a few dozen.
const maxReads = 20_000

// A SeekHead that says it is megabytes long, of nothing but two-byte elements: read one
// element at a time, it was millions of reads for one request.
func TestASeekHeadOfMegabytesIsNotWalked(t *testing.T) {
	filler := bytes.Repeat([]byte{0xEC, 0x80}, 2<<20) // two million empty Voids
	head := element(eSeekHd, filler, true)
	attach := element(eAttach, element([]byte{0x61, 0xA7}, bytes.Repeat([]byte{1}, 3000), true), true)
	body := append(append(append([]byte{}, head...), attach...), element(eCluster, []byte("f"), false)...)
	file := append(element(eEBML, []byte{0x42, 0x86, 0x81, 0x01}, false), element(eSegment, body, true)...)
	c := &countingReader{r: bytes.NewReader(file)}
	Find(c, int64(len(file)))
	if n := c.reads.Load(); n > maxReads {
		t.Errorf("%d reads of one head", n)
	}
}

// Attachments that say they run past the end of the file: a file this does not read (it is
// sent as it is), not a Void that a player would skip past the file's end.
func TestAttachmentsPastTheEndAreLeftAlone(t *testing.T) {
	file, attachAt, _, _ := sample(4000, true)
	// The attachments' 8-byte size (after their 4-byte ID), made larger than the file.
	binary.BigEndian.PutUint64(file[attachAt+4:attachAt+12], uint64(len(file)*4))
	file[attachAt+4] = 0x01
	a, _ := Find(bytes.NewReader(file), int64(len(file)))
	if len(a.Patches) != 0 {
		t.Errorf("attachments past the end were made a Void: %+v", a)
	}
}

// A SeekHead entry for attachments that points outside the file (or past what a number
// holds): nothing is read there, and the file's real attachments still are.
func TestASeekPositionOutsideTheFileIsPassedOver(t *testing.T) {
	file, _, seekIDAt, _ := sample(4000, false)
	want, _ := Find(bytes.NewReader(file), int64(len(file)))
	// The entry's SeekPosition follows its SeekID: ID 53 AC, size 84, four bytes of position.
	posAt := seekIDAt + 4 + 3
	for _, pos := range []uint32{0xFFFFFFFF, 0x7FFFFFF0} {
		binary.BigEndian.PutUint32(file[posAt:posAt+4], pos)
		a, err := Find(bytes.NewReader(file), int64(len(file)))
		if err != nil || a.Hidden != want.Hidden || len(a.Patches) != len(want.Patches) {
			t.Errorf("position %#x: %+v %v, want %+v", pos, a, err, want)
		}
	}
}

// Whatever the bytes: no panic, a bounded number of reads, and patches inside the file
// that do not overlap.
func FuzzFind(f *testing.F) {
	for _, long := range []bool{false, true} {
		file, _, _, _ := sample(300, long)
		f.Add(file)
	}
	f.Add(mkvmergeLaid())
	f.Add([]byte{0x1A, 0x45, 0xDF, 0xA3, 0x80, 0x18, 0x53, 0x80, 0x67, 0xFF})
	f.Add([]byte{})
	f.Fuzz(func(t *testing.T, file []byte) {
		c := &countingReader{r: bytes.NewReader(file)}
		a, _ := Find(c, int64(len(file)))
		if n := c.reads.Load(); n > maxReads {
			t.Fatalf("%d reads", n)
		}
		if a.Tags < 0 || a.Tags > len(a.Patches) {
			t.Fatalf("%d entries for Tags among %d patches", a.Tags, len(a.Patches))
		}
		if len(a.Patches) > 0 && !a.Holds(bytes.NewReader(file)) {
			t.Fatalf("the file does not hold what its own patches were found over")
		}
		ps := append([]Patch(nil), a.Patches...)
		sort.Slice(ps, func(i, j int) bool { return ps[i].Offset < ps[j].Offset })
		end := int64(0)
		for _, p := range ps {
			if p.Offset < end || p.Offset < 0 || p.Offset+int64(len(p.Data)) > int64(len(file)) {
				t.Fatalf("patch at %d (+%d) in a file of %d, after one ending at %d", p.Offset, len(p.Data), len(file), end)
			}
			end = p.Offset + int64(len(p.Data))
		}
		if a.Hidden > int64(len(file)) {
			t.Fatalf("hides %d bytes of %d", a.Hidden, len(file))
		}
	})
}
