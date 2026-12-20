package music

import (
	"bytes"
	"encoding/binary"
	"math"
	"reflect"
	"slices"
	"strings"
	"testing"
	"unicode/utf16"
)

// ---- tags made byte by byte, as the writers write them ----

func syncsafeBytes(n int) []byte {
	return []byte{byte(n >> 21 & 0x7F), byte(n >> 14 & 0x7F), byte(n >> 7 & 0x7F), byte(n & 0x7F)}
}

// id3Frame is one frame of an ID3v2 tag of version ver (3 or 4).
func id3Frame(ver int, id string, body []byte) []byte {
	size := make([]byte, 4)
	if ver == 4 {
		size = syncsafeBytes(len(body))
	} else {
		binary.BigEndian.PutUint32(size, uint32(len(body)))
	}
	return append(append(append([]byte(id), size...), 0, 0), body...)
}

// id3Text is a text frame's body in UTF-8 (encoding 3), its values apart by NULs.
func id3Text(vals ...string) []byte { return append([]byte{3}, []byte(strings.Join(vals, "\x00"))...) }

// id3UTF16 is a text frame's body in UTF-16 with a byte order mark (encoding 1), little-endian.
func id3UTF16(vals ...string) []byte {
	b := []byte{1}
	for i, v := range vals {
		if i > 0 {
			b = append(b, 0, 0)
		}
		b = append(b, 0xFF, 0xFE)
		for _, u := range utf16.Encode([]rune(v)) {
			b = binary.LittleEndian.AppendUint16(b, u)
		}
	}
	return b
}

// id3Tag is a whole ID3v2 tag with padding after its frames.
func id3Tag(ver int, frames ...[]byte) []byte {
	body := bytes.Join(frames, nil)
	body = append(body, make([]byte, 64)...) // padding
	return append(append([]byte{'I', 'D', '3', byte(ver), 0, 0}, syncsafeBytes(len(body))...), body...)
}

// apeTag is an APEv2 tag (items and footer) of text items: a value of several is
// written with NULs between.
func apeTag(items ...[2]string) []byte {
	var b []byte
	for _, it := range items {
		b = binary.LittleEndian.AppendUint32(b, uint32(len(it[1])))
		b = binary.LittleEndian.AppendUint32(b, 0)
		b = append(append(b, it[0]...), 0)
		b = append(b, it[1]...)
	}
	foot := []byte("APETAGEX")
	foot = binary.LittleEndian.AppendUint32(foot, 2000)
	foot = binary.LittleEndian.AppendUint32(foot, uint32(len(b)+32))
	foot = binary.LittleEndian.AppendUint32(foot, uint32(len(items)))
	foot = binary.LittleEndian.AppendUint32(foot, 0)
	foot = append(foot, make([]byte, 8)...)
	return append(b, foot...)
}

func mp4BoxOf(name string, children ...[]byte) []byte {
	body := bytes.Join(children, nil)
	b := binary.BigEndian.AppendUint32(nil, uint32(8+len(body)))
	return append(append(b, name...), body...)
}

// mp4Data is an item's value: type 1 (UTF-8), no locale.
func mp4Data(v string) []byte { return mp4BoxOf("data", append([]byte{0, 0, 0, 1, 0, 0, 0, 0}, v...)) }

// mp4Ilst is an item list with the iTunes items it is given (name: values) and freeform
// ones (----).
func mp4Ilst(items map[string][]string, freeform map[string][]string) []byte {
	var kids [][]byte
	for name, vals := range items {
		var data [][]byte
		for _, v := range vals {
			data = append(data, mp4Data(v))
		}
		kids = append(kids, mp4BoxOf(name, data...))
	}
	for name, vals := range freeform {
		parts := [][]byte{mp4BoxOf("mean", append(make([]byte, 4), "com.apple.iTunes"...)), mp4BoxOf("name", append(make([]byte, 4), name...))}
		for _, v := range vals {
			parts = append(parts, mp4Data(v))
		}
		kids = append(kids, mp4BoxOf("----", parts...))
	}
	return mp4BoxOf("ilst", kids...)
}

