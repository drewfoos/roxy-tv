package music

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"html"
	"log/slog"
	"net/url"
	"sort"
	"strconv"
	"strings"
	"time"
	"unicode"

	"github.com/roxy-media/roxy/server/internal/store"
)

// A history of listens brought in from a Google Takeout of the music service (the owner
// came from it: "importing YouTube history and data"): the file's entries are read here
// and kept by the store (store/music_imported.go); each is matched to a song of the
// library by its title and artist; the ones that are a song become listens of it. Matching
// is done again after a scan that brought songs in, so a song added later takes its old
// listens then.

// takeoutEntry is one entry of the history file of a Takeout (watch-history.json): what
// was played (title, titleUrl), on which of the two sites (header), whose it is
// (subtitles: the channel) and when (time, UTC).
type takeoutEntry struct {
	Header    string `json:"header"`
	Title     string `json:"title"`
	TitleURL  string `json:"titleUrl"`
	Time      string `json:"time"`
	Subtitles []struct {
		Name string `json:"name"`
	} `json:"subtitles"`
	Details []struct {
		Name string `json:"name"`
	} `json:"details"`
}

// Takeout's names for its two sites and for an advertisement.
const (
	takeoutMusic = "YouTube Music"
	takeoutVideo = "YouTube"
	takeoutAd    = "From Google Ads"
	// What an entry's title begins with ("Watched <title>"), and what a channel of songs
	// made by the service itself ends with ("<artist> - Topic").
	takeoutWatched = "Watched "
	takeoutTopic   = " - Topic"
)

// Longest a title or an artist read from a file is kept (a file is the owner's, but it
// is still a file sent over the network).
const (
	importedTitleMax  = 300
	importedArtistMax = 200
)

// ReadTakeout reads entries of a Takeout's history file: each an entry of the JSON file as
// the file has it, or one entry of the web page's file (the page's text from one entry's
// head to the next's, as a JSON string: readTakeoutPage). What cannot be a listen is left
// out and counted in skipped: an advertisement, a video that was removed (its entry names
// no video), another site's entry, an entry with no time.
func ReadTakeout(raw []json.RawMessage) (out []store.MusicImportedEntry, skipped int) {
	for _, r := range raw {
		var e takeoutEntry
		var page string
		switch {
		case len(r) > 0 && r[0] == '"' && json.Unmarshal(r, &page) == nil:
			got, ok := readTakeoutPage(page)
			if !ok {
				skipped++
				continue
			}
			e = got
		case json.Unmarshal(r, &e) != nil:
			skipped++
			continue
		}
		entry, ok := readTakeoutEntry(e)
		if !ok {
			skipped++
			continue
		}
		out = append(out, entry)
	}
	return out, skipped
}

func readTakeoutEntry(e takeoutEntry) (store.MusicImportedEntry, bool) {
	var service string
	switch e.Header {
	case takeoutMusic:
		service = "music"
	case takeoutVideo:
		service = "video"
	default:
		return store.MusicImportedEntry{}, false
	}
	for _, d := range e.Details {
		if d.Name == takeoutAd {
			return store.MusicImportedEntry{}, false
		}
	}
	video := videoOf(e.TitleURL)
	at, err := time.Parse(time.RFC3339Nano, e.Time)
	if video == "" || err != nil {
		return store.MusicImportedEntry{}, false
	}
	title := strings.TrimSpace(strings.TrimPrefix(e.Title, takeoutWatched))
	// A video gone private or removed is named by its address alone.
	if title == "" || strings.HasPrefix(title, "https://") || strings.HasPrefix(title, "http://") {
		return store.MusicImportedEntry{}, false
	}
	artist := ""
	if len(e.Subtitles) > 0 {
		artist = strings.TrimSpace(strings.TrimSuffix(strings.TrimSpace(e.Subtitles[0].Name), takeoutTopic))
	}
	return store.MusicImportedEntry{
		Service: service, Video: video,
		Title: cut(title, importedTitleMax), Artist: cut(artist, importedArtistMax), At: at.UTC(),
	}, true
}

// TakeoutPageEntry is what begins an entry of a Takeout's history as a web page
// (watch-history.html: the head of the entry, the site's name). A client cuts the page
// into entries there and sends each from it to the next.
const TakeoutPageEntry = `<p class="mdl-typography--title">`

