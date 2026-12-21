package metadata

import (
	"cmp"
	"context"
	"encoding/json"
	"encoding/xml"
	"errors"
	"fmt"
	"image"
	"io"
	"io/fs"
	"log/slog"
	"math"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"

	"github.com/roxy-media/roxy/server/internal/library"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/music"
	"github.com/roxy-media/roxy/server/internal/safefs"
	"github.com/roxy-media/roxy/server/internal/store"
)

// Local metadata: Kodi-style .nfo files and artwork sitting next to the media, the way
// Jellyfin, Kodi and Plex read them. Custom shows no provider lists (One Pace, fan edits,
// home video) carry their own: tvshow.nfo + poster.jpg in the show folder, and an .nfo
// (+ "-thumb.jpg") per episode.
//
//   <Show>/tvshow.nfo, poster.jpg|folder.jpg, fanart.jpg|backdrop.jpg, clearlogo.png|logo.png, keyart.jpg
//   <Show>/[Season NN/]<episode>.nfo, <episode>-thumb.jpg
//   <Movie>/movie.nfo or <file>.nfo, poster.jpg, fanart.jpg, clearlogo.png, keyart.jpg
//
// An .nfo that names provider ids (<uniqueid type="tmdb">, <tmdbid>, ...) only points the
// normal lookup at the right entry. One without ids is the metadata itself.

type nfoDoc struct {
	XMLName       xml.Name
	Title         string   `xml:"title"`
	OriginalTitle string   `xml:"originaltitle"`
	SortTitle     string   `xml:"sorttitle"`
	Plot          string   `xml:"plot"`
	Outline       string   `xml:"outline"`
	Tagline       string   `xml:"tagline"`
	Year          string   `xml:"year"`
	Premiered     string   `xml:"premiered"`
	Aired         string   `xml:"aired"`
	Genres        []string `xml:"genre"`
	Studios       []string `xml:"studio"`
	MPAA          string   `xml:"mpaa"`
	// <rating max="100">85</rating>: out of max (10 when it names none), with Kodi's
	// older <votes> beside it.
	Rating struct {
		Value string `xml:",chardata"`
		Max   string `xml:"max,attr"`
	} `xml:"rating"`
	Votes        string `xml:"votes"`
	Season       string `xml:"season"`
	SeasonNumber string `xml:"seasonnumber"` // season.nfo
	Episode      string `xml:"episode"`
	Status       string `xml:"status"`
	// <episodenumberend>: the last episode a multi-episode file holds (Jellyfin's tag).
	EpisodeNumberEnd string `xml:"episodenumberend"`
	// <namedseason number="1">Arc name</namedseason> in tvshow.nfo: season titles.
	NamedSeasons []struct {
		Number string `xml:"number,attr"`
		Value  string `xml:",chardata"`
	} `xml:"namedseason"`
	// <lockdata>true</lockdata>: the .nfo is the metadata, even when it names ids (no
	// online lookup changes it).
	LockData string `xml:"lockdata"`
	// A special's place in story order (Jellyfin / TVDB tags, then Kodi's).
	AirsBeforeSeason  string `xml:"airsbefore_season"`
	AirsBeforeEpisode string `xml:"airsbefore_episode"`
	AirsAfterSeason   string `xml:"airsafter_season"`
	DisplaySeason     string `xml:"displayseason"`
	DisplayEpisode    string `xml:"displayepisode"`
	UniqueIDs         []struct {
		Type  string `xml:"type,attr"`
		Value string `xml:",chardata"`
	} `xml:"uniqueid"`
	TMDBID    string `xml:"tmdbid"`
	TVDBID    string `xml:"tvdbid"`
	IMDBID    string `xml:"imdbid"`
	IMDBIDAlt string `xml:"imdb_id"` // Jellyfin's series writer's name for it (its reader takes both)
	AniListID string `xml:"anilistid"`
	ID        string `xml:"id"`
	// <episodeguide>: where a show's episodes are listed, naming the show. Kodi up to 16
	// (and Jellyfin's writer to this day) give the address of TVDB's or TMDB's list,
	// <url cache="81189-en.xml">http://thetvdb.com/api/.../series/81189/all/en.zip</url>;
	// Kodi 20 a JSON object of the ids, {"tvdb": "81189", "tmdb": "1396"}.
	EpisodeGuide episodeGuide `xml:"episodeguide"`
	// The people: <actor> (with <name>, <role>, <order>), <director>, and the writers as
	// Kodi writes them (<credits>) and as Jellyfin also reads them (<writer>).
	Actors []struct {
		Name  string `xml:"name"`
		Role  string `xml:"role"`
		Order string `xml:"order"`
	} `xml:"actor"`
	Directors []string `xml:"director"`
	Credits   []string `xml:"credits"`
	Writers   []string `xml:"writer"`
	// Kodi 17's ratings: <ratings><rating name="imdb" max="10" default="true"><value>.
	Ratings []struct {
		Default string `xml:"default,attr"`
		Max     string `xml:"max,attr"`
		Value   string `xml:"value"`
		Votes   string `xml:"votes"`
	} `xml:"ratings>rating"`

	// links are the ids named by a provider's address outside the XML: a file that is
	// nothing but the address (Kodi's own form), or the line after the XML.
	links map[string]string
}

// maxNFO is the most an .nfo may hold: text of a few kilobytes as a rule.
const maxNFO = 4 << 20

// readNFOFile reads an .nfo whole (nil, nil when there is none): never one symlinked out of
// the media folders, nor a pipe in its place, nor one larger than maxNFO (each was read with
// os.ReadFile: a pipe held the metadata pass for good, and a file of gigabytes filled the
// memory).
// The numbers an .nfo gives are no larger than a file name can give (a season of three
// digits, an episode of four): an .nfo comes with whatever a download carries, and one
// that said an episode ran to episode two billion was believed, and put the server out of
// memory (a season's refresh counted every number up to it).
const (
	nfoMaxSeason  = 999
	nfoMaxEpisode = 9999
)

// nfoNumber reads a whole number from 0 to most.
func nfoNumber(v string, most int) (int, bool) {
	n, err := strconv.Atoi(strings.TrimSpace(v))
	return n, err == nil && n >= 0 && n <= most
}

// errNFOUnreadable: an .nfo is there but could not be read (its permissions, the disk). It
// is not "no .nfo": read so, a title described by its .nfo was looked up online as if it
// had none, renamed, and given another show's id and episodes for good.
var errNFOUnreadable = errors.New("an .nfo that cannot be read")

func readNFOFile(path string) ([]byte, error) {
	b, err := safefs.ReadBeside(path, maxNFO)
	switch {
	case err == nil:
		return b, nil
	case errors.Is(err, fs.ErrNotExist) || errors.Is(err, syscall.ENOTDIR):
		return nil, nil
	case errors.Is(err, safefs.ErrEscapes) || errors.Is(err, safefs.ErrNotAFile) || errors.Is(err, safefs.ErrTooLarge):
		return nil, err // refused for what it is, now and later: no .nfo to read
	}
	return nil, fmt.Errorf("%w: %s: %v", errNFOUnreadable, filepath.Base(path), err)
}

// readNFO parses an .nfo file. Kodi allows a URL line after the XML; anything after the
// root element is ignored. A missing file returns (nil, nil).
func readNFO(path string) (*nfoDoc, error) {
	b, err := readNFOFile(path)
	if b == nil || err != nil {
		return nil, err
	}
	docs, err := decodeNFO(b)
	if err != nil {
		return nil, fmt.Errorf("%s: %w", filepath.Base(path), err)
	}
	return docs[0], nil
}

