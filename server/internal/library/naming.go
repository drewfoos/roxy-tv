package library

import (
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"
)

// Fallback filename parsing for libraries not fed by Sonarr/Radarr webhooks (ADR-0005).
// Handles TRaSH-style names and the common anime shapes. Webhook ingest supersedes this.

// seasonYear is a season numbered by its year ("S2017E368", "Season 2009"), as TVDB
// and Sonarr number some variety, talk and wrestling shows: 1900 to 2099 only, so a
// four-digit number that is a resolution or a code ("S2160E01") is not a season.
const seasonYear = `(?:19|20)\d{2}`

// seasonWords are the word "season" in the languages Jellyfin knows ("série 2", "3.
// Staffel", "Sezonul 1"); a lone "s" is only taken at a folder name's start ("S2").
const seasonWords = `season|seasong|series|staffel|saison|temporada|temporadas|stagione|seizoen|sezon|sezona|sezonul|säsong|sæson|sesong|kausi|évad|evad|sezóna|série|serie|séria|seria|сезон|сезона|σεζόν|mevsim|musim`

// lastEpisodeWord marks a show's last episode after its number: "- 12 END".
const lastEpisodeWord = `(?i:end|final)`

var (
	// "S02E01", "S02E01v2" (a release-version suffix glued on), and more episodes after it:
	// "S01E01-E02", "S01E01E02E03", "S01E01-02" (the chain; "-1080p" is not one: a word
	// follows the digits). Either side is the name's end or anything but a letter or a
	// digit, an underscore too ("Show_S01E02_720p", "MOONLIGHTING_s01e01-e04"): \b takes
	// "_" for a letter, so those names had no SxxExx at all (or a loose "-e04" as the
	// episode). Go's regexp has no look-behind: the guards are matched and the token is
	// group 1 (see findSxxExx). The season and the episode may stand apart, "S3 E9",
	// "S01.E02", "S01 - E02", or be joined by an x, "S01x02", "S01xE02" (Kodi's shapes,
	// as Jellyfin reads them). A season of four digits is a year (seasonYear). A letter
	// a to i right after the episode's number is a part of that episode ("S01E01a",
	// "S01E01b": the kiddie shows' two stories an episode, as Kodi reads them): group 4.
	reSxxExx   = regexp.MustCompile(`(?i)(?:^|[^a-z0-9])(S(\d{1,3}|` + seasonYear + `)(?:[ ._-]*E|xE?)(\d{1,4})([a-i])?((?:-?E\d{1,4}|-\d{1,4})*)(?:v\d)?)(?:$|[^a-z0-9])`)
	reChainNum = regexp.MustCompile(`\d{1,4}`)
	// "S02E01S02E03": the tokens of a multi-episode file glued together, with nothing
	// between them (Kodi's shape). A separator is put between them before the name is read;
	// glued, neither token stood as a word of its own and the file had no number at all.
	reGluedSxxExx = regexp.MustCompile(`(?i)(E\d{1,4})(S\d{1,3}E\d)`)
	reAbsDash     = regexp.MustCompile(`\s-\s(\d{1,4})(?:v\d)?\s-\s`) // "Title - S01E01 - 001 - Ep"  or "Title - 001 - Ep"
	// "[Group] Title S2 - 01 (1080p)", "Title 2nd Season - 03", "Title Season 2 - 03": a
	// season token before the dash makes the number an episode of that season, not an
	// absolute number.
	reSeasonDash = regexp.MustCompile(`(?i)(?:^|[\s._\])])(?:S(\d{1,2})|(\d{1,2})(?:st|nd|rd|th)[\s._]+Season|Season[\s._]+(\d{1,2}))\s+-\s+(\d{1,4})(?:v\d)?(?:$|[\s._\[(])`)
	// "Show - 12 [1080p]", and "Show - 12 END [1080p]" / "- 24 Final": the word fansub
	// groups put after a show's last episode (any other word after the number is a title,
	// left to the arr app's numbers).
	// "Show - 01-02 [1080p]": a range, as Plex reads it (group 2, its last episode).
	reAbsBracket = regexp.MustCompile(`\s-\s(\d{1,4})(?:v\d)?(?:-(\d{1,4})(?:v\d)?)?(?:\s+` + lastEpisodeWord + `)?\s*(?:\[|\(|$)`)
	// "Show - 01 - 02 [1080p]": what follows " - 01 - " when the range's last episode does.
	reAbsDashEnd = regexp.MustCompile(`^(\d{1,4})(?:v\d)?\s*(?:\[|\(|$)`)
	// "12 END", "12v2 Final": a dash part that is only the number, as a title would be.
	reNumberOnly = regexp.MustCompile(`^\d{1,4}(?:v\d)?(?:\s+` + lastEpisodeWord + `)?$`)
	// "01-02": a dash part that is only an absolute range.
	reRangeOnly = regexp.MustCompile(`^\d{1,4}(?:v\d)?-\d{1,4}(?:v\d)?$`)
	// "[DB]Tokyo Magnitude 8.0_-_01_(Dual Audio_10bit_BD1080p_x265)": underscores for spaces.
	reAbsUnderscore = regexp.MustCompile(`_-_(\d{1,4})(?:v\d)?(?:_|\(|\[|$)`)
	// "Episode 1 - The Golden Age" (Berserk Memorial Edition): an episode of the folder's season.
	reEpisodeWord = regexp.MustCompile(`(?i)(?:^|[\s._\-\]])episode[\s._]*(\d{1,4})(?:v\d)?(?:$|[\s._\-\[(])`)
	// Provider ids in a folder or file name: [tmdbid-123], {tvdb-1}, (imdb=tt1), [anilist-5]
	// (Jellyfin reads the same set, in any of the three brackets, with - or =).
	// A bare IMDb id, "tt" and 7 or 8 digits standing alone, as Radarr's {ImdbId} writes it
	// ("Film (2020) tt1234567"): read when no bracketed one is there, as Jellyfin does.
	reBareImdb = regexp.MustCompile(`(?i)(?:^|[^a-z0-9])(tt\d{7,8})(?:$|[^a-z0-9])`)
	reIDTag    = regexp.MustCompile(`(?i)[\[{(](tvdbid|tmdbid|imdbid|tvmazeid|anidbid|anilistid|anisearchid|tvdb|tmdb|imdb|tvmaze|anidb|anilist|anisearch)[-=](tt\d+|\d+)[\]})]`)
	// "1x01", "01x05", with more episodes after it: "-1x02", "x02", " - 1x02", " - x02",
	// and glued to a dash "-02" or "-E02" (Kodi's chains, as Jellyfin reads them). A spaced
	// number without its x is a title's ("1x07 - 12 Angry Men"). Two-digit episode at
	// least, so a resolution such as 1920x1080 (four digits each side) never matches.
	// A part letter after the episode ("1x03b") as for SxxExx: group 3, the chain group 4.
	reNxM = regexp.MustCompile(`(?i)(?:^|[\s._\-\[(])(\d{1,2})x(\d{2,3})([a-i])?((?:\s*-\s*(?:\d{1,2})?x\d{2,3}|-?(?:\d{1,2})?x\d{2,3}|-E?\d{2,3})*)(?:$|[\s._\-\])])`)
	// Sonarr's "Duplicate" style repeats the whole token for each episode:
	// "S01E01.S01E02", "S01E01 - S01E02" (read after the first one, see ParseEpisodeFile).
	reSxxExxAgain = regexp.MustCompile(`(?i)^[ ._-]*S(\d{1,3}|` + seasonYear + `)(?:[ ._-]*E|xE?)(\d{1,4})(?:v\d)?(?:$|[^a-z0-9])`)
	// "Season 1 Episode 2", "Season 01 - Episode 02".
	reSeasonEpisodeWords = regexp.MustCompile(`(?i)season[\s._]*(\d{1,3}|` + seasonYear + `)[\s._\-]*episode[\s._]*(\d{1,4})`)
	reYear               = regexp.MustCompile(`\((19|20)\d{2}\)`)
	// Season folders: "Season 2", "S2", "Season 2 - Arc name", "Season 02 (2023)", the word
	// in other languages ("Staffel 2", "Saison 2", "Temporada 2", ...), "2nd Season",
	// "第2季", "シーズン2", "시즌 2".
	reSeasonDir     = regexp.MustCompile(`(?i)^(?:s|` + seasonWords + `)[\s._-]*(\d{1,3}|` + seasonYear + `)(?:$|[\s._\-(\[])`)
	reSeasonOrdinal = regexp.MustCompile(`(?i)^(\d{1,3})(?:st|nd|rd|th)[\s._-]+season\b`)
	reSeasonCJK     = regexp.MustCompile(`^(?:第\s*(\d{1,3})\s*[季期]|シーズン\s*(\d{1,3})|시즌\s*(\d{1,3})|(\d{1,3})\s*시즌)`)
	// "第二季", "第十二期": the season in Chinese numerals (one to twenty).
	reSeasonCJKNumeral = regexp.MustCompile(`^第\s*([一二三四五六七八九十]{1,3})\s*[季期]`)
	// "第02話", "第3集": an episode's number in Japanese and Chinese.
	reCJKEpisode = regexp.MustCompile(`第\s*(\d{1,4})\s*[話话集]`)
	// A release folder holding a season pack: "Show.S02.1080p.WEB" / "Show S02 [1080p]".
	reSeasonRelease = regexp.MustCompile(`(?i)[\s._\-\[]S(\d{1,2})(?:[\s._\-\]]|$)`)
	// A show's specials: "Specials", and a BD batch's or a fansub folder's "OVA", "OVAs",
	// "OAD", "SP", "SPs" (Plex and Jellyfin keep them as season 0).
	reSpecials = regexp.MustCompile(`(?i)^(?:specials?|ovas?|oads?|sps?)$`)
	reRlsGroup = regexp.MustCompile(`-([A-Za-z0-9]+)$`)
	// Scene-style "Title.Of.Film.2019.1080p.BluRay.x265-GRP": the first bare year token
	// separated by dots/underscores/spaces ends the title.
	reSceneYear = regexp.MustCompile(`(?:^|[. _(\[])((?:19|20)\d{2})(?:[. _)\]]|$)`)
)