// readTakeoutPage reads one entry of the history as a web page. Its body is three lines:
// "Watched <a href="VIDEO">TITLE</a>", "<a href="CHANNEL">CHANNEL</a>" (not always there),
// and the date, "Feb 4, 2022, 4:20:56 PM CST" or "4 Feb 2022, 16:20:56 GMT+05:30". The
// page is English only: in another language its dates are not read.
func readTakeoutPage(entry string) (takeoutEntry, bool) {
	var e takeoutEntry
	head, ok := strings.CutPrefix(entry, TakeoutPageEntry)
	if !ok {
		return e, false
	}
	if i := strings.IndexByte(head, '<'); i >= 0 {
		e.Header = strings.TrimSpace(html.UnescapeString(head[:i]))
	}
	const bodyStart = `mdl-typography--body-1">`
	i := strings.Index(entry, bodyStart)
	if i < 0 {
		return e, false
	}
	body, rest, ok := strings.Cut(entry[i+len(bodyStart):], "</div>")
	if !ok {
		return e, false
	}
	if strings.Contains(rest, takeoutAd) {
		e.Details = append(e.Details, struct {
			Name string `json:"name"`
		}{takeoutAd})
	}
	for _, br := range []string{"<br/>", "<br />"} {
		body = strings.ReplaceAll(body, br, "<br>")
	}
	lines := strings.Split(body, "<br>")
	last := len(lines) - 1
	for last > 0 && strings.TrimSpace(pageText(lines[last])) == "" {
		last--
	}
	if last < 1 {
		return e, false
	}
	at, ok := pageTime(pageText(lines[last]))
	if !ok {
		return e, false
	}
	e.Time = at.UTC().Format(time.RFC3339)
	address, title, ok := pageLink(lines[0])
	if !ok {
		return e, false // a removed video: no link
	}
	e.TitleURL, e.Title = address, title
	if last > 1 {
		if _, channel, ok := pageLink(lines[1]); ok {
			e.Subtitles = append(e.Subtitles, struct {
				Name string `json:"name"`
			}{channel})
		}
	}
	return e, true
}

// pageLink is the first link of a line of the page: where it goes and its words.
func pageLink(line string) (address, words string, ok bool) {
	const open = `<a href="`
	i := strings.Index(line, open)
	if i < 0 {
		return "", "", false
	}
	rest := line[i+len(open):]
	address, rest, ok = strings.Cut(rest, `">`)
	if !ok {
		return "", "", false
	}
	words, _, ok = strings.Cut(rest, "</a>")
	if !ok {
		return "", "", false
	}
	return html.UnescapeString(address), strings.TrimSpace(html.UnescapeString(words)), true
}

// pageText is a line of the page as words: its tags taken out, its entities read.
func pageText(line string) string {
	var b strings.Builder
	in := false
	for _, r := range line {
		switch {
		case r == '<':
			in = true
		case r == '>':
			in = false
		case !in:
			b.WriteRune(r)
		}
	}
	return html.UnescapeString(b.String())
}

// pageZones are the offsets of the zones a Takeout names its times in. It writes every
// time with the offset of the export's zone, whatever daylight saving was on at that time.
var pageZones = map[string]int{ // minutes east of UTC
	"UTC": 0, "GMT": 0, "WET": 0, "WEST": 60, "BST": 60, "CET": 60, "CEST": 120, "EET": 120, "EEST": 180, "MSK": 180,
	"PKT": 300, "IST": 330, "WIB": 420, "HKT": 480, "SGT": 480, "AWST": 480, "JST": 540, "KST": 540,
	"ACST": 570, "ACDT": 630, "AEST": 600, "AEDT": 660, "NZST": 720, "NZDT": 780,
	"HST": -600, "AKST": -540, "AKDT": -480, "PST": -480, "PDT": -420, "MST": -420, "MDT": -360,
	"CST": -360, "CDT": -300, "EST": -300, "EDT": -240, "AST": -240, "ADT": -180, "NST": -210, "NDT": -150,
}

var pageMonths = map[string]time.Month{
	"Jan": 1, "Feb": 2, "Mar": 3, "Apr": 4, "May": 5, "Jun": 6, "Jul": 7, "Aug": 8, "Sep": 9, "Sept": 9, "Oct": 10, "Nov": 11, "Dec": 12,
}

// pageTime reads a date of the page: "Feb 4, 2022, 4:20:56 PM CST" (the space before PM
// may be a narrow one) or "4 Feb 2022, 16:20:56 GMT+05:30". A zone it does not know is
// read as the server's own.
func pageTime(text string) (time.Time, bool) {
	parts := strings.FieldsFunc(text, func(r rune) bool { return r == ',' || unicode.IsSpace(r) })
	if len(parts) < 4 {
		return time.Time{}, false
	}
	var day, year int
	month, monthFirst := pageMonths[parts[0]]
	var err error
	if monthFirst {
		day, err = strconv.Atoi(parts[1])
	} else {
		month = pageMonths[parts[1]]
		day, err = strconv.Atoi(parts[0])
	}
	if err != nil || month == 0 {
		return time.Time{}, false
	}
	if year, err = strconv.Atoi(parts[2]); err != nil {
		return time.Time{}, false
	}
	clock := strings.Split(parts[3], ":")
	if len(clock) != 3 {
		return time.Time{}, false
	}
	var hms [3]int
	for i, c := range clock {
		if hms[i], err = strconv.Atoi(c); err != nil {
			return time.Time{}, false
		}
	}
	rest := parts[4:]
	if len(rest) > 0 && (rest[0] == "AM" || rest[0] == "PM") {
		hms[0] %= 12
		if rest[0] == "PM" {
			hms[0] += 12
		}
		rest = rest[1:]
	}
	loc := time.Local
	if len(rest) > 0 {
		if l, ok := pageZone(rest[0]); ok {
			loc = l
		}
	}
	return time.Date(year, month, day, hms[0], hms[1], hms[2], 0, loc), true
}

