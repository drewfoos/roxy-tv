package musicsource

import (
	"encoding/json"
	"math"
	"strconv"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"
)

// What a source's answers are made of, and how each is held to what it may be before
// anything else sees it (clean). Lenient where two spellings are likely (an artist as a
// name or as {name, ref}; a number as a number or as digits in a string), strict about
// what goes on to be used: a ref that is not a ref drops its item.

// About is what a source says of itself.
type About struct {
	Name     string `json:"name"`
	Version  string `json:"version"`
	Protocol int    `json:"protocol"`
	Can      Can    `json:"can"`
	// Limits: what the source says it will not do (all optional).
	Limits Limits `json:"limits"`
}

// Limits are a source's own limits, where it states them.
type Limits struct {
	// Seconds: the longest song it fetches (0: it does not say). A longer one asked for
	// fails as "too_long", so Roxy does not suggest it.
	Seconds Number `json:"seconds"`
}

// UnmarshalJSON reads {"seconds": n}; anything else is no limit, and the rest of the
// answer is still read.
func (l *Limits) UnmarshalJSON(b []byte) error {
	var in struct {
		Seconds Number `json:"seconds"`
	}
	_ = json.Unmarshal(b, &in)
	*l = Limits{Seconds: in.Seconds}
	return nil
}

func (a *About) clean() {
	a.Name, a.Version = Text(a.Name), Text(a.Version)
	if len(a.Name) > 60 {
		a.Name = cutText(a.Name, 60)
	}
	if len(a.Version) > 40 {
		a.Version = cutText(a.Version, 40)
	}
}

// Can names what a source can do: "similar", "resolve", "search", "artist", "album",
// "art", "fetch" (and what a later version may add). Read from a list of names or from
// an object of switches.
type Can map[string]bool

// canWords are the things a client asks about; a source's other words are not kept.
var canWords = map[string]bool{"similar": true, "resolve": true, "search": true, "artist": true, "album": true, "art": true, "fetch": true, "new": true, "listen": true, "better": true}

func (c *Can) UnmarshalJSON(b []byte) error {
	out := Can{}
	var list []string
	var switches map[string]bool
	switch {
	case json.Unmarshal(b, &list) == nil:
		for _, w := range list {
			if canWords[w] {
				out[w] = true
			}
		}
	case json.Unmarshal(b, &switches) == nil:
		for w, on := range switches {
			if on && canWords[w] {
				out[w] = true
			}
		}
	}
	*c = out
	return nil
}

// Does reports whether the source said it can do that.
func (a *About) Does(what string) bool { return a != nil && a.Can[what] }

// Named is something with a name and, where the source has a page for it, a ref.
type Named struct {
	Name string `json:"name"`
	Ref  string `json:"ref,omitempty"`
}

// UnmarshalJSON reads {"name", "ref"} or a plain name.
func (n *Named) UnmarshalJSON(b []byte) error {
	var plain string
	if json.Unmarshal(b, &plain) == nil {
		*n = Named{Name: plain}
		return nil
	}
	var full struct {
		Name string `json:"name"`
		Ref  string `json:"ref"`
	}
	_ = json.Unmarshal(b, &full) // (anything else: an artist without a name, dropped by clean)
	*n = Named{Name: full.Name, Ref: full.Ref}
	return nil
}

// NamedList is a list of artists, read from a list (of names or of {name, ref}) or from
// one of either standing alone.
type NamedList []Named

func (l *NamedList) UnmarshalJSON(b []byte) error {
	var list []Named
	if json.Unmarshal(b, &list) == nil {
		*l = list
		return nil
	}
	var one Named
	_ = one.UnmarshalJSON(b)
	*l = nil
	if one.Name != "" {
		*l = NamedList{one}
	}
	return nil
}

// AlbumOf is the album a song is on.
type AlbumOf struct {
	Title string `json:"title"`
	Ref   string `json:"ref,omitempty"`
}

// UnmarshalJSON reads {"title", "ref"} or a plain title.
func (a *AlbumOf) UnmarshalJSON(b []byte) error {
	var plain string
	if json.Unmarshal(b, &plain) == nil {
		*a = AlbumOf{Title: plain}
		return nil
	}
	var full struct {
		Title string `json:"title"`
		Ref   string `json:"ref"`
	}
	_ = json.Unmarshal(b, &full)
	*a = AlbumOf{Title: full.Title, Ref: full.Ref}
	return nil
}

