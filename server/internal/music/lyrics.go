package music

import (
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"sort"
	"strconv"
	"strings"
	"unicode"
	"unicode/utf16"
	"unicode/utf8"

	"golang.org/x/text/language"

	"github.com/roxy-media/roxy/server/internal/safefs"
)

// Lyrics are a song's words. Synced lyrics carry the time each line is sung at.
type Lyrics struct {
	Source string      `json:"source"` // "lrc" | "txt" | "embedded" | "online"
	Synced bool        `json:"synced"`
	Lines  []LyricLine `json:"lines"`
}

// LyricLine is one line; Ms is when it starts (0 on every line of unsynced lyrics).
type LyricLine struct {
	Ms   int64  `json:"ms"`
	Text string `json:"text"`
}

// maxLyricsFile: a lyrics file is a few kilobytes; anything much larger is not one.
const maxLyricsFile = 1 << 20

// What a song's lyrics may come to once read (ParseLyrics): a long song has a few hundred
// lines and a chorus comes back a handful of times.
const (
	maxLyricLines = 5000
	maxLineMarks  = 32
	maxLyricsText = 256 << 10
)

// lyricsExts are the files read as a song's lyrics when they sit beside it under its
// name ("Song.mp3" + "Song.lrc"), in the order they are preferred: ".elrc" is Jellyfin's
// name for an LRC file whose lines carry each word's time as well ("enhanced" LRC).
var lyricsExts = []string{".lrc", ".elrc", ".txt"}

// lyricsKind is the kind of lyrics a lyrics file's extension says ("lrc" for both kinds
// of LRC: the words' times are read past, as in any LRC), "" for no lyrics file.
func lyricsKind(ext string) string {
	switch strings.ToLower(ext) {
	case ".lrc", ".elrc":
		return "lrc"
	case ".txt":
		return "txt"
	}
	return ""
}

// lyricsSidecars lists the lyrics files beside a song, among the names in its folder (in
// any case), in the order they are preferred: its own name with each of lyricsExts
// ("Song.lrc", "Song.elrc"), then its name with a language before the extension
// ("Song.en.lrc", "Song.ja.lrc": Jellyfin and Plex read those; by name), the synced
// kinds before the plain ("Song.txt", "Song.en.txt"). A language is one ISO 639 knows by
// two letters, written so or by three ("eng", "jpn"), with a region or script after it
// ("pt-BR", "zh_Hans"); a name that is another song's ("Song.en.mp3" beside "Song.mp3")
// is that song's.
func lyricsSidecars(audioName string, names []string) []string {
	stem := strings.ToLower(strings.TrimSuffix(audioName, filepath.Ext(audioName)))
	type found struct {
		name       string
		synced     bool
		lang       bool
		ext, lower string
	}
	var all []found
	var audioStems map[string]bool // asked for only when a name has a language
	for _, n := range names {
		lower := strings.ToLower(n)
		ext := filepath.Ext(lower)
		kind := lyricsKind(ext)
		if kind == "" || !strings.HasPrefix(lower, stem+".") {
			continue
		}
		rest := strings.TrimSuffix(lower[len(stem)+1:], ext)
		f := found{name: n, synced: kind == "lrc", ext: ext, lower: lower}
		switch {
		case lower == stem+ext:
		case lyricsLanguage(rest):
			if audioStems == nil {
				audioStems = map[string]bool{}
				for _, other := range names {
					if IsAudioFile(other) {
						audioStems[strings.ToLower(strings.TrimSuffix(other, filepath.Ext(other)))] = true
					}
				}
			}
			if audioStems[stem+"."+rest] {
				continue // another song's
			}
			f.lang = true
		default:
			continue
		}
		all = append(all, f)
	}
	rank := func(f found) int {
		r := 0
		if !f.synced {
			r += 2
		}
		if f.lang {
			r++
		}
		return r
	}
	extRank := func(ext string) int { return slices.Index(lyricsExts, ext) }
	sort.SliceStable(all, func(i, j int) bool {
		a, b := all[i], all[j]
		if ra, rb := rank(a), rank(b); ra != rb {
			return ra < rb
		}
		if !a.lang && extRank(a.ext) != extRank(b.ext) {
			return extRank(a.ext) < extRank(b.ext)
		}
		return a.lower < b.lower
	})
	out := make([]string, len(all))
	for i, f := range all {
		out[i] = f.name
	}
	return out
}

