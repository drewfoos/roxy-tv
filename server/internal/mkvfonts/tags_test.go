package mkvfonts

import (
	"bytes"
	"encoding/binary"
	"testing"
)

// mkvmerge writes a file's statistics Tags after its last cluster and names them in the
// SeekHead at its start. A player reads at the open every element the SeekHead names
// (mpv and FFmpeg put off only the Cues), so it goes to the end of the file and back
// before the first picture: over the network, two connections more. 1,975 of the 2,392
// Matroska files here are laid out so (2026-12-19). The view names the trailing Tags
// nothing in the SeekHead: nobody is sent to them, and the Tags themselves stay.

var (
	eCues     = []byte{0x1C, 0x53, 0xBB, 0x6B}
	eTags     = []byte{0x12, 0x54, 0xC3, 0x67}
	eChapters = []byte{0x10, 0x43, 0xA7, 0x70}
)

// part is a top-level element of a made-up file: its ID, its data, and whether the
// SeekHead at the start names it.
type part struct {
	id    []byte
	data  []byte
	named bool
}

// laid is a Matroska file of these parts in order after a SeekHead that names the named
// ones; and, for each part, where it begins in the file and (for a named one) where its
// SeekID's four bytes are.
func laid(parts ...part) (file []byte, at []int, seekIDAt []int) {
	entry := func(id []byte, pos int) []byte {
		p := make([]byte, 4)
		binary.BigEndian.PutUint32(p, uint32(pos))
		return element(eSeek, append(element(eSeekID, id, false), element(eSeekPos, p, false)...), false)
	}
	head := func(pos []int) []byte {
		var entries []byte
		for i, p := range parts {
			if p.named {
				entries = append(entries, entry(p.id, pos[i])...)
			}
		}
		return element(eSeekHd, entries, false)
	}
	// The SeekHead's length does not depend on the positions it holds (4 bytes each).
	pos := make([]int, len(parts))
	at0 := len(head(pos))
	var body []byte
	for i, p := range parts {
		pos[i] = at0 + len(body)
		body = append(body, element(p.id, p.data, true)...)
	}
	sh := head(pos)
	ebml := element(eEBML, []byte{0x42, 0x86, 0x81, 0x01}, false)
	file = append(ebml, element(eSegment, append(sh, body...), true)...)
	segStart := len(ebml) + 4 + 8
	at = make([]int, len(parts))
	seekIDAt = make([]int, len(parts))
	for i, p := range parts {
		at[i] = segStart + pos[i]
		seekIDAt[i] = -1
		if p.named {
			// SeekID: 53 AB, size 84, the four bytes of the ID, then 53 AC 84 and the position.
			want := append(append([]byte{0x53, 0xAB, 0x84}, p.id...), 0x53, 0xAC, 0x84, 0, 0, 0, 0)
			binary.BigEndian.PutUint32(want[len(want)-4:], uint32(pos[i]))
			seekIDAt[i] = bytes.Index(file, want) + 3
		}
	}
	return file, at, seekIDAt
}

// mkvmergeLaid is a file as mkvmerge lays it out: fonts ahead of the clusters, Cues and the
// statistics Tags after them.
func mkvmergeLaid() []byte {
	file, _, _ := laid(
		part{eInfo, []byte("info"), true},
		part{eTracks, []byte("tracks"), true},
		part{eAttach, element([]byte{0x61, 0xA7}, bytes.Repeat([]byte{0xAB}, 300), true), true},
		part{eCluster, []byte("frames"), false},
		part{eCues, []byte("cues"), true},
		part{eTags, []byte("statistics"), true},
	)
	return file
}

func found(t *testing.T, file []byte) Apart {
	t.Helper()
	a, err := Find(bytes.NewReader(file), int64(len(file)))
	if err != nil {
		t.Fatal(err)
	}
	return a
}

// changedAt is every place the view differs from the file.
func changedAt(file, view []byte) []int {
	var out []int
	for i := range file {
		if file[i] != view[i] {
			out = append(out, i)
		}
	}
	return out
}