// ParseMovieName extracts a title and year from a movie file stem or folder name.
// Handles "Title (2019) [tags]" and scene-style "Title.2019.1080p.x265-GRP".
func ParseMovieName(name string) (title string, year *int, ids map[string]string) {
	ids = idTags(name)
	s := withoutBareImdb(reIDTag.ReplaceAllString(name, ""))
	// Dotted scene names: the part outside brackets has no spaces and dots as separators.
	if head := stripBrackets(s); !strings.Contains(head, " ") && strings.Count(head, ".") >= 2 {
		s = strings.ReplaceAll(s, ".", " ")
	}
	s = strings.ReplaceAll(s, "_", " ")
	// The last year with something before it is the film's, as Jellyfin reads it: a year
	// that starts the name, or one before the release year, is part of the title ("1917
	// (2019)", "2001 A Space Odyssey (1968)", "Blade Runner 2049 (2017)"). The first year
	// used to win, so these came out with the wrong title and year (and no match).
	var ym []int
	for from := 0; from < len(s); {
		m := reSceneYear.FindStringSubmatchIndex(s[from:])
		if m == nil {
			break
		}
		for i := range m {
			m[i] += from
		}
		if m[2] > 0 && strings.TrimSpace(strings.Trim(s[:m[2]], "([ ._")) != "" {
			ym = m
		}
		from = m[3] // the separator after a year can start the next one ("2049.2017")
	}
	if ym == nil {
		if m := reSceneYear.FindStringSubmatchIndex(s); m != nil && m[2] > 0 {
			ym = m
		}
	}
	if ym != nil {
		y, _ := strconv.Atoi(s[ym[2]:ym[3]])
		year = &y
		s = s[:ym[2]] // everything before the year is the title
	}
	s = stripBrackets(s)
	if year == nil {
		// No year to end the title: it ends at the first release tag instead ("Movie
		// 1080p BluRay x264" is "Movie"), as Jellyfin's CleanStrings do.
		for _, m := range reReleaseTag.FindAllStringIndex(s, -1) {
			if m[0] > 0 { // a tag word that starts the name is part of the title
				s = s[:m[0]]
				break
			}
		}
	}
	s = strings.TrimRight(strings.TrimSpace(s), " -([")
	return strings.TrimSpace(s), year, ids
}