// readNFOAll is readNFO for a multi-episode file's .nfo, which holds one <episodedetails>
// block per episode one after the other: all of them, by their episode numbers (nil for
// no file). The blocks are not always written in that order: taken as written, a file
// whose .nfo held episode 2 before episode 1 was numbered 2, with no end, titled "B / A".
// A block with no number of its own goes after the numbered ones.
func readNFOAll(path string) ([]*nfoDoc, error) {
	b, err := readNFOFile(path)
	if b == nil || err != nil {
		return nil, err
	}
	docs, err := decodeNFO(b)
	if err != nil {
		return nil, fmt.Errorf("%s: %w", filepath.Base(path), err)
	}
	sortByEpisode(docs)
	return docs, nil
}

// sortByEpisode puts an .nfo's documents in their episode numbers' order, one with no
// number after the numbered ones.
func sortByEpisode(docs []*nfoDoc) {
	slices.SortStableFunc(docs, func(a, b *nfoDoc) int {
		x, xok := nfoNumber(a.Episode, nfoMaxEpisode)
		y, yok := nfoNumber(b.Episode, nfoMaxEpisode)
		switch {
		case xok && yok:
			return cmp.Compare(x, y)
		case xok:
			return -1
		case yok:
			return 1
		}
		return 0
	})
}

// nfoNames finds an .nfo under its name in any case ("Show.NFO", "TVSHOW.NFO", "Movie.Nfo",
// as artwork already was): each folder is listed once. Only the exact names were read.
type nfoNames map[string]map[string]string // folder -> lower-case name -> the name

// find is the path of the .nfo named as path names it, in any case: path itself when no
// such file is there (or the folder cannot be listed, which reading it will say).
func (n nfoNames) find(path string) string {
	dir, base := filepath.Dir(path), filepath.Base(path)
	names := n.of(dir)
	if real, ok := names[strings.ToLower(base)]; ok && real != base {
		if _, exact := names["\x00"+base]; !exact {
			return filepath.Join(dir, real)
		}
	}
	return path
}

// of lists dir's .nfo files once: lower-case name -> name, and every exact name under
// "\x00" + name (a name that is there as written wins over another case of it).
func (n nfoNames) of(dir string) map[string]string {
	names, ok := n[dir]
	if !ok {
		names = map[string]string{}
		if entries, err := os.ReadDir(dir); err == nil {
			for _, e := range entries {
				if name := e.Name(); !e.IsDir() && strings.EqualFold(filepath.Ext(name), ".nfo") {
					if _, taken := names[strings.ToLower(name)]; !taken {
						names[strings.ToLower(name)] = name
					}
					names["\x00"+name] = name
				}
			}
		}
		n[dir] = names
	}
	return names
}

// reEpisodeNFO is Kodi 22's .nfo of one episode of a multi-episode file,
// "<file>-S01E02.nfo": the part after the file's name.
var reEpisodeNFO = regexp.MustCompile(`(?i)^-S(\d{1,3})E(\d{1,4})\.nfo$`)

// readEpisodeNFOs reads Kodi 22's .nfo files of a multi-episode file (stem: its path
// without extension), one an episode, "<file>-S01E01.nfo", "<file>-S01E02.nfo" (Kodi
// writes them so since 2025, and its own .nfo no more): their documents, in the episodes'
// order, as readNFOAll gives a file's blocks. None when there are fewer than two.
func readEpisodeNFOs(names nfoNames, stem string) ([]*nfoDoc, error) {
	dir, base := filepath.Dir(stem), filepath.Base(stem)
	var docs []*nfoDoc
	for lower, name := range names.of(dir) {
		if strings.HasPrefix(lower, "\x00") || len(name) <= len(base) || !strings.EqualFold(name[:len(base)], base) || !reEpisodeNFO.MatchString(name[len(base):]) {
			continue
		}
		d, err := readNFOAll(filepath.Join(dir, name))
		if err != nil {
			return nil, err
		}
		if len(d) > 0 {
			docs = append(docs, d[0])
		}
	}
	if len(docs) < 2 {
		return nil, nil // one alone is no multi-episode file's (another file's name, longer)
	}
	sortByEpisode(docs)
	return docs, nil
}

// nfoRoots are the root elements an .nfo of a video is written in (Kodi's and Jellyfin's
// writers). Another element is no document: a release's .nfo is text, in which a stray
// "<b>Notes</b>" decoded as a document with nothing in it, and an .nfo made of nothing was
// "the metadata" of its film (its address's id lost).
var nfoRoots = map[string]bool{"movie": true, "tvshow": true, "episodedetails": true, "season": true, "musicvideo": true}

// decodeNFO reads the documents of an .nfo (its nfoRoots elements) in order. The ids its
// providers' addresses name outside them are kept (links): Kodi's URL line after the XML,
// or one before it (it was lost there), and a file that is only an address (Kodi's other
// form) is one document with only those. What follows anything that is not XML after
// them ends the reading. At least one, or an error.
func decodeNFO(b []byte) ([]*nfoDoc, error) {
	text := nfoText(b)
	dec := xml.NewDecoder(strings.NewReader(text))
	dec.Strict = false
	dec.AutoClose = xml.HTMLAutoClose
	dec.Entity = xml.HTMLEntity
	// The text is UTF-8 by now whatever its declaration says (nfoText): an .nfo that
	// declared ISO-8859-1 or windows-1252 was refused whole ("encoding declared but
	// Decoder.CharsetReader is nil"), as was one in UTF-16 ("invalid UTF-8").
	dec.CharsetReader = func(_ string, r io.Reader) (io.Reader, error) { return r, nil }
	var docs []*nfoDoc
	var outside strings.Builder // the text around the documents
	var end int64               // where the last element read ended
	var err error
	for err == nil {
		var tok xml.Token
		if tok, err = dec.Token(); err != nil {
			break
		}
		switch t := tok.(type) {
		case xml.CharData:
			outside.Write(t)
			outside.WriteByte('\n')
		case xml.StartElement:
			var doc nfoDoc
			if err = dec.DecodeElement(&doc, &t); err != nil {
				break
			}
			end = dec.InputOffset()
			if nfoRoots[strings.ToLower(doc.XMLName.Local)] {
				docs = append(docs, &doc)
			}
		}
	}
	if end > int64(len(text)) {
		end = int64(len(text))
	}
	// What could not be read as XML: the text from the end of the last element.
	if !errors.Is(err, io.EOF) {
		outside.WriteString(text[end:])
	}
	links := providerLinks(outside.String())
	if len(docs) == 0 {
		if len(links) == 0 {
			if err == nil || errors.Is(err, io.EOF) {
				err = errors.New("no .nfo document in it")
			}
			return nil, err
		}
		return []*nfoDoc{{links: links}}, nil
	}
	for _, d := range docs {
		d.links = links
	}
	return docs, nil
}

// nfoText is an .nfo's bytes as UTF-8 text: read as a lyrics file is (music.LyricsText:
// UTF-8, UTF-16 by its mark or its look, else Windows-1252, which ISO-8859-1 is a part
// of), or as they are when that finds no text in them.
func nfoText(b []byte) string {
	if t, ok := music.LyricsText(b); ok {
		return t
	}
	return string(b)
}