func TestTrailingTagsAreHiddenFromPlayers(t *testing.T) {
	// mkvmerge's layout: Info and Tracks ahead of the clusters, Cues and Tags after them.
	file, _, ids := laid(
		part{eInfo, []byte("info"), true},
		part{eTracks, []byte("tracks"), true},
		part{eCluster, []byte("frames"), false},
		part{eCues, []byte("cues"), true},
		part{eTags, []byte("statistics"), true},
	)
	a := found(t, file)
	if a.Hidden != 0 || a.Tags != 1 || len(a.Patches) != 1 {
		t.Fatalf("a file with no fonts and trailing Tags: %+v, want one patch (the Tags' name) and nothing hidden", a)
	}
	v := viewOf(t, file, a)
	want := []int{ids[4], ids[4] + 1, ids[4] + 2, ids[4] + 3}
	if got := changedAt(file, v); len(got) != 4 || got[0] != want[0] || got[3] != want[3] {
		t.Fatalf("the view differs from the file at %v, want only the Tags' SeekID at %v", got, want)
	}
	if !bytes.Equal(v[ids[4]:ids[4]+4], []byte{0, 0, 0, 0}) {
		t.Errorf("the SeekHead still names the Tags: % x", v[ids[4]:ids[4]+4])
	}
	// The Cues' entry is as it was (a player reads them when it first seeks), and so are
	// the Tags themselves.
	if !bytes.Equal(v[ids[3]:ids[3]+4], eCues) {
		t.Errorf("the SeekHead's entry for the Cues changed: % x", v[ids[3]:ids[3]+4])
	}
	if !bytes.Contains(v, append(append([]byte{}, eTags...), 0x01)) {
		t.Errorf("the Tags element is gone from the view")
	}
	// The patches are held to the file they were found in.
	if !a.Holds(bytes.NewReader(file)) {
		t.Errorf("the file no longer holds what its patches were found over")
	}
	other := append([]byte(nil), file...)
	other[ids[4]+1] ^= 0xFF
	if a.Holds(bytes.NewReader(other)) {
		t.Errorf("another file's bytes under the patch count as this file's")
	}
}

func TestTagsAheadOfTheClustersAreLeftNamed(t *testing.T) {
	// FFmpeg's layout: the Tags ahead of the first cluster. Reading them costs no seek.
	file, _, _ := laid(
		part{eInfo, []byte("info"), true},
		part{eTags, []byte("tags"), true},
		part{eTracks, []byte("tracks"), true},
		part{eCluster, []byte("frames"), false},
		part{eCues, []byte("cues"), true},
	)
	if a := found(t, file); len(a.Patches) != 0 || a.Tags != 0 {
		t.Errorf("Tags ahead of the first cluster: %+v, want the file as it is", a)
	}
}

func TestWhatAPlayerMustStillReadAtTheEndIsLeftNamed(t *testing.T) {
	// Chapters after the clusters (53 files here) and a second SeekHead there (20 files):
	// a player needs both, so their entries stay; the Tags beside them are still hidden.
	file, _, ids := laid(
		part{eInfo, []byte("info"), true},
		part{eTracks, []byte("tracks"), true},
		part{eCluster, []byte("frames"), false},
		part{eCues, []byte("cues"), true},
		part{eChapters, []byte("chapters"), true},
		part{eSeekHd, []byte{}, true},
		part{eTags, []byte("statistics"), true},
	)
	a := found(t, file)
	v := viewOf(t, file, a)
	if a.Tags != 1 || len(a.Patches) != 1 {
		t.Fatalf("%+v, want the Tags' entry alone", a)
	}
	for i, name := range map[int]string{3: "Cues", 4: "Chapters", 5: "the second SeekHead"} {
		if !bytes.Equal(v[ids[i]:ids[i]+4], file[ids[i]:ids[i]+4]) {
			t.Errorf("the entry for %s changed", name)
		}
	}
}

func TestFontsAndTrailingTagsAreBothHidden(t *testing.T) {
	font := element([]byte{0x61, 0xA7}, bytes.Repeat([]byte{0xAB}, 5000), true)
	file, at, ids := laid(
		part{eInfo, []byte("info"), true},
		part{eTracks, []byte("tracks"), true},
		part{eAttach, font, true},
		part{eCluster, []byte("frames"), false},
		part{eCues, []byte("cues"), true},
		part{eTags, []byte("statistics"), true},
	)
	a := found(t, file)
	if a.Hidden < 5000 || a.Tags != 1 || len(a.Patches) != 3 {
		t.Fatalf("%+v, want the fonts a Void and both entries named nothing", a)
	}
	v := viewOf(t, file, a)
	if v[at[2]] != idVoid {
		t.Errorf("the attachments' place begins with %#x, not a Void", v[at[2]])
	}
	for _, i := range []int{2, 5} {
		if !bytes.Equal(v[ids[i]:ids[i]+4], []byte{0, 0, 0, 0}) {
			t.Errorf("entry %d is still named: % x", i, v[ids[i]:ids[i]+4])
		}
	}
	if !a.Holds(bytes.NewReader(file)) {
		t.Errorf("the file no longer holds what its patches were found over")
	}
}