// pageZone is the zone a page's time names: by its abbreviation, or as "GMT+05:30",
// "GMT-6" or "UTC+0530".
func pageZone(name string) (*time.Location, bool) {
	if minutes, ok := pageZones[name]; ok {
		return time.FixedZone(name, minutes*60), true
	}
	off, ok := strings.CutPrefix(name, "GMT")
	if !ok {
		off, ok = strings.CutPrefix(name, "UTC")
	}
	if !ok || len(off) < 2 || (off[0] != '+' && off[0] != '-') {
		return nil, false
	}
	sign := 1
	if off[0] == '-' {
		sign = -1
	}
	h, m := off[1:], "0"
	if a, b, found := strings.Cut(h, ":"); found {
		h, m = a, b
	} else if len(h) == 4 {
		h, m = h[:2], h[2:]
	}
	hours, err1 := strconv.Atoi(h)
	mins, err2 := strconv.Atoi(m)
	if err1 != nil || err2 != nil || hours > 14 || mins > 59 {
		return nil, false
	}
	return time.FixedZone(name, sign*(hours*3600+mins*60)), true
}

// videoOf is the id of the video an entry's address names ("…/watch?v=<id>"), or "".
func videoOf(address string) string {
	u, err := url.Parse(address)
	if err != nil {
		return ""
	}
	v := u.Query().Get("v")
	if len(v) != 11 {
		return ""
	}
	for _, r := range v {
		if !(r >= 'a' && r <= 'z' || r >= 'A' && r <= 'Z' || r >= '0' && r <= '9' || r == '-' || r == '_') {
			return ""
		}
	}
	return v
}

// cut keeps at most n bytes of s, ending on a whole character.
func cut(s string, n int) string {
	if len(s) <= n {
		return s
	}
	for n > 0 && !utf8Start(s[n]) {
		n--
	}
	return s[:n]
}

func utf8Start(b byte) bool { return b&0xC0 != 0x80 }

// matcher finds the song of the library an imported entry is.
type matcher struct {
	byTitle    map[string][]matched // the folded bare title -> the songs with it
	byWhole    map[string][]matched // the folded whole title -> the songs with it
	artistKeys map[string]bool      // every artist the library credits, as nameKeys
	duration   map[string]int64     // song -> its length, ms
	// Names a profile's history gives an artist of the library, learned from it
	// (learnAliases) or said by the profile: the folded name -> the artist's folded name.
	aliases map[string]string
	// Names (folded) whose word was changed: their entries that are listens are looked at
	// again too, so that a name taken back or pointed elsewhere takes its listens with it.
	reconsider map[string]bool
}

type matched struct {
	id      string
	credits int             // how many artists it credits
	joined  []string        // every credited artist, folded and run together ("sawanohiroyukinzk")
	artist  string          // the first artist it credits, folded
	title   string          // the whole title, folded
	version string          // the words that tell its release from another (versionWords)
	names   map[string]bool // every credited artist, folded, and run together
}

func newMatcher(tracks []store.MusicTrackToMatch) *matcher {
	m := &matcher{byTitle: map[string][]matched{}, byWhole: map[string][]matched{}, artistKeys: map[string]bool{}, duration: map[string]int64{}}
	for _, t := range tracks {
		names := map[string]bool{}
		for _, n := range append([]string{t.Artist}, t.Credits...) {
			for _, k := range nameKeys(n) {
				names[k] = true
			}
		}
		m.duration[t.ID] = t.DurationMs
		key := Fold(bareTitle(t.Title))
		first := t.Artist
		if len(t.Credits) > 0 {
			first = t.Credits[0]
		}
		var joined []string
		for _, n := range append([]string{t.Artist}, t.Credits...) {
			if k := nameKeys(n); len(k) == 2 {
				joined = append(joined, k[1])
			}
			for _, k := range nameKeys(n) {
				m.artistKeys[k] = true
			}
		}
		c := matched{id: t.ID, credits: max(len(t.Credits), 1), joined: joined, artist: Fold(first), title: Fold(t.Title), version: versionWords(t.Title), names: names}
		m.byTitle[key] = append(m.byTitle[key], c)
		m.byWhole[c.title] = append(m.byWhole[c.title], c)
	}
	return m
}

// nameKeys are the forms an artist's name is compared in: folded ("ac dc"), and run
// together ("acdc"), which a channel's name often is ("ImagineDragonsVEVO").
func nameKeys(name string) []string {
	f := Fold(name)
	if f == "" {
		return nil
	}
	return []string{f, strings.ReplaceAll(f, " ", "")}
}

// channelKeys are the forms a channel's name is compared in: its own, and without what a
// channel adds to the artist's name ("VEVO", "Official", "Music").
func channelKeys(channel string) []string {
	keys := nameKeys(channel)
	if len(keys) == 0 {
		return nil
	}
	joined := keys[1]
	for _, end := range []string{"vevo", "official", "music", "tv"} {
		if trimmed := strings.TrimSuffix(joined, end); trimmed != joined && trimmed != "" {
			keys = append(keys, trimmed)
			joined = trimmed
		}
	}
	return keys
}