// Number is a whole number read from a number or from digits in a string; anything else
// (and anything that is not a whole number of a sane size) is 0.
type Number int

func (n *Number) UnmarshalJSON(b []byte) error {
	*n = 0
	s := strings.Trim(strings.TrimSpace(string(b)), `"`)
	f, err := strconv.ParseFloat(s, 64)
	if err != nil || math.IsNaN(f) || math.IsInf(f, 0) || f < 0 || f > 1e9 {
		return nil
	}
	*n = Number(f)
	return nil
}

// Song is a song a source knows.
type Song struct {
	Ref     string    `json:"ref"`
	Title   string    `json:"title"`
	Artists NamedList `json:"artists"`
	Album   *AlbumOf  `json:"album,omitempty"`
	Seconds Number    `json:"seconds,omitempty"`
	Year    Number    `json:"year,omitempty"`
	Art     string    `json:"art,omitempty"` // a key for Picture
}

// clean holds a song to what it may be, and says whether it is one (a ref and a title).
func (s *Song) clean() bool {
	s.Title = Text(s.Title)
	if !ValidRef(s.Ref) || s.Title == "" {
		return false
	}
	s.Artists = cleanNamed(s.Artists)
	if s.Album != nil {
		s.Album.Title = Text(s.Album.Title)
		if !ValidRef(s.Album.Ref) {
			s.Album.Ref = ""
		}
		if s.Album.Title == "" {
			s.Album = nil
		}
	}
	if s.Seconds > 86400 {
		s.Seconds = 0
	}
	if s.Year < 1000 || s.Year > 9999 {
		s.Year = 0
	}
	if !ValidRef(s.Art) {
		s.Art = ""
	}
	return true
}

// ArtistNames are the names of the artists a song credits.
func (s *Song) ArtistNames() []string {
	out := make([]string, 0, len(s.Artists))
	for _, a := range s.Artists {
		out = append(out, a.Name)
	}
	return out
}

func cleanNamed(in NamedList) NamedList {
	out := make(NamedList, 0, min(len(in), 20))
	for _, a := range in {
		if len(out) == 20 { // nobody credits more; a song with a thousand "artists" is not kept so
			break
		}
		a.Name = Text(a.Name)
		if a.Name == "" {
			continue
		}
		if !ValidRef(a.Ref) {
			a.Ref = ""
		}
		out = append(out, a)
	}
	return out
}

func cleanSongs(in []Song) []Song {
	out := make([]Song, 0, min(len(in), MaxList))
	for i := range in {
		if len(out) == MaxList {
			break
		}
		if in[i].clean() {
			out = append(out, in[i])
		}
	}
	return out
}

// Album is an album, a single or an EP a source knows.
type Album struct {
	Ref     string    `json:"ref"`
	Title   string    `json:"title"`
	Artists NamedList `json:"artists"`
	Year    Number    `json:"year,omitempty"`
	Kind    string    `json:"kind,omitempty"` // "album", "single" or "ep"
	Songs   Number    `json:"songs,omitempty"`
	Art     string    `json:"art,omitempty"`
}

func (a *Album) clean() bool {
	a.Title = Text(a.Title)
	if !ValidRef(a.Ref) || a.Title == "" {
		return false
	}
	a.Artists = cleanNamed(a.Artists)
	if a.Year < 1000 || a.Year > 9999 {
		a.Year = 0
	}
	switch a.Kind = strings.ToLower(strings.TrimSpace(a.Kind)); a.Kind {
	case "album", "single", "ep":
	default:
		a.Kind = "album"
	}
	if a.Songs > 10000 {
		a.Songs = 0
	}
	if !ValidRef(a.Art) {
		a.Art = ""
	}
	return true
}

func cleanAlbums(in []Album) []Album {
	out := make([]Album, 0, min(len(in), MaxList))
	for i := range in {
		if len(out) == MaxList {
			break
		}
		if in[i].clean() {
			out = append(out, in[i])
		}
	}
	return out
}

// Artist is an artist a source knows.
type Artist struct {
	Ref  string `json:"ref"`
	Name string `json:"name"`
	Art  string `json:"art,omitempty"`
}

