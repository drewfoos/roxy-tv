package music

import (
	"errors"
	"io"
	"math/bits"
	"sync"
)

// An MP3 with a seek table of its own, for the app's player.
//
// An MP3 has no timestamps. A player that is asked for a place in one finds a byte to read
// from by the table in its first frame (the Xing header: a hundred entries, each a place in
// 1/256ths of the file) and then names the frame it lands on by that same table read
// backwards, taking the bitrate as even inside each hundredth. In a file of varying
// bitrate it is not even, and the time the player names is not the frame's: measured with
// the app's own player (Media3 1.11.1) on 30 of the library's MP3s, a seek landed a median
// 0.3 s and up to 1.8 s from where the player said it was, and synced lyrics ran early or
// late for the rest of the song (six-area audit M1; 468 of the library's 694 MP3s).
//
// The same player prefers an ID3 MLLT frame to the Xing table ("metadata takes priority
// as it can provide greater precision"): a list of references, each the bytes and the
// milliseconds from the one before. With a reference at every frame, a seek lands on a
// frame whose place is in the list and whose time is exact (to the millisecond). The file
// itself is left as it is: the app is sent a view of it, a small ID3 tag holding that
// frame in front of the file's own bytes (the player reads the first tag of the file and
// steps over the next, the file's own). Only the app asks for it (?seek=frames); a player
// that reads the whole song first (the web's) has exact times anyway.

// mp3SyncBytes is how far a frame header is looked for, at the file's start or after a
// frame that was not one: the player's own bound (Mp3Extractor.MAX_SEARCH_BYTES).
const mp3SyncBytes = 128 * 1024

// mp3MaxFrames bounds the walk: a day of 48 kHz audio at 1152 samples a frame.
const mp3MaxFrames = 24 * 3600 * 48000 / 1152

// ErrNoMP3Frames: the file is not one an MLLT seek table can be made for (no run of MPEG
// audio frames found the way the player finds them, or one too odd for the table).
var ErrNoMP3Frames = errors.New("music: no seek table for this file")

// mp3Header is a frame header's facts, as the player reads them (MpegAudioUtil).
type mp3Header struct {
	size, samples, rate int
	mono, mpeg1         bool
}

var (
	mp3RatesV1   = [3]int{44100, 48000, 32000}
	mp3BitrateV1 = [3][14]int{
		{32, 64, 96, 128, 160, 192, 224, 256, 288, 320, 352, 384, 416, 448}, // layer I
		{32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384},    // layer II
		{32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320},     // layer III
	}
	mp3BitrateV2L1 = [14]int{32, 48, 56, 64, 80, 96, 112, 128, 144, 160, 176, 192, 224, 256}
	mp3BitrateV2   = [14]int{8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160}
)

// parseMP3Header reads a 4-byte frame header; ok false for anything the player would not
// take as one (no sync, reserved version or layer, free or bad bitrate, bad rate).
func parseMP3Header(h uint32) (mp3Header, bool) {
	if h&0xFFE00000 != 0xFFE00000 {
		return mp3Header{}, false
	}
	version := (h >> 19) & 3 // 3: MPEG-1, 2: MPEG-2, 0: MPEG-2.5
	layer := (h >> 17) & 3   // 3: I, 2: II, 1: III
	bitrateIndex := (h >> 12) & 15
	rateIndex := (h >> 10) & 3
	if version == 1 || layer == 0 || bitrateIndex == 0 || bitrateIndex == 15 || rateIndex == 3 {
		return mp3Header{}, false
	}
	rate := mp3RatesV1[rateIndex]
	switch version {
	case 2:
		rate /= 2
	case 0:
		rate /= 4
	}
	padding := int((h >> 9) & 1)
	hd := mp3Header{rate: rate, mono: (h>>6)&3 == 3, mpeg1: version == 3}
	var bitrate int
	switch {
	case layer == 3: // layer I
		if version == 3 {
			bitrate = mp3BitrateV1[0][bitrateIndex-1] * 1000
		} else {
			bitrate = mp3BitrateV2L1[bitrateIndex-1] * 1000
		}
		hd.size = (12*bitrate/rate + padding) * 4
		hd.samples = 384
		return hd, true
	case version == 3:
		bitrate = mp3BitrateV1[3-layer][bitrateIndex-1] * 1000
	default:
		bitrate = mp3BitrateV2[bitrateIndex-1] * 1000
	}
	switch {
	case version == 3:
		hd.size = 144*bitrate/rate + padding
		hd.samples = 1152
	case layer == 1: // MPEG-2/2.5 layer III
		hd.size = 72*bitrate/rate + padding
		hd.samples = 576
	default: // MPEG-2/2.5 layer II
		hd.size = 144*bitrate/rate + padding
		hd.samples = 1152
	}
	return hd, true
}

