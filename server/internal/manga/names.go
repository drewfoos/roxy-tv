package manga

import (
	"path"
	"regexp"
	"strconv"
	"strings"
)

// What the names say. A folder is "Series (2018)"; a volume "Series v01 (2005)
// (Group)_(E646E022).cbz", "Series Vol.01-04 …", "Series v11 (97-98)"; a folder inside a
// series' folder is another edition of it, or its extras.

var (
	reYear     = regexp.MustCompile(`\((19\d\d|20\d\d)(?:-(?:19\d\d|20\d\d)?)?\)`)
	reCRC      = regexp.MustCompile(`[\s_]*[(\[][0-9A-Fa-f]{8}[)\]]$`)
	reBrackets = regexp.MustCompile(`\([^()]*\)|\[[^\[\]]*\]|\{[^{}]*\}`)
	reVolume   = regexp.MustCompile(`(?i)(?:^|[\s_.\-])v(?:ol(?:ume)?s?)?[\s_.]*(\d{1,4}(?:\.\d{1,2})?)(?:\s*-\s*v?(\d{1,4}(?:\.\d{1,2})?))?(?:$|[^\d.]|\.\D)`)
	reChapter  = regexp.MustCompile(`(?i)(?:^|[\s_.\-])(?:c|ch|chap|chapter|episode|ep)[\s_.]*(\d{1,4}(?:\.\d{1,2})?)(?:\s*-\s*c?(\d{1,4}(?:\.\d{1,2})?))?(?:$|[^\d.]|\.\D)`)
	reRange    = regexp.MustCompile(`\((\d{1,4}(?:\.\d{1,2})?)\s*-\s*(\d{1,4}(?:\.\d{1,2})?)\)`)
	reHash     = regexp.MustCompile(`#\s*(\d{1,4}(?:\.\d{1,2})?)`)
	reLastNum  = regexp.MustCompile(`(?:^|\s)(\d{1,4}(?:\.\d{1,2})?)$`)
	reExtra    = regexp.MustCompile(`(?i)\b(extras?|specials?|art\s?books?|omakes?|one[\s-]?shots?|bonus|side stor(?:y|ies)|illustrations?|fan\s?books?|guide\s?books?|data\s?books?)\b`)
)

func number(s string) *float64 {
	if s == "" {
		return nil
	}
	v, err := strconv.ParseFloat(s, 64)
	if err != nil {
		return nil
	}
	return &v
}

// tidy makes a name of what is left of one: no brackets, no underscores for spaces, no
// dashes left hanging.
func tidy(s string) string {
	s = strings.Join(strings.Fields(strings.ReplaceAll(s, "_", " ")), " ")
	return strings.Trim(s, " -–—:,.")
}

// seriesName reads a series' folder.
func seriesName(dir string) (title string, year int) {
	base := path.Base(dir)
	if m := reYear.FindStringSubmatch(base); m != nil {
		year, _ = strconv.Atoi(m[1])
	}
	title = tidy(reBrackets.ReplaceAllString(base, " "))
	if title == "" {
		title = tidy(strings.Trim(base, "()[]{}"))
	}
	if title == "" {
		title = base
	}
	return title, year
}

// editionOf reads a folder inside a series' folder ("" is the folder itself).
func editionOf(dir string) (name, kind string) {
	if dir == "" {
		return "", "main"
	}
	name = tidy(strings.NewReplacer("[", " ", "]", " ", "{", " ", "}", " ", "/", " · ").Replace(dir))
	if name == "" {
		name = dir
	}
	if reExtra.MatchString(name) {
		return name, "extra"
	}
	return name, "other"
}

// volumeName is what a volume's file name says.
type volumeName struct {
	Unit        string // "volume", "chapter" or "" (neither: an artbook, an extra)
	Number      *float64
	NumberEnd   *float64
	Title       string   // what is left when the series and the numbers are taken out
	ChapterFrom *float64 // "(97-98)"
	ChapterTo   *float64
	Series      string // what stands before the number
}