func (a *Artist) clean() bool {
	a.Name = Text(a.Name)
	if !ValidRef(a.Ref) || a.Name == "" {
		return false
	}
	if !ValidRef(a.Art) {
		a.Art = ""
	}
	return true
}

func cleanArtists(in []Artist) []Artist {
	out := make([]Artist, 0, min(len(in), MaxList))
	for i := range in {
		if len(out) == MaxList {
			break
		}
		if in[i].clean() {
			out = append(out, in[i])
		}
	}
	return out
}

// Found is what a search found.
type Found struct {
	Songs   []Song   `json:"songs"`
	Albums  []Album  `json:"albums"`
	Artists []Artist `json:"artists"`
}

func (f *Found) clean() {
	f.Songs, f.Albums, f.Artists = cleanSongs(f.Songs), cleanAlbums(f.Albums), cleanArtists(f.Artists)
}

// ArtistPage is an artist's page: their top songs, their albums and singles (the newest
// first) and artists like them.
type ArtistPage struct {
	Artist  Artist   `json:"artist"`
	Songs   []Song   `json:"songs"`
	Albums  []Album  `json:"albums"`
	Singles []Album  `json:"singles"`
	Similar []Artist `json:"similar"`
}

func (p *ArtistPage) clean() bool {
	if !p.Artist.clean() {
		return false
	}
	p.Songs, p.Albums, p.Singles, p.Similar = cleanSongs(p.Songs), cleanAlbums(p.Albums), cleanAlbums(p.Singles), cleanArtists(p.Similar)
	return true
}

// AlbumPage is an album and its songs in their order.
type AlbumPage struct {
	Album Album  `json:"album"`
	Songs []Song `json:"songs"`
}

func (p *AlbumPage) clean() bool {
	if !p.Album.clean() {
		return false
	}
	p.Songs = cleanSongs(p.Songs)
	return true
}

// Known is a name another service has for a song, as an imported history holds it.
type Known struct {
	Service string `json:"service"`
	ID      string `json:"id"`
}

// Seed is a song as Roxy names it to a source: by its title and artists, with the ref
// when it came from this source and the names an imported history has for it.
type Seed struct {
	Title   string   `json:"title"`
	Artists []string `json:"artists"`
	Album   string   `json:"album,omitempty"`
	Seconds int      `json:"seconds,omitempty"`
	Ref     string   `json:"ref,omitempty"`
	Known   []Known  `json:"known,omitempty"`
}

// cleanSeeds holds what is sent to the same bounds as what is read.
func cleanSeeds(in []Seed) []Seed {
	out := make([]Seed, 0, len(in))
	for _, s := range in {
		c := Seed{Title: Text(s.Title), Album: Text(s.Album), Seconds: s.Seconds, Artists: []string{}}
		for _, a := range s.Artists {
			if a = Text(a); a != "" && len(c.Artists) < 20 {
				c.Artists = append(c.Artists, a)
			}
		}
		if ValidRef(s.Ref) {
			c.Ref = s.Ref
		}
		for _, k := range s.Known {
			if ValidRef(k.ID) && ValidRef(k.Service) && len(c.Known) < 5 {
				c.Known = append(c.Known, k)
			}
		}
		out = append(out, c)
	}
	return out
}

// The states of a fetch.
const (
	FetchWaiting  = "waiting"
	FetchFetching = "fetching"
	FetchDone     = "done"
	FetchFailed   = "failed"
	FetchLater    = "later"
)

// Arrived is a song as a fetch wrote it: its tags, by which the library finds it.
type Arrived struct {
	Title   string   `json:"title"`
	Artists []string `json:"artists"`
	Album   string   `json:"album"`
	Seconds Number   `json:"seconds"`
	Codec   string   `json:"codec"`
}

// Fetch is how one fetch stands.
type Fetch struct {
	ID       string     `json:"id"`
	Ref      string     `json:"ref"`
	State    string     `json:"state"`
	Progress float64    `json:"progress,omitempty"`
	When     *time.Time `json:"when,omitempty"`   // later: when it is tried again
	Reason   string     `json:"reason,omitempty"` // a word
	Error    string     `json:"error,omitempty"`  // words for a person
	Arrived  *Arrived   `json:"arrived,omitempty"`
}