// mp3HeadersMatch: two headers of one stream (the player's mask: sync, version, layer and
// sample rate).
func mp3HeadersMatch(a, b uint32) bool { return a&0xFFFE0C00 == b&0xFFFE0C00 }

// blockReader reads a file a block at a time for the walk (a frame header is 4 bytes, and
// a song has thousands of frames).
type blockReader struct {
	r     io.ReaderAt
	size  int64
	block []byte
	at    int64 // where block begins; -1: nothing read
	n     int   // how much of block was read
}

func newBlockReader(r io.ReaderAt, size int64) *blockReader {
	return &blockReader{r: r, size: size, block: make([]byte, 64<<10), at: -1}
}

// bytesAt fills p from the file at off; false when the file ends first or cannot be read.
func (b *blockReader) bytesAt(p []byte, off int64) bool {
	if off < 0 || off+int64(len(p)) > b.size {
		return false
	}
	for i := range p {
		pos := off + int64(i)
		if b.at < 0 || pos < b.at || pos >= b.at+int64(b.n) {
			n, err := b.r.ReadAt(b.block, pos)
			if n <= 0 && err != nil {
				return false
			}
			b.at, b.n = pos, n
		}
		p[i] = b.block[pos-b.at]
	}
	return true
}

func (b *blockReader) u32(off int64) (uint32, bool) {
	var p [4]byte
	if !b.bytesAt(p[:], off) {
		return 0, false
	}
	return uint32(p[0])<<24 | uint32(p[1])<<16 | uint32(p[2])<<8 | uint32(p[3]), true
}

// mp3Sync finds the first frame at or after from the way the player does (synchronize in
// Mp3Extractor): a header followed by three more of the same stream, each where the one
// before says it ends, looked for over at most mp3SyncBytes. It returns the frame's place
// and header.
func mp3Sync(b *blockReader, from int64) (int64, uint32, bool) {
	for pos := from; pos <= from+mp3SyncBytes; pos++ {
		first, ok := b.u32(pos)
		if !ok {
			return 0, 0, false
		}
		hd, ok := parseMP3Header(first)
		if !ok {
			continue
		}
		at, good := pos+int64(hd.size), 1
		for good < 4 {
			h, ok := b.u32(at)
			if !ok {
				break
			}
			next, valid := parseMP3Header(h)
			if !valid || !mp3HeadersMatch(h, first) {
				break
			}
			at += int64(next.size)
			good++
		}
		// At the file's end with at least one frame found, the player takes what it found.
		if good == 4 || (good > 0 && at+4 > b.size) {
			return pos, first, true
		}
	}
	return 0, 0, false
}

// id3TagsEnd is where the ID3v2 tags at a file's head end, as the player counts them: one
// after another, each its header and the size it states (a footer is not counted: the
// player then finds it is no frame and looks on past it).
func id3TagsEnd(b *blockReader) int64 {
	var pos int64
	for {
		var h [10]byte
		if !b.bytesAt(h[:], pos) || h[0] != 'I' || h[1] != 'D' || h[2] != '3' {
			return pos
		}
		size := int64(h[6]&0x7f)<<21 | int64(h[7]&0x7f)<<14 | int64(h[8]&0x7f)<<7 | int64(h[9]&0x7f)
		if pos+10+size > b.size {
			return pos
		}
		pos += 10 + size
	}
}

