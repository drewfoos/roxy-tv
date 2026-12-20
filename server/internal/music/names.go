package music

import (
	"crypto/sha256"
	"encoding/hex"
	"slices"
	"strings"
	"unicode"
)

// Fold makes a name comparable: lower case, accents off, punctuation and runs of spaces
// as one space ("Fryslân" and "FRYSLAN" are one word, "AC/DC" and "ac dc" one name). A
// name that is nothing but punctuation ("!!!") is kept as it is written, lower case.
func Fold(s string) string {
	var b strings.Builder
	space := false
	for _, r := range strings.ToLower(s) {
		if unicode.Is(unicode.Mn, r) {
			continue // a combining accent: the letter before it is already written
		}
		plain, ok := plainLetter[r]
		switch {
		case ok:
			if space && b.Len() > 0 {
				b.WriteByte(' ')
			}
			space = false
			b.WriteString(plain)
		case unicode.IsLetter(r) || unicode.IsDigit(r):
			if space && b.Len() > 0 {
				b.WriteByte(' ')
			}
			space = false
			b.WriteRune(r)
		default:
			space = true
		}
	}
	if b.Len() == 0 {
		return strings.Join(strings.Fields(strings.ToLower(s)), " ")
	}
	return b.String()
}

// SortName is the name a list is ordered by: without a leading article, folded (accents
// off: "Ōkami" among the O's, not after Z), and with every run of digits as long as any
// other, so that numbers go by their size ("Vol. 2" before "Vol. 10", "Part 9" before
// "Part 10"). The article is one only when a space follows it as the name is written:
// folding first made "a-ha" "a ha", and then "ha", under H (so too "A.R. Rahman" under R
// and "The-Dream" under D). Lists of songs, albums and artists are ordered by it, and so
// is a list of the library's titles (an .nfo's sort title, where there is one, in the
// title's place).
func SortName(s string) string {
	name := strings.TrimSpace(s)
	for _, article := range []string{"the ", "a ", "an "} {
		if len(name) > len(article) && strings.EqualFold(name[:len(article)], article) {
			if rest := strings.TrimSpace(name[len(article):]); rest != "" {
				name = rest
				break
			}
		}
	}
	return padNumbers(Fold(name))
}

// sortDigits is how long every run of digits is made in a sort name.
const sortDigits = 10

// padNumbers puts zeros before every run of digits shorter than sortDigits.
func padNumbers(s string) string {
	if !strings.ContainsAny(s, "0123456789") {
		return s
	}
	var b strings.Builder
	for i := 0; i < len(s); {
		if s[i] < '0' || s[i] > '9' {
			b.WriteByte(s[i])
			i++
			continue
		}
		j := i
		for j < len(s) && s[j] >= '0' && s[j] <= '9' {
			j++
		}
		if n := j - i; n < sortDigits {
			b.WriteString(strings.Repeat("0", sortDigits-n))
		}
		b.WriteString(s[i:j])
		i = j
	}
	return b.String()
}

// keyID makes an id from what a thing is (an artist's folded name, an album's key): the
// same artist or album always has the same id, across scans and across databases.
func keyID(kind, key string) string {
	sum := sha256.Sum256([]byte(kind + keySep + key))
	return hex.EncodeToString(sum[:16])
}

// ArtistID is the id of the artist with this name.
func ArtistID(name string) string { return keyID("artist", Fold(name)) }

// UnknownArtist is who a file without an artist tag is filed under.
const UnknownArtist = "Unknown Artist"

// VariousArtists is the album artist of a compilation that names none.
const VariousArtists = "Various Artists"

// Names that contain what otherwise separates two artists. A library's own artist folders
// are the better guide (see Credits); these cover the well-known ones met as guests.
var wholeNames = map[string]bool{
	"tyler the creator":               true,
	"earth wind fire":                 true,
	"crosby stills nash young":        true,
	"crosby stills nash":              true,
	"emerson lake palmer":             true,
	"blood sweat tears":               true,
	"peter paul and mary":             true,
	"now now":                         true,
	"10 000 maniacs":                  true,
	"simon garfunkel":                 true,
	"hall oates":                      true,
	"daryl hall john oates":           true,
	"mumford sons":                    true,
	"florence the machine":            true,
	"iron wine":                       true,
	"marina and the diamonds":         true,
	"above beyond":                    true,
	"chloe x halle":                   true,
	"brooks dunn":                     true,
	"big brother the holding company": true,
	"captain tennille":                true,
	"kool the gang":                   true,
	"derek the dominos":               true,
	"dan shay":                        true,
	"she him":                         true,
	"matt kim":                        true,
	"angus julia stone":               true,
	"me first and the gimme gimmes":   true,
	"sofi tukker":                     true,
	"zeds dead":                       true,
	// Names that hold what always separates two artists (" / ", ";"), kept whole even
	// where a tag credits them beside others.
	"loona odd eye circle": true,
	"loona yyxy":           true,
	"r n gemie":            true, // R!N / Gemie
	"we na":                true, // We;Na
	"kairon irse":          true, // Kairon; IRSE!
}