// reReleaseTag finds the first release tag in a name: resolution, source, codec, audio,
// language and edition words that are never part of a film's title (Jellyfin's
// CleanStrings list), separated by spaces, dots, dashes or underscores.
var reReleaseTag = regexp.MustCompile(`(?i)(?:^|[ _.,\-])(?:3d|hsbs|htab|fsbs|ftab|sbs|mvc|hdr|hdr10|dv|uhd|ultrahd|4k|2160p|1080p|1080i|720p|720i|576p|576i|480p|480i|ac3|dts|aac|truehd|atmos|ddp5\.1|dd5\.1|dc|divx|divx5|dsr|dsrip|dvd|dvdrip|dvdscr|dvdscreener|screener|cam|hdtv|hdrip|hdtvrip|internal|limited|multi|ntsc|pal|pdtv|proper|repack|rerip|retail|cd[1-9]|r5|bd5|bd|svcd|unrated|ws|telesync|telecine|brrip|bdrip|bluray|blu-ray|remux|web-?dl|web-?rip|webrip|x264|x265|h\.?264|h\.?265|hevc|avc|xvid|10bit|8bit|extended|remastered|imax)(?:[ _.,\-]|$)`)

// LooksLikeMovie reports whether a file in a series library (parts: its path below the
// library's folder, split on "/") is better treated as a movie: no season/episode/absolute
// numbering, and a year in the file name, or in the folder name when the file sits
// directly in that folder (<dir>/<file>). A file inside one of its show's season folders
// (or Specials) is the show's, whatever year its name holds: "Doctor Who (2005)/Specials/
// Doctor Who - The Christmas Invasion (2005).mkv" was a film called "Specials", and the
// special was missing from its show.
func LooksLikeMovie(p ParsedName, parts []string) bool {
	if p.Season != nil || p.Episode != nil || p.Absolute != nil || p.AirDate != "" {
		return false // numbered, or named by a full date (a daily show's episode)
	}
	if len(parts) == 0 {
		return false
	}
	file := parts[len(parts)-1]
	stem := strings.TrimSuffix(file, filepath.Ext(file))
	if len(parts) > 2 {
		if _, inSeason := folderSeason(parts, SeriesFolderIndex(parts)); inSeason {
			return false
		}
	}
	if reSceneYear.MatchString(stem) {
		return true
	}
	return len(parts) == 2 && reSceneYear.MatchString(parts[0])
}

type ParsedName struct {
	Season     *int
	Episode    *int
	EpisodeEnd *int // the last episode a file holds, after Episode or Absolute
	// SeasonDash: the numbers came from a "S2 - 01" style name (read as absolute
	// numbers before such names were understood).
	SeasonDash   bool
	Absolute     *int
	ProviderIDs  map[string]string
	ReleaseGroup string
	CleanTitle   string
	// AirDate (YYYY-MM-DD) of a file named by its date ("Show 2024.03.15"), read only when
	// the name carries no episode number: daily shows. The metadata pass finds its episode.
	AirDate string
	// SubEpisode is the part letter of an episode told in parts ("S01E01a", "1x03b"):
	// "a" to "i", or "". The file is that episode, an item of its own beside its other
	// parts (they were no episode at all, each a bare file name).
	SubEpisode string
}

// MaxEpisodeRange is the most episodes past its first that one file is taken to hold
// (Kodi's bound, for the same reason): a chain that runs further is a name's other
// number ("S01E05-2019", "S01E01-E1080"), and the file is its first episode alone. Read
// as a range, such a name covered episodes 5 to 2019: every placeholder in that span was
// deleted, and the season was counted as holding 2019 episodes.
const MaxEpisodeRange = 50

// chainEnd is the last episode a multi-episode chain names after first (nums: its
// numbers as written): its last number, read up to a year ("S01E01-03-2019" ends at 3);
// first when the chain is empty, goes backwards, or runs past MaxEpisodeRange.
func chainEnd(first int, nums []string) int {
	last := first
	for _, n := range nums {
		if isYear(n) {
			break
		}
		last, _ = strconv.Atoi(n)
	}
	if last <= first || last-first > MaxEpisodeRange {
		return first
	}
	return last
}

// absoluteEnd is the last episode of an absolute range from first to end as written
// ("01-02"), bounded as a chain is (chainEnd); nil when it names no more than first.
func absoluteEnd(first int, end string) *int {
	if last := chainEnd(first, []string{end}); last > first {
		return &last
	}
	return nil
}

