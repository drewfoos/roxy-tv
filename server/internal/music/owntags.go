package music

import (
	"bytes"
	"encoding/binary"
	"fmt"
	"io"
	"regexp"
	"strconv"
	"strings"
	"unicode"
	"unicode/utf16"
	"unicode/utf8"

	"github.com/roxy-media/roxy/server/internal/safefs"
)

// Tags read by Roxy itself, beside ffprobe.
//
// ffprobe gives one value a tag. A tag of several values is read wrong, each kind its own
// way: an ID3v2.4 TXXX frame of several (ARTISTS, as Picard writes it) came out of the
// image's ffprobe as its first value with a ";" after it, and the others under keys made
// of whatever bytes were in memory (27 files here, different at every run); upstream
// ffmpeg keeps an ID3 frame's first value and drops the rest; an APEv2 list and an MP4
// item of several values keep their first. And a FLAC tagged in ID3v2 lost every tag
// once its Vorbis block held one field (ffmpeg's own FLAC muxer writes ENCODER).
//
// So the tags where lists live are read here too: an ID3v2.3/2.4 tag at the head of the
// file, an APEv2 tag at its end, an MP4's item list. Only the tag itself is read (frames
// that are pictures are stepped over by their size), nothing is believed without a
// bound, and a tag that cannot be read is no tag here: ffprobe's word stands.

// ownTags is what a file's own tag says, each value by itself. The names are ffprobe's
// (lower case), so they stand beside its tags: "artist", "album_artist", "artists",
// "musicbrainz release group id".
type ownTags struct {
	kind   string // "id3", "ape" or "mp4"; "" when the file has none of them
	values map[string][]string
	// synced is an ID3 tag's synchronised lyrics (SYLT), which ffprobe does not read.
	synced *syncedLyrics
	// slashed is an ID3v2.3 ARTISTS value with a "/" in it that its ids did not split.
	slashed string
	// fill are values that stand only where neither ffprobe nor the tag's own values say
	// anything: an MP3's ReplayGain in an ID3 RVA2 frame, or in the APEv2 tag mp3gain
	// puts at its end.
	fill map[string]string
}

const (
	// maxOwnFrame is the largest frame, item or atom whose value is read. Text is
	// kilobytes; a picture is megabytes, and is stepped over.
	maxOwnFrame = 1 << 20
	// maxOwnTag is the largest APEv2 tag read (it is read whole: its items have no
	// index). A larger one is left to ffprobe.
	maxOwnTag = 32 << 20
	// maxOwnEntries is how many frames, items or atoms are looked at in one tag, and
	// maxOwnValues how many values of one name are kept.
	maxOwnEntries = 4096
	maxOwnValues  = 64
)

// readOwnTags reads the tags of the file at path that ffprobe reads wrong. A file that
// cannot be opened or holds none gives none.
func readOwnTags(path string) ownTags {
	f, fi, err := safefs.OpenRegular(path)
	if err != nil {
		return ownTags{}
	}
	defer f.Close()
	return ownTagsOf(f, fi.Size())
}

// ownTagsOf reads the tags of a file of the given size.
func ownTagsOf(r io.ReaderAt, size int64) ownTags {
	var head [12]byte
	n, _ := r.ReadAt(head[:], 0)
	switch {
	case n >= 10 && string(head[:3]) == "ID3":
		if t := readID3v2(r, size); t.kind != "" {
			// mp3gain and its kind write their ReplayGain into an APEv2 tag at the end of
			// an MP3 that has an ID3 tag at its head (Jellyfin and Kodi read it).
			for key, vals := range readAPEv2(r, size).values {
				if strings.HasPrefix(key, "replaygain_") && len(vals) > 0 && len(t.values[key]) == 0 {
					t.fillIn(key, vals[0])
				}
			}
			return t
		}
	case n >= 8 && string(head[4:8]) == "ftyp":
		return readMP4Tags(r, size)
	}
	return readAPEv2(r, size)
}

// fillIn notes a value that stands only where nothing else says one (see fill); the
// first said stands.
func (t *ownTags) fillIn(key, value string) {
	if t.fill == nil {
		t.fill = map[string]string{}
	}
	if _, had := t.fill[key]; !had && value != "" {
		t.fill[key] = clipTag(key, value)
	}
}