var (
	reIMDbLink   = regexp.MustCompile(`\btt\d{7,12}\b`)
	reTMDBLink   = regexp.MustCompile(`(?i)themoviedb\.org/(?:3/)?(movie|tv)/(\d+)`)
	reTVDBLink   = regexp.MustCompile(`(?i)thetvdb\.com/\S*?(?:[?&;]id=|/series/)(\d+)\b`)
	tmdbLinkKind = map[string]string{"movie": "tmdb:movie", "tv": "tmdb:tv"}
)

// providerLinks finds the ids in providers' addresses: IMDb's title id, TMDB's film or
// series (kept apart: which one counts depends on what the .nfo is of), TVDB's series.
func providerLinks(text string) map[string]string {
	out := map[string]string{}
	if m := reIMDbLink.FindString(text); m != "" {
		out["imdb"] = m
	}
	for _, m := range reTMDBLink.FindAllStringSubmatch(text, -1) {
		if k := tmdbLinkKind[strings.ToLower(m[1])]; out[k] == "" {
			out[k] = m[2]
		}
	}
	if m := reTVDBLink.FindStringSubmatch(text); m != nil {
		out["tvdb"] = m[1]
	}
	if len(out) == 0 {
		return nil
	}
	return out
}

// placement is where a special belongs in story order: airsbefore_season /
// airsbefore_episode / airsafter_season, or else Kodi's displayseason / displayepisode
// (an episode of 4096, Kodi's "after the season", or none means after the season).
// All nil when the .nfo places it nowhere.
func (d *nfoDoc) placement() (beforeSeason, beforeEp, afterSeason *int) {
	num := func(v string, most int) *int {
		if n, ok := nfoNumber(v, most); ok && n > 0 {
			return &n
		}
		return nil
	}
	beforeSeason, beforeEp, afterSeason = num(d.AirsBeforeSeason, nfoMaxSeason), num(d.AirsBeforeEpisode, nfoMaxEpisode), num(d.AirsAfterSeason, nfoMaxSeason)
	if beforeSeason != nil {
		return beforeSeason, beforeEp, nil // airsbefore wins: it is the more precise place
	}
	if afterSeason != nil {
		return nil, nil, afterSeason
	}
	if ds := num(d.DisplaySeason, nfoMaxSeason); ds != nil {
		if de := num(d.DisplayEpisode, nfoMaxEpisode); de != nil && *de < 4096 {
			return ds, de, nil
		}
		return nil, nil, ds
	}
	return nil, nil, nil
}

// locked reports <lockdata>true</lockdata>.
func (d *nfoDoc) locked() bool { return strings.EqualFold(strings.TrimSpace(d.LockData), "true") }

// ids collects the provider ids the .nfo names for an item of kind t: only those of their
// provider's shape (model.ProviderIDValid: a tool that knew no id leaves "0" or another
// provider's in its place, and such a one was saved, and saved again at every refresh).
// An address after the XML (links) counts last, and a TMDB or TVDB address only for what
// it names: a film's for a film, a series' for a series.
func (d *nfoDoc) ids(t model.ItemType) map[string]string {
	out := map[string]string{}
	for _, u := range d.UniqueIDs {
		k, v := strings.ToLower(strings.TrimSpace(u.Type)), strings.TrimSpace(u.Value)
		switch k {
		case "tmdb", "tvdb", "imdb", "anilist", "mal":
			if model.ProviderIDValid(k, v) {
				out[k] = v
			}
		}
	}
	put := func(k, v string) {
		if v = strings.TrimSpace(v); out[k] == "" && model.ProviderIDValid(k, v) {
			out[k] = v
		}
	}
	for k, v := range map[string]string{"tmdb": d.TMDBID, "tvdb": d.TVDBID, "imdb": d.IMDBID, "anilist": d.AniListID} {
		put(k, v)
	}
	put("imdb", d.IMDBIDAlt)
	put("imdb", d.ID)
	if t == model.TypeSeries {
		// A show's episode guide names it as surely as its ids do: an .nfo that named
		// the show only so (Kodi's older and newer forms, Jellyfin's own) had no ids, and
		// was taken for the whole of its metadata, with no lookup ever.
		// (A numeric <id> beside it is the same show's id at the guide's provider.)
		for k, v := range d.EpisodeGuide.ids() {
			put(k, v)
		}
	}
	put("imdb", d.links["imdb"])
	switch t {
	case model.TypeMovie:
		put("tmdb", d.links["tmdb:movie"])
	case model.TypeSeries:
		put("tmdb", d.links["tmdb:tv"])
		put("tvdb", d.links["tvdb"])
	}
	return out
}

// episodeGuide is an .nfo's <episodeguide>: its text, and the addresses of its <url>s.
type episodeGuide struct {
	Text string   `xml:",chardata"`
	URLs []string `xml:"url"`
}

// ids are the provider ids an episode guide names: the keys of Kodi 20's JSON object
// ({"tvdb": "81189", "tmdb": 1396, "imdb": "tt0903747"}), else the show its addresses are
// of (TVDB's series list, TMDB's series).
func (g episodeGuide) ids() map[string]string {
	out := map[string]string{}
	if text := strings.TrimSpace(g.Text); strings.HasPrefix(text, "{") {
		var obj map[string]any
		if json.Unmarshal([]byte(text), &obj) == nil {
			for k, v := range obj {
				k = strings.ToLower(strings.TrimSpace(k))
				if k != "tvdb" && k != "tmdb" && k != "imdb" {
					continue
				}
				switch v := v.(type) {
				case string:
					out[k] = strings.TrimSpace(v)
				case float64:
					if v > 0 && v == math.Trunc(v) && v < 1e15 {
						out[k] = strconv.FormatInt(int64(v), 10)
					}
				}
			}
		}
	}
	links := providerLinks(strings.Join(append(g.URLs, g.Text), "\n"))
	for k, v := range map[string]string{"tvdb": links["tvdb"], "tmdb": links["tmdb:tv"]} {
		if out[k] == "" && v != "" {
			out[k] = v
		}
	}
	return out
}

func (d *nfoDoc) meta() store.ItemMetadata {
	sortTitle := strings.TrimSpace(d.SortTitle) // "" clears one set before: the .nfo decides
	m := store.ItemMetadata{
		Title:          strings.TrimSpace(d.Title),
		SortTitle:      &sortTitle,
		Overview:       strings.TrimSpace(firstNonEmpty(d.Plot, d.Outline)),
		Tagline:        strings.TrimSpace(d.Tagline),
		OfficialRating: ageRating(d.MPAA),
		Premiered:      nfoDate(firstNonEmpty(d.Premiered, d.Aired)),
		Status:         strings.TrimSpace(d.Status),
	}
	// "Action / Comedy" in one <genre> is two genres (tools that write one tag).
	seen := map[string]bool{}
	for _, g := range d.Genres {
		for _, part := range strings.Split(g, "/") {
			if part = strings.TrimSpace(part); part != "" && !seen[strings.ToLower(part)] {
				seen[strings.ToLower(part)] = true
				m.Genres = append(m.Genres, part)
			}
		}
	}
	if len(d.Studios) > 0 {
		m.Studio = strings.TrimSpace(d.Studios[0])
	}
	if r, votes, ok := d.rating(); ok {
		m.CommunityRating, m.RatingCount = r, votes
	}
	y, _ := nfoNumber(d.Year, 9999)
	if y == 0 {
		y = dateYear(m.Premiered)
	}
	if raw := strings.TrimSpace(firstNonEmpty(d.Premiered, d.Aired)); y == 0 && len(raw) == 4 {
		y, _ = nfoNumber(raw, 9999) // a year alone where the date goes
		if y < 1000 {
			y = 0
		}
	}
	if y > 0 {
		m.Year = &y
	}
	return m
}