// mp4Meta is an ISO meta box (a full box: four bytes of version and flags) holding ilst.
func mp4Meta(ilst []byte) []byte {
	hdlr := mp4BoxOf("hdlr", append(make([]byte, 8), []byte("mdirappl\x00\x00\x00\x00\x00\x00\x00\x00\x00")...))
	return mp4BoxOf("meta", append(make([]byte, 4), append(hdlr, ilst...)...))
}

// ---- the tests ----

// An ID3v2.4 tag's lists are read value by value, in UTF-8 and UTF-16 alike; a picture
// frame is stepped over; MusicBrainz's ids come from TXXX and UFID.
func TestOwnTagsReadID3v24Lists(t *testing.T) {
	tag := id3Tag(4,
		id3Frame(4, "TIT2", id3UTF16("Song One")),
		id3Frame(4, "TPE1", id3Text("Artist A", "Artist B")),
		id3Frame(4, "APIC", append([]byte{0, 'i', 'm', 'a', 'g', 'e', '/', 'p', 'n', 'g', 0, 3, 0}, bytes.Repeat([]byte{0xFF}, 5000)...)),
		id3Frame(4, "TXXX", id3Text("ARTISTS", "Artist A", "Artist B")),
		id3Frame(4, "TXXX", id3UTF16("MusicBrainz Release Group Id", "rg-1")),
		id3Frame(4, "UFID", append([]byte("http://musicbrainz.org\x00"), "rec-1"...)),
		id3Frame(4, "TDOR", id3Text("1969-09-26")),
		id3Frame(4, "TCON", id3Text("(17)", "Pop")),
	)
	file := append(tag, bytes.Repeat([]byte{0xFF, 0xFB, 0x90, 0x00}, 100)...)
	got := ownTagsOf(bytes.NewReader(file), int64(len(file)))
	want := map[string][]string{
		"title": {"Song One"}, "artist": {"Artist A", "Artist B"}, "artists": {"Artist A", "Artist B"},
		"musicbrainz release group id": {"rg-1"}, "musicbrainz_trackid": {"rec-1"}, "tdor": {"1969-09-26"}, "genre": {"Pop"},
	}
	if got.kind != "id3" || !reflect.DeepEqual(got.values, want) {
		t.Errorf("read %q %q\nwant %q", got.kind, got.values, want)
	}
}

// ID3v2.3: plain frame sizes, UTF-16 lists, an unsynchronised tag.
func TestOwnTagsReadID3v23(t *testing.T) {
	tag := id3Tag(3,
		id3Frame(3, "TPE1", id3UTF16("Artist A", "Artist B")),
		id3Frame(3, "TPE2", id3Text("Ålbum Artist")),
		id3Frame(3, "TORY", []byte("\x001969")), // Latin-1
	)
	got := ownTagsOf(bytes.NewReader(tag), int64(len(tag)))
	want := map[string][]string{"artist": {"Artist A", "Artist B"}, "album_artist": {"Ålbum Artist"}, "tory": {"1969"}}
	if !reflect.DeepEqual(got.values, want) {
		t.Errorf("read %q, want %q", got.values, want)
	}
	// Unsynchronised: every 0xFF is followed by a 0x00 put in, the tag's flag says so.
	frames := id3Frame(3, "TPE1", append([]byte{0}, "Caf\xe9 \xff"...))
	var unsync []byte
	for _, c := range frames {
		unsync = append(unsync, c)
		if c == 0xFF {
			unsync = append(unsync, 0)
		}
	}
	body := append(unsync, make([]byte, 16)...)
	tag = append(append([]byte{'I', 'D', '3', 3, 0, 0x80}, syncsafeBytes(len(body))...), body...)
	got = ownTagsOf(bytes.NewReader(tag), int64(len(tag)))
	if v := got.values["artist"]; len(v) != 1 || v[0] != "Café ÿ" {
		t.Errorf("an unsynchronised tag: %q, want Café ÿ", v)
	}
}