func (t *ownTags) add(key string, vals ...string) {
	key = strings.ToLower(strings.TrimSpace(key))
	if key == "" || !utf8.ValidString(key) || strings.IndexFunc(key, unicode.IsControl) >= 0 {
		return
	}
	if t.values == nil {
		t.values = map[string][]string{}
	}
	for _, v := range vals {
		v = strings.TrimSpace(strings.TrimPrefix(v, "\ufeff"))
		if v == "" || len(t.values[key]) >= maxOwnValues {
			continue
		}
		t.values[key] = append(t.values[key], clipTag(key, v))
	}
}

// plainNames are the tags a list does not live in: ffprobe's word on them stands, and the
// file's own tag only fills in where ffprobe gave nothing (it reads ID3's genre numbers by
// their table, and joins ID3v2.3's date parts).
var plainNames = map[string]bool{
	"title": true, "album": true, "track": true, "disc": true, "date": true, "tdor": true, "tory": true,
	"genre": true, "compilation": true,
}

// mergeInto puts the file's own tags among ffprobe's (tags): each value ffprobe reads
// wrong is replaced, and a tag ffprobe gave nothing of is added. fillOnly: the own tag is
// not the one the file is read by (an ID3v2 tag at the head of a FLAC), and only fills in
// what the file's own comment leaves out, name by name. It returns the lists: each value
// of "artists" and of "artist", by itself.
func (t ownTags) mergeInto(tags map[string]string, fillOnly bool) map[string][]string {
	lists := map[string][]string{}
	for key, vals := range t.values {
		if len(vals) == 0 {
			continue
		}
		if tags[key] != "" && (fillOnly || plainNames[key]) {
			continue
		}
		tags[key] = strings.Join(vals, ";")
		if key == "artists" || key == "artist" {
			lists[key] = vals
		}
	}
	for key, v := range t.fill {
		if tags[key] == "" {
			tags[key] = v
		}
	}
	return lists
}

// ---- ID3v2 ----

// id3Names are the text frames read, by ffprobe's name for each.
var id3Names = map[string]string{
	"TIT2": "title", "TPE1": "artist", "TPE2": "album_artist", "TALB": "album", "TRCK": "track", "TPOS": "disc",
	"TDRC": "date", "TYER": "date", "TDOR": "tdor", "TORY": "tory", "TCON": "genre", "TCMP": "compilation",
}