// ageRating is an .nfo's age rating as the badge shows it, as TMDB's are: "PG-13", "TV-14".
// Tools write more around it: Kodi's own scrapers "Rated PG-13" (their default prefix),
// others a country before it ("US:PG-13", "Germany: FSK-18", "DE-FSK-18") or a list of
// countries' ratings ("US:PG-13 / GB:12A", the US one taken, else the first). Each was
// shown in the badge as written. Anything else is kept as written ("FSK 16", "TV-MA").
func ageRating(s string) string {
	s = strings.TrimSpace(s)
	if strings.Contains(s, "/") {
		parts := strings.Split(s, "/")
		pick := ""
		for _, p := range parts {
			if p = strings.TrimSpace(p); p == "" {
				continue
			}
			if pick == "" {
				pick = p
			}
			if country, _, ok := strings.Cut(p, ":"); ok && usCountry[strings.ToLower(strings.TrimSpace(country))] {
				pick = p
				break
			}
		}
		s = pick
	}
	if len(s) > 5 && strings.EqualFold(s[:5], "rated") && (s[5] == ' ' || s[5] == ':') {
		if rest := strings.TrimSpace(strings.TrimLeft(s[5:], " :")); rest != "" {
			s = rest
		}
	}
	// A country before a colon (no rating holds one), or two letters and a dash before
	// a rating that is a word and a number ("DE-FSK-18"; never "TV-14", "PG-13", "TV-MA").
	if _, rest, ok := strings.Cut(s, ":"); ok && strings.TrimSpace(rest) != "" {
		s = strings.TrimSpace(rest)
	} else if m := reCountryDash.FindStringSubmatch(s); m != nil {
		s = m[1]
	}
	return s
}

var (
	usCountry     = map[string]bool{"us": true, "usa": true, "united states": true, "united states of america": true}
	reCountryDash = regexp.MustCompile(`^[A-Za-z]{2}-([A-Za-z]{2,}[- ]?\d.*)$`)
)

// The most people an .nfo names that are kept, and the longest name or part: an .nfo
// comes with whatever a download carries (Kodi's export of a long-running show lists a
// few hundred actors at most).
const (
	nfoMaxActors     = 200
	nfoMaxCrew       = 50 // directors, and writers
	nfoMaxPersonText = 256
)

// people are the cast and crew the .nfo names: its actors in their <order> (as written
// where it gives none), its directors, and its writers (<credits>, then <writer>), each
// once, within the bounds above. A name written "A / B" in one tag is two people, as tools
// that write one tag for all of them do.
func (d *nfoDoc) people() []store.ItemPerson {
	clip := func(v string) string {
		v = strings.Join(strings.Fields(v), " ") // no line breaks or runs of spaces
		if r := []rune(v); len(r) > nfoMaxPersonText {
			v = strings.TrimSpace(string(r[:nfoMaxPersonText]))
		}
		return v
	}
	type actor struct {
		name, role string
		order      int
		ordered    bool
	}
	var actors []actor
	seen := map[string]bool{}
	for _, a := range d.Actors {
		name, role := clip(a.Name), clip(a.Role)
		key := strings.ToLower(name) + "\x00" + strings.ToLower(role)
		if name == "" || seen[key] {
			continue
		}
		seen[key] = true
		o, ok := nfoNumber(a.Order, math.MaxInt32)
		actors = append(actors, actor{name, role, o, ok})
		if len(actors) == nfoMaxActors {
			break
		}
	}
	slices.SortStableFunc(actors, func(a, b actor) int {
		switch {
		case a.ordered && b.ordered:
			return cmp.Compare(a.order, b.order)
		case a.ordered:
			return -1
		case b.ordered:
			return 1
		}
		return 0
	})
	var out []store.ItemPerson
	for _, a := range actors {
		out = append(out, store.ItemPerson{Kind: "actor", Name: a.name, Role: a.role})
	}
	crew := func(kind string, lists ...[]string) {
		seen := map[string]bool{}
		n := 0
		for _, list := range lists {
			for _, v := range list {
				for _, name := range strings.Split(v, "/") {
					if name = clip(name); name == "" || seen[strings.ToLower(name)] || n == nfoMaxCrew {
						continue
					}
					seen[strings.ToLower(name)] = true
					out = append(out, store.ItemPerson{Kind: kind, Name: name})
					n++
				}
			}
		}
	}
	crew("director", d.Directors)
	crew("writer", d.Credits, d.Writers)
	return out
}

// rating is the .nfo's rating out of ten and how many votes it comes from (0: not said):
// Kodi 17's <ratings>, the one marked default first, as Kodi reads them, and only without
// one of those the single <rating> (with a decimal comma too, "7,5"), each brought to ten
// from its max. <rating> was read first: an .nfo that holds both (Radarr's writer gives
// TMDB's in <rating> and IMDb's, the default, in <ratings>) showed the one it did not mark,
// and with no count.
func (d *nfoDoc) rating() (float64, int, bool) {
	read := func(v string) (float64, bool) {
		r, err := strconv.ParseFloat(strings.Replace(strings.TrimSpace(v), ",", ".", 1), 64)
		return r, err == nil && r > 0 && !math.IsInf(r, 0)
	}
	outOfTen := func(value, scale string) (float64, bool) {
		r, ok := read(value)
		if !ok {
			return 0, false
		}
		if most, ok := read(scale); ok && most != 10 {
			r = r * 10 / most // it was taken out of ten (an 85 of 100 was no rating)
		}
		return r, r <= 10
	}
	for _, def := range []bool{true, false} {
		for _, rt := range d.Ratings {
			if strings.EqualFold(strings.TrimSpace(rt.Default), "true") != def {
				continue
			}
			if r, ok := outOfTen(rt.Value, rt.Max); ok {
				return r, nfoVotes(rt.Votes), true
			}
		}
	}
	if r, ok := outOfTen(d.Rating.Value, d.Rating.Max); ok {
		return r, nfoVotes(d.Votes), true
	}
	return 0, 0, false
}

// maxVotes is the most votes a rating is taken to come from (IMDb's most voted title has
// about three million): a larger count is no count.
const maxVotes = 1_000_000_000

// nfoVotes is an .nfo's <votes> as Kodi reads it, its digits alone ("12,345", "12.345"):
// 0 when it has none or more than maxVotes.
func nfoVotes(v string) int {
	n := 0
	for _, c := range v {
		if c < '0' || c > '9' {
			continue
		}
		n = n*10 + int(c-'0')
		if n > maxVotes {
			return 0
		}
	}
	return n
}

// nfoDate is an .nfo's date as YYYY-MM-DD: as tools write it, "2019-03-01" (with a time
// after it, or unpadded "2019-3-1"), "2019/03/01", the day first "01-03-2019" / "01.03.2019"
// (Kodi's other form), or the month first with slashes, "12/25/2019" (the US order, the day
// first when that is no date). "" for anything else: "12/25/2019" was kept as it was, and
// its year read as 12 was laid over the provider's.
func nfoDate(s string) string {
	s = strings.TrimSpace(s)
	day := func(y, m, d string) string {
		yi, _ := strconv.Atoi(y)
		mi, _ := strconv.Atoi(m)
		di, _ := strconv.Atoi(d)
		t := time.Date(yi, time.Month(mi), di, 0, 0, 0, 0, time.UTC)
		if yi < 1000 || mi < 1 || mi > 12 || di < 1 || t.Day() != di {
			return ""
		}
		return t.Format("2006-01-02")
	}
	if m := reNFODateYMD.FindStringSubmatch(s); m != nil {
		return day(m[1], m[2], m[3])
	}
	if m := reNFODateDMY.FindStringSubmatch(s); m != nil {
		if m[2] == "/" {
			if d := day(m[4], m[1], m[3]); d != "" {
				return d
			}
		}
		return day(m[4], m[3], m[1])
	}
	return ""
}