// An APEv2 tag at the end of the file, before an ID3v1 tag: a list's every value.
func TestOwnTagsReadAPEv2Lists(t *testing.T) {
	file := append([]byte("wvpk and some audio"), apeTag([2]string{"Artist", "Artist A\x00Artist B"}, [2]string{"Artists", "Artist A\x00Artist B"},
		[2]string{"Album Artist", "Someone"}, [2]string{"MUSICBRAINZ_RELEASEGROUPID", "rg-2"})...)
	v1 := append([]byte("TAG"), make([]byte, 125)...)
	for _, f := range [][]byte{file, append(append([]byte{}, file...), v1...)} {
		got := ownTagsOf(bytes.NewReader(f), int64(len(f)))
		want := map[string][]string{"artist": {"Artist A", "Artist B"}, "artists": {"Artist A", "Artist B"},
			"album artist": {"Someone"}, "musicbrainz_releasegroupid": {"rg-2"}}
		if got.kind != "ape" || !reflect.DeepEqual(got.values, want) {
			t.Errorf("read %q %q, want %q", got.kind, got.values, want)
		}
	}
}

// An MP4's item list: an item of two values, and a freeform (----) list.
func TestOwnTagsReadMP4Lists(t *testing.T) {
	ilst := mp4Ilst(map[string][]string{"\xa9ART": {"Artist A", "Artist B"}, "aART": {"Artist A"}},
		map[string][]string{"ARTISTS": {"Artist A", "Artist B"}, "MusicBrainz Release Group Id": {"rg-3"}})
	file := bytes.Join([][]byte{
		mp4BoxOf("ftyp", []byte("M4A \x00\x00\x00\x00M4A mp42isom")),
		mp4BoxOf("mdat", bytes.Repeat([]byte{1}, 300)),
		mp4BoxOf("moov", mp4BoxOf("mvhd", make([]byte, 100)), mp4BoxOf("udta", mp4Meta(ilst))),
	}, nil)
	got := ownTagsOf(bytes.NewReader(file), int64(len(file)))
	want := map[string][]string{"artist": {"Artist A", "Artist B"}, "album_artist": {"Artist A"},
		"artists": {"Artist A", "Artist B"}, "musicbrainz release group id": {"rg-3"}}
	if got.kind != "mp4" || !reflect.DeepEqual(got.values, want) {
		t.Errorf("read %q %q, want %q", got.kind, got.values, want)
	}
}

// What the image's ffprobe makes of an ID3v2.4 tag with TXXX:ARTISTS of two names (its
// first with a ";" after it, the second under a key of memory's bytes), read with the
// file's own tag: every artist is credited, and no key of junk is kept.
func TestTheFilesOwnListsWinOverFFprobes(t *testing.T) {
	probe := `{"format": {"format_name": "mp3", "duration": "10", "tags": {"title": "Song", "artist": "Artist A & Artist B",
		"ARTISTS": "Artist A;", "\u0016^\u000c\u0001": "Artist B", "date": "2011"}},
		"streams": [{"index": 0, "codec_name": "mp3", "codec_type": "audio"}]}`
	tag := id3Tag(4, id3Frame(4, "TPE1", id3Text("Artist A & Artist B")), id3Frame(4, "TXXX", id3Text("ARTISTS", "Artist A", "Artist B")))
	info, err := parseProbeOwn([]byte(probe), "/m/s.mp3", ownTagsOf(bytes.NewReader(tag), int64(len(tag))))
	if err != nil {
		t.Fatal(err)
	}
	if !reflect.DeepEqual(info.Artists, []string{"Artist A", "Artist B"}) {
		t.Errorf("artists %q, want both", info.Artists)
	}
	// Without the file's own: ffprobe's junk key holds no artist, and ARTISTS its first.
	info, _ = parseProbe([]byte(probe), "/m/s.mp3")
	if !reflect.DeepEqual(info.Artists, []string{"Artist A"}) {
		t.Errorf("ffprobe's alone: %q", info.Artists)
	}
}