// lyricsLanguage reports whether the part of a lyrics file's name between the song's
// name and the extension names a language (see lyricsSidecars).
func lyricsLanguage(part string) bool {
	if len(part) < 2 || len(part) > 16 || strings.ContainsAny(part, ". ") {
		return false
	}
	tag, err := language.Parse(strings.ReplaceAll(part, "_", "-"))
	if err != nil {
		return false
	}
	base, _ := tag.Base()
	b := base.String()
	return len(b) == 2 && b != "und"
}

// SidecarKind says which lyrics file a song has beside it ("lrc", "txt" or ""), given the
// names in its folder (lower case, as present[name] = true).
func SidecarKind(audioName string, present map[string]bool) string {
	names := make([]string, 0, len(present))
	for n := range present {
		names = append(names, n)
	}
	if found := lyricsSidecars(audioName, names); len(found) > 0 {
		return lyricsKind(filepath.Ext(found[0]))
	}
	return ""
}

// LyricsFile is a lyrics file beside a song: where it is and what kind of lyrics it holds
// ("lrc" / "txt").
type LyricsFile struct {
	Path, Kind string
}

// LyricsFiles lists the lyrics files beside an audio file in the order they are
// preferred (see lyricsSidecars), whatever the case of their names ("Song.LRC").
func LyricsFiles(audioPath string) []LyricsFile {
	dir := filepath.Dir(audioPath)
	entries, err := os.ReadDir(dir)
	if err != nil {
		return nil
	}
	names := make([]string, 0, len(entries))
	for _, e := range entries {
		if !e.IsDir() {
			names = append(names, e.Name())
		}
	}
	var out []LyricsFile
	for _, n := range lyricsSidecars(filepath.Base(audioPath), names) {
		out = append(out, LyricsFile{Path: filepath.Join(dir, n), Kind: lyricsKind(filepath.Ext(n))})
	}
	return out
}

// SidecarPath finds the lyrics file of kind ("lrc" / "txt") beside an audio file,
// whatever the case of its name ("Song.LRC"): the first of LyricsFiles of that kind.
func SidecarPath(audioPath, kind string) (string, bool) {
	for _, f := range LyricsFiles(audioPath) {
		if f.Kind == kind {
			return f.Path, true
		}
	}
	return "", false
}

// MaxLyricsFile is how large a lyrics file may be (and the lyrics in a tag).
const MaxLyricsFile = maxLyricsFile

// ReadLyricsFile reads a lyrics file. One that is too large, not text, or not a file at
// all (a pipe or a device with a lyrics file's name) is refused.
func ReadLyricsFile(path string) (string, bool) {
	b, err := safefs.ReadRegular(path, maxLyricsFile)
	if err != nil {
		return "", false
	}
	return decodeText(b)
}

// LyricsText is a lyrics file's bytes as text (UTF-8, UTF-16 with its mark, else Latin-1);
// false for what is not text.
func LyricsText(b []byte) (string, bool) { return decodeText(b) }

// decodeText reads a text file as UTF-8, or as UTF-16 when it starts with that mark
// (lyrics tools on Windows write both). Anything else that is not valid UTF-8 is read as
// Latin-1, which is what old .lrc files are.
func decodeText(b []byte) (string, bool) {
	switch {
	case len(b) >= 3 && b[0] == 0xEF && b[1] == 0xBB && b[2] == 0xBF:
		b = b[3:]
	case len(b) >= 2 && ((b[0] == 0xFF && b[1] == 0xFE) || (b[0] == 0xFE && b[1] == 0xFF)):
		return utf16Text(b[2:], b[0] == 0xFF), true
	}
	// UTF-16 without its mark (some tools leave it out): every other byte of a text in
	// Latin letters is zero. It was refused as "binary", and the song had no lyrics.
	if little, ok := looksUTF16(b); ok {
		return utf16Text(b, little), true
	}
	if utf8.Valid(b) {
		if strings.ContainsRune(string(b), 0) {
			return "", false // binary
		}
		return string(b), true
	}
	runes := make([]rune, len(b))
	for i, c := range b {
		if c == 0 {
			return "", false
		}
		// Windows-1252, which is Latin-1 but for 0x80 to 0x9F: the curly quotes and the
		// dashes of every lyrics file typed on Windows. Read as Latin-1 they were
		// control characters, and "don't" was "don" and "t" with nothing between.
		if c >= 0x80 && c <= 0x9F && windows1252[c-0x80] != 0 {
			runes[i] = windows1252[c-0x80]
			continue
		}
		runes[i] = rune(c)
	}
	return string(runes), true
}