var (
	reNFODateYMD = regexp.MustCompile(`^(\d{4})[-/.](\d{1,2})[-/.](\d{1,2})(?:$|[ T])`)
	reNFODateDMY = regexp.MustCompile(`^(\d{1,2})([-/.])(\d{1,2})[-/.](\d{4})(?:$|[ T])`)
)

// imageExts are the picture files local artwork may be (Kodi and Jellyfin names).
var imageExts = []string{".jpg", ".jpeg", ".png", ".webp", ".tbn"}

// withExts expands base names ("poster") to every artwork extension.
func withExts(bases ...string) []string {
	out := make([]string, 0, len(bases)*len(imageExts))
	for _, b := range bases {
		for _, e := range imageExts {
			out = append(out, b+e)
		}
	}
	return out
}

// firstFile returns the first of names that exists in dir, as "file://<path>#<mtime>".
// Names are matched without regard to case ("Poster.JPG").
func firstFile(dir string, names ...string) string {
	entries, err := os.ReadDir(dir)
	if err != nil {
		return ""
	}
	have := map[string]string{}
	for _, e := range entries {
		if !e.IsDir() {
			have[strings.ToLower(e.Name())] = e.Name()
		}
	}
	for _, n := range names {
		real, ok := have[strings.ToLower(n)]
		if !ok {
			continue
		}
		p := filepath.Join(dir, real)
		if st, err := os.Stat(p); err == nil && !st.IsDir() && safefs.NoEscape(p) == nil {
			return "file://" + p + "#" + strconv.FormatInt(st.ModTime().Unix(), 10)
		}
	}
	return ""
}

// applyLocal reads an item's .nfo files and artwork before the provider lookup. handled
// means the item was filled from them (no provider lookup): an .nfo without provider
// ids, or one with <lockdata>true</lockdata>. An .nfo with ids has them saved on the item
// (and it.ProviderIDs) so the lookup uses them, and handled is false; overlayLocal then
// lays the .nfo's own fields, episode .nfo files and local artwork over what the lookup
// brought, as Jellyfin does.
func (s *Service) applyLocal(ctx context.Context, it *model.Item) (handled bool, err error) {
	handled, _, err = s.applyLocalAt(ctx, it)
	return handled, err
}

// applyLocalAt is applyLocal, with what lies beside the item's media (nil when it has no
// files).
func (s *Service) applyLocalAt(ctx context.Context, it *model.Item) (handled bool, loc *local, err error) {
	loc, err = s.localFor(ctx, it)
	if err != nil || loc == nil || loc.nfo == nil {
		return false, loc, err
	}
	nfo := loc.nfo
	if ids := nfo.ids(it.Type); len(ids) > 0 {
		if it.ProviderIDs == nil {
			it.ProviderIDs = map[string]string{}
		}
		changed := false
		for k, v := range ids {
			if it.ProviderIDs[k] != v {
				it.ProviderIDs[k] = v
				changed = true
			}
		}
		if changed {
			if err := s.store.ReplaceProviderIDs(ctx, it.ID, it.ProviderIDs); err != nil {
				return false, loc, err
			}
			slog.Info("metadata: ids from .nfo", "item", it.Title, "ids", ids)
		}
		if !nfo.locked() {
			return false, loc, nil
		}
	}

	// No ids (or locked): the .nfo and the files around it are the metadata.
	m := nfo.meta()
	if m.Title == "" {
		m.Title = it.Title
	}
	// Marks the title as described by its .nfo (Library settings lists it as matched).
	m.ProviderIDs = map[string]string{"nfo": "1"}
	if err := s.store.UpdateItemMetadata(ctx, it.ID, m); err != nil {
		return true, loc, err
	}
	if err := s.store.ReplaceItemPeople(ctx, it.ID, nfo.people()); err != nil {
		return true, loc, err
	}
	n, err := s.localRest(ctx, it, loc)
	if err != nil {
		return true, loc, err
	}
	slog.Info("metadata: from .nfo", "item", it.Title, "title", m.Title, "episodes", n)
	return true, loc, nil
}

// overlayLocal runs after the provider lookup for an item applyLocal did not handle: the
// fields its .nfo sets win over the provider's (an empty field leaves the provider's),
// season names from tvshow.nfo, every episode's .nfo, and artwork next to the media wins
// over fetched art (art picked by hand stays). Nothing is read when there is nothing
// local.
func (s *Service) overlayLocal(ctx context.Context, it *model.Item) {
	loc, err := s.localFor(ctx, it)
	if err != nil {
		slog.Warn("metadata: local files", "item", it.Title, "err", err)
		return
	}
	if loc == nil {
		return
	}
	if loc.nfo != nil {
		m := nfoOverlay(loc.nfo.meta())
		if err := s.store.UpdateItemMetadata(ctx, it.ID, m); err != nil {
			slog.Warn("metadata: .nfo fields", "item", it.Title, "err", err)
		}
	}
	// The people the .nfo names (none without one: an .nfo taken away takes them along).
	var people []store.ItemPerson
	if loc.nfo != nil {
		people = loc.nfo.people()
	}
	if err := s.store.ReplaceItemPeople(ctx, it.ID, people); err != nil {
		slog.Warn("metadata: .nfo people", "item", it.Title, "err", err)
	}
	if n, err := s.localRest(ctx, it, loc); err != nil {
		slog.Warn("metadata: local files", "item", it.Title, "err", err)
	} else if n > 0 {
		slog.Info("metadata: episode .nfo files", "item", it.Title, "episodes", n)
	}
}

// nfoOverlay keeps only what an .nfo with ids should lay over a provider's data: its
// genres and studio only when it names some (an empty list would not clear anything
// anyway), its title only when set. ItemMetadata's update already skips empty fields.
func nfoOverlay(m store.ItemMetadata) store.ItemMetadata {
	m.ProviderIDs = nil
	return m
}

// local is what sits next to an item's media: its folder, its first file's stem, and its
// top .nfo (movie.nfo / <file>.nfo, or tvshow.nfo).
type local struct {
	dir, stem string
	paths     []store.ItemPath
	nfo       *nfoDoc
	names     nfoNames // the .nfo files of the folders looked into
	// shared: a movie in a folder of several films (a collection). The folder's own files
	// (movie.nfo, poster.jpg, fanart.jpg) are then not this film's: only its <file>.nfo
	// and <file>-poster are. They used to be read for every film in the folder, giving
	// each one the folder's provider ids, title and artwork.
	shared bool
}