// parseVolume reads a volume's file name; series are the names its series goes by.
func parseVolume(file string, series ...string) volumeName {
	base := strings.TrimSuffix(file, path.Ext(file))
	// First of all: "(C342CA8A)" has been read as a chapter 342.
	base = reCRC.ReplaceAllString(base, "")
	var v volumeName
	if m := reRange.FindStringSubmatch(base); m != nil {
		v.ChapterFrom, v.ChapterTo = number(m[1]), number(m[2])
	}
	plain := reBrackets.ReplaceAllString(base, " ")
	rest := plain
	take := func(re *regexp.Regexp, unit string) bool {
		m := re.FindStringSubmatchIndex(plain)
		if m == nil {
			return false
		}
		group := func(i int) string {
			if 2*i >= len(m) || m[2*i] < 0 {
				return ""
			}
			return plain[m[2*i]:m[2*i+1]]
		}
		v.Unit, v.Number, v.NumberEnd = unit, number(group(1)), number(group(2))
		if v.NumberEnd != nil && *v.NumberEnd <= *v.Number {
			v.NumberEnd = nil
		}
		end := m[3]
		if len(m) > 4 && m[4] >= 0 {
			end = m[5]
		}
		v.Series = tidy(plain[:m[0]])
		rest = plain[end:]
		return true
	}
	if !take(reVolume, "volume") && !take(reChapter, "chapter") && !take(reHash, "chapter") {
		rest = tidy(plain)
		for _, s := range series {
			if s == "" {
				continue
			}
			if len(rest) > len(s) && strings.EqualFold(rest[:len(s)], s) && !isWord(rest[len(s)]) {
				rest = rest[len(s):]
				break
			}
		}
		// "Series 012": a bare number at the end, with the series before it.
		if m := reLastNum.FindStringSubmatchIndex(tidy(rest)); m != nil && len(tidy(rest)) == m[3]-m[2] {
			v.Unit, v.Number, rest = "chapter", number(tidy(rest)), ""
		}
	}
	v.Title = tidy(rest)
	if m := reVolume.FindStringSubmatchIndex(" " + v.Title); m != nil && m[0] == 0 {
		v.Title = "" // the number said twice
	}
	return v
}

func isWord(b byte) bool {
	return b >= '0' && b <= '9' || b >= 'a' && b <= 'z' || b >= 'A' && b <= 'Z' || b >= 0x80
}

// Chapter is where one begins in a volume.
type Chapter struct {
	Page  int    `json:"page"` // from 0
	Name  string `json:"name"` // "Chapter 12", "Mission 3", or what its folder is called
	Title string `json:"title,omitempty"`
}

var (
	reDirChapter  = regexp.MustCompile(`(?i)(?:^|[\s_.\-])(c|ch|chap|chapter|ep|episode|mission|act|scene|stage|page|part|extra mission|short mission)[\s_.]*0*(\d{1,4}(?:\.\d{1,2})?)(?:$|[^\d.]|\.\D|\.$)`)
	rePageChapter = regexp.MustCompile(`(?i)(?:^|[\s_\-])c(\d{2,4}(?:\.\d{1,2})?)(?:x\d+)?(?:$|[\s_\-(\[])`)
	reSquare      = regexp.MustCompile(`\[([^\[\]]+)\]`)
	reGroupSaid   = regexp.MustCompile(`(?i)^(cover|dig(ital)?|web|na|gb|en(g|glish)?|hd|hq|raw|end|credits?|version .*|\d+px|toc|.*comics|.*press)$`)
)