func ParseEpisodeFile(name string) ParsedName {
	stem := strings.TrimSuffix(name, filepath.Ext(name))
	written := stem
	stem = foldWidth(stem) // the numbers are read in ASCII ("- ０１", "【Grp】"); the title is as written
	p := ParsedName{ProviderIDs: idTags(written)}
	stem = reGluedSxxExx.ReplaceAllString(stem, "$1.$2")
	if m, ok := findSxxExx(stem); ok {
		s, _ := strconv.Atoi(m.season)
		e, _ := strconv.Atoi(m.episode)
		p.Season, p.Episode = &s, &e
		p.SubEpisode = strings.ToLower(m.sub)
		// The last number of the chain is the last episode the file holds.
		nums := reChainNum.FindAllString(m.chain, -1)
		// "S01E01.S01E02": the same season again, each episode with its own token.
		end := m.end
		for {
			a := reSxxExxAgain.FindStringSubmatchIndex(stem[end:])
			if a == nil {
				break
			}
			if again, _ := strconv.Atoi(stem[end+a[2] : end+a[3]]); again != s {
				break
			}
			nums = append(nums, stem[end+a[4]:end+a[5]])
			end += a[5]
		}
		if last := chainEnd(e, nums); last > e {
			p.EpisodeEnd = &last
		}
		// "... - S01E01 - 001 - ..." : the first " - NNN - " after SxxExx is the absolute number
		if a := reAbsDash.FindStringSubmatch(stem[end:]); a != nil {
			n, _ := strconv.Atoi(a[1])
			p.Absolute = &n
		}
	} else if a := reSeasonEpisodeWords.FindStringSubmatch(stem); a != nil {
		s, _ := strconv.Atoi(a[1])
		e, _ := strconv.Atoi(a[2])
		p.Season, p.Episode = &s, &e
	} else if loc := reNxM.FindStringSubmatchIndex(stem); loc != nil && !isYear(stem[loc[4]:loc[5]]) {
		s, _ := strconv.Atoi(stem[loc[2]:loc[3]])
		e, _ := strconv.Atoi(stem[loc[4]:loc[5]])
		p.Season, p.Episode = &s, &e
		if loc[6] >= 0 {
			p.SubEpisode = strings.ToLower(stem[loc[6]:loc[7]])
		}
		// As for SxxExx, the chain's last number is the last episode.
		if ee := chainEnd(e, reChainNum.FindAllString(stem[loc[8]:loc[9]], -1)); ee > e {
			p.EpisodeEnd = &ee
		}
	} else if a := reSeasonDash.FindStringSubmatch(stem); a != nil {
		s, _ := strconv.Atoi(firstNonEmpty(a[1], a[2], a[3]))
		e, _ := strconv.Atoi(a[4])
		p.Season, p.Episode = &s, &e
		p.SeasonDash = true
	} else if a := reAbsDash.FindStringSubmatchIndex(stem); a != nil {
		n, _ := strconv.Atoi(stem[a[2]:a[3]])
		p.Absolute = &n
		if e := reAbsDashEnd.FindStringSubmatch(stem[a[1]:]); e != nil {
			p.EpisodeEnd = absoluteEnd(n, e[1])
		}
	} else if a := reAbsBracket.FindStringSubmatch(stem); a != nil {
		n, _ := strconv.Atoi(a[1])
		p.Absolute = &n
		if a[2] != "" {
			p.EpisodeEnd = absoluteEnd(n, a[2])
		}
	} else if a := reAbsUnderscore.FindStringSubmatchIndex(stem); a != nil && !isYear(stem[a[2]:a[3]]) {
		n, _ := strconv.Atoi(stem[a[2]:a[3]])
		p.Absolute = &n
		p.CleanTitle = strings.TrimSpace(strings.ReplaceAll(stripBrackets(stem[:a[0]]), "_", " "))
	} else if a := reEpisodeWord.FindStringSubmatch(stem); a != nil && !isYear(a[1]) {
		n, _ := strconv.Atoi(a[1])
		p.Episode = &n
	} else if a := reCJKEpisode.FindStringSubmatch(stem); a != nil {
		n, _ := strconv.Atoi(a[1])
		p.Episode = &n
	}
	if p.Season == nil && p.Episode == nil && p.Absolute == nil {
		p.AirDate = parseAirDate(stem)
	}
	if m := reRlsGroup.FindStringSubmatch(stripBrackets(stem)); m != nil {
		p.ReleaseGroup = m[1]
	}
	if written != stem {
		p.CleanTitle = cleanTitle(written)
	} else if p.CleanTitle == "" {
		p.CleanTitle = cleanTitle(stem)
	}
	return p
}

// foldWidth is a name with full-width letters, digits and signs ("０１", "Ｓｅａｓｏｎ"), the
// ideographic space and lenticular brackets ("【Grp】") in their ASCII forms, as Japanese
// and Chinese releases write them: for reading its numbers, never for an identity or a
// title. A name with none of them is returned as it is.
func foldWidth(s string) string {
	wide := func(r rune) bool { return r >= 0xFF01 && r <= 0xFF5E || r == 0x3000 || r == '【' || r == '】' }
	if !strings.ContainsFunc(s, wide) {
		return s
	}
	return strings.Map(func(r rune) rune {
		switch {
		case r >= 0xFF01 && r <= 0xFF5E:
			return r - 0xFEE0
		case r == 0x3000:
			return ' '
		case r == '【':
			return '['
		case r == '】':
			return ']'
		}
		return r
	}, s)
}

// cjkNumber is a number from one to twenty in Chinese numerals ("二", "十二", "二十"); 0
// for anything else.
func cjkNumber(s string) int {
	digit := map[rune]int{'一': 1, '二': 2, '三': 3, '四': 4, '五': 5, '六': 6, '七': 7, '八': 8, '九': 9}
	r := []rune(s)
	switch {
	case len(r) == 1 && r[0] == '十':
		return 10
	case len(r) == 1:
		return digit[r[0]]
	case len(r) == 2 && r[0] == '十' && digit[r[1]] > 0:
		return 10 + digit[r[1]]
	case len(r) == 2 && r[0] == '二' && r[1] == '十':
		return 20
	}
	return 0
}

// sxxexx is an SxxExx token found in a name: where it starts and ends (its guards left
// out), and its season, first episode, part letter and chain of more episodes as written.
type sxxexx struct {
	start, end                  int
	season, episode, sub, chain string
}

// findSxxExx finds the first SxxExx token in s.
func findSxxExx(s string) (sxxexx, bool) {
	m := reSxxExx.FindStringSubmatchIndex(s)
	if m == nil {
		return sxxexx{}, false
	}
	t := sxxexx{start: m[2], end: m[3], season: s[m[4]:m[5]], episode: s[m[6]:m[7]], chain: s[m[10]:m[11]]}
	if m[8] >= 0 {
		t.sub = s[m[8]:m[9]]
	}
	return t, true
}