// Fonts after the first cluster (57 files here) with the Tags behind them: the fonts a
// Void, both entries named nothing, and only the Cues left for a player to put off.
func TestFontsAndTagsAfterTheClusters(t *testing.T) {
	font := element([]byte{0x61, 0xA7}, bytes.Repeat([]byte{0xAB}, 3000), true)
	file, at, ids := laid(
		part{eInfo, []byte("info"), true},
		part{eTracks, []byte("tracks"), true},
		part{eCluster, []byte("frames"), false},
		part{eCues, []byte("cues"), true},
		part{eAttach, font, true},
		part{eTags, []byte("statistics"), true},
	)
	a := found(t, file)
	v := viewOf(t, file, a)
	if a.Hidden < 3000 || a.Tags != 1 || v[at[4]] != idVoid {
		t.Fatalf("%+v, the attachments' place begins with %#x", a, v[at[4]])
	}
	if !bytes.Equal(v[ids[3]:ids[3]+4], eCues) || !bytes.Equal(v[ids[5]:ids[5]+4], []byte{0, 0, 0, 0}) {
		t.Errorf("Cues % x, Tags % x", v[ids[3]:ids[3]+4], v[ids[5]:ids[5]+4])
	}
}

// An entry for Tags that points nowhere a Tags element can be (past the end of the file,
// before the segment's own data, at the first cluster or before it) is left as it is: only
// what sends a player past the clusters is worth a patch, and a file is never patched on a
// guess. A file with no cluster where the walk ends has no "after the clusters".
func TestATagsEntryThatPointsNowhereIsLeftAlone(t *testing.T) {
	file, _, ids := laid(
		part{eInfo, []byte("info"), true},
		part{eTracks, []byte("tracks"), true},
		part{eCluster, []byte("frames"), false},
		part{eCues, []byte("cues"), true},
		part{eTags, []byte("statistics"), true},
	)
	posAt := ids[4] + 4 + 3 // the entry's SeekPosition: 53 AC 84, then four bytes
	for _, pos := range []uint32{0xFFFFFFF0, uint32(len(file)), 0} {
		f := append([]byte(nil), file...)
		binary.BigEndian.PutUint32(f[posAt:posAt+4], pos)
		if a, _ := Find(bytes.NewReader(f), int64(len(f))); len(a.Patches) != 0 {
			t.Errorf("a Tags entry at %#x: %+v, want no patch", pos, a)
		}
	}
	noCluster, _, _ := laid(
		part{eInfo, []byte("info"), true},
		part{eTracks, []byte("tracks"), true},
		part{eTags, []byte("statistics"), true},
	)
	if a, _ := Find(bytes.NewReader(noCluster), int64(len(noCluster))); len(a.Patches) != 0 {
		t.Errorf("a file with no cluster: %+v, want no patch", a)
	}
}

// A SeekHead that names attachments the file does not hold (and trailing Tags): the entry
// for the attachments is left as it was, as before; the Tags' entry is named nothing.
func TestAnEntryForFontsThatAreNotThereIsLeftAlone(t *testing.T) {
	file, _, ids := laid(
		part{eInfo, []byte("info"), true},
		part{eTracks, []byte("tracks"), true},
		part{eCluster, []byte("frames"), false},
		part{eTags, []byte("statistics"), true},
	)
	// The Tracks' entry renamed to attachments: it points at Tracks, which are not attachments.
	copy(file[ids[1]:], eAttach)
	a := found(t, file)
	if a.Hidden != 0 || a.Tags != 1 || len(a.Patches) != 1 || a.Patches[0].Offset != int64(ids[3]) {
		t.Errorf("%+v, want the Tags' entry alone at %d", a, ids[3])
	}
}