// chaptersOf finds a volume's chapters: a folder for each, or the number in the pages' own
// names ("Series - c012 (v02) - p034 [Title] [Publisher] [Group].jpg"). None when neither
// says so.
func chaptersOf(pages []string) []Chapter {
	dirs := map[string]bool{}
	for _, p := range pages {
		dirs[path.Dir(p)] = true
	}
	var out []Chapter
	seen := map[string]bool{}
	begin := func(key string, i int, c Chapter) {
		if key == "" || seen[key] {
			return
		}
		seen[key] = true
		c.Page = i
		out = append(out, c)
	}
	if len(dirs) > 1 {
		for i, p := range pages {
			d := path.Dir(p)
			if d == "." {
				continue // a cover beside the chapters' folders
			}
			begin(d, i, chapterFolder(path.Base(d)))
		}
	} else {
		for i, p := range pages {
			base := strings.TrimSuffix(path.Base(p), path.Ext(p))
			m := rePageChapter.FindStringSubmatchIndex(base)
			if m == nil {
				continue
			}
			num := trimNumber(base[m[2]:m[3]])
			begin(num, i, Chapter{Name: "Chapter " + num, Title: bracketTitle(base[m[1]-1:])})
		}
	}
	if len(out) < 2 {
		return nil // one chapter is the volume
	}
	if out[0].Page > 0 && out[0].Page <= 12 {
		out[0].Page = 0 // the cover and the contents belong to what follows them
	}
	return out
}

func trimNumber(s string) string {
	if v := number(s); v != nil {
		return strconv.FormatFloat(*v, 'f', -1, 64)
	}
	return s
}

// chapterFolder reads the name of a chapter's folder.
func chapterFolder(dir string) Chapter {
	plain := reSquare.ReplaceAllString(dir, " ")
	// Brackets at the end are who made it and in which language ("(gb)", "(2020) (LuCaZ)").
	for {
		cut := strings.TrimRight(plain, " _")
		i := strings.LastIndexByte(cut, '(')
		if i <= 0 || !strings.HasSuffix(cut, ")") {
			break
		}
		plain = cut[:i]
	}
	if ms := reDirChapter.FindAllStringSubmatchIndex(plain, -1); ms != nil {
		m := ms[len(ms)-1]
		word := strings.ToLower(plain[m[2]:m[3]])
		title := tidy(plain[m[5]:])
		switch word {
		case "c", "ch", "chap", "ep", "episode":
			word = "chapter"
		}
		return Chapter{Name: capital(word) + " " + trimNumber(plain[m[4]:m[5]]), Title: title}
	}
	name := tidy(plain)
	if m := reLastNum.FindStringSubmatchIndex(name); m != nil && m[2] > 0 {
		return Chapter{Name: "Chapter " + trimNumber(name[m[2]:m[3]])}
	}
	if name == "" {
		name = dir
	}
	return Chapter{Name: name}
}

func capital(s string) string { return strings.ToUpper(s[:1]) + s[1:] }

// bracketTitle is the chapter's title among the brackets after its number: not the
// publisher, not "[dig]", and never the last (who made the scan).
func bracketTitle(s string) string {
	all := reSquare.FindAllStringSubmatch(s, -1)
	if len(all) < 2 {
		return ""
	}
	for _, m := range all[:len(all)-1] {
		t := strings.TrimSpace(m[1])
		if t != "" && !reGroupSaid.MatchString(t) && publisherIn("["+t+"]") == "" {
			return t
		}
	}
	return ""
}

// publishers whose name in a page's or a file's name says whose edition a volume is.
var publishers = []string{
	"VIZ Media", "Kodansha Comics", "Kodansha", "Yen Press", "Tappytoon", "Seven Seas", "Dark Horse", "Square Enix",
	"Tokyopop", "Vertical", "Webtoon", "Tapas", "J-Novel Club", "Denpa", "Ghost Ship", "One Peace Books", "Titan", "Shueisha", "MangaPlus",
}

func publisherIn(name string) string {
	low := strings.ToLower(name)
	for _, p := range publishers {
		q := strings.ToLower(p)
		for _, b := range [][2]string{{"[", "]"}, {"(", ")"}} {
			if strings.Contains(low, b[0]+q+b[1]) {
				return p
			}
		}
	}
	if strings.Contains(low, "[viz]") || strings.Contains(low, "(viz)") {
		return "VIZ Media"
	}
	return ""
}

// IsArchive goes by the name; what the file is, is looked at when it is opened.
func IsArchive(name string) bool {
	switch strings.ToLower(path.Ext(name)) {
	case ".cbz", ".cbr", ".zip", ".rar":
		return !strings.HasPrefix(path.Base(name), ".")
	}
	return false
}