// utf16Text reads UTF-16, pairs of surrogates as the one character they are (each half
// was taken for a character of its own, and anything outside the basic plane, an emoji,
// came out as two that are none).
func utf16Text(b []byte, little bool) string {
	units := make([]uint16, 0, len(b)/2)
	for i := 0; i+1 < len(b); i += 2 {
		if little {
			units = append(units, uint16(b[i+1])<<8|uint16(b[i]))
		} else {
			units = append(units, uint16(b[i])<<8|uint16(b[i+1]))
		}
	}
	return string(utf16.Decode(units))
}

// looksUTF16 reports whether text without a mark is UTF-16, and of which byte order: an
// even number of bytes of which, in one of the two places of each pair, nearly all are
// zero and in the other hardly any.
func looksUTF16(b []byte) (little, ok bool) {
	if len(b) < 8 || len(b)%2 != 0 {
		return false, false
	}
	var even, odd int
	for i, c := range b {
		if c == 0 {
			if i%2 == 0 {
				even++
			} else {
				odd++
			}
		}
	}
	pairs := len(b) / 2
	switch {
	case odd*10 >= pairs*7 && even*20 <= pairs:
		return true, true
	case even*10 >= pairs*7 && odd*20 <= pairs:
		return false, true
	}
	return false, false
}

// windows1252 is what the bytes 0x80 to 0x9F are in Windows-1252 (0: not used there).
var windows1252 = [32]rune{
	0x20AC, 0, 0x201A, 0x0192, 0x201E, 0x2026, 0x2020, 0x2021, 0x02C6, 0x2030, 0x0160, 0x2039, 0x0152, 0, 0x017D, 0,
	0, 0x2018, 0x2019, 0x201C, 0x201D, 0x2022, 0x2013, 0x2014, 0x02DC, 0x2122, 0x0161, 0x203A, 0x0153, 0, 0x017E, 0x0178,
}

var (
	reLrcTime = regexp.MustCompile(`^\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?\]`)
	// With hours ("[1:02:03.45]": a mix, a concert). Told from minutes, seconds and
	// hundredths written with a colon ("[02:03:45]") by its dot.
	reLrcHours = regexp.MustCompile(`^\[(\d{1,2}):(\d{1,2}):(\d{1,2})\.(\d{1,3})\]`)
	reLrcMeta  = regexp.MustCompile(`^\[([a-zA-Z#]+):([^\]]*)\]\s*$`)
	// Word-by-word times inside a line ("<00:12.34>"), which only karaoke players use.
	reLrcWord = regexp.MustCompile(`<\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?>`)
	// An address where words should be: what a release group leaves in a lyrics file or a
	// lyrics tag in place of the lyrics ("www.t.me/somebody"). Nobody sings one.
	// (An ending of two letters counts only with something after it, "name.me/x": a
	// sentence that ends in "me" and runs into the next, "back to me.To the place", is
	// no address, and the line was left out.)
	reAdvert = regexp.MustCompile(`(?i)(https?://|www\.|\bt\.me/|\b[a-z0-9-]+\.(com|net|org|xyz)(/|\b)|\b[a-z0-9-]+\.(io|me|tv|ru|cc|to)/)`)
)

// lrcMeta is what a line in brackets with a colon is about the file, not words: the keys
// LRC knows. Any such line was taken for one, and "[Chorus: Rihanna]" or "[Outro: both]"
// went out of plain lyrics while "[Verse 1: Eminem]" and "[Bridge]" stayed.
var lrcMeta = map[string]bool{"ar": true, "ti": true, "al": true, "au": true, "by": true, "re": true, "ve": true, "la": true,
	"length": true, "offset": true, "tool": true, "id": true, "lang": true, "#": true}

// isAdvert reports whether a line is an address left in place of words.
func isAdvert(line string) bool {
	return reAdvert.MatchString(line)
}

// hasWords reports whether lines hold anything that is sung: a letter or a digit somewhere.
func hasWords(lines []LyricLine) bool {
	for _, l := range lines {
		for _, r := range l.Text {
			if unicode.IsLetter(r) || unicode.IsDigit(r) {
				return true
			}
		}
	}
	return false
}

// lyricsOrNothing is a file's own lyrics tag as it is kept: nothing when it holds no lyrics.
func lyricsOrNothing(text string) string {
	if LyricsKind(text, "embedded") == "" {
		return ""
	}
	return text
}

// LyricsKind says whether text is lyrics at all ("" when it is not: empty, or nothing
// but an address), and of which kind when it is.
func LyricsKind(text, source string) string {
	if len(ParseLyrics(text, source).Lines) == 0 {
		return ""
	}
	return source
}