// bareTitle is a title without what tells one release of a song from another: words in
// brackets ("(Official Video)", "[Remastered]", "(feat. X)"), what follows a bar, a guest
// named after "feat." or "ft.", and a version named after a dash ("- Remastered 2011",
// "- Radio Edit").
func bareTitle(title string) string {
	var b strings.Builder
	depth := 0
	for _, r := range title {
		switch r {
		case '(', '[', '{', '【':
			depth++
		case ')', ']', '}', '】':
			if depth > 0 {
				depth--
			}
		default:
			if depth == 0 {
				b.WriteRune(r)
			}
		}
	}
	bare := b.String()
	// What an upload adds after a bar ("Song [Official Audio] | Worlds 2017 - League of Legends").
	if i := strings.Index(bare, " | "); i > 0 {
		bare = bare[:i]
	}
	lower := asciiLower(bare) // (the same length as bare, byte for byte: the cuts below are made in both)
	for _, guest := range []string{" feat. ", " feat ", " ft. ", " ft ", " featuring "} {
		if i := strings.Index(lower, guest); i > 0 {
			bare, lower = bare[:i], lower[:i]
		}
	}
	for _, dash := range []string{" - ", " – ", " — "} {
		if i := strings.LastIndex(bare, dash); i > 0 {
			rest := Fold(bare[i+len(dash):])
			for _, w := range []string{"remaster", "version", "edit", "mono", "stereo", "single", "mix"} {
				if strings.Contains(rest, w) {
					bare = bare[:i]
					break
				}
			}
		}
	}
	if strings.TrimSpace(bare) == "" {
		return title
	}
	return bare
}

// asciiLower is s with A-Z in lower case and every other byte as it is.
func asciiLower(s string) string {
	b := []byte(s)
	for i, c := range b {
		if c >= 'A' && c <= 'Z' {
			b[i] = c + 'a' - 'A'
		}
	}
	return string(b)
}

// splitArtists are the artists a credit names ("A & B", "A, B", "A x B", "A feat. B",
// "A meets B").
func splitArtists(credit string) []string {
	s := " " + credit + " "
	for _, sep := range []string{" & ", ", ", " x ", " X ", " × ", " and ", " feat. ", " ft. ", " featuring ", " with ", " meets ", " vs. ", " vs ", " VS "} {
		s = strings.ReplaceAll(s, sep, "\x00")
	}
	var out []string
	for _, p := range strings.Split(s, "\x00") {
		if p = strings.TrimSpace(p); p != "" {
			out = append(out, p)
		}
	}
	return out
}

// match is the song an entry is, or "". In turn: a song of the same bare title that
// credits the channel's artist (the music service's own entries name the song and its
// artist as the library does); and, for a video titled "Artist - Title", a song of that
// title that credits one of those artists. Never a song by its title alone: a library
// holds more than one "Home".
func (m *matcher) match(title, artist string) string {
	named := splitArtists(artist) // "HoneyWorks meets Sphere": the first must be credited
	keys := append(channelKeys(artist), m.aliasOf(artist)...)
	if len(named) > 1 {
		keys = append(keys, nameKeys(named[0])...)
		keys = append(keys, m.aliasOf(named[0])...)
	}
	if id := m.byCredit(title, keys, nameWords(artist), m.everyKey(named)); id != "" {
		return id
	}
	for _, dash := range []string{" - ", " – ", " — "} {
		if who, what, ok := strings.Cut(title, dash); ok {
			named := splitArtists(who)
			if len(named) == 0 {
				continue
			}
			keys := append(nameKeys(named[0]), m.aliasOf(named[0])...)
			if id := m.byCredit(what, keys, nil, m.everyKey(named)); id != "" {
				return id
			}
		}
	}
	return m.byWholeTitle(title, artist)
}

// everyKey are the keys of every artist a credit names, one list an artist.
func (m *matcher) everyKey(named []string) [][]string {
	out := make([][]string, 0, len(named))
	for _, a := range named {
		out = append(out, append(nameKeys(a), m.aliasOf(a)...))
	}
	return out
}

// distinctTitle is how long a whole title must be, folded, to be matched by itself: a
// title as long as "Misfit Toys (from the series Arcane League of Legends)" is one song's,
// where "Home" is many.
const distinctTitle = 30

// noArtist are the names a site writes where it names no artist ("Release": the music
// service's own uploads of a release).
var noArtist = map[string]bool{"": true, "release": true, "various artists": true, "various": true, "unknown artist": true}

// byWholeTitle is the one song of the library whose whole title is the entry's, when that
// title is long enough to be one song's and the entry names no artist ("Release"). An
// entry under an artist's name is that artist's recording: a cover of a long title under
// another name was taken for the song.
func (m *matcher) byWholeTitle(title, artist string) string {
	whole := Fold(title)
	songs := m.byWhole[whole]
	if len(songs) != 1 || len([]rune(whole)) < distinctTitle || !noArtist[Fold(artist)] {
		return ""
	}
	return songs[0].id
}

