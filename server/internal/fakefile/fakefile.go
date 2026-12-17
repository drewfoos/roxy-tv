// Package fakefile tells a file named as media that is something else: a program, a script
// or an archive given a video's or a song's name. Torrents and Soulseek shares carry such
// fakes (one named as an episode was a 1.2 GB Windows program). The library and the music
// scan refuse them, a file the library knew that was replaced by one is taken out of it,
// and a file is looked at again where it is sent, so a fake never plays as an episode or a
// song in Roxy. Nothing is ever run by Roxy; but a fake that sat among the episodes misled.
//
// A real file must never be taken for a fake (the library would drop it), so a file is
// told as one only when it begins as a program or an archive in full (a Windows program's
// own header, not "MZ" alone; a script's "#!/", not "#!", which AMR sound begins with) AND
// does not begin as any kind of media: a Blu-ray stream begins with a 4-byte time that can
// be anything, and its packets after it say what it is.
package fakefile

import (
	"bytes"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"os"

	"github.com/roxy-media/roxy/server/internal/safefs"
)

// ErrNotMedia is the refusal of a file named as media whose content is not.
var ErrNotMedia = errors.New("not media")

// headSize is how much of a file is looked at: a Windows program's own header is found by
// a place written at 0x3C (0x80 to 0x200 in practice), and two packets of a transport
// stream say that it is one.
const headSize = 4096

// programs are the beginnings of what is never a video or a song, and what each is.
var programs = []struct {
	is   func(head []byte) bool
	what string
}{
	{windowsProgram, "a Windows program"},
	{prefix("\x7fELF"), "a Linux program"},
	{prefix("#!/"), "a script"},
	{prefix("#! /"), "a script"},
	{prefix("PK\x03\x04"), "a zip archive"},
	{prefix("Rar!\x1a\x07"), "a rar archive"},
	{prefix("7z\xbc\xaf\x27\x1c"), "a 7z archive"},
	{prefix("\xca\xfe\xba\xbe"), "a Java or macOS program"},
	{prefix("\xcf\xfa\xed\xfe"), "a macOS program"},
	{prefix("\xce\xfa\xed\xfe"), "a macOS program"},
	{prefix("\xfe\xed\xfa\xcf"), "a macOS program"},
	{prefix("\xfe\xed\xfa\xce"), "a macOS program"},
	{prefix("dex\n0"), "an Android program"},
}

// media are the beginnings of the kinds of media the library and the music read.
var media = []func(head []byte) bool{
	prefix("\x1a\x45\xdf\xa3"), // Matroska, WebM
	isoBox,                     // MP4, MOV, M4A, 3GP
	prefix("RIFF"),             // AVI, WAV
	packets(0, 188),            // MPEG transport stream
	packets(4, 192),            // the same with a 4-byte time before each packet (Blu-ray)
	prefix("\x00\x00\x01\xba"), // MPEG program stream (VOB, MPG)
	prefix("\x00\x00\x01\xb3"), // MPEG video
	prefix("\x30\x26\xb2\x75"), // ASF: WMV, WMA
	prefix("FLV"),
	prefix(".RMF"), // RealMedia
	prefix("ID3"),
	mpegAudio, // MP3, AAC without a tag
	prefix("fLaC"), prefix("OggS"), prefix("MAC "), prefix("wvpk"), prefix("FORM"),
	prefix("DSD "), prefix("FRM8"), prefix("MPCK"), prefix("TTA1"), prefix("#!AMR"),
	prefix("NSVf"), prefix("NSVs"),
}

func prefix(p string) func([]byte) bool {
	return func(head []byte) bool { return bytes.HasPrefix(head, []byte(p)) }
}

// windowsProgram: "MZ", and the "PE" header at the place the old header names.
func windowsProgram(head []byte) bool {
	if !bytes.HasPrefix(head, []byte("MZ")) || len(head) < 0x40 {
		return false
	}
	at := int64(binary.LittleEndian.Uint32(head[0x3c:]))
	return at+4 <= int64(len(head)) && bytes.Equal(head[at:at+4], []byte("PE\x00\x00"))
}

// isoBox: the first box of an ISO media file (its size, then its kind).
func isoBox(head []byte) bool {
	if len(head) < 8 {
		return false
	}
	switch string(head[4:8]) {
	case "ftyp", "moov", "mdat", "free", "wide", "skip", "pnot":
		return true
	}
	return false
}

// packets: transport stream packets of size bytes, the first sync byte at first.
func packets(first, size int) func([]byte) bool {
	return func(head []byte) bool {
		return len(head) > first+size && head[first] == 0x47 && head[first+size] == 0x47
	}
}

// mpegAudio: an MPEG audio frame's sync (MP3, or AAC in ADTS) at the very start.
func mpegAudio(head []byte) bool {
	return len(head) > 1 && head[0] == 0xff && head[1]&0xe0 == 0xe0
}

// What says what a file beginning with head is when it is a program, a script or an
// archive, and "" when it is not one of them (it may still be a damaged or an odd file:
// only what is certainly not media is told).
func What(head []byte) string {
	for _, is := range media {
		if is(head) {
			return ""
		}
	}
	for _, p := range programs {
		if p.is(head) {
			return p.what
		}
	}
	return ""
}

// Check reads the start of the file at path and refuses it (ErrNotMedia, saying what it
// is) when it is a program, a script or an archive. A file that cannot be read is not
// judged here: whoever reads it next says why.
func Check(path string) error {
	f, _, err := safefs.OpenRegular(path)
	if err != nil {
		return nil
	}
	defer f.Close()
	return CheckOpen(f)
}

// CheckOpen is Check of a file already open, read where it begins without moving its
// place: where a file is sent, the file looked at is the file that is sent (a name looked
// at, then opened again, can by then be another file).
func CheckOpen(f io.ReaderAt) error {
	head := make([]byte, headSize)
	n, err := f.ReadAt(head, 0)
	if err != nil && !errors.Is(err, io.EOF) {
		return nil
	}
	if what := What(head[:n]); what != "" {
		return fmt.Errorf("%w: it is %s", ErrNotMedia, what)
	}
	return nil
}

var _ io.ReaderAt = (*os.File)(nil)
