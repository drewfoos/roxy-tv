// Package mkvfonts serves a Matroska file as a player reads it in one pass: the same bytes,
// but for the few that make its attachments (the subtitles' fonts) a Void element, which a
// player steps over without reading, and its SeekHead entries for them, and for Tags that
// lie after the clusters, names of nothing.
//
// A third of the anime here carries more than 5 MB of fonts ahead of its first frame, one
// in ten more than 19 MB, the largest 54 MB (2026-12-17). A player reads all of it before
// the first picture at every start, over the network. The app keeps the fonts apart (by
// their content, once for every file that carries them), hands them to its player as a
// folder, and opens the file this way.
//
// And 1,975 of the 2,392 Matroska files here (2026-12-19) have mkvmerge's statistics Tags
// after their last cluster, named in the SeekHead at the start. A player reads at the open
// every element the SeekHead names but the Cues, which it puts off until a seek: so it
// went to the end of the file and back before the first picture, two connections more over
// the network (0.67 -> 0.46 s to the first picture on a link of 40 Mbit/s and 50 ms). The
// Tags hold nothing a player of Roxy's shows (the tracks' names and languages are in
// Tracks); they stay where they are, and only the SeekHead stops naming them. What a
// player must read there stays named: Chapters, a second SeekHead, the Cues.
package mkvfonts

import (
	"bytes"
	"crypto/sha256"
	"encoding/binary"
	"encoding/hex"
	"errors"
	"io"
	"sort"
)

// The Matroska element IDs this reads (with their length markers, as they are written).
const (
	idEBML        = 0x1A45DFA3
	idSegment     = 0x18538067
	idSeekHead    = 0x114D9B74
	idSeek        = 0x4DBB
	idSeekID      = 0x53AB
	idSeekPos     = 0x53AC
	idAttachments = 0x1941A469
	idTags        = 0x1254C367
	idCluster     = 0x1F43B675
	idVoid        = 0xEC
)

// A Patch is bytes written over the file's at Offset; Was is what the file holds there.
type Patch struct {
	Offset int64
	Data   []byte
	Was    []byte
}

// Apart holds the patches that make a file the view a player is given: how many bytes of
// attachments they hide (Hidden) and how many SeekHead entries for Tags after the clusters
// they name nothing (Tags). No patches: the file has neither, or is not one this reads,
// and is sent as it is.
type Apart struct {
	Patches []Patch
	Hidden  int64
	Tags    int
}

// maxLevel1 is how many top-level elements are looked at before the first cluster: a
// Matroska header holds a handful.
const maxLevel1 = 256

// maxSeekHead and maxSeeks bound a SeekHead: a real one is a few hundred bytes naming a
// dozen elements. One that says it is longer is not read (the file is sent as it is): read
// an element at a time, a SeekHead of megabytes of empty elements was millions of reads.
const (
	maxSeekHead = 64 << 10
	maxSeeks    = 1024
)

// errNotMatroska: not a file this reads; it is then served as it is.
var errNotMatroska = errors.New("not a Matroska file this reads")