// Separators that always stand between two artists.
var strongSeps = []string{";", " / ", " feat. ", " feat ", " ft. ", " ft ", " featuring ", " with ", " • ", " · ", " vs. ", " vs "}

// Credits reads an artist tag as the artists it names, the main one first.
//
// Tags join artists in many ways: "A feat. B", "A, B & C", "A; B", "A • B". Splitting at
// every comma or ampersand would cut real names in two ("Tyler, The Creator", "Simon &
// Garfunkel"), so a name is kept whole when the library knows it (known: the folded names
// of its artist folders and of artists tagged alone under a plain name, one without a
// comma, an ampersand or an " x ") or it is one of the famous ones
// above, and an ampersand or " x " only separates the last name of a comma list or two
// names of which one is known.
//
// hint is the name of the artist folder the file sits in ("" for none). When one of the
// credited artists is that folder's, that one is the main artist: the folder is where
// the song was filed.
func Credits(tag, hint string, known func(folded string) bool) []string {
	tag = strings.TrimSpace(tag)
	if tag == "" {
		return []string{UnknownArtist}
	}
	isWhole := func(name string) bool {
		f := Fold(name)
		return f != "" && (wholeNames[f] || (hint != "" && f == Fold(hint)) || (known != nil && known(f)))
	}
	var out []string
	if isWhole(tag) {
		out = []string{tag}
	} else {
		for _, part := range splitStrong(tag, isWhole) {
			out = append(out, splitList(part, isWhole)...)
		}
	}
	return orderCredits(out, tag, hint)
}

// splitStrong cuts a tag at its strong separators, except inside a name kept whole that
// holds one ("Kairon; IRSE!", "LOONA / ODD EYE CIRCLE"): the longest run of words between
// separators and commas that is such a name, what stands between them and all, is not cut.
func splitStrong(tag string, isWhole func(string) bool) []string {
	words, seps := cutAll(tag, append(append([]string{}, strongSeps...), ", "))
	strong := func(sep string) bool { return sep != ", " }
	joined := func(i, j int) string {
		var b strings.Builder
		for k := i; k < j; k++ {
			if k > i {
				b.WriteString(seps[k-1])
			}
			b.WriteString(words[k])
		}
		return strings.TrimSpace(b.String())
	}
	// kept[k]: the separator after word k is inside a name kept whole.
	kept := make([]bool, len(seps))
	for i := 0; i < len(words); {
		j := i + 1
		for k := min(len(words), i+4); k > i+1; k-- {
			if slices.ContainsFunc(seps[i:k-1], strong) && isWhole(joined(i, k)) {
				j = k
				break
			}
		}
		for k := i; k < j-1; k++ {
			kept[k] = true
		}
		i = j
	}
	var out []string
	from := 0
	for k, sep := range seps {
		if strong(sep) && !kept[k] {
			out = append(out, joined(from, k+1))
			from = k + 1
		}
	}
	return append(out, joined(from, len(words)))
}

// orderCredits tidies a list of credited names: one of each, in order, the artist whose
// folder the file is in (hint) first. An empty list is the tag itself.
func orderCredits(names []string, tag, hint string) []string {
	seen := map[string]bool{}
	var credits []string
	for _, name := range names {
		name = unwrap(strings.TrimSpace(name))
		f := Fold(name)
		if name == "" || seen[f] {
			continue
		}
		seen[f] = true
		credits = append(credits, name)
	}
	if len(credits) == 0 {
		if tag = strings.TrimSpace(tag); tag == "" {
			tag = UnknownArtist
		}
		return []string{tag}
	}
	if hint != "" {
		h := Fold(hint)
		for i, name := range credits {
			if i > 0 && Fold(name) == h {
				credits = append([]string{name}, append(append([]string{}, credits[:i]...), credits[i+1:]...)...)
				break
			}
		}
	}
	return credits
}