func firstNonEmpty(vals ...string) string {
	for _, v := range vals {
		if v != "" {
			return v
		}
	}
	return ""
}

// isYear reports a four-digit 19xx/20xx number, which is never an episode number.
func isYear(s string) bool {
	return len(s) == 4 && (strings.HasPrefix(s, "19") || strings.HasPrefix(s, "20"))
}

// ParseSeriesDir extracts title, year and id tags from a series folder name. A folder
// named as a release gives the show's name alone (showName). The title is what the
// metadata search looks for; the show's identity is its folder, whatever this says.
func ParseSeriesDir(name string) (title string, year *int, ids map[string]string) {
	ids = idTags(name)
	if m := reYear.FindString(name); m != "" {
		y, _ := strconv.Atoi(strings.Trim(m, "()"))
		year = &y
	}
	t := withoutBareImdb(reIDTag.ReplaceAllString(name, ""))
	t = reYear.ReplaceAllString(t, "")
	return showName(strings.TrimSpace(t)), year, ids
}

var (
	reSquareTags = regexp.MustCompile(`\[[^\]]*\]`)
	reRoundGroup = regexp.MustCompile(`\(([^()]*)\)`)
	// reAudioTag is a release's audio or subtitles tag: "Dual Audio", "Multi-Subs".
	reAudioTag = regexp.MustCompile(`(?i)^(?:dual|multi)[ ._-]?(?:audio|subs?)(?:[ ._-]|$)`)
)

// showName is a show folder's name without what a release adds to it, as Jellyfin reads
// one: group and quality tags in square brackets, and everything from a season or episode
// token on ("Bunker.S03.1080p.PULSAR.WEB-DL..." is "Bunker", "[Judas] Show (Season 1)
// [1080p]" is "Show"), or from the first release tag of a name with no spaces; dots and
// underscores between words become spaces ("Marvel's.Agents.of.S.H.I.E.L.D." keeps its
// acronym). Such names went to the metadata search whole and matched nothing. A plain
// name ("The Office (US)", "Extended Family", "[Oshi no Ko]") is left as it is.
func showName(name string) string {
	s, release := name, false
	if bare := strings.Join(strings.Fields(reSquareTags.ReplaceAllString(s, " ")), " "); bare != s && bare != "" {
		s, release = bare, true
	}
	// A BD batch's tags in round brackets ("[Grp] Show (BD 1080p)", "Show (Dual Audio)"):
	// the name ends where the first group that begins with a release tag does. Round
	// brackets that say something else stay ("The Office (US)", "Show (Code White)").
	for _, m := range reRoundGroup.FindAllStringSubmatchIndex(s, -1) {
		inner := s[m[2]:m[3]]
		if loc := reReleaseTag.FindStringIndex(inner); m[0] > 0 && (loc != nil && loc[0] == 0 || reAudioTag.MatchString(inner)) {
			s, release = s[:m[0]], true
			break
		}
	}
	cut := -1
	if m, ok := findSxxExx(s); ok {
		cut = m.start
	}
	for _, re := range []*regexp.Regexp{reSeasonRelease, reSeasonWordIn, reSeasonOrdinalIn} {
		if loc := re.FindStringIndex(s); loc != nil && (cut < 0 || loc[0] < cut) {
			cut = loc[0]
		}
	}
	if cut > 0 { // a name that is only the token ("Season 2") stays
		s, release = s[:cut], true
	}
	dotted := !strings.ContainsAny(s, " ") && strings.ContainsAny(s, "._")
	if !release && !dotted {
		return name
	}
	if dotted {
		if loc := reReleaseTag.FindStringIndex(s); loc != nil && loc[0] > 0 {
			s = s[:loc[0]]
		}
		s = wordsApart(s)
	}
	if s = strings.TrimSpace(strings.TrimRight(s, " -_")); s == "" {
		return name
	}
	return s
}

// wordsApart turns the dots and underscores between words into spaces, keeping those of
// an acronym: a run of them becomes a space when a word beside it has two letters or more
// ("The.Show.P.I" is "The Show P.I").
func wordsApart(s string) string {
	runes := []rune(s)
	sep := func(r rune) bool { return r == '.' || r == '_' }
	word := func(i, step int) int {
		n := 0
		for ; i >= 0 && i < len(runes) && !sep(runes[i]) && !unicode.IsSpace(runes[i]); i += step {
			n++
		}
		return n
	}
	var b strings.Builder
	for i := 0; i < len(runes); {
		if !sep(runes[i]) {
			b.WriteRune(runes[i])
			i++
			continue
		}
		j := i
		for j < len(runes) && sep(runes[j]) {
			j++
		}
		if word(i-1, -1) >= 2 || word(j, 1) >= 2 {
			b.WriteByte(' ')
		} else {
			b.WriteString(string(runes[i:j]))
		}
		i = j
	}
	return strings.TrimSpace(b.String())
}

var (
	reDateYMD = regexp.MustCompile(`(?:^|[\s._\-\[(])((?:19|20)\d{2})[.\-_ ](\d{1,2})[.\-_ ](\d{1,2})(?:$|[\s._\-\])])`)
	reDateDMY = regexp.MustCompile(`(?:^|[\s._\-\[(])(\d{1,2})[.\-_ ](\d{1,2})[.\-_ ]((?:19|20)\d{2})(?:$|[\s._\-\])])`)
)

// parseAirDate reads a date in a file name as YYYY-MM-DD: its first reading by
// AirDateReadings, "" when there is none.
func parseAirDate(stem string) string {
	if r := AirDateReadings(stem); len(r) > 0 {
		return r[0]
	}
	return ""
}