// ParseLyrics reads lyrics text. Text with LRC time marks ("[01:23.45]words") comes back
// synced and in time order: a line with several marks is sung at each of them, and the
// file's own offset ("[offset:+250]", milliseconds, positive = earlier) is applied. Text
// without marks comes back line by line, unsynced. An address left where words should be
// is left out, and text with nothing sung in it comes back with no lines: not lyrics.
//
// What comes back is bounded whatever the text: at most maxLyricLines lines, a line sung
// at most maxLineMarks times, and maxLyricsText bytes of words in all (the rest is left
// out). A line is given once for each of its marks, so one line with a hundred thousand
// marks and half a megabyte of words, a file well inside the size a lyrics file may be,
// was fifty gigabytes on its way out.
func ParseLyrics(text, source string) Lyrics {
	// (A byte-order mark left at the head of a tag or an answer stands before the first
	// line's bracket, and that line was no time mark.)
	text = strings.TrimPrefix(text, "\uFEFF")
	text = strings.ReplaceAll(strings.ReplaceAll(text, "\r\n", "\n"), "\r", "\n")
	out := Lyrics{Source: source}
	var synced []LyricLine
	var plain []string
	var offset int64
	words, full := 0, false
	// room reports whether one more line of this length may be taken, and counts it.
	room := func(taken int, line string) bool {
		if taken >= maxLyricLines || words+len(line) > maxLyricsText {
			full = true
			return false
		}
		words += len(line)
		return true
	}
	for _, raw := range strings.Split(text, "\n") {
		if full {
			break
		}
		line := strings.TrimSpace(raw)
		if m := reLrcMeta.FindStringSubmatch(line); m != nil && lrcMeta[strings.ToLower(m[1])] {
			if strings.EqualFold(m[1], "offset") {
				offset, _ = strconv.ParseInt(strings.TrimSpace(m[2]), 10, 64)
			}
			continue // [ar:], [ti:], [length:], [by:] ... are about the file, not words
		}
		var times []int64
		for {
			if h := reLrcHours.FindStringSubmatch(line); h != nil {
				hours, _ := strconv.ParseInt(h[1], 10, 64)
				min, _ := strconv.ParseInt(h[2], 10, 64)
				sec, _ := strconv.ParseInt(h[3], 10, 64)
				frac, _ := strconv.ParseInt((h[4] + "00")[:3], 10, 64)
				if len(times) < maxLineMarks {
					times = append(times, hours*3600000+min*60000+sec*1000+frac)
				}
				line = strings.TrimSpace(line[len(h[0]):])
				continue
			}
			m := reLrcTime.FindStringSubmatch(line)
			if m == nil {
				break
			}
			min, _ := strconv.ParseInt(m[1], 10, 64)
			sec, _ := strconv.ParseInt(m[2], 10, 64)
			var ms int64
			if m[3] != "" {
				frac, _ := strconv.ParseInt(m[3], 10, 64)
				switch len(m[3]) {
				case 1:
					ms = frac * 100
				case 2:
					ms = frac * 10
				default:
					ms = frac
				}
			}
			if len(times) < maxLineMarks {
				times = append(times, min*60000+sec*1000+ms)
			}
			line = strings.TrimSpace(line[len(m[0]):])
		}
		line = strings.TrimSpace(reLrcWord.ReplaceAllString(line, ""))
		if isAdvert(line) {
			continue
		}
		if len(times) == 0 {
			if room(len(plain), line) {
				plain = append(plain, line)
			}
			continue
		}
		for _, t := range times {
			if !room(len(synced), line) {
				break
			}
			synced = append(synced, LyricLine{Ms: t, Text: line})
		}
	}
	if len(synced) > 0 {
		for i := range synced {
			if synced[i].Ms -= offset; synced[i].Ms < 0 {
				synced[i].Ms = 0
			}
		}
		sort.SliceStable(synced, func(i, j int) bool { return synced[i].Ms < synced[j].Ms })
		if !hasWords(synced) {
			return out // time marks and nothing sung at them
		}
		out.Synced, out.Lines = true, synced
		return out
	}
	// Unsynced: the words as written, without blank lines at either end.
	for len(plain) > 0 && plain[0] == "" {
		plain = plain[1:]
	}
	for len(plain) > 0 && plain[len(plain)-1] == "" {
		plain = plain[:len(plain)-1]
	}
	lines := make([]LyricLine, 0, len(plain))
	for _, l := range plain {
		lines = append(lines, LyricLine{Text: l})
	}
	if hasWords(lines) {
		out.Lines = lines
	}
	return out
}