// readID3v2 reads an ID3v2.3 or 2.4 tag at the head of the file (2.2, and a tag whose
// frames are compressed or encrypted, are left to ffprobe).
func readID3v2(r io.ReaderAt, size int64) ownTags {
	var h [10]byte
	if _, err := r.ReadAt(h[:], 0); err != nil {
		return ownTags{}
	}
	ver, flags := h[3], h[5]
	tagSize, ok := syncsafe(h[6:10])
	if (ver != 3 && ver != 4) || !ok || tagSize > size-10 {
		return ownTags{}
	}
	var body io.ReaderAt = io.NewSectionReader(r, 10, tagSize)
	if ver == 3 && flags&0x80 != 0 {
		// The whole tag is unsynchronised (every 0xFF 0x00 stands for 0xFF): read whole
		// and put back, when it is not too large to be.
		if tagSize > maxOwnTag {
			return ownTags{}
		}
		b := make([]byte, tagSize)
		if _, err := body.ReadAt(b, 0); err != nil {
			return ownTags{}
		}
		b = resync(b)
		body, tagSize = bytes.NewReader(b), int64(len(b))
	}
	off := int64(0)
	if flags&0x40 != 0 { // an extended header
		var e [4]byte
		if _, err := body.ReadAt(e[:], 0); err != nil {
			return ownTags{}
		}
		if ver == 3 {
			off = 4 + int64(binary.BigEndian.Uint32(e[:]))
		} else if n, ok := syncsafe(e[:]); ok {
			off = n
		} else {
			return ownTags{}
		}
	}
	t := ownTags{kind: "id3"}
	budget := int64(maxOwnTag) // what is read of frames in all
	for i := 0; i < maxOwnEntries && off+10 <= tagSize; i++ {
		var fh [10]byte
		if _, err := body.ReadAt(fh[:], off); err != nil {
			break
		}
		id := string(fh[:4])
		if !frameID(id) {
			break // padding, or the tag is over
		}
		n := int64(binary.BigEndian.Uint32(fh[4:8]))
		if ver == 4 {
			// 2.4 sizes are syncsafe; some writers put plain ones there (iTunes), and a
			// byte with its high bit set says so.
			if s, ok := syncsafe(fh[4:8]); ok {
				n = s
			}
		}
		data := off + 10
		if n < 0 || n > tagSize-data {
			break
		}
		off = data + n
		want := id == "TXXX" || id == "UFID" || id3Names[id] != "" || (id == "SYLT" && t.synced == nil) || id == "RVA2"
		if !want || n == 0 || n > maxOwnFrame {
			continue
		}
		if budget -= n; budget < 0 {
			break
		}
		b := make([]byte, n)
		if _, err := body.ReadAt(b, data); err != nil {
			break
		}
		if b = frameBody(ver, fh[9], b); b == nil {
			continue
		}
		switch id {
		case "TXXX":
			vals := id3Strings(b[0], b[1:])
			if len(vals) >= 2 {
				t.add(vals[0], vals[1:]...)
			}
		case "UFID":
			// The MusicBrainz recording id is the identifier owned by MusicBrainz.
			if owner, id, found := bytes.Cut(b, []byte{0}); found && string(owner) == "http://musicbrainz.org" && utf8.Valid(id) {
				t.add("musicbrainz_trackid", string(id))
			}
		case "SYLT":
			t.synced = readSYLT(b)
		case "RVA2":
			readRVA2(b, &t)
		default:
			vals := id3Strings(b[0], b[1:])
			if id == "TCON" {
				vals = id3Genres(vals)
			}
			t.add(id3Names[id], vals...)
		}
	}
	if ver == 3 {
		t.splitV23Lists()
	}
	return t
}

// reMBID is a MusicBrainz id: a UUID.
var reMBID = regexp.MustCompile(`^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$`)

// splitV23Lists reads ID3v2.3's way of writing the ARTISTS list: v2.3 has no lists, and
// Picard (mutagen's v23_sep) writes one value with a "/" between the names, and the
// artists' MusicBrainz ids the same way. A "/" is in names too ("AC/DC", "HUNTR/X"), so
// the value is split here only where the ids say how many artists it names (Kodi's rule):
// as many ids, each one, as names between the slashes. "AC/DC" with one id stays whole,
// and so does a value whose ids count other than its names. A value with no ids at all is
// noted (slashed): buildRow splits it only where every part is an artist the library
// knows and the whole is not (see slashedArtists).
func (t *ownTags) splitV23Lists() {
	names, ids := t.values["artists"], t.values["musicbrainz artist id"]
	if len(names) != 1 || !strings.Contains(names[0], "/") {
		return
	}
	if len(ids) == 0 {
		t.slashed = names[0]
		return
	}
	if len(ids) != 1 {
		return
	}
	parts, idParts := strings.Split(names[0], "/"), strings.Split(ids[0], "/")
	if len(parts) != len(idParts) || len(parts) > maxOwnValues {
		return
	}
	for i := range parts {
		parts[i], idParts[i] = strings.TrimSpace(parts[i]), strings.TrimSpace(idParts[i])
		if parts[i] == "" || !reMBID.MatchString(idParts[i]) {
			return
		}
	}
	t.values["artists"] = parts
}

// frameBody is a frame's data as text frames are read: nil for a frame that is
// compressed or encrypted, or holds no text.
func frameBody(ver, format byte, b []byte) []byte {
	if ver == 3 {
		if format&0xC0 != 0 { // compressed, encrypted
			return nil
		}
		if format&0x20 != 0 { // a group's byte
			b = b[min(1, len(b)):]
		}
	} else {
		if format&0x0C != 0 { // compressed, encrypted
			return nil
		}
		if format&0x40 != 0 { // a group's byte
			b = b[min(1, len(b)):]
		}
		if format&0x01 != 0 { // the data's length before unsynchronisation
			b = b[min(4, len(b)):]
		}
		if format&0x02 != 0 {
			b = resync(b)
		}
	}
	if len(b) < 2 {
		return nil
	}
	return b
}