func (s *Service) localFor(ctx context.Context, it *model.Item) (*local, error) {
	paths, err := s.store.PathsUnder(ctx, it.ID)
	if err != nil || len(paths) == 0 {
		return nil, err
	}
	loc := &local{paths: paths, names: nfoNames{}}
	if it.Type == model.TypeMovie {
		// The film's folder: the file's, or the one above a part's folder ("CD1").
		fileDir := filepath.Dir(paths[0].Path)
		loc.dir = fileDir
		if root := s.libraryRoot(ctx, it.LibraryID); root != "" {
			loc.dir = library.FilmFolderOf(root, paths[0].Path)
		}
		loc.stem = strings.TrimSuffix(filepath.Base(paths[0].Path), filepath.Ext(paths[0].Path))
		one, ferr := library.FolderHoldsOneFilm(loc.dir)
		loc.shared = ferr != nil || !one
		if loc.nfo, err = readNFO(loc.names.find(filepath.Join(fileDir, loc.stem+".nfo"))); err == nil && loc.nfo == nil && !loc.shared {
			loc.nfo, err = readNFO(loc.names.find(filepath.Join(loc.dir, "movie.nfo")))
		}
	} else {
		loc.dir = s.showDir(ctx, it, paths[0].Path)
		if loc.dir == "" {
			return nil, nil
		}
		loc.nfo, err = readNFO(loc.names.find(filepath.Join(loc.dir, "tvshow.nfo")))
	}
	if errors.Is(err, errNFOUnreadable) {
		return nil, err // the title waits until it can be read (process)
	}
	if err != nil {
		slog.Warn("metadata: unreadable .nfo", "item", it.Title, "err", err)
		loc.nfo = nil
	}
	return loc, nil
}

// filesAway reports whether none of a title's recorded files can be seen: its drive is not
// there (an empty stand-in in its place, a drive mounted inside the library and away), or
// they cannot be looked at. Nothing next to them can be read then, and "no .nfo" would be
// a guess: a title described by its .nfo was looked up online by its name, renamed, and
// kept another show's id and episodes after the drive was back. A title with no files
// recorded is not away.
func (s *Service) filesAway(ctx context.Context, it *model.Item) (bool, error) {
	paths, err := s.store.PathsUnder(ctx, it.ID)
	if err != nil || len(paths) == 0 {
		return false, err
	}
	for _, p := range paths {
		if _, err := os.Stat(p.Path); err == nil {
			return false, nil
		}
	}
	return true, nil
}

// localRest applies everything local but the top .nfo's fields: artwork, and for a
// series the season names, every episode's .nfo and thumb, and season posters. Returns
// how many episode .nfo files were read.
func (s *Service) localRest(ctx context.Context, it *model.Item, loc *local) (int, error) {
	s.localArtwork(ctx, it, loc)
	if it.Type != model.TypeSeries {
		return 0, nil
	}
	if loc.nfo != nil {
		for _, ns := range loc.nfo.NamedSeasons {
			num, ok := nfoNumber(ns.Number, nfoMaxSeason)
			title := strings.TrimSpace(ns.Value)
			if !ok || title == "" {
				continue
			}
			if se := s.seasonByNumber(ctx, it, num, ""); se != nil && se.Title != title {
				if err := s.store.UpdateItemMetadata(ctx, se.ID, store.ItemMetadata{Title: title}); err != nil {
					slog.Warn("metadata: season name from .nfo", "series", it.Title, "season", num, "err", err)
				}
			}
		}
	}
	n := 0
	seasons := map[string]*model.Item{} // season folder -> its season item (from season.nfo)
	moved := false
	for _, p := range loc.paths {
		stem := strings.TrimSuffix(p.Path, filepath.Ext(p.Path))
		docs, err := readNFOAll(loc.names.find(stem + ".nfo"))
		if err == nil && len(docs) == 0 {
			docs, err = readEpisodeNFOs(loc.names, stem)
		}
		if err != nil {
			slog.Warn("metadata: unreadable episode .nfo", "path", p.Path, "err", err)
			continue
		}
		var index, end *int // the .nfo's <episode> (and the last one a multi-episode file holds)
		var seasonNum *int  // the .nfo's <season>
		if len(docs) > 0 {
			ep := docs[0]
			if v, ok := nfoNumber(ep.Episode, nfoMaxEpisode); ok && v > 0 {
				index = &v
			}
			if v, ok := nfoNumber(ep.Season, nfoMaxSeason); ok {
				seasonNum = &v
			}
			last := strings.TrimSpace(ep.EpisodeNumberEnd)
			if len(docs) > 1 {
				last = strings.TrimSpace(docs[len(docs)-1].Episode)
			}
			// As far as one file can hold (library.MaxEpisodeRange: an .nfo that said an
			// episode ran to episode 2019 hid every placeholder between).
			if v, ok := nfoNumber(last, nfoMaxEpisode); ok && index != nil && v > *index && v-*index <= library.MaxEpisodeRange {
				end = &v
			}
			em := ep.meta()
			em.Year = nil
			if len(docs) > 1 { // "Title A / Title B", as Jellyfin shows a multi-episode file
				var titles []string
				for _, d := range docs {
					if t := strings.TrimSpace(d.Title); t != "" {
						titles = append(titles, t)
					}
				}
				em.Title = strings.Join(titles, " / ")
			}
			if err := s.store.UpdateItemMetadata(ctx, p.ItemID, em); err != nil {
				return n, err
			}
			if ids := ep.ids(model.TypeEpisode); len(ids) > 0 {
				if err := s.store.SetProviderIDs(ctx, p.ItemID, ids); err != nil {
					return n, err
				}
			}
			// A special's place in story order (next-up plays it there). Only season 0
			// has one; the .nfo decides, so one it no longer names is cleared.
			bs, be, as := ep.placement()
			if seasonNum == nil || *seasonNum != 0 {
				bs, be, as = nil, nil, nil
			}
			if err := s.store.SetSpecialPlacement(ctx, p.ItemID, bs, be, as); err != nil {
				return n, err
			}
			n++
		}
		base := filepath.Base(stem)
		if src := firstFile(filepath.Dir(p.Path), append(withExts(base+"-thumb"), withExts(base)...)...); src != "" {
			s.fetchImage(ctx, p.ItemID, "thumb", src)
		}
		// Where the episode belongs: a season.nfo in its folder places it in that season,
		// whatever the folder is called ("[One Pace][1-7] Romance Dawn" is season 1);
		// otherwise the .nfo's own <season>.
		epDir := filepath.Dir(p.Path)
		season, seen := seasons[epDir]
		if !seen {
			season = s.localSeason(ctx, it, epDir, loc.names)
			seasons[epDir] = season
			if season != nil {
				moved = true
			}
		}
		if season == nil && seasonNum != nil {
			season = s.seasonByNumber(ctx, it, *seasonNum, "")
			moved = true
		}
		if season != nil || index != nil {
			if err := s.placeInSeason(ctx, p.ItemID, season, index, end); err != nil {
				slog.Warn("metadata: placing episode in its season", "path", p.Path, "err", err)
			}
		}
	}
	if moved {
		if dropped, err := s.store.PruneOrphans(ctx); err == nil && dropped > 0 {
			slog.Info("metadata: empty seasons removed", "series", it.Title, "count", dropped)
		}
	}
	s.localSeasonPosters(ctx, it, loc)
	return n, nil
}