// nameWords are the words of an artist's name, folded, when it has two or more of three
// letters or more: what a credit that runs them together, in either order, holds
// ("Hiroyuki SAWANO" in "SawanoHiroyuki[nZk]").
func nameWords(name string) []string {
	var out []string
	for _, w := range strings.Fields(Fold(name)) {
		if len([]rune(w)) >= 3 {
			out = append(out, w)
		}
	}
	if len(out) < 2 {
		return nil
	}
	return out
}

// holdsWords says whether one of the credits, run together, holds every one of the words.
func (c matched) holdsWords(words []string) bool {
	if len(words) == 0 {
		return false
	}
	for _, j := range c.joined {
		all := true
		for _, w := range words {
			if !strings.Contains(j, w) {
				all = false
				break
			}
		}
		if all {
			return true
		}
	}
	return false
}

// aliasOf is the artist of the library a name of the history was learned to be, as keys.
func (m *matcher) aliasOf(name string) []string {
	if a, ok := m.aliases[Fold(name)]; ok {
		return nameKeys(a)
	}
	return nil
}

// withAliases is the matcher with a profile's learned names.
func (m *matcher) withAliases(aliases map[string]string) *matcher {
	c := *m
	c.aliases = aliases
	return &c
}

// aliasEvidence is what a history says of the names it gives artists: a name -> an artist
// of the library -> the titles that name played that are that artist's songs alone.
type aliasEvidence map[string]map[string]map[string]bool

// aliasTitles is how many different songs must agree before a name is taken for an artist.
const aliasTitles = 2

// note looks at an entry no song was found for: a song of the music service, under a name
// the library does not credit (米津玄師 where the library says Kenshi Yonezu). When every
// song of the library with its title is one artist's, the entry says the name may be that
// artist's.
func (m *matcher) note(ev aliasEvidence, e store.MusicImportedEntry) {
	if e.Service != "music" || e.Artist == "" || (e.Outcome == store.ImportedListen && e.TrackID != "") {
		return
	}
	title := Fold(bareTitle(e.Title))
	songs := m.byTitle[title]
	if len(songs) == 0 || m.match(e.Title, e.Artist) != "" {
		return
	}
	artist := songs[0].artist
	for _, c := range songs[1:] {
		if c.artist != artist {
			return // the title is more than one artist's: it says nothing of the name
		}
	}
	name := Fold(e.Artist)
	if name == "" || name == artist {
		return
	}
	if ev[name] == nil {
		ev[name] = map[string]map[string]bool{}
	}
	if ev[name][artist] == nil {
		ev[name][artist] = map[string]bool{}
	}
	ev[name][artist][title] = true
}

// learnAliases are the names a history gives artists of the library: a name whose songs
// are all one artist's, at least aliasTitles different ones. A name that also played
// another artist's song is none: never a guess from one title.
func (ev aliasEvidence) learnAliases() map[string]string {
	out := map[string]string{}
	for name, artists := range ev {
		if len(artists) != 1 {
			continue
		}
		for artist, titles := range artists {
			if len(titles) >= aliasTitles {
				out[name] = artist
			}
		}
	}
	return out
}

// byCredit is the song of the entry's bare title that credits the artist (by one of keys,
// or holding every one of words), as pickVersion picks it; named are all the artists the
// entry names, for telling apart songs its title does not.
func (m *matcher) byCredit(title string, keys, words []string, named [][]string) string {
	return pickVersion(m.creditedBy(title, keys, words), title, named)
}

// creditedBy are the songs of the entry's bare title, recordings of its kind, that credit
// the artist (by one of keys, or holding every one of words).
func (m *matcher) creditedBy(title string, keys, words []string) []matched {
	var credited []matched
	for _, c := range m.byTitle[Fold(bareTitle(title))] {
		ok := c.holdsWords(words)
		for _, k := range keys {
			if ok || c.names[k] {
				ok = true
				break
			}
		}
		if ok && sameKind(title, c) {
			credited = append(credited, c)
		}
	}
	return credited
}

// otherRecordings are words that make a title another recording than the song's own (a
// cover by someone else, a remix, the song slowed down): such an entry is a song of the
// library only when that song's title says the same.
var otherRecordings = map[string]bool{
	"cover": true, "remix": true, "nightcore": true, "slowed": true, "sped": true, "reverb": true,
	"8d": true, "instrumental": true, "karaoke": true, "bootleg": true, "fanmade": true, "mashup": true,
}

// sameKind says whether the entry's title and the song's are recordings of the same kind:
// every word of otherRecordings in the entry's version words is in the song's.
func sameKind(title string, c matched) bool {
	theirs := map[string]bool{}
	for _, w := range strings.Fields(c.version) {
		theirs[w] = true
	}
	for _, w := range strings.Fields(Fold(title)) {
		if otherRecordings[w] && !theirs[w] && !strings.Contains(c.title, w) {
			return false
		}
	}
	return true
}