// frameID: four capital letters or digits, as every ID3v2.3/2.4 frame is named.
func frameID(id string) bool {
	for i := 0; i < len(id); i++ {
		if c := id[i]; (c < 'A' || c > 'Z') && (c < '0' || c > '9') {
			return false
		}
	}
	return len(id) == 4
}

// syncsafe reads a 28-bit size written seven bits a byte; ok is false for bytes that are
// not syncsafe.
func syncsafe(b []byte) (int64, bool) {
	var n int64
	for _, c := range b[:4] {
		if c&0x80 != 0 {
			return 0, false
		}
		n = n<<7 | int64(c)
	}
	return n, true
}

// resync undoes unsynchronisation: 0xFF 0x00 stands for 0xFF.
func resync(b []byte) []byte {
	out := b[:0:0]
	for i := 0; i < len(b); i++ {
		out = append(out, b[i])
		if b[i] == 0xFF && i+1 < len(b) && b[i+1] == 0 {
			i++
		}
	}
	return out
}

// id3Strings reads a frame's strings in its encoding (0 Latin-1, 1 UTF-16 with a byte
// order mark, 2 UTF-16 big-endian, 3 UTF-8): several are kept apart by a NUL (two bytes
// of it in UTF-16), which is how ID3v2.4 writes a list (and TXXX its description first).
func id3Strings(enc byte, b []byte) []string {
	var out []string
	switch enc {
	case 0, 3:
		for _, part := range bytes.Split(b, []byte{0}) {
			if enc == 0 {
				out = append(out, latin1(part))
			} else {
				out = append(out, string(bytes.ToValidUTF8(part, []byte("\ufffd"))))
			}
		}
	case 1, 2:
		bigEndian := enc == 2
		var units []uint16
		flush := func() {
			out = append(out, string(utf16.Decode(units)))
			units = units[:0]
		}
		first := true // the next unit begins a string: it may be a byte order mark
		for i := 0; i+1 < len(b); i += 2 {
			u := binary.LittleEndian.Uint16(b[i:])
			if bigEndian {
				u = binary.BigEndian.Uint16(b[i:])
			}
			if first && enc == 1 && (u == 0xFEFF || u == 0xFFFE) {
				if u == 0xFFFE {
					bigEndian = !bigEndian
				}
				first = false
				continue
			}
			first = false
			if u == 0 {
				flush()
				first = true
				continue
			}
			units = append(units, u)
		}
		flush()
	default:
		return nil
	}
	// A list's last value ends with a NUL as often as not: no empty value after it.
	for len(out) > 0 && strings.TrimSpace(out[len(out)-1]) == "" {
		out = out[:len(out)-1]
	}
	return out
}

// readRVA2 reads an ID3 RVA2 frame (relative volume adjustment) as ReplayGain, as
// ReplayGain writers use it: its identification "track" (or none) or "album", and on the
// master channel (1) the gain in 1/512 dB and the peak in as many bits as it says. Other
// channels and frames are passed by.
func readRVA2(b []byte, t *ownTags) {
	id, rest, found := bytes.Cut(b, []byte{0})
	if !found {
		return
	}
	var which string
	switch strings.ToLower(strings.TrimSpace(latin1(id))) {
	case "track", "":
		which = "track"
	case "album":
		which = "album"
	default:
		return
	}
	for len(rest) >= 4 {
		channel, adjust, bits := rest[0], int16(binary.BigEndian.Uint16(rest[1:3])), int(rest[3])
		size := (bits + 7) / 8
		if len(rest) < 4+size {
			return
		}
		peakBytes := rest[4 : 4+size]
		rest = rest[4+size:]
		if channel != 1 {
			continue
		}
		t.fillIn("replaygain_"+which+"_gain", strconv.FormatFloat(float64(adjust)/512, 'f', 2, 64)+" dB")
		// The peak's bits, from the top: as many as said, read as a fraction of full scale.
		if bits > 0 && size <= 4 {
			var v uint64
			for _, c := range peakBytes {
				v = v<<8 | uint64(c)
			}
			v <<= uint(((8 - bits&7) & 7) + (4-size)*8)
			t.fillIn("replaygain_"+which+"_peak", strconv.FormatFloat(float64(v)/float64(1<<31-1), 'f', 6, 64))
		}
		return
	}
}