// localArtwork picks up artwork next to the media under the names Kodi and Jellyfin
// use, in any case and as .jpg, .jpeg, .png, .webp or .tbn. It wins over fetched art;
// art picked by hand (locked) stays. A film's poster may be named as its file, "Film
// (2010).jpg" (Plex's first form, and the only one a film loose among others has; Jellyfin's
// Primary; Kodi's "Film (2010).tbn"): it was not read, and such a film had no poster.
func (s *Service) localArtwork(ctx context.Context, it *model.Item, loc *local) {
	poster := []string{"poster", "folder", "cover", "default"}
	if it.Type == model.TypeMovie {
		poster = append([]string{loc.stem + "-poster", loc.stem}, append(poster, "movie")...)
	} else {
		poster = append(poster, "show")
	}
	backdrop := []string{"fanart", "backdrop", "background", "art", "fanart1", "backdrop1"}
	logo := []string{"clearlogo", "logo"}
	// Kodi's keyart: a poster with no words on it, the vertical banner ("hero").
	hero := []string{"keyart"}
	if it.Type == model.TypeMovie && loc.shared {
		// A film in a collection folder: only the artwork named after its own file.
		poster, backdrop, logo, hero = []string{loc.stem + "-poster", loc.stem}, nil, nil, nil
	}
	if it.Type == model.TypeMovie {
		backdrop = append([]string{loc.stem + "-fanart", loc.stem + "-backdrop"}, backdrop...)
		logo = append([]string{loc.stem + "-clearlogo", loc.stem + "-logo"}, logo...)
		hero = append([]string{loc.stem + "-keyart"}, hero...)
	}
	for typ, bases := range map[string][]string{"poster": poster, "backdrop": backdrop, "logo": logo, "hero": hero} {
		src := firstFile(loc.dir, withExts(bases...)...)
		if typ == "poster" {
			src = posterOf(loc.dir, bases...)
		}
		if src != "" {
			s.fetchImage(ctx, it.ID, typ, src)
		}
	}
}

// localFirst is what one lookup knows of the pictures beside the media, so that a
// provider's picture is not downloaded over one of them only to be replaced by it again a
// moment later (Jellyfin downloads a provider's picture only for an item that has none of
// that kind). Each refresh did: the provider's picture was saved over the local one and
// served for a moment, the resized copies were dropped, then the local file was read back
// over it, with a new picture tag each time, so every client fetched it again.
//
// While a lookup runs (withLocalFirst), a provider's picture for an item whose picture of
// that kind is a file beside the media is held back (fetchImages); the pictures beside
// the media laid in that lookup are noted. When the lookup has laid them (after
// overlayLocal), a held picture whose item's picture is not one laid then (its file gone,
// or no longer named as that item's) is downloaded after all (releaseHeld): the end is the
// same as before, without the round trip.
type localFirst struct {
	mu     sync.Mutex
	held   map[imageKey][]string        // provider pictures held back
	offers map[imageKey]map[string]bool // the pictures beside the media laid in this lookup
}

type imageKey struct{ item, typ string }

type localFirstKey struct{}

// withLocalFirst is ctx for one lookup that holds a provider's picture back where one
// beside the media is in use.
func withLocalFirst(ctx context.Context) (context.Context, *localFirst) {
	lf := &localFirst{held: map[imageKey][]string{}, offers: map[imageKey]map[string]bool{}}
	return context.WithValue(ctx, localFirstKey{}, lf), lf
}

func localFirstOf(ctx context.Context) *localFirst {
	lf, _ := ctx.Value(localFirstKey{}).(*localFirst)
	return lf
}

// offer notes a picture beside the media laid for an item.
func (lf *localFirst) offer(k imageKey, src string) {
	lf.mu.Lock()
	defer lf.mu.Unlock()
	if lf.offers[k] == nil {
		lf.offers[k] = map[string]bool{}
	}
	lf.offers[k][src] = true
}

// hold keeps a provider's pictures for an item back, the last asked for.
func (lf *localFirst) hold(k imageKey, srcs []string) {
	lf.mu.Lock()
	defer lf.mu.Unlock()
	lf.held[k] = srcs
}

// releaseHeld downloads the provider's pictures held back in a lookup whose item has no
// picture beside the media laid in it after all. ctx is the lookup's own (without
// withLocalFirst).
func (s *Service) releaseHeld(ctx context.Context, lf *localFirst) {
	type heldOne struct {
		srcs   []string
		offers map[string]bool
	}
	lf.mu.Lock()
	held := make(map[imageKey]heldOne, len(lf.held))
	for k, v := range lf.held {
		held[k] = heldOne{v, lf.offers[k]}
	}
	lf.mu.Unlock()
	for k, h := range held {
		img, err := s.store.GetItemImage(ctx, k.item, k.typ)
		if err != nil {
			continue
		}
		if img != nil && h.offers[img.SourceURL] {
			continue // the picture beside the media stands
		}
		if it, err := s.store.GetItem(ctx, k.item); err != nil || it == nil {
			continue // gone in the lookup (a season emptied by the .nfo files' places)
		}
		s.fetchImages(ctx, k.item, k.typ, h.srcs, false)
	}
}

// posterOf is the first of bases' pictures in dir that is a poster (firstFile): a
// folder.jpg is one only when it is shaped as one, narrower than 4:5 (Kodi's rule); a wide
// one (a banner, a still from the film) is passed over for the next name, and with none
// the provider's poster stays. It was taken as the poster whatever its shape.
func posterOf(dir string, bases ...string) string {
	for _, b := range bases {
		src := firstFile(dir, withExts(b)...)
		if src == "" || strings.EqualFold(b, "folder") && !posterShaped(src) {
			continue
		}
		return src
	}
	return ""
}

// posterShaped reports whether the picture at src (firstFile's "file://<path>#<time>") is
// narrower than 4:5, from its header alone; true when it cannot be told (reading it whole
// later will say what it is).
func posterShaped(src string) bool {
	path := strings.TrimPrefix(src, "file://")
	if i := strings.LastIndex(path, "#"); i > 0 {
		path = path[:i]
	}
	f, _, err := safefs.OpenRegular(path)
	if err != nil {
		return true
	}
	defer f.Close()
	cfg, _, err := image.DecodeConfig(io.LimitReader(f, maxLocalArt))
	if err != nil || cfg.Width <= 0 || cfg.Height <= 0 {
		return true
	}
	return cfg.Width*5 < cfg.Height*4
}

// localFileExt are the sidecar files that feed local metadata.
var localFileExt = map[string]bool{".nfo": true, ".jpg": true, ".jpeg": true, ".png": true, ".webp": true, ".tbn": true}

// localChangedSince reports whether any .nfo or image next to the item's media (the show
// or movie folder, its season folders, beside each file) changed after t.
func (s *Service) localChangedSince(ctx context.Context, it *model.Item, t time.Time) bool {
	paths, err := s.store.PathsUnder(ctx, it.ID)
	if err != nil || len(paths) == 0 {
		return false
	}
	dirs := map[string]bool{}
	for _, p := range paths {
		dirs[filepath.Dir(p.Path)] = true
	}
	if it.Type == model.TypeSeries {
		if d := s.showDir(ctx, it, paths[0].Path); d != "" {
			dirs[d] = true
		}
	}
	for d := range dirs {
		entries, err := os.ReadDir(d)
		if err != nil {
			continue
		}
		for _, e := range entries {
			if e.IsDir() || !localFileExt[strings.ToLower(filepath.Ext(e.Name()))] {
				continue
			}
			if info, err := e.Info(); err == nil && info.ModTime().After(t) {
				return true
			}
		}
	}
	return false
}

// libraryRoot is the folder of the library id ("" when there is none).
func (s *Service) libraryRoot(ctx context.Context, id int64) string {
	libs, err := s.store.ListLibraries(ctx)
	if err != nil {
		return ""
	}
	for _, l := range libs {
		if l.ID == id {
			return l.Root
		}
	}
	return ""
}

// showDir is the series folder: the first path component under the library root.
func (s *Service) showDir(ctx context.Context, it *model.Item, file string) string {
	libs, err := s.store.ListLibraries(ctx)
	if err != nil {
		return ""
	}
	for _, l := range libs {
		if l.ID != it.LibraryID {
			continue
		}
		rel, err := filepath.Rel(l.Root, file)
		if err != nil || strings.HasPrefix(rel, "..") {
			return ""
		}
		parts := strings.Split(filepath.ToSlash(rel), "/")
		if len(parts) < 2 {
			return "" // a loose file in the root: no show folder to read
		}
		return filepath.Join(l.Root, filepath.Join(parts[:library.SeriesFolderIndex(parts)+1]...))
	}
	return ""
}