// shownArtist is how an artist tag that is a list joined by ";" is shown: "A & B", "A,
// B & C" ("A; B; C" when a name holds an ampersand or a comma itself), where it showed
// "A;B". Names kept whole that hold a ";" ("We;Na": isWhole) stay as they are, and a tag
// that is one name is returned as it is. Folded, the shown text is the tag (Fold drops
// what stands between names), so what is matched by it does not move.
func shownArtist(tag string, isWhole func(string) bool) string {
	if !strings.Contains(tag, ";") {
		return tag
	}
	parts, _ := cutAll(tag, []string{";"})
	var names []string
	for i := 0; i < len(parts); {
		j := i + 1
		for k := min(len(parts), i+4); k > i+1; k-- {
			if isWhole(strings.Join(parts[i:k], ";")) {
				j = k
				break
			}
		}
		if name := strings.TrimSpace(strings.Join(parts[i:j], ";")); name != "" {
			names = append(names, name)
		}
		i = j
	}
	if len(names) < 2 {
		return tag
	}
	return joinNames(names)
}

// wellKnown reports a name of the well-known ones kept whole (wholeNames).
func wellKnown(name string) bool { return wholeNames[Fold(name)] }

// joinNames is how a list of names is shown: "A & B", "A, B & C", and "A; B; C" when a
// name holds an ampersand or a comma itself.
func joinNames(names []string) string {
	if len(names) < 2 {
		return strings.Join(names, "")
	}
	for _, n := range names {
		if strings.Contains(n, "&") || strings.Contains(n, ",") {
			return strings.Join(names, "; ")
		}
	}
	return strings.Join(names[:len(names)-1], ", ") + " & " + names[len(names)-1]
}

// unwrap takes a name out of the brackets around the whole of it ("(Guest)"); brackets
// inside a name are part of it ("Nodoka Toyohama (CV: Maaya Uchida)").
func unwrap(name string) string {
	for len(name) >= 2 && (name[0] == '(' && name[len(name)-1] == ')' && !strings.ContainsAny(name[1:len(name)-1], "()") ||
		name[0] == '[' && name[len(name)-1] == ']' && !strings.ContainsAny(name[1:len(name)-1], "[]")) {
		name = strings.TrimSpace(name[1 : len(name)-1])
	}
	return name
}

// splitList reads one stretch between strong separators: "A", "A, B", "A, B & C", "A & B".
func splitList(s string, isWhole func(string) bool) []string {
	s = strings.TrimSpace(s)
	if s == "" {
		return nil
	}
	if isWhole(s) {
		return []string{s}
	}
	parts := strings.Split(s, ", ")
	if len(parts) == 1 {
		return splitPair(s, isWhole, false)
	}
	var out []string
	for i := 0; i < len(parts); {
		// A known name may itself hold commas ("Tyler, The Creator, Frank Ocean"): the
		// longest run of parts that is one is taken whole.
		taken := false
		for j := min(len(parts), i+4); j > i+1; j-- {
			if whole := strings.Join(parts[i:j], ", "); isWhole(whole) {
				out = append(out, whole)
				i, taken = j, true
				break
			}
		}
		if taken {
			continue
		}
		// "A, B & C": the ampersand ends the list. Anywhere else it is part of a name
		// unless one side is an artist the library knows.
		out = append(out, splitPair(parts[i], isWhole, i == len(parts)-1)...)
		i++
	}
	return out
}

// splitPair separates "A & B" (or "A x B", "A and B" is left alone) when listEnd says the
// ampersand closes a comma list, or when one of the two is a known artist.
func splitPair(s string, isWhole func(string) bool, listEnd bool) []string {
	s = strings.TrimSpace(s)
	if s == "" {
		return nil
	}
	if isWhole(s) {
		return []string{s}
	}
	for _, sep := range []string{" & ", " x ", " X "} {
		i := strings.Index(s, sep)
		if i <= 0 {
			continue
		}
		left, right := strings.TrimSpace(s[:i]), strings.TrimSpace(s[i+len(sep):])
		if left == "" || right == "" {
			continue
		}
		if (listEnd && sep == " & ") || isWhole(left) || isWhole(right) {
			return append([]string{left}, splitPair(right, isWhole, listEnd)...)
		}
	}
	return []string{s}
}

// splitAny cuts s at every occurrence of any of seps (matched without regard to case).
func splitAny(s string, seps []string) []string {
	parts, _ := cutAll(s, seps)
	return parts
}

// cutAll is splitAny that also says what stood between each piece and the next, as written.
func cutAll(s string, seps []string) (parts, between []string) {
	start := 0
	for i := 0; i < len(s); {
		matched := 0
		for _, sep := range seps {
			if len(s)-i >= len(sep) && strings.EqualFold(s[i:i+len(sep)], sep) {
				matched = len(sep)
				break
			}
		}
		if matched == 0 {
			i++
			continue
		}
		parts = append(parts, s[start:i])
		between = append(between, s[i:i+matched])
		i += matched
		start = i
	}
	return append(parts, s[start:]), between
}