// AirDateReadings are the days a date in a file name can be, as YYYY-MM-DD: "2024.03.15"
// / "2024-03-15" year first; "15.03.2024" day first, and "03.15.2024" month first (the US
// order, Kodi's mm.dd.yyyy). A date that reads both ways ("04.05.2024") gives both, the
// day-first one first (it is the file's identity, as before); the guide's day picks
// between them (the metadata pass). None when the name holds no real date. Month first
// used to be no date at all: "Show.03.15.2024.Guest" was a film called "Show 03 15".
func AirDateReadings(stem string) []string {
	day := func(y, m, d string) string {
		yi, _ := strconv.Atoi(y)
		mi, _ := strconv.Atoi(m)
		di, _ := strconv.Atoi(d)
		t := time.Date(yi, time.Month(mi), di, 0, 0, 0, 0, time.UTC)
		if mi < 1 || mi > 12 || di < 1 || t.Day() != di {
			return ""
		}
		return t.Format("2006-01-02")
	}
	if a := reDateYMD.FindStringSubmatch(stem); a != nil {
		if d := day(a[1], a[2], a[3]); d != "" {
			return []string{d}
		}
		return nil
	}
	a := reDateDMY.FindStringSubmatch(stem)
	if a == nil {
		return nil
	}
	var out []string
	for _, d := range []string{day(a[3], a[2], a[1]), day(a[3], a[1], a[2])} {
		if d != "" && (len(out) == 0 || out[0] != d) {
			out = append(out, d)
		}
	}
	return out
}

// SeriesFolderIndex is which folder of a file's path (relative to the library root, split
// on "/") is its show: the first, or the second when the show sits inside a grouping folder
// ("Kids/Show/Season 01/x.mkv": the third folder is a season and the first two are not), as
// Jellyfin finds shows at any depth.
func SeriesFolderIndex(parts []string) int {
	if len(parts) >= 4 {
		_, s0 := ParseSeasonDir(parts[0])
		_, s1 := seasonDirIn(parts[1], parts[0])
		_, s2 := seasonDirIn(parts[2], parts[1])
		if s2 && !s0 && !s1 {
			return 1
		}
	}
	return 0
}

// ParseSeasonDir returns the season number for "Season 01", "S2", "Specials" (0), "OVA"
// (0).
func ParseSeasonDir(name string) (int, bool) {
	name = foldWidth(name)
	if reSpecials.MatchString(strings.TrimSpace(name)) {
		return 0, true
	}
	name = strings.TrimSpace(name)
	if m := reSeasonDir.FindStringSubmatch(name); m != nil {
		n, _ := strconv.Atoi(m[1])
		return n, true
	}
	if m := reSeasonOrdinal.FindStringSubmatch(name); m != nil {
		n, _ := strconv.Atoi(m[1])
		return n, true
	}
	if m := reSeasonCJK.FindStringSubmatch(name); m != nil {
		n, _ := strconv.Atoi(firstNonEmpty(m[1], m[2], m[3], m[4]))
		return n, true
	}
	if m := reSeasonCJKNumeral.FindStringSubmatch(name); m != nil {
		if n := cjkNumber(m[1]); n > 0 {
			return n, true
		}
	}
	// A bare number ("01", "2"): a season folder in a show folder (never a year).
	if n, err := strconv.Atoi(name); err == nil && n >= 0 && len(name) <= 3 {
		return n, true
	}
	if m := reSeasonRelease.FindStringSubmatch(name); m != nil {
		n, _ := strconv.Atoi(m[1])
		return n, true
	}
	return 0, false
}

var (
	// "Show Season 2", "[Grp] Show (Season 2) [1080p]", "Show.Season.2.1080p": the word and
	// its number anywhere in the name, as words of their own.
	reSeasonWordIn = regexp.MustCompile(`(?i)(?:^|[\s._\-(\[])(?:` + seasonWords + `)[\s._-]*(\d{1,3}|` + seasonYear + `)(?:$|[\s._\-)\]])`)
	// "Show 2nd Season", "3. Staffel", "3.Staffel": the number before the word, marked as an
	// ordinal (a bare "Show 2 Season" is not taken).
	reSeasonOrdinalIn = regexp.MustCompile(`(?i)(?:^|[\s._\-(\[])(\d{1,3})(?:st|nd|rd|th|\.)[\s._-]*(?:` + seasonWords + `)(?:$|[\s._\-)\]])`)
	reLeadingTags     = regexp.MustCompile(`^(?:\s*\[[^\]]*\])+`)
)

// seasonDirIn is ParseSeasonDir for a folder inside a show's folder (show, its name), which
// also reads the shapes only such a folder has: the show's name or a group's tag before
// the word ("Stargate SG-1 Season 1", "[Judas] Show (Season 2) [1080p]", "Show.Season.2.
// 1080p.BluRay", "Show 2nd Season", "3. Staffel"). Only "Season 2" at the start was a
// season, so "Show/Show Season 2/Show - 05.mkv" landed in season 1 as absolute 5, the same
// item as season 1's episode 5. A folder that is an episode's own ("Episode 1 Season 2",
// "Show Season 3 - 12") is not a season; nor is one at the library's root (a show, read by
// ParseSeasonDir alone: "Seinfeld Season 2").
func seasonDirIn(dir, show string) (int, bool) {
	dir = foldWidth(dir)
	if n, ok := ParseSeasonDir(dir); ok {
		return n, true
	}
	if p := ParseEpisodeFile(dir); p.Episode != nil || p.Absolute != nil {
		return 0, false
	}
	rest := reIDTag.ReplaceAllString(dir, "")
	rest = reLeadingTags.ReplaceAllString(rest, "")
	// The show's own name first: a number in it ("Stargate SG-1") is not the season's.
	if title, _, _ := ParseSeriesDir(show); title != "" {
		if cut := loosePrefixLen(rest, title); cut > 0 {
			rest = rest[cut:]
		}
	}
	for _, re := range []*regexp.Regexp{reSeasonWordIn, reSeasonOrdinalIn} {
		if m := re.FindStringSubmatch(rest); m != nil {
			n, _ := strconv.Atoi(m[1])
			return n, true
		}
	}
	return 0, false
}