// mp3Frames walks the file's frames as the player reads them: the places of its audio
// frames (the Xing, Info or VBRI frame first, if any, is not one), where the last ends,
// the samples in a frame and the sample rate.
func mp3Frames(r io.ReaderAt, size int64) (places []int64, end int64, samples, rate int, err error) {
	b := newBlockReader(r, size)
	pos, sync, ok := mp3Sync(b, id3TagsEnd(b))
	if !ok {
		return nil, 0, 0, 0, ErrNoMP3Frames
	}
	first, _ := parseMP3Header(sync)
	samples, rate = first.samples, first.rate
	// A first frame that is a seek header carries no sound: the player steps over it, and
	// its first frame of sound is the table's first reference.
	xingAt := int64(21)
	switch {
	case first.mpeg1 && !first.mono:
		xingAt = 36
	case !first.mpeg1 && first.mono:
		xingAt = 13
	}
	var tag [4]byte
	if (b.bytesAt(tag[:], pos+xingAt) && (string(tag[:]) == "Xing" || string(tag[:]) == "Info")) ||
		(b.bytesAt(tag[:], pos+36) && string(tag[:]) == "VBRI") {
		pos += int64(first.size)
	}
	for len(places) < mp3MaxFrames {
		h, ok := b.u32(pos)
		if !ok {
			break
		}
		hd, valid := parseMP3Header(h)
		if !valid || !mp3HeadersMatch(h, sync) {
			// Not a frame where one should be: the player looks on from the next byte.
			next, nh, found := mp3Sync(b, pos+1)
			if !found {
				break
			}
			if nhd, _ := parseMP3Header(nh); nhd.samples != samples || nhd.rate != rate {
				break // another stream after this one: the table stops where this one does
			}
			pos, sync = next, nh
			continue
		}
		places = append(places, pos)
		pos += int64(hd.size)
		end = pos
	}
	if len(places) == 0 || rate == 0 {
		return nil, 0, 0, 0, ErrNoMP3Frames
	}
	return places, min(end, size), samples, rate, nil
}

// MP3SeekHead is the ID3v2.4 tag that goes in front of an MP3 for the app's player: its
// one frame, MLLT, has a reference at every frame of sound and one where the last ends,
// so that a seek lands on a frame the player knows the time of. ErrNoMP3Frames for a file
// that is no MP3 the table can be made for (it is then sent as it is).
func MP3SeekHead(r io.ReaderAt, size int64) ([]byte, error) {
	places, end, samples, rate, err := mp3Frames(r, size)
	if err != nil {
		return nil, err
	}
	refs := append(places[1:], end)
	// Each reference: the bytes from the one before, and its time to the millisecond (the
	// times are added up by the player, so each step is the rounded time of the frame's
	// end less the rounded time of its start, and no rounding gathers along the song).
	steps := make([]uint32, len(refs))
	millis := make([]uint32, len(refs))
	prev, prevMs := places[0], int64(0)
	for i, at := range refs {
		ms := (int64(i+1)*int64(samples)*1000 + int64(rate)/2) / int64(rate)
		if at-prev > 1<<24-1 || ms-prevMs > 1<<24-1 {
			return nil, ErrNoMP3Frames // a gap the table cannot say (24 bits)
		}
		steps[i], millis[i] = uint32(at-prev), uint32(ms-prevMs)
		prev, prevMs = at, ms
	}
	baseBytes, baseMs := steps[0], millis[0]
	var spreadBytes, spreadMs uint32
	for i := range steps {
		baseBytes, baseMs = min(baseBytes, steps[i]), min(baseMs, millis[i])
	}
	for i := range steps {
		spreadBytes, spreadMs = max(spreadBytes, steps[i]-baseBytes), max(spreadMs, millis[i]-baseMs)
	}
	bitsBytes, bitsMs := bits.Len32(spreadBytes), bits.Len32(spreadMs)
	// The player counts the references as the frame's bits over the bits of one, so the
	// last byte's spare bits must be fewer than a reference has: at least eight to one.
	if bitsBytes+bitsMs < 8 {
		bitsBytes = 8 - bitsMs
	}
	body := make([]byte, 10, 10+(len(refs)*(bitsBytes+bitsMs)+7)/8)
	body[0], body[1] = 0, 1 // MPEG frames between references
	put24(body[2:], baseBytes)
	put24(body[5:], baseMs)
	body[8], body[9] = byte(bitsBytes), byte(bitsMs)
	var w bitWriter
	for i := range steps {
		w.put(steps[i]-baseBytes, bitsBytes)
		w.put(millis[i]-baseMs, bitsMs)
	}
	body = append(body, w.done()...)
	frame := append([]byte("MLLT"), syncsafe32(len(body))...)
	frame = append(frame, 0, 0)
	frame = append(frame, body...)
	head := append([]byte{'I', 'D', '3', 4, 0, 0}, syncsafe32(len(frame))...)
	return append(head, frame...), nil
}