// localSeason reads <dir>/season.nfo and returns the series' season item for its
// <seasonnumber>, created (titled from the .nfo, "Romance Dawn") or retitled as needed,
// with the folder's poster. Nil when the folder has no usable season.nfo.
func (s *Service) localSeason(ctx context.Context, series *model.Item, dir string, names nfoNames) *model.Item {
	doc, err := readNFO(names.find(filepath.Join(dir, "season.nfo")))
	if err != nil || doc == nil {
		return nil
	}
	num, ok := nfoNumber(doc.SeasonNumber, nfoMaxSeason)
	if !ok {
		return nil
	}
	title := strings.TrimSpace(doc.Title)
	season := s.seasonByNumber(ctx, series, num, title)
	if season == nil {
		return nil
	}
	if (title != "" && season.Title != title) || (doc.Plot != "" && season.Overview != doc.Plot) {
		if title == "" {
			title = season.Title
		}
		if err := s.store.UpdateItemMetadata(ctx, season.ID, store.ItemMetadata{Title: title, Overview: doc.Plot, ProviderIDs: map[string]string{"nfo": "1"}}); err == nil {
			season.Title = title
		}
	}
	if src := posterOf(dir, "poster", "folder"); src != "" {
		s.fetchImage(ctx, season.ID, "poster", src)
	}
	return season
}

// seasonByNumber is the series' season item for num, created when missing (titled title,
// or "Season N" / "Specials"). Its GUID is the one the scanner gives the same season.
func (s *Service) seasonByNumber(ctx context.Context, series *model.Item, num int, title string) *model.Item {
	guid := fmt.Sprintf("%s:season:%d", series.GUID, num)
	season, err := s.store.GetItemByGUID(ctx, guid)
	if err != nil {
		return nil
	}
	if season != nil {
		return season
	}
	if title == "" {
		title = fmt.Sprintf("Season %d", num)
		if num == 0 {
			title = "Specials"
		}
	}
	season = &model.Item{ID: newID(), GUID: guid, LibraryID: series.LibraryID, Type: model.TypeSeason, ParentID: &series.ID, Title: title, IndexAired: &num}
	if err := s.store.UpsertItem(ctx, season); err != nil {
		slog.Warn("metadata: creating a season from .nfo files", "series", series.Title, "season", num, "err", err)
		return nil
	}
	return season
}

// placeInSeason moves an episode under season when it sits elsewhere (season nil: it
// stays where it is) and gives it the episode number index (and end, the last episode a
// multi-episode file holds) when set.
func (s *Service) placeInSeason(ctx context.Context, episodeID string, season *model.Item, index, end *int) error {
	ep, err := s.store.GetItem(ctx, episodeID)
	if err != nil || ep == nil {
		return err
	}
	inSeason := season == nil || (ep.ParentID != nil && *ep.ParentID == season.ID && ep.SeasonAired != nil && season.IndexAired != nil && *ep.SeasonAired == *season.IndexAired)
	indexed := index == nil || (ep.IndexAired != nil && *ep.IndexAired == *index)
	ended := end == nil || (ep.IndexAiredEnd != nil && *ep.IndexAiredEnd == *end)
	if inSeason && indexed && ended {
		return nil
	}
	if season != nil {
		ep.ParentID = &season.ID
		ep.SeasonAired = season.IndexAired
	}
	if index != nil {
		ep.IndexAired = index
	}
	if end != nil {
		ep.IndexAiredEnd = end
	}
	return s.store.UpsertItem(ctx, ep)
}

// localSeasonPosters picks up season posters: "seasonNN-poster" (or
// "season-specials-poster") in the show folder, a poster inside the season's own folder
// ("Season NN", "Season N", "Specials"; then the one folder that holds its episodes,
// whatever it is called), and "season-all-poster" for any season without one of its own.
func (s *Service) localSeasonPosters(ctx context.Context, series *model.Item, loc *local) {
	dir := loc.dir
	seasons, err := s.store.Children(ctx, series.ID, model.TypeSeason)
	if err != nil {
		return
	}
	own := s.seasonFolders(ctx, dir, seasons, loc.paths)
	all := firstFile(dir, withExts("season-all-poster")...)
	for _, se := range seasons {
		if se.IndexAired == nil {
			continue
		}
		n := *se.IndexAired
		names := []string{fmt.Sprintf("season%02d-poster", n), fmt.Sprintf("season%d-poster", n)}
		folders := []string{fmt.Sprintf("Season %02d", n), fmt.Sprintf("Season %d", n)}
		if n == 0 {
			names = append([]string{"season-specials-poster"}, names...)
			folders = append(folders, "Specials")
		}
		src := firstFile(dir, withExts(names...)...)
		for _, f := range folders {
			if src == "" {
				src = posterOf(filepath.Join(dir, f), "poster", "folder", "cover")
			}
		}
		// The folder its episodes are in, by Jellyfin's names (any folder) and Plex's
		// ("Season01.jpg"; "season-specials-poster" in the specials' folder). Only those
		// three folder names were looked into: "S01", "season 2", "Season 03 (2015)" or a
		// Plex "Season01.jpg" gave the season no poster.
		if f := own[se.ID]; src == "" && f != "" {
			bases := []string{"poster", "folder", "cover", "default", fmt.Sprintf("season%02d", n), fmt.Sprintf("season%d", n)}
			if n == 0 {
				bases = append(bases, "season-specials-poster")
			}
			src = posterOf(f, bases...)
		}
		if src == "" {
			src = all
		}
		if src != "" {
			s.fetchImage(ctx, se.ID, "poster", src)
		}
	}
}

// seasonFolders is each season's own folder (season id -> folder): the one folder under the
// show folder that holds its episodes, when it holds no other season's. A season whose
// episodes lie in more than one folder, or in the show folder itself, has none: which of
// them would be its picture is anybody's guess (and the show folder's poster is the
// show's).
func (s *Service) seasonFolders(ctx context.Context, showDir string, seasons []model.Item, paths []store.ItemPath) map[string]string {
	seasonOf := map[string]string{} // episode id -> season id
	for _, se := range seasons {
		eps, err := s.store.Children(ctx, se.ID, model.TypeEpisode)
		if err != nil {
			return nil
		}
		for _, e := range eps {
			seasonOf[e.ID] = se.ID
		}
	}
	folders := map[string]map[string]bool{} // season id -> its episodes' folders
	holds := map[string]map[string]bool{}   // folder -> the seasons it holds
	for _, p := range paths {
		se, ok := seasonOf[p.ItemID]
		if !ok {
			continue // an extra, or not an episode of any season
		}
		f := filepath.Dir(p.Path)
		if folders[se] == nil {
			folders[se] = map[string]bool{}
		}
		folders[se][f] = true
		if holds[f] == nil {
			holds[f] = map[string]bool{}
		}
		holds[f][se] = true
	}
	out := map[string]string{}
	for se, fs := range folders {
		if len(fs) != 1 {
			continue
		}
		for f := range fs {
			rel, err := filepath.Rel(showDir, f)
			below := err == nil && rel != "." && rel != ".." && !strings.HasPrefix(rel, ".."+string(filepath.Separator))
			if below && len(holds[f]) == 1 {
				out[se] = f
			}
		}
	}
	return out
}