// loosePrefixLen is how many bytes at the start of s spell title when only letters and
// digits count, case ignored ("The.Wonder.Years" begins with "The Wonder Years"); -1 when
// it does not begin so.
func loosePrefixLen(s, title string) int {
	i := 0
	for _, tr := range title {
		if !unicode.IsLetter(tr) && !unicode.IsDigit(tr) {
			continue
		}
		for {
			if i >= len(s) {
				return -1
			}
			r, size := utf8.DecodeRuneInString(s[i:])
			if unicode.IsLetter(r) || unicode.IsDigit(r) {
				if unicode.ToLower(r) != unicode.ToLower(tr) {
					return -1
				}
				i += size
				break
			}
			i += size
		}
	}
	return i
}

func idTags(s string) map[string]string {
	out := map[string]string{}
	for _, m := range reIDTag.FindAllStringSubmatch(s, -1) {
		key := strings.ToLower(m[1])
		key = strings.TrimSuffix(key, "id")
		switch key {
		case "tvdb", "tmdb", "imdb", "tvmaze", "anidb", "anilist", "anisearch":
			out[key] = m[2]
		}
	}
	if _, ok := out["imdb"]; !ok {
		if m := reBareImdb.FindStringSubmatch(s); m != nil {
			out["imdb"] = strings.ToLower(m[1])
		}
	}
	if len(out) == 0 {
		return nil
	}
	return out
}

// withoutBareImdb is s without its bare IMDb id and the separators before it ("Superman:
// Red Son - tt10985510" is "Superman: Red Son").
func withoutBareImdb(s string) string {
	m := reBareImdb.FindStringSubmatchIndex(s)
	if m == nil {
		return s
	}
	before, after := strings.TrimRight(s[:m[2]], " ._-"), s[m[3]:]
	if before == "" {
		after = strings.TrimLeft(after, " ._-")
	}
	return before + after
}

var reBrackets = regexp.MustCompile(`\[[^\]]*\]|\([^)]*\)|\{[^}]*\}`)

func stripBrackets(s string) string { return strings.TrimSpace(reBrackets.ReplaceAllString(s, "")) }

func cleanTitle(stem string) string {
	s := stripBrackets(stem)
	if m, ok := findSxxExx(s); ok {
		s = s[:m.start]
	}
	if i := reSeasonDash.FindStringIndex(s); i != nil {
		s = s[:i[0]]
	}
	if i := reSeasonEpisodeWords.FindStringIndex(s); i != nil {
		s = s[:i[0]]
	}
	if i := reNxM.FindStringIndex(s); i != nil {
		s = s[:i[0]]
	}
	s = strings.TrimRight(s, " -._")
	return strings.TrimSpace(s)
}

// rePartWord is a part's number in a name: "Part 3", "Part.III", "pt_IV", "Pt.2".
var rePartWord = regexp.MustCompile(`(?i)(?:^|[\s._\-\]])(?:part|pt)[\s._\-]*(\d{1,2}|[ivx]{1,6})(?:$|[\s._\-\[(])`)

// partNumber reads the number of a part named so ("Part III" is 3), in digits or in roman
// numerals up to 39; false when the name has none.
func partNumber(stem string) (int, bool) {
	m := rePartWord.FindStringSubmatch(stem)
	if m == nil {
		return 0, false
	}
	if n, err := strconv.Atoi(m[1]); err == nil {
		return n, n > 0
	}
	n := romanNumber(strings.ToLower(m[1]))
	return n, n > 0
}

// romanNumber is a roman numeral of i, v and x as a number, 0 when it is not written as
// one ("iiii", "vx").
func romanNumber(s string) int {
	value := map[byte]int{'i': 1, 'v': 5, 'x': 10}
	n := 0
	for i := 0; i < len(s); i++ {
		v := value[s[i]]
		if i+1 < len(s) && value[s[i+1]] > v {
			n -= v
		} else {
			n += v
		}
	}
	if n <= 0 || n > 39 || roman(n) != s {
		return 0 // written otherwise than the one way it is written: no numeral
	}
	return n
}

// roman writes a number from 1 to 39 in roman numerals (lower case).
func roman(n int) string {
	var b strings.Builder
	for _, d := range []struct {
		v int
		s string
	}{{10, "x"}, {9, "ix"}, {5, "v"}, {4, "iv"}, {1, "i"}} {
		for ; n >= d.v; n -= d.v {
			b.WriteString(d.s)
		}
	}
	return b.String()
}

var (
	// A special loose in its show's folder or among its specials, after the show's name:
	// "[Grp] Show - OVA [1080p]", "- OVA2", "- OAD 3", "- SP01" (group 1, its number).
	reLooseSpecial = regexp.MustCompile(`(?i)(?:^|\s-\s|_-_|\.)(?:ova|oad|sp)[\s._]?(\d{1,3})?(?:v\d)?$`)
	// A recap numbered between two episodes: "[Grp] Show - 12.5 [1080p]".
	reHalfEpisode = regexp.MustCompile(`(?:^|\s-\s|_-_)\d{1,4}\.\d(?:v\d)?$`)
)

// looseSpecial says whether a file's name (stem, without its extension) is a show's
// special by its name alone, as Plex reads "SP01" and Kodi a ".5" episode: an OVA, an OAD
// or an SP after the show's name (and its number, 0 for none), or a recap numbered x.5
// (no number). A fansub folder keeps them loose beside the episodes.
func looseSpecial(stem string) (n int, ok bool) {
	s := stripBrackets(stem)
	if m := reLooseSpecial.FindStringSubmatch(s); m != nil {
		n, _ = strconv.Atoi(m[1])
		return n, true
	}
	return 0, reHalfEpisode.MatchString(s)
}

var reTitleNumber = regexp.MustCompile(`^(.*\S)[ ._]+(\d{1,4})$`)