// Find reads the head of a Matroska file (and its SeekHeads) for its attachments and for
// Tags named after its clusters. It reads a few kilobytes: element headers and the
// SeekHeads, never an attachment.
func Find(r io.ReaderAt, size int64) (Apart, error) {
	var out Apart
	id, at, err := readID(r, 0)
	if err != nil || id != idEBML {
		return out, errNotMatroska
	}
	n, at, err := readSize(r, at)
	if err != nil || n < 0 {
		return out, errNotMatroska
	}
	at += n
	id, at, err = readID(r, at)
	if err != nil || id != idSegment {
		return out, errNotMatroska
	}
	if _, at, err = readSize(r, at); err != nil {
		return out, errNotMatroska
	}
	segment := at
	attachments := map[int64]bool{}
	var named []seekEntry     // what the SeekHeads name, of the kinds this hides
	firstCluster := int64(-1) // where the clusters begin (-1: the walk did not come to one)
	for i := 0; i < maxLevel1 && at < size; i++ {
		start := at
		id, a, err := readID(r, at)
		if err != nil {
			break
		}
		n, a, err := readSize(r, a)
		if err != nil {
			break
		}
		if id == idCluster {
			firstCluster = start
		}
		if id == idCluster || n < 0 {
			break // the header ends at the first cluster (or anything of unknown size)
		}
		switch id {
		case idSeekHead:
			if n > maxSeekHead {
				return Apart{}, errNotMatroska
			}
			found, err := seekHead(r, a, a+n, segment)
			if err != nil {
				return Apart{}, err
			}
			named = append(named, found...)
		case idAttachments:
			attachments[start] = true
		}
		at = a + n
	}
	// Attachments the SeekHeads name that lie after the first cluster: hidden too. A
	// position outside the segment (or past what a number holds) names nothing.
	// there says whether the element at pos, inside the segment and the file, is a want.
	there := func(pos int64, want uint32) bool {
		if pos < segment || pos >= size {
			return false
		}
		id, _, err := readID(r, pos)
		return err == nil && id == want
	}
	var fontNames []Patch
	tagNames := map[int64]bool{} // where the patches for Tags go
	for _, e := range named {
		unnamed := Patch{Offset: e.idAt, Data: make([]byte, 4)}
		switch e.id {
		case idAttachments:
			fontNames = append(fontNames, unnamed)
			if !attachments[e.pos] && there(e.pos, idAttachments) {
				attachments[e.pos] = true
			}
		case idTags:
			// Only Tags that are there, after the clusters: Tags in the head cost a player no
			// seek, and an entry that points at something else is left as the file has it.
			if firstCluster >= 0 && e.pos > firstCluster && !tagNames[e.idAt] && there(e.pos, idTags) {
				tagNames[e.idAt] = true
				out.Patches = append(out.Patches, unnamed)
			}
		}
	}
	var voids []span
	for pos := range attachments {
		p, hidden, err := asVoid(r, pos, size)
		if err != nil {
			return Apart{}, err
		}
		out.Patches = append(out.Patches, p)
		voids = append(voids, span{pos, pos + (p.Offset - pos) + int64(len(p.Data)) + hidden, hidden})
	}
	// Attachments that say they begin inside other attachments (no real file has any) go
	// with the Void that covers those: settled leaves their patch out, and what they hold is
	// counted once.
	for _, v := range voids {
		if !within(v.from, voids) {
			out.Hidden += v.hides
		}
	}
	if out.Hidden > 0 {
		// With nothing put apart, the entries for attachments stay as they are: named
		// nothing alone, they change nothing worth having.
		out.Patches = append(out.Patches, fontNames...)
	}
	if len(out.Patches) == 0 {
		return Apart{}, nil
	}
	out, err = settled(out, voids)
	if err != nil {
		return Apart{}, err
	}
	for _, p := range out.Patches {
		if tagNames[p.Offset] {
			out.Tags++ // counted here: an entry inside a Void was left out with it
		}
	}
	return withWas(r, out)
}

// span is an element made a Void: where it begins and ends, and the bytes of attachments in it.
type span struct{ from, to, hides int64 }

// within says whether pos lies inside one of the spans, past its first byte.
func within(pos int64, in []span) bool {
	for _, v := range in {
		if pos > v.from && pos < v.to {
			return true
		}
	}
	return false
}

// settled leaves out a SeekHead patch that lies inside a Void (it is skipped whole anyway)
// and refuses patches that overlap otherwise: two elements of one file never do, so such
// a file is not one this reads.
func settled(a Apart, voids []span) (Apart, error) {
	var kept []Patch
	for _, p := range a.Patches {
		if !within(p.Offset, voids) {
			kept = append(kept, p)
		}
	}
	sort.Slice(kept, func(i, j int) bool { return kept[i].Offset < kept[j].Offset })
	for i := 1; i < len(kept); i++ {
		if kept[i].Offset < kept[i-1].Offset+int64(len(kept[i-1].Data)) {
			return Apart{}, errNotMatroska
		}
	}
	a.Patches = kept
	return a, nil
}