// pickVersion is the one of the songs (same bare title, same artist) that the entry's title
// names: the only one; the one whose whole title is the entry's; the one whose version
// words are the entry's ("Live", "Acoustic", "Remastered 2011", none for the plain song);
// of those the title does not tell apart, the one with the fewest artists (fewestCredits).
// Several that nothing tells apart are none: a listen not counted is better than one
// counted for another recording.
func pickVersion(songs []matched, title string, named [][]string) string {
	if len(songs) <= 1 {
		if len(songs) == 1 {
			return songs[0].id
		}
		return ""
	}
	whole := Fold(title)
	var same []matched
	for _, c := range songs {
		if c.title == whole {
			same = append(same, c)
		}
	}
	if len(same) == 0 {
		words := versionWords(title)
		for _, c := range songs {
			if c.version == words {
				same = append(same, c)
			}
		}
	}
	return mostNamed(same, named)
}

// mostNamed is the one of the songs that credits the most of the artists the entry names,
// then the fewest artists (fewestCredits): of "Enemy" by Imagine Dragons and by Imagine
// Dragons & JID, an entry that names both is the second, one that names Imagine Dragons
// alone the first.
func mostNamed(songs []matched, named [][]string) string {
	score := func(c matched) int {
		n := 0
		for _, keys := range named {
			for _, k := range keys {
				if c.names[k] {
					n++
					break
				}
			}
		}
		return n
	}
	best := -1
	var top []matched
	for _, c := range songs {
		switch sc := score(c); {
		case sc > best:
			best, top = sc, []matched{c}
		case sc == best:
			top = append(top, c)
		}
	}
	return fewestCredits(top)
}

// fewestCredits is the one of the songs that credits the fewest artists, or none when two
// credit as few: of "Everytime We Touch" by Cascada and by Cascada x Steve Aoki, an entry
// that names Cascada alone is the first.
func fewestCredits(songs []matched) string {
	found, least, tied := "", 0, false
	for _, c := range songs {
		switch {
		case found == "" || c.credits < least:
			found, least, tied = c.id, c.credits, false
		case c.credits == least:
			tied = true
		}
	}
	if tied {
		return ""
	}
	return found
}

// versionWords are the words of a title that its bare title leaves out, folded and in
// order, without what a site adds to any upload ("Official Video", "Lyrics", "HD"): what
// tells a live or a remastered recording from the song.
func versionWords(title string) string {
	bare := map[string]bool{}
	for _, w := range strings.Fields(Fold(bareTitle(title))) {
		bare[w] = true
	}
	var out []string
	for _, w := range strings.Fields(Fold(title)) {
		if !bare[w] && !uploadWords[w] {
			out = append(out, w)
		}
	}
	return strings.Join(out, " ")
}

// uploadWords are what a site adds to the title of an upload, whatever recording it is.
var uploadWords = map[string]bool{
	"official": true, "video": true, "music": true, "audio": true, "lyric": true, "lyrics": true,
	"hd": true, "hq": true, "4k": true, "mv": true, "visualizer": true, "visualiser": true, "clip": true,
	"topic": true, "full": true, "explicit": true, "clean": true,
}

// listenNeeds is how long a song must have played to be a listen: half of it or four
// minutes, whichever comes first (the players' rule: api/music.go, musicPlayed).
func listenNeeds(durationMs int64) time.Duration {
	half := time.Duration(durationMs) * time.Millisecond / 2
	return min(half, 4*time.Minute)
}

// sessionGap is how much longer than the song the time to the next entry may be and still
// say how long the song played: past it, the listening stopped there (the music was put
// away, the phone left playing nothing), and whether the song was heard to its end or
// left after a few seconds is not known. A stop costs a few minutes at most (a pause, an
// advertisement between songs).
const sessionGap = 15 * time.Minute

// playedLongEnough says whether a song that began at the entry and was followed by the
// next one after gap is a listen: long enough for one, and not so long that the gap was a
// stop in the listening rather than the song.
func playedLongEnough(gap time.Duration, durationMs int64) bool {
	return gap >= listenNeeds(durationMs) && gap <= time.Duration(durationMs)*time.Millisecond+sessionGap
}

// settleOne says what an entry of a history is: its song and whether it is a listen.
// Takeout says when a song began and not how long it played: a song is taken to have
// played until the next entry began ([next]), and is a listen when that was long enough
// and not so long that the listening stopped there (playedLongEnough); the newest entry has
// nothing after it, and is not a listen until a later import shows it played long enough. A listen stays one, except a song of the main site once the
// profile no longer counts those. changed is false when the entry stays as it was.
func (m *matcher) settleOne(e store.MusicImportedEntry, next *time.Time, videoToo bool) (store.MusicImportedEntry, bool) {
	out := e
	out.WasTrack, out.WasOutcome = e.TrackID, e.Outcome
	if e.Outcome == store.ImportedListen && e.TrackID != "" && !m.reconsider[Fold(e.Artist)] {
		if e.Service != "video" || videoToo {
			return e, false
		}
		out.Outcome = store.ImportedOther
		return out, true
	}
	out.TrackID = m.match(e.Title, e.Artist)
	switch {
	case out.TrackID == "":
		out.Outcome = store.ImportedMissing
	case e.Service == "video" && !videoToo:
		out.Outcome = store.ImportedOther
	case next == nil || !playedLongEnough(next.Sub(e.At), m.duration[out.TrackID]):
		out.Outcome = store.ImportedShort
	default:
		out.Outcome = store.ImportedListen
	}
	return out, out.TrackID != e.TrackID || out.Outcome != e.Outcome
}