// syncedLyrics is a SYLT frame's lines, each at its time: in milliseconds, or in MPEG
// frames from the start of the song (frames).
type syncedLyrics struct {
	frames bool
	at     []int64
	text   []string
}

// readSYLT reads an ID3 SYLT frame of lyrics (content type 1) or of a transcription (2):
// its encoding, language, time format (1: MPEG frames, 2: milliseconds), content type
// and description, then text and a four-byte time, again and again. Each piece of text
// is a line, unless a piece begins with a line break: then the writer marked where its
// lines begin and the pieces between are syllables of one line. nil for anything else,
// or no line with words; at most maxLyricLines lines and maxLyricsText bytes of words.
func readSYLT(b []byte) *syncedLyrics {
	if len(b) < 6 {
		return nil
	}
	enc, format, kind := b[0], b[4], b[5]
	if (format != 1 && format != 2) || (kind != 1 && kind != 2) || enc > 3 {
		return nil
	}
	rest := b[6:]
	// The terminator of a string in this encoding: one NUL, or two on an even place.
	cut := func(p []byte) (text, after []byte, ok bool) {
		if enc == 0 || enc == 3 {
			i := bytes.IndexByte(p, 0)
			if i < 0 {
				return nil, nil, false
			}
			return p[:i], p[i+1:], true
		}
		for i := 0; i+1 < len(p); i += 2 {
			if p[i] == 0 && p[i+1] == 0 {
				return p[:i], p[i+2:], true
			}
		}
		return nil, nil, false
	}
	str := func(p []byte) string {
		vals := id3Strings(enc, p)
		if len(vals) == 0 {
			return ""
		}
		return vals[0]
	}
	if _, after, ok := cut(rest); ok { // the description
		rest = after
	} else {
		return nil
	}
	type piece struct {
		at   int64
		text string
	}
	var pieces []piece
	breaks := false
	for len(rest) > 0 && len(pieces) < maxLyricLines*maxLineMarks {
		text, after, ok := cut(rest)
		if !ok || len(after) < 4 {
			break
		}
		p := piece{at: int64(binary.BigEndian.Uint32(after[:4])), text: str(text)}
		rest = after[4:]
		if strings.HasPrefix(p.text, "\n") || strings.HasPrefix(p.text, "\r") {
			breaks = true
		}
		pieces = append(pieces, p)
	}
	out := &syncedLyrics{frames: format == 1}
	words := 0
	add := func(at int64, text string) bool {
		text = strings.Join(strings.Fields(text), " ")
		if len(out.at) >= maxLyricLines || words+len(text) > maxLyricsText {
			return false
		}
		words += len(text)
		out.at, out.text = append(out.at, at), append(out.text, text)
		return true
	}
	if !breaks {
		for _, p := range pieces {
			if !add(p.at, p.text) {
				break
			}
		}
	} else {
		var line strings.Builder
		at, open := int64(0), false
		for _, p := range pieces {
			if t := strings.TrimLeft(p.text, "\r\n"); len(t) != len(p.text) || !open {
				if open && !add(at, line.String()) {
					open = false
					break
				}
				line.Reset()
				at, open, p.text = p.at, true, t
			}
			if line.Len() < maxLyricsText {
				line.WriteString(p.text)
			}
		}
		if open {
			add(at, line.String())
		}
	}
	if !hasWords(linesOf(out.text)) {
		return nil
	}
	return out
}

func linesOf(texts []string) []LyricLine {
	out := make([]LyricLine, len(texts))
	for i, t := range texts {
		out[i] = LyricLine{Text: t}
	}
	return out
}