// withWas records what the file holds where each patch goes (see Holds).
func withWas(r io.ReaderAt, a Apart) (Apart, error) {
	for i := range a.Patches {
		was := make([]byte, len(a.Patches[i].Data))
		if _, err := r.ReadAt(was, a.Patches[i].Offset); err != nil {
			return Apart{}, errNotMatroska
		}
		a.Patches[i].Was = was
	}
	return a, nil
}

// Holds says whether the file still holds, where each patch goes, what it held when the
// patches were found: a file put in its place with the same size and time is another file.
func (a Apart) Holds(r io.ReaderAt) bool {
	for _, p := range a.Patches {
		got := make([]byte, len(p.Was))
		if _, err := r.ReadAt(got, p.Offset); err != nil || !bytes.Equal(got, p.Was) {
			return false
		}
	}
	return true
}

// Name names the view these patches make of a file: the same patches, the same name. It
// goes into the ETag of what is served, so bytes a client kept of a view that hid less (a
// server from before the Tags were named nothing) are never joined to this one's.
func (a Apart) Name() string {
	h := sha256.New()
	var n [16]byte
	for _, p := range a.Patches {
		binary.BigEndian.PutUint64(n[:8], uint64(p.Offset))
		binary.BigEndian.PutUint64(n[8:], uint64(len(p.Data)))
		h.Write(n[:])
		h.Write(p.Data)
	}
	return hex.EncodeToString(h.Sum(nil)[:4])
}

// A seekEntry is a SeekHead's entry for attachments or Tags: what it names, where its
// SeekID's four bytes are (zeroed, they are a name of nothing, which a player passes
// over), and where in the file it points (-1: nowhere a number holds).
type seekEntry struct {
	id   uint32
	idAt int64
	pos  int64
}

// seekHead reads a SeekHead's entries for the kinds of element this hides.
func seekHead(r io.ReaderAt, at, end, segment int64) ([]seekEntry, error) {
	var found []seekEntry
	for seeks := 0; at < end; seeks++ {
		if seeks == maxSeeks {
			return nil, errNotMatroska
		}
		id, a, err := readID(r, at)
		if err != nil {
			return nil, errNotMatroska
		}
		n, a, err := readSize(r, a)
		if err != nil || n < 0 {
			return nil, errNotMatroska
		}
		if id == idSeek {
			var seekID []byte
			var idAt int64
			pos := int64(-1)
			for c := a; c < a+n; {
				cid, ca, err := readID(r, c)
				if err != nil {
					return nil, errNotMatroska
				}
				cn, ca, err := readSize(r, ca)
				if err != nil || cn < 0 || cn > 8 {
					return nil, errNotMatroska
				}
				buf := make([]byte, cn)
				if _, err := r.ReadAt(buf, ca); err != nil {
					return nil, errNotMatroska
				}
				switch cid {
				case idSeekID:
					seekID, idAt = buf, ca
				case idSeekPos:
					var v uint64
					for _, b := range buf {
						v = v<<8 | uint64(b)
					}
					if v < 1<<62 {
						pos = int64(v)
					}
				}
				c = ca + cn
			}
			if len(seekID) == 4 {
				if what := binary.BigEndian.Uint32(seekID); what == idAttachments || what == idTags {
					e := seekEntry{id: what, idAt: idAt, pos: -1}
					if pos >= 0 && pos < 1<<62-segment {
						e.pos = segment + pos
					}
					found = append(found, e)
				}
			}
		}
		at = a + n
	}
	return found, nil
}