// A FLAC tagged in ID3v2 whose Vorbis comment holds only ENCODER (ffmpeg's own FLAC
// muxer writes it): the ID3 tag fills what the comment leaves out, the comment wins
// where both say something.
func TestAFLACsID3TagFillsWhatItsCommentLeavesOut(t *testing.T) {
	probe := `{"format": {"format_name": "flac", "duration": "10", "tags": {"ENCODER": "Lavf62", "DATE": "2020"}},
		"streams": [{"index": 0, "codec_name": "flac", "codec_type": "audio"}]}`
	tag := id3Tag(4, id3Frame(4, "TIT2", id3Text("Title")), id3Frame(4, "TPE1", id3Text("Artist")), id3Frame(4, "TALB", id3Text("Album")),
		id3Frame(4, "TDRC", id3Text("1999")), id3Frame(4, "TRCK", id3Text("4/9")))
	info, err := parseProbeOwn([]byte(probe), "/m/s.flac", ownTagsOf(bytes.NewReader(tag), int64(len(tag))))
	if err != nil {
		t.Fatal(err)
	}
	if info.Title != "Title" || info.Artist != "Artist" || info.Album != "Album" || info.Track != 4 {
		t.Errorf("the ID3 tag's fields were not taken: %+v", info)
	}
	if info.Year != 2020 {
		t.Errorf("year %d: the Vorbis comment's 2020 wins over the ID3 tag's 1999", info.Year)
	}
}

// Tags that are not what they say are no tags, and nothing is read past a bound.
func TestOwnTagsRefuseWhatDoesNotFit(t *testing.T) {
	for name, file := range map[string][]byte{
		"an ID3 size past the file":    append([]byte{'I', 'D', '3', 4, 0, 0}, syncsafeBytes(1<<27)...),
		"a frame past its tag":         id3Tag(4, append([]byte("TPE1"), 0x7F, 0x7F, 0x7F, 0x7F, 0, 0, 3, 'x')),
		"ID3v2.2":                      append([]byte{'I', 'D', '3', 2, 0, 0, 0, 0, 0, 10}, make([]byte, 10)...),
		"an APE size past the file":    append([]byte("APETAGEX\xd0\x07\x00\x00\xff\xff\xff\x00\x01\x00\x00\x00"), make([]byte, 16)...),
		"an MP4 box larger than it is": append(mp4BoxOf("ftyp", []byte("M4A ")), 0x7F, 0xFF, 0xFF, 0xFF, 'm', 'o', 'o', 'v'),
		"nothing":                      {},
	} {
		got := ownTagsOf(bytes.NewReader(file), int64(len(file)))
		if len(got.values) != 0 {
			t.Errorf("%s: read %q", name, got.values)
		}
	}
}

// rva2 is an ID3 RVA2 frame's body: its identification, then the master channel's gain
// (1/512 dB) and a 16-bit peak.
func rva2(id string, gain, peak float64) []byte {
	b := append([]byte(id), 0, 1)
	b = binary.BigEndian.AppendUint16(b, uint16(int16(math.Round(gain*512))))
	return binary.BigEndian.AppendUint16(append(b, 16), uint16(math.Round(peak*32768)))
}