// UnmarshalJSON reads a fetch whose "when" may be anything: a time that cannot be read is
// no time, and the rest of the fetch is still read.
func (f *Fetch) UnmarshalJSON(b []byte) error {
	type plain Fetch
	var w struct {
		plain
		When     json.RawMessage `json:"when"`
		Progress json.RawMessage `json:"progress"`
	}
	if err := json.Unmarshal(b, &w); err != nil {
		return err
	}
	*f = Fetch(w.plain)
	f.When, f.Progress = nil, 0
	var at time.Time
	if len(w.When) > 0 && json.Unmarshal(w.When, &at) == nil && !at.IsZero() {
		f.When = &at
	}
	var p float64
	if len(w.Progress) > 0 && json.Unmarshal(w.Progress, &p) == nil && !math.IsNaN(p) {
		f.Progress = math.Max(0, math.Min(1, p))
	}
	return nil
}

func cleanFetches(in []Fetch) []Fetch {
	out := make([]Fetch, 0, min(len(in), MaxList))
	for _, f := range in {
		if len(out) == MaxList {
			break
		}
		if !ValidRef(f.ID) {
			continue
		}
		switch f.State {
		case FetchWaiting, FetchFetching, FetchDone, FetchFailed, FetchLater:
		default:
			continue // a state this version does not know says nothing
		}
		if !ValidRef(f.Ref) {
			f.Ref = ""
		}
		f.Reason = word(f.Reason)
		f.Error = Text(f.Error)
		if f.Arrived != nil {
			a := f.Arrived
			a.Title, a.Album, a.Codec = Text(a.Title), Text(a.Album), word(a.Codec)
			names := make([]string, 0, min(len(a.Artists), 20))
			for _, n := range a.Artists {
				if n = Text(n); n != "" && len(names) < 20 {
					names = append(names, n)
				}
			}
			a.Artists = names
			if a.Seconds > 86400 {
				a.Seconds = 0
			}
		}
		out = append(out, f)
	}
	return out
}

// ValidRef reports whether s may be a ref, a picture key or a fetch id: 1 to MaxRef
// characters of letters, digits and "-_.~:=@+,", not beginning with a dot. Such a name
// goes into an address as one piece of its path, and is nothing else: not a path of its
// own (no slash, and never "." or ".."), not a question, not a second header.
func ValidRef(s string) bool {
	if s == "" || len(s) > MaxRef || s[0] == '.' {
		return false
	}
	for i := 0; i < len(s); i++ {
		c := s[i]
		ok := c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' ||
			c == '-' || c == '_' || c == '.' || c == '~' || c == ':' || c == '=' || c == '@' || c == '+' || c == ','
		if !ok {
			return false
		}
	}
	return true
}

// Text is a string from outside as it is kept: valid UTF-8, with no control character
// (a line break in a title is a space), no space at its ends, and at most MaxText bytes.
func Text(s string) string {
	if !utf8.ValidString(s) {
		s = strings.ToValidUTF8(s, "")
	}
	clean := true
	for _, r := range s {
		if unicode.IsControl(r) || r == ' ' || r == ' ' || r == utf8.RuneError {
			clean = false
			break
		}
	}
	if !clean {
		s = strings.Map(func(r rune) rune {
			switch {
			case r == '\n' || r == '\r' || r == '\t' || r == ' ' || r == ' ':
				return ' '
			case unicode.IsControl(r) || r == utf8.RuneError:
				return -1
			}
			return r
		}, s)
	}
	return strings.TrimSpace(cutText(strings.TrimSpace(s), MaxText))
}

// cutText keeps at most n bytes of s, ending on a whole character.
func cutText(s string, n int) string {
	if len(s) <= n {
		return s
	}
	for n > 0 && !utf8.RuneStart(s[n]) {
		n--
	}
	return s[:n]
}

// word is a short name made of letters, digits, "-" and "_" ("not_found", "opus"), in
// lower case; anything else is no word.
func word(s string) string {
	s = strings.ToLower(strings.TrimSpace(s))
	if s == "" || len(s) > 40 {
		return ""
	}
	for i := 0; i < len(s); i++ {
		c := s[i]
		if !(c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '-' || c == '_') {
			return ""
		}
	}
	return s
}