// asVoid is the patch that makes the element at pos (attachments) a Void element of the
// same length: its ID and size become the Void's ID and a size that covers the rest. An
// element that says it runs past the end of the file is not one this reads.
func asVoid(r io.ReaderAt, pos, size int64) (Patch, int64, error) {
	_, a, err := readID(r, pos)
	if err != nil {
		return Patch{}, 0, errNotMatroska
	}
	n, data, err := readSize(r, a)
	if err != nil || n < 0 || n > size-data {
		return Patch{}, 0, errNotMatroska
	}
	head := data - pos       // the attachments' ID and size
	total := head + n        // the whole element, which the Void covers
	k := min(int(head-1), 8) // the Void's size takes the rest of the head, 8 bytes at most
	if k < 1 {
		return Patch{}, 0, errNotMatroska
	}
	voidSize := total - 1 - int64(k)
	if voidSize < 0 || voidSize >= int64(1)<<(7*k)-1 {
		return Patch{}, 0, errNotMatroska
	}
	b := make([]byte, 1+k)
	b[0] = idVoid
	v := voidSize
	for i := k; i >= 1; i-- {
		b[i] = byte(v)
		v >>= 8
	}
	b[1] |= 0x80 >> (k - 1) // the length marker
	return Patch{Offset: pos, Data: b}, n, nil
}

// readID reads an element ID (1-4 bytes, its length marker kept) at off.
func readID(r io.ReaderAt, off int64) (uint32, int64, error) {
	var first [1]byte
	if _, err := r.ReadAt(first[:], off); err != nil {
		return 0, 0, err
	}
	l := 1
	for mask := byte(0x80); l <= 4 && first[0]&mask == 0; mask >>= 1 {
		l++
	}
	if l > 4 {
		return 0, 0, errNotMatroska
	}
	buf := make([]byte, l)
	if _, err := r.ReadAt(buf, off); err != nil {
		return 0, 0, err
	}
	var v uint32
	for _, b := range buf {
		v = v<<8 | uint32(b)
	}
	return v, off + int64(l), nil
}

// readSize reads an element's size (a variable-length number of 1-8 bytes) at off; -1 for
// "unknown" (every value bit set).
func readSize(r io.ReaderAt, off int64) (int64, int64, error) {
	var first [1]byte
	if _, err := r.ReadAt(first[:], off); err != nil {
		return 0, 0, err
	}
	l := 1
	mask := byte(0x80)
	for l <= 8 && first[0]&mask == 0 {
		mask >>= 1
		l++
	}
	if l > 8 {
		return 0, 0, errNotMatroska
	}
	buf := make([]byte, l)
	if _, err := r.ReadAt(buf, off); err != nil {
		return 0, 0, err
	}
	v := int64(buf[0] & (mask - 1))
	all := v == int64(mask-1)
	for _, b := range buf[1:] {
		v = v<<8 | int64(b)
		all = all && b == 0xFF
	}
	if all {
		return -1, off + int64(l), nil
	}
	return v, off + int64(l), nil
}

// View is a file read with patches written over it: what is served.
type View struct {
	f       io.ReadSeeker
	patches []Patch
	pos     int64
}

// NewView reads f with the patches over it (f at its start).
func NewView(f io.ReadSeeker, a Apart) *View { return &View{f: f, patches: a.Patches} }

// Read reads the file and writes the patches over what was read.
func (v *View) Read(p []byte) (int, error) {
	n, err := v.f.Read(p)
	if n > 0 {
		from, to := v.pos, v.pos+int64(n)
		for _, pt := range v.patches {
			ps, pe := pt.Offset, pt.Offset+int64(len(pt.Data))
			if pe <= from || ps >= to {
				continue
			}
			lo, hi := max(ps, from), min(pe, to)
			copy(p[lo-from:hi-from], pt.Data[lo-ps:hi-ps])
		}
		v.pos = to
	}
	return n, err
}

// Seek moves the file and the view together.
func (v *View) Seek(offset int64, whence int) (int64, error) {
	pos, err := v.f.Seek(offset, whence)
	if err == nil {
		v.pos = pos
	}
	return pos, err
}