// An MP3's ReplayGain where other players put it: mp3gain's APEv2 tag at the end of a
// file with an ID3 tag at its head (Jellyfin and Kodi read it), and ID3's own RVA2 frame.
// Each goes with its peak, and a TXXX gain (Picard's, foobar2000's) stands before them
// (interop audit MUS-10).
func TestAnMP3sAPEv2GainIsRead(t *testing.T) {
	probe := `{"format": {"format_name": "mp3", "duration": "4", "tags": {"title": "Song"}}, "streams": [{"index": 0, "codec_name": "mp3", "codec_type": "audio", "sample_rate": "44100"}]}`
	read := func(file []byte) *FileInfo {
		t.Helper()
		info, err := parseProbeOwn([]byte(probe), "/m/s.mp3", ownTagsOf(bytes.NewReader(file), int64(len(file))))
		if err != nil {
			t.Fatal(err)
		}
		return info
	}
	is := func(v *float64, want float64) bool { return v != nil && math.Abs(*v-want) < 0.001 }
	audio := bytes.Repeat([]byte{0xFF, 0xFB, 0x90, 0x00}, 100)
	ape := apeTag([2]string{"REPLAYGAIN_TRACK_GAIN", "-4.25 dB"}, [2]string{"REPLAYGAIN_TRACK_PEAK", "0.912"},
		[2]string{"REPLAYGAIN_ALBUM_GAIN", "-3.10 dB"}, [2]string{"REPLAYGAIN_ALBUM_PEAK", "0.990"}, [2]string{"MP3GAIN_MINMAX", "120,190"})
	v1 := append([]byte("TAG"), make([]byte, 125)...)
	head := id3Tag(4, id3Frame(4, "TIT2", id3Text("Song")))
	for name, file := range map[string][]byte{
		"APEv2":           bytes.Join([][]byte{head, audio, ape}, nil),
		"APEv2 and ID3v1": bytes.Join([][]byte{head, audio, ape, v1}, nil),
	} {
		info := read(file)
		if !is(info.GainTrack, -4.25) || !is(info.PeakTrack, 0.912) || !is(info.GainAlbum, -3.10) || !is(info.PeakAlbum, 0.990) {
			t.Errorf("%s: gains %v %v, peaks %v %v", name, info.GainTrack, info.GainAlbum, info.PeakTrack, info.PeakAlbum)
		}
	}
	// RVA2, track and album.
	info := read(append(id3Tag(4, id3Frame(4, "RVA2", rva2("track", -3.5, 0.3)), id3Frame(4, "RVA2", rva2("album", -2, 0.75))), audio...))
	if !is(info.GainTrack, -3.5) || !is(info.PeakTrack, 0.3) || !is(info.GainAlbum, -2) || !is(info.PeakAlbum, 0.75) {
		t.Errorf("RVA2: gains %v %v, peaks %v %v", info.GainTrack, info.GainAlbum, info.PeakTrack, info.PeakAlbum)
	}
	// A TXXX gain stands before both; another channel than the master is passed by.
	txxx := id3Tag(4, id3Frame(4, "TXXX", id3Text("REPLAYGAIN_TRACK_GAIN", "-1.00 dB")), id3Frame(4, "TXXX", id3Text("REPLAYGAIN_TRACK_PEAK", "0.5")),
		id3Frame(4, "RVA2", rva2("track", -3.5, 0.3)))
	info = read(bytes.Join([][]byte{txxx, audio, ape}, nil))
	if !is(info.GainTrack, -1) || !is(info.PeakTrack, 0.5) {
		t.Errorf("TXXX first: %v %v", info.GainTrack, info.PeakTrack)
	}
	side := rva2("track", -3.5, 0.3)
	side[len("track")+1] = 2 // the front right channel
	if info := read(append(id3Tag(4, id3Frame(4, "RVA2", side)), audio...)); info.GainTrack != nil {
		t.Errorf("a channel's own gain was taken for the song's: %v", *info.GainTrack)
	}
}

