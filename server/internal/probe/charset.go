package probe

import (
	"bytes"
	"io"
	"os"
	"regexp"
	"strings"
	"unicode/utf8"
)

// The character set of a subtitle file ffmpeg converts (SAMI, MicroDVD).
//
// ffmpeg reads their text as UTF-8 unless told otherwise (-sub_charenc), and drops every
// line that is not: a SAMI of Windows-1252, or the classic Korean one in CP949, came out
// with no lines at all, or failed ("Invalid UTF-8 in decoded subtitles text", then
// "Decode error rate exceeds maximum"). UTF-16 is not named: ffmpeg reads it by its mark
// itself, and refuses a set named for text it has already made UTF-8.

// charsetHead is how much of the file is looked at.
const charsetHead = 4 << 20

// sidecarCharset is what -sub_charenc is given for the file the tracks are converted
// from; "" when ffmpeg reads it as it is (UTF-8, or a mark ffmpeg knows) or the tracks
// are not of a converted text file.
func sidecarCharset(path string, tracks []TextTrack) string {
	converted := false
	for _, t := range tracks {
		converted = converted || t.Codec == "sami" || t.Codec == "microdvd"
	}
	if !converted {
		return ""
	}
	f, err := os.Open(path)
	if err != nil {
		return "" // ffmpeg says what is wrong with it
	}
	defer f.Close()
	head, err := io.ReadAll(io.LimitReader(f, charsetHead))
	if err != nil {
		return ""
	}
	return legacyCharset(head, len(head) == charsetHead)
}

// legacyCharset is the 8-bit character set the text is in, by iconv's name; "" for UTF-8
// and for text that begins with a mark of UTF-8 or UTF-16. What is not UTF-8 is taken
// for Windows-1252, as the lyrics reader does (music.LyricsText), unless a SAMI file
// names a language of its own in its styles ("lang: ko-KR"): its code page then. cut: the
// text goes on past head, which may end inside a character.
func legacyCharset(head []byte, cut bool) string {
	if bytes.HasPrefix(head, []byte{0xEF, 0xBB, 0xBF}) || bytes.HasPrefix(head, []byte{0xFF, 0xFE}) || bytes.HasPrefix(head, []byte{0xFE, 0xFF}) {
		return ""
	}
	if (utf8.Valid(head) || cut && validUTF8Head(head)) && bytes.IndexByte(head, 0) < 0 {
		return ""
	}
	for _, m := range samiLang.FindAllSubmatch(head, 16) {
		if cs := codePageOf(strings.ToLower(string(m[1]))); cs != "" {
			return cs
		}
	}
	return "CP1252"
}

// validUTF8Head: the text is UTF-8, but for a character cut short at the end of what was
// read.
func validUTF8Head(b []byte) bool {
	for cut := 1; cut <= 3 && cut < len(b); cut++ {
		if utf8.Valid(b[:len(b)-cut]) && !utf8.FullRune(b[len(b)-cut:]) {
			return true
		}
	}
	return false
}

// samiLang finds the languages a SAMI file's style classes name (".KRCC { Name: Korean;
// lang: ko-KR; }").
var samiLang = regexp.MustCompile(`(?i)lang\s*:\s*([a-z]{2,3}(?:-[a-z]{2,4})?)`)

// codePageOf is the Windows code page text of the language was written in before UTF-8;
// "" for a language of Windows-1252's.
func codePageOf(lang string) string {
	base, region, _ := strings.Cut(lang, "-")
	switch base {
	case "ko", "kor":
		return "CP949"
	case "ja", "jpn":
		return "CP932"
	case "zh", "zho", "chi":
		if region == "tw" || region == "hk" || region == "mo" || region == "hant" {
			return "BIG5"
		}
		return "GBK"
	case "ru", "rus", "uk", "ukr", "bg", "bul", "be", "bel", "sr", "srp", "mk", "mkd":
		return "CP1251"
	case "el", "ell", "gre":
		return "CP1253"
	case "tr", "tur":
		return "CP1254"
	case "he", "heb", "iw":
		return "CP1255"
	case "ar", "ara", "fa", "fas", "per":
		return "CP1256"
	case "pl", "pol", "cs", "ces", "cze", "sk", "slk", "slo", "hu", "hun", "ro", "ron", "rum", "hr", "hrv", "sl", "slv":
		return "CP1250"
	case "th", "tha":
		return "CP874"
	case "vi", "vie":
		return "CP1258"
	}
	return ""
}