// lrc writes the lines as LRC text ("[mm:ss.mmm]words"), times in MPEG frames made
// milliseconds by the song's sample rate (an MP3's frame is 1152 samples, 576 below 32
// kHz). "" when the times cannot be told (frames of a song that is not an MP3, or of no
// known rate), and a line past a day is left out.
func (l *syncedLyrics) lrc(codec string, sampleRate int) string {
	if l == nil {
		return ""
	}
	perFrame := 0.0
	if l.frames {
		if codec != "mp3" || sampleRate <= 0 {
			return ""
		}
		samples := 1152.0
		if sampleRate < 32000 {
			samples = 576
		}
		perFrame = samples * 1000 / float64(sampleRate)
	}
	var b strings.Builder
	for i, at := range l.at {
		ms := at
		if l.frames {
			ms = int64(float64(at) * perFrame)
		}
		if ms < 0 || ms >= 24*3600*1000 {
			continue
		}
		fmt.Fprintf(&b, "[%d:%02d:%02d.%03d]%s\n", ms/3600000, ms/60000%60, ms/1000%60, ms%1000, l.text[i])
	}
	return b.String()
}

func latin1(b []byte) string {
	r := make([]rune, len(b))
	for i, c := range b {
		r[i] = rune(c)
	}
	return string(r)
}

// id3Genres drops ID3v1 genre numbers ("(17)", "17"), which name a genre only by a table
// ffprobe has (and reads them by): what is left is a genre written out.
func id3Genres(vals []string) []string {
	var out []string
	for _, v := range vals {
		v = strings.TrimSpace(v)
		for strings.HasPrefix(v, "(") {
			end := strings.IndexByte(v, ')')
			if end < 0 || strings.Trim(v[1:end], "0123456789") != "" && v[1:end] != "RX" && v[1:end] != "CR" {
				break
			}
			v = strings.TrimSpace(v[end+1:])
		}
		if v != "" && strings.Trim(v, "0123456789") != "" {
			out = append(out, v)
		}
	}
	return out
}

// ---- APEv2 ----

// readAPEv2 reads an APEv2 tag at the end of the file (WavPack, Monkey's Audio,
// Musepack; some MP3s), before an ID3v1 tag when there is one.
func readAPEv2(r io.ReaderAt, size int64) ownTags {
	end := size
	var v1 [3]byte
	if size >= 128 {
		if _, err := r.ReadAt(v1[:], size-128); err == nil && string(v1[:]) == "TAG" {
			end = size - 128
		}
	}
	if end < 32 {
		return ownTags{}
	}
	var foot [32]byte
	if _, err := r.ReadAt(foot[:], end-32); err != nil || string(foot[:8]) != "APETAGEX" {
		return ownTags{}
	}
	tagSize := int64(binary.LittleEndian.Uint32(foot[12:16])) // the items and this footer
	count := int(binary.LittleEndian.Uint32(foot[16:20]))
	if tagSize < 32 || tagSize > maxOwnTag || tagSize > end || count > maxOwnEntries {
		return ownTags{}
	}
	b := make([]byte, tagSize-32)
	if _, err := r.ReadAt(b, end-tagSize); err != nil {
		return ownTags{}
	}
	t := ownTags{kind: "ape"}
	for i := 0; i < count && len(b) >= 8; i++ {
		n := int64(binary.LittleEndian.Uint32(b[:4]))
		itemFlags := binary.LittleEndian.Uint32(b[4:8])
		b = b[8:]
		key, rest, found := bytes.Cut(b, []byte{0})
		if !found || n > int64(len(rest)) {
			break
		}
		value := rest[:n]
		b = rest[n:]
		// Text (UTF-8; a list's values apart by NULs), not binary or a locator.
		if (itemFlags>>1)&3 != 0 || !utf8.Valid(key) {
			continue
		}
		var vals []string
		for _, v := range bytes.Split(value, []byte{0}) {
			vals = append(vals, string(bytes.ToValidUTF8(v, []byte("\ufffd"))))
		}
		t.add(apeName(string(key)), vals...)
	}
	return t
}

// apeName is an APEv2 item's name as ffprobe gives it ("Album Artist" for ffprobe is
// album artist too: the scan reads both spellings).
func apeName(key string) string {
	switch strings.ToLower(key) {
	case "track":
		return "track"
	case "albumartist":
		return "album_artist"
	}
	return key
}

// ---- MP4 ----

// mp4Names are the items of an MP4's list read here, by ffprobe's name for each.
var mp4Names = map[string]string{
	"\xa9ART": "artist", "aART": "album_artist", "\xa9nam": "title", "\xa9alb": "album",
}