func put24(b []byte, v uint32) { b[0], b[1], b[2] = byte(v>>16), byte(v>>8), byte(v) }

func syncsafe32(n int) []byte {
	return []byte{byte(n>>21) & 0x7f, byte(n>>14) & 0x7f, byte(n>>7) & 0x7f, byte(n) & 0x7f}
}

// bitWriter packs values most significant bit first, as ID3's MLLT reads them.
type bitWriter struct {
	out  []byte
	cur  byte
	used int
}

func (w *bitWriter) put(v uint32, n int) {
	for i := n - 1; i >= 0; i-- {
		w.cur = w.cur<<1 | byte(v>>uint(i)&1)
		if w.used++; w.used == 8 {
			w.out, w.cur, w.used = append(w.out, w.cur), 0, 0
		}
	}
}

func (w *bitWriter) done() []byte {
	if w.used > 0 {
		w.out = append(w.out, w.cur<<uint(8-w.used))
	}
	return w.out
}

// SeekHeads keeps the seek tags made lately, by the file they were made for (its path,
// size and time written): a player asks for a song in several requests (its start, a
// seek, the rest after a pause), and each would otherwise walk the whole file again.
type SeekHeads struct {
	mu    sync.Mutex
	kept  map[string][]byte // nil value: the file has none (sent as it is)
	order []string
	most  int
}

// NewSeekHeads keeps up to most tags (a tag is about 1.5 bytes a frame: 14 KB for four minutes).
func NewSeekHeads(most int) *SeekHeads {
	return &SeekHeads{kept: map[string][]byte{}, most: max(most, 1)}
}

// Of is the tag for the file under key, made by make the first time.
func (s *SeekHeads) Of(key string, make func() ([]byte, error)) []byte {
	s.mu.Lock()
	head, ok := s.kept[key]
	s.mu.Unlock()
	if ok {
		return head
	}
	head, err := make()
	if err != nil {
		head = nil
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if _, ok := s.kept[key]; !ok {
		s.kept[key] = head
		s.order = append(s.order, key)
		for len(s.order) > s.most {
			delete(s.kept, s.order[0])
			s.order = s.order[1:]
		}
	}
	return s.kept[key]
}

// Prefixed is a file read with head in front of it, as one file (with Seek, for ranges).
type Prefixed struct {
	head []byte
	f    io.ReadSeeker
	size int64 // the file's
	off  int64
}

// NewPrefixed: head, then the size bytes of f.
func NewPrefixed(head []byte, f io.ReadSeeker, size int64) *Prefixed {
	return &Prefixed{head: head, f: f, size: size}
}

func (p *Prefixed) Read(b []byte) (int, error) {
	total := int64(len(p.head)) + p.size
	if p.off >= total {
		return 0, io.EOF
	}
	if p.off < int64(len(p.head)) {
		n := copy(b, p.head[p.off:])
		p.off += int64(n)
		return n, nil
	}
	if _, err := p.f.Seek(p.off-int64(len(p.head)), io.SeekStart); err != nil {
		return 0, err
	}
	if rest := total - p.off; int64(len(b)) > rest {
		b = b[:rest]
	}
	n, err := p.f.Read(b)
	p.off += int64(n)
	if err == io.EOF && p.off < total {
		err = io.ErrUnexpectedEOF // the file is shorter than it said
	}
	return n, err
}

func (p *Prefixed) Seek(offset int64, whence int) (int64, error) {
	total := int64(len(p.head)) + p.size
	var at int64
	switch whence {
	case io.SeekStart:
		at = offset
	case io.SeekCurrent:
		at = p.off + offset
	case io.SeekEnd:
		at = total + offset
	default:
		return 0, errors.New("music: bad whence")
	}
	if at < 0 {
		return 0, errors.New("music: seek before the start")
	}
	p.off = at
	return at, nil
}
