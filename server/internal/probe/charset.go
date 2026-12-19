package probe

import (
	"bytes"
	"io"
	"os"
	"regexp"
	"strings"
	"unicode/utf8"

	"golang.org/x/text/encoding"
	"golang.org/x/text/encoding/charmap"
	"golang.org/x/text/encoding/japanese"
	"golang.org/x/text/encoding/korean"
	"golang.org/x/text/encoding/simplifiedchinese"
	"golang.org/x/text/encoding/traditionalchinese"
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
	converted, lang := false, ""
	for _, t := range tracks {
		if t.Codec == "sami" || t.Codec == "microdvd" {
			converted = true
			if lang == "" {
				lang = t.Language
			}
		}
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
	return legacyCharsetIn(head, len(head) == charsetHead, lang)
}

// legacyCharset is the 8-bit character set the text is in, by iconv's name; "" for UTF-8
// and for text that begins with a mark of UTF-8 or UTF-16. What is not UTF-8 is taken
// for Windows-1252, as the lyrics reader does (music.LyricsText), unless a SAMI file
// names a language of its own in its styles ("lang: ko-KR"): its code page then. cut: the
// text goes on past head, which may end inside a character.
func legacyCharset(head []byte, cut bool) string { return legacyCharsetIn(head, cut, "") }

// legacyCharsetIn is legacyCharset for a track of the language lang (its sidecar's tag,
// "Film.ru.sub"; "" for none): what is not UTF-8 and names no language of its own is
// taken for that language's code page before Windows-1252, as Kodi's subtitle character
// set follows the language (Russian Windows-1251, Korean CP949).
func legacyCharsetIn(head []byte, cut bool, lang string) string {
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
	if cs := CodePageOf(lang); cs != "" {
		return cs
	}
	return "CP1252"
}

// CodePageOf is the code page (iconv's name) text in the language lang (ISO 639-1 or -2,
// a region after it) was written in before UTF-8; "" for a language of Windows-1252's,
// or none.
func CodePageOf(lang string) string { return codePageOf(strings.ToLower(strings.TrimSpace(lang))) }

// codePages are the code pages CodePageOf names, as decoders.
var codePages = map[string]encoding.Encoding{
	"CP949":  korean.EUCKR, // x/text's EUC-KR is Windows' 949, every Hangul syllable
	"CP932":  japanese.ShiftJIS,
	"GBK":    simplifiedchinese.GBK,
	"BIG5":   traditionalchinese.Big5,
	"CP1250": charmap.Windows1250, "CP1251": charmap.Windows1251, "CP1253": charmap.Windows1253,
	"CP1254": charmap.Windows1254, "CP1255": charmap.Windows1255, "CP1256": charmap.Windows1256,
	"CP874": charmap.Windows874, "CP1258": charmap.Windows1258,
}

// DecodeCodePage reads text in the code page cs (one CodePageOf names) as UTF-8. false
// for another name, and for what is not text (a NUL in it). A byte the code page has no
// letter for becomes U+FFFD.
func DecodeCodePage(b []byte, cs string) (string, bool) {
	enc, ok := codePages[cs]
	if !ok || bytes.IndexByte(b, 0) >= 0 {
		return "", false
	}
	out, err := enc.NewDecoder().Bytes(b)
	if err != nil {
		return "", false
	}
	return string(bytes.ToValidUTF8(out, []byte("\ufffd"))), true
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