// settleImported settles a run of entries, oldest first (the last of them the newest).
func (m *matcher) settleImported(entries []store.MusicImportedEntry, videoToo bool) (changed []store.MusicImportedEntry) {
	for i, e := range entries {
		var next *time.Time
		if i+1 < len(entries) {
			next = &entries[i+1].At
		}
		if c, ok := m.settleOne(e, next, videoToo); ok {
			changed = append(changed, c)
		}
	}
	return changed
}

// importVideoKey is the setting that says a profile counts songs played on the main site
// too (a bool: off when not set).
func importVideoKey(scope string) string { return "music.import.video." + scope }

// ImportVideoToo says whether a profile counts the songs it played on the service's main
// site as listens, as well as the music service's.
func (s *Service) ImportVideoToo(ctx context.Context, scope string) (bool, error) {
	var on bool
	_, err := s.store.GetSetting(ctx, importVideoKey(scope), &on)
	return on, err
}

// SetImportVideoToo sets it.
func (s *Service) SetImportVideoToo(ctx context.Context, scope string, on bool) error {
	return s.store.SetSetting(ctx, importVideoKey(scope), on)
}

// When entries last came in for a profile, and when the last matching that read them all
// began (settings, Unix nanoseconds): entries that came after it are not matched yet (an
// import stopped between its sending and its matching).
func importSentKey(scope string) string    { return "music.import.sent." + scope }
func importMatchedKey(scope string) string { return "music.import.matched." + scope }

// ImportSent notes that entries of a profile's history came in and are not matched yet.
func (s *Service) ImportSent(ctx context.Context, scope string) error {
	return s.store.SetSetting(ctx, importSentKey(scope), time.Now().UnixNano())
}

// ImportPending says whether entries came in for a profile after its last matching began.
func (s *Service) ImportPending(ctx context.Context, scope string) (bool, error) {
	var sent, matched int64
	if _, err := s.store.GetSetting(ctx, importSentKey(scope), &sent); err != nil {
		return false, err
	}
	if _, err := s.store.GetSetting(ctx, importMatchedKey(scope), &matched); err != nil {
		return false, err
	}
	return sent > matched, nil
}

// importAliasesKey is the setting of the names a profile said its history gives artists of
// the library (a map: the name as the history writes it -> the artist's name in the
// library): "Lilas" for 幾田りら, where the library has one song of hers and the matching
// cannot learn it (learnAliases needs two).
func importAliasesKey(scope string) string { return "music.import.aliases." + scope }

// MaxImportAliases is how many names a profile may say are artists of the library.
const MaxImportAliases = 1000

// ErrTooManyAliases is SetImportAlias's answer past MaxImportAliases.
var ErrTooManyAliases = errors.New("music: as many names as a profile may give artists")

// ImportAliases are the names a profile said its history gives artists of the library.
func (s *Service) ImportAliases(ctx context.Context, scope string) (map[string]string, error) {
	out := map[string]string{}
	if _, err := s.store.GetSetting(ctx, importAliasesKey(scope), &out); err != nil {
		return nil, err
	}
	return out, nil
}

// SetImportAlias says that the name the history writes is the artist (by the library's
// name of them); an empty artist takes the word back.
func (s *Service) SetImportAlias(ctx context.Context, scope, name, artist string) error {
	aliases, err := s.ImportAliases(ctx, scope)
	if err != nil {
		return err
	}
	if artist == "" {
		delete(aliases, name)
	} else {
		if _, had := aliases[name]; !had && len(aliases) >= MaxImportAliases {
			return ErrTooManyAliases
		}
		aliases[name] = artist
	}
	return s.store.SetSetting(ctx, importAliasesKey(scope), aliases)
}

// importRules names the matching's rules: raise it when what an entry matches changes, so
// that a start matches the imported histories again (and only then: a history of a
// hundred thousand entries is two walks over it). Set for a profile once a matching of
// its whole history with these rules is done.
const importRules = 1

func importRulesKey(scope string) string { return "music.import.rules." + scope }

// MatchImported matches a profile's imported history to the library as it is and counts
// the listens it has; listens says how many were new. The listens under the names in
// reconsider (as the history writes them) are matched again as well (their word changed).
func (s *Service) MatchImported(ctx context.Context, scope string, reconsider ...string) (listens int, err error) {
	began := time.Now().UnixNano()
	tracks, err := s.store.MusicTracksToMatch(ctx)
	if err != nil {
		return 0, err
	}
	m := newMatcher(tracks)
	for _, name := range reconsider {
		if m.reconsider == nil {
			m.reconsider = map[string]bool{}
		}
		m.reconsider[Fold(name)] = true
	}
	if listens, err = s.matchImported(ctx, m, scope); err != nil {
		return listens, err
	}
	if err := s.store.SetSetting(ctx, importRulesKey(scope), importRules); err != nil {
		return listens, err
	}
	return listens, s.store.SetSetting(ctx, importMatchedKey(scope), began)
}

// importPage is how many entries a matching reads at a time. (A variable for the tests.)
var importPage = 2000