// readMP4Tags reads an MP4's item list (moov/udta/meta/ilst, or moov/meta/ilst).
func readMP4Tags(r io.ReaderAt, size int64) ownTags {
	moov, moovEnd, ok := mp4Find(r, 0, size, "moov")
	if !ok {
		return ownTags{}
	}
	meta, metaEnd, ok := mp4Find(r, moov, moovEnd, "meta")
	if !ok {
		udta, udtaEnd, found := mp4Find(r, moov, moovEnd, "udta")
		if !found {
			return ownTags{}
		}
		if meta, metaEnd, ok = mp4Find(r, udta, udtaEnd, "meta"); !ok {
			return ownTags{}
		}
	}
	// meta is a full box (four bytes of version and flags) in the ISO form, and not in
	// QuickTime's, whose first child comes at once.
	var first [8]byte
	if _, err := r.ReadAt(first[:], meta); err != nil {
		return ownTags{}
	}
	if string(first[4:8]) != "hdlr" {
		meta += 4
	}
	ilst, ilstEnd, ok := mp4Find(r, meta, metaEnd, "ilst")
	if !ok {
		return ownTags{}
	}
	t := ownTags{kind: "mp4"}
	off := ilst
	budget := int64(maxOwnTag) // what is read of items in all
	for i := 0; i < maxOwnEntries && off+8 <= ilstEnd; i++ {
		name, data, end, ok := mp4Box(r, off, ilstEnd)
		if !ok {
			break
		}
		off = end
		key := mp4Names[name]
		if name != "----" && key == "" {
			continue
		}
		if end-data > maxOwnFrame {
			continue
		}
		if budget -= end - data; budget < 0 {
			break
		}
		item := make([]byte, end-data)
		if _, err := r.ReadAt(item, data); err != nil {
			break
		}
		var vals []string
		mp4Children(item, func(child string, b []byte) {
			switch child {
			case "name":
				if name == "----" && len(b) > 4 {
					key = string(b[4:]) // after its version and flags
				}
			case "data":
				// Type (UTF-8 is 1), then a locale, then the value.
				if len(b) >= 8 && binary.BigEndian.Uint32(b[:4])&0xFFFFFF == 1 {
					vals = append(vals, string(bytes.ToValidUTF8(b[8:], []byte("\ufffd"))))
				}
			}
		})
		if key != "" {
			t.add(key, vals...)
		}
	}
	return t
}

// mp4Box reads the box at off, which must end by end: its type, where its data begins
// and where it ends.
func mp4Box(r io.ReaderAt, off, end int64) (name string, data, boxEnd int64, ok bool) {
	var h [16]byte
	if off < 0 || off+8 > end {
		return "", 0, 0, false
	}
	if _, err := r.ReadAt(h[:8], off); err != nil {
		return "", 0, 0, false
	}
	n := int64(binary.BigEndian.Uint32(h[:4]))
	data = off + 8
	switch n {
	case 0: // to the end
		n = end - off
	case 1: // a 64-bit size follows
		if off+16 > end {
			return "", 0, 0, false
		}
		if _, err := r.ReadAt(h[8:16], off+8); err != nil {
			return "", 0, 0, false
		}
		big := binary.BigEndian.Uint64(h[8:16])
		if big > uint64(end-off) {
			return "", 0, 0, false
		}
		n, data = int64(big), off+16
	}
	if n < data-off || n > end-off {
		return "", 0, 0, false
	}
	return string(h[4:8]), data, off + n, true
}

// mp4Find is the data of the first box of the type among those from off to end.
func mp4Find(r io.ReaderAt, off, end int64, want string) (data, boxEnd int64, ok bool) {
	for i := 0; i < maxOwnEntries; i++ {
		name, d, e, found := mp4Box(r, off, end)
		if !found {
			return 0, 0, false
		}
		if name == want {
			return d, e, true
		}
		off = e
	}
	return 0, 0, false
}

// mp4Children calls fn with each box inside b (a box's data held in memory).
func mp4Children(b []byte, fn func(name string, data []byte)) {
	r := bytes.NewReader(b)
	off := int64(0)
	for i := 0; i < maxOwnEntries; i++ {
		name, d, e, ok := mp4Box(r, off, int64(len(b)))
		if !ok {
			return
		}
		fn(name, b[d:e])
		off = e
	}
}