// FolderTitleNumber reads "<folder name> <number>" file stems, e.g. "Arlong Park 07" in
// "[One Pace][69-95] Arlong Park", or "One Piece 1001" in "One Piece (1999)". The name
// must equal the folder's (bracket tags removed, case and punctuation ignored), so titles
// that merely end in a number ("Mob Psycho 100", "Blade Runner 2049") are never read as
// an episode; nor is a year.
func FolderTitleNumber(stem, dir string) (int, bool) {
	m := reTitleNumber.FindStringSubmatch(stem)
	if m == nil {
		return 0, false
	}
	key := func(s string) string {
		var b strings.Builder
		for _, r := range strings.ToLower(reBrackets.ReplaceAllString(s, " ")) {
			if unicode.IsLetter(r) || unicode.IsDigit(r) {
				b.WriteRune(r)
			}
		}
		return b.String()
	}
	name, folder := key(m[1]), key(dir)
	if name == "" || name != folder {
		return 0, false
	}
	n, err := strconv.Atoi(m[2])
	if err != nil || n <= 0 || isYear(m[2]) {
		return 0, false
	}
	return n, true
}

var (
	// "[Group] Show [04][1080p]", "[Group][Show][21]", "Show [12v2]": a bracket holding only
	// an episode number (not a year or a resolution).
	reBracketNumber = regexp.MustCompile(`[\[(](\d{1,4})(?:v\d)?[\])]`)
	// "Show ep01", "Show.E01.1080p", "Show_ep_03".
	reEpToken = regexp.MustCompile(`(?i)(?:^|[\s._\-\]])(?:ep[\s._]?(\d{1,4})|e(\d{2,4}))(?:v\d)?(?:$|[\s._\-\[(])`)
	// "01.mkv", "01 - Title", "01.Title", "012v2": a file named by its number.
	reLeadingNumber = regexp.MustCompile(`^(\d{1,4})(?:v\d)?(?:$|[\s._\-])`)
)

var resolutions = map[string]bool{"240": true, "360": true, "480": true, "540": true, "576": true, "720": true, "1080": true, "1440": true, "2160": true, "4320": true}

// ParseWeakEpisode reads episode numbers from names the main parser leaves alone, as
// Jellyfin also accepts: a number in its own brackets after the title (fansub style), an
// "ep01" / ".E01." token, or a name that starts with the number. These are guesses about
// loosely named files, so the scanner tries them only after the arr app's numbers (the
// hint) and only when nothing else gave a number. ok false when none fits.
// reNotAnEpisode: words that mark a loosely numbered file as something else (a creditless
// opening or ending, an OVA, a recap, a preview, a menu): "[Grp] Show NCED [02]" is not
// episode 2. Short tags only in capitals ("Ed, Edd n Eddy [05]" is an episode).
var (
	reNotAnEpisode     = regexp.MustCompile(`(?i)(?:^|[^\p{L}\p{N}])(?:nc ?op|nc ?ed|ova|oad|recap|preview|menu|teaser|trailer)\d*(?:[^\p{L}\p{N}]|$)`)
	reNotAnEpisodeTags = regexp.MustCompile(`(?:^|[^\p{L}\p{N}])(?:OP|ED|PV|CM|SP)\d*(?:[^\p{L}\p{N}]|$)`)
	reAnySxxExx        = regexp.MustCompile(`(?i)(?:^|[^a-z])S\d+E\d+`)
)

func ParseWeakEpisode(stem string) (n int, ok bool) {
	n, _, ok = weakEpisode(stem)
	return n, ok
}

// weakShape is which loose shape gave a number: how sure it is that the name is an
// episode's, against a year that says film (see beatsYear).
type weakShape int

const (
	weakBracket weakShape = iota // "[Group] Show [07]"
	weakToken                    // "Show ep07", "Show.E07"
	weakLeading                  // "07 - Title", "300"
)

// beatsYear says whether a loose episode number of this shape outweighs the year
// that makes a file look like a film (LooksLikeMovie): a mark that only an episode has
// ("ep07", "E07") over any year; a number in its own brackets after the group's over a
// year on the folder alone (Sonarr names a show's folder "Title (Year)"). A name that
// begins with a number never does: "300 (2006)/300.mkv" is a film.
func (w weakShape) beatsYear(yearInName bool) bool {
	return w == weakToken || w == weakBracket && !yearInName
}

func weakEpisode(stem string) (n int, how weakShape, ok bool) {
	stem = foldWidth(stem)
	// Loose numbers are a guess: an NCED, OVA or recap carrying the same number became
	// that episode (several of them one item, as "versions", beside the real one). A name
	// that holds an SxxExx the main parser could not read (a season that is no year, in
	// "S2160E01-E02") is not guessed at either: its loose "-E02" is the second episode,
	// and "S2009E23-E24" once came out as episode 24.
	if reNotAnEpisode.MatchString(stem) || reNotAnEpisodeTags.MatchString(stem) || reAnySxxExx.MatchString(stem) {
		return 0, 0, false
	}
	// The first bracket is usually the release group; any later one holding only a
	// number is the episode.
	for i, m := range reBracketNumber.FindAllStringSubmatchIndex(stem, -1) {
		v := stem[m[2]:m[3]]
		if (i == 0 && m[0] == 0) || isYear(v) || resolutions[v] {
			continue
		}
		if n, err := strconv.Atoi(v); err == nil && n > 0 {
			return n, weakBracket, true
		}
	}
	if m := reEpToken.FindStringSubmatch(stem); m != nil {
		v := firstNonEmpty(m[1], m[2])
		if n, err := strconv.Atoi(v); err == nil && n > 0 && !isYear(v) {
			return n, weakToken, true
		}
	}
	if m := reLeadingNumber.FindStringSubmatch(stem); m != nil && !isYear(m[1]) && !resolutions[m[1]] {
		if n, err := strconv.Atoi(m[1]); err == nil && n > 0 {
			return n, weakLeading, true
		}
	}
	return 0, 0, false
}