// Picard's ID3v2.3 lists: v2.3 has none, so ARTISTS is one value with a "/" between the
// names, and the MusicBrainz artist ids the same. As many ids as names: the artists, each
// credited (as the same tags in v2.4 are). A "/" in a name stays: "AC/DC" with its one id,
// and a list whose ids do not count its names, or with none, are left whole (interop
// audit MUS-9).
func TestPicardsID3v23ListsSplitByTheirIDs(t *testing.T) {
	const id1, id2, id3 = "0d1f2c3e-4a5b-4c6d-8e7f-90a1b2c3d4e5", "1e2f3a4b-5c6d-4e7f-8a9b-0c1d2e3f4a5b", "2f3a4b5c-6d7e-4f8a-9b0c-1d2e3f4a5b6c"
	probe := `{"format": {"format_name": "mp3", "duration": "4", "tags": {"title": "Again"}}, "streams": [{"index": 0, "codec_name": "mp3", "codec_type": "audio", "sample_rate": "44100"}]}`
	artists := func(ver int, tpe1, list, ids string) []string {
		t.Helper()
		frames := [][]byte{id3Frame(ver, "TPE1", id3UTF16(tpe1)), id3Frame(ver, "TXXX", id3UTF16("ARTISTS", list))}
		if ids != "" {
			frames = append(frames, id3Frame(ver, "TXXX", id3UTF16("MusicBrainz Artist Id", ids)))
		}
		tag := id3Tag(ver, frames...)
		info, err := parseProbeOwn([]byte(probe), "/m/s.mp3", ownTagsOf(bytes.NewReader(tag), int64(len(tag))))
		if err != nil {
			t.Fatal(err)
		}
		return info.Artists
	}
	for _, c := range []struct {
		name            string
		tpe1, list, ids string
		want            []string
	}{
		{"two names, two ids", "Kestrel & Marlowe", "Kestrel/Marlowe", id1 + "/" + id2, []string{"Kestrel", "Marlowe"}},
		{"three", "A, B & C", "A / B/C", id1 + "/" + id2 + "/" + id3, []string{"A", "B", "C"}},
		{"AC/DC, one id", "AC/DC", "AC/DC", id1, []string{"AC/DC"}},
		{"AC/DC and a guest, two ids", "AC/DC feat. Guest", "AC/DC/Guest", id1 + "/" + id2, []string{"AC/DC/Guest"}},
		{"no ids", "Kestrel & Marlowe", "Kestrel/Marlowe", "", []string{"Kestrel/Marlowe"}},
		{"ids that are none", "Kestrel & Marlowe", "Kestrel/Marlowe", "x/y", []string{"Kestrel/Marlowe"}},
	} {
		if got := artists(3, c.tpe1, c.list, c.ids); !slices.Equal(got, c.want) {
			t.Errorf("%s: %q, want %q", c.name, got, c.want)
		}
	}
	// ID3v2.4 writes lists as lists: a "/" there is in a name, ids or not.
	if got := artists(4, "HUNTR/X", "HUNTR/X", id1+"/"+id2); !slices.Equal(got, []string{"HUNTR/X"}) {
		t.Errorf("v2.4: %q", got)
	}
}

// Picard's ID3v2.3 list with no ids, through the scan: split only where every name
// between the slashes is an artist the library knows and the whole is not. AC/DC filed in
// "AC/" (as download tools cut its name) stays one artist, as do HUNTR/X and K/DA.
func TestPicardsID3v23ListsSplitByKnownNames(t *testing.T) {
	l := newTestLib(t)
	v23 := func(rel, title, tpe1, artists string) {
		tag := id3Tag(3, id3Frame(3, "TIT2", id3UTF16(title)), id3Frame(3, "TPE1", id3UTF16(tpe1)), id3Frame(3, "TXXX", id3UTF16("ARTISTS", artists)))
		l.put(rel, song{tags: tags("title", title, "artist", tpe1), contents: string(tag) + rel})
	}
	// Known as artists of their own: Kestrel and Marlowe from another file's list, read
	// in the same pass (the audit's library: no file is tagged with either alone).
	l.put("Kestrel & Marlowe/Version Four/01 Four.mp3", song{tags: tags("title", "Four", "artist", "Kestrel & Marlowe", "artists", "Kestrel;Marlowe")})
	v23("Kestrel & Marlowe/Version Three/01 Three.mp3", "Three", "Kestrel & Marlowe", "Kestrel/Marlowe")
	v23("AC/Back In Black/01.mp3", "Hells Bells", "AC/DC", "AC/DC")
	v23("DC/Something/01.mp3", "Something", "DC", "DC") // "DC" known too: AC/DC is still one
	v23("HUNTR/Golden/01.mp3", "Golden", "HUNTR/X", "HUNTR/X")
	v23("Unknown Pair/Album/01.mp3", "Pair", "Kestrel/Stranger", "Kestrel/Stranger")
	l.scan(false)
	credits := func(title string) []string {
		var out []string
		for _, a := range l.track(title).Artists {
			out = append(out, a.Name)
		}
		return out
	}
	for title, want := range map[string][]string{
		"Three":       {"Kestrel", "Marlowe"},
		"Hells Bells": {"AC/DC"},
		"Golden":      {"HUNTR/X"},
		"Pair":        {"Kestrel/Stranger"},
	} {
		if got := credits(title); !slices.Equal(got, want) {
			t.Errorf("%s: %q, want %q", title, got, want)
		}
	}
}