// eachImportedPage reads a profile's imported history a page at a time, in order.
func (s *Service) eachImportedPage(ctx context.Context, scope string, fn func([]store.MusicImportedEntry) error) error {
	var afterAt time.Time
	afterVideo := ""
	for {
		page, err := s.store.MusicImportedPage(ctx, scope, afterAt, afterVideo, importPage)
		if err != nil {
			return err
		}
		if err := fn(page); err != nil {
			return err
		}
		if len(page) < importPage {
			return nil
		}
		afterAt, afterVideo = page[len(page)-1].At, page[len(page)-1].Video
	}
}

func (s *Service) matchImported(ctx context.Context, m *matcher, scope string) (int, error) {
	videoToo, err := s.ImportVideoToo(ctx, scope)
	if err != nil {
		return 0, err
	}
	// First what the history says of the names it gives artists, then the matching with them.
	ev := aliasEvidence{}
	if err := s.eachImportedPage(ctx, scope, func(page []store.MusicImportedEntry) error {
		for _, e := range page {
			m.note(ev, e)
		}
		return nil
	}); err != nil {
		return 0, err
	}
	aliases := ev.learnAliases()
	said, err := s.ImportAliases(ctx, scope)
	if err != nil {
		return 0, err
	}
	for name, artist := range said { // what the profile said goes before what was learned
		aliases[Fold(name)] = Fold(artist)
	}
	m = m.withAliases(aliases)
	listens := 0
	var changed []store.MusicImportedEntry
	settle := func() error {
		n, err := s.store.SettleMusicImported(ctx, scope, changed)
		listens += n
		changed = changed[:0]
		return err
	}
	// An entry is settled once the one after it is read.
	var held *store.MusicImportedEntry
	if err := s.eachImportedPage(ctx, scope, func(page []store.MusicImportedEntry) error {
		for i := range page {
			if held != nil {
				if c, ok := m.settleOne(*held, &page[i].At, videoToo); ok {
					changed = append(changed, c)
				}
			}
			e := page[i]
			held = &e
		}
		if len(changed) >= importPage {
			return settle()
		}
		return nil
	}); err != nil {
		return listens, err
	}
	if held != nil {
		if c, ok := m.settleOne(*held, nil, videoToo); ok {
			changed = append(changed, c)
		}
	}
	return listens, settle()
}

// matchImportedAgain matches every profile's imported history that has entries no song
// was found for: a scan brought songs in. newRules: only the histories last matched with
// other rules (a start: nothing came in, but the build may match more than the last).
func (s *Service) matchImportedAgain(ctx context.Context, newRules bool) error {
	scopes, err := s.store.MusicImportScopes(ctx)
	if err != nil || len(scopes) == 0 {
		return err
	}
	var m *matcher
	for _, scope := range scopes {
		if newRules {
			var rules int
			if _, err := s.store.GetSetting(ctx, importRulesKey(scope), &rules); err != nil {
				return err
			}
			if rules == importRules {
				continue
			}
		}
		if m == nil {
			tracks, err := s.store.MusicTracksToMatch(ctx)
			if err != nil {
				return err
			}
			m = newMatcher(tracks)
		}
		began := time.Now()
		n, err := s.matchImported(ctx, m, scope)
		if err != nil {
			return fmt.Errorf("profile %s: %w", scope, err)
		}
		if err := s.store.SetSetting(ctx, importRulesKey(scope), importRules); err != nil {
			return err
		}
		if n > 0 {
			slog.Info("music: an imported history was matched again", "profile", scope, "listens", n, "took", time.Since(began).Round(time.Millisecond))
		}
	}
	return nil
}

// ImportMatch is a song of the library that entries of a history were taken for under
// another title or another artist's name: what a listener checks when a match looks wrong.
type ImportMatch struct {
	Title  string `json:"title"`
	Artist string `json:"artist"`
	Plays  int    `json:"plays"`
	Track  struct {
		ID     string `json:"id"`
		Title  string `json:"title"`
		Artist string `json:"artist"`
	} `json:"track"`
}

// ImportMatchesElsewhere are a profile's imported entries taken for a song whose title or
// artist is not the one they gave, the ones played most first (at most limit).
func (s *Service) ImportMatchesElsewhere(ctx context.Context, scope string, limit int) ([]ImportMatch, error) {
	all, err := s.store.MusicImportedMatches(ctx, scope)
	if err != nil {
		return nil, err
	}
	out := []ImportMatch{}
	for _, m := range all {
		if Fold(m.Title) == Fold(m.TrackTitle) && strings.Contains(Fold(m.TrackArtist), Fold(m.Artist)) {
			continue // the song as the history named it
		}
		var x ImportMatch
		x.Title, x.Artist, x.Plays = m.Title, m.Artist, m.Plays
		x.Track.ID, x.Track.Title, x.Track.Artist = m.TrackID, m.TrackTitle, m.TrackArtist
		out = append(out, x)
	}
	sort.SliceStable(out, func(i, j int) bool {
		if out[i].Plays != out[j].Plays {
			return out[i].Plays > out[j].Plays
		}
		return out[i].Title < out[j].Title
	})
	if len(out) > limit {
		out = out[:limit]
	}
	return out, nil
}
