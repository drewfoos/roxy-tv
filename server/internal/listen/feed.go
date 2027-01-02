// Package listen is what is listened to and is not music: podcasts, read from their public
// feeds, and audiobooks, from folders of the owner's or from LibriVox's free ones
// (docs/api/listen.md). An episode is fetched once and kept a while, and every device plays
// that one copy: the big hosts put adverts in as they send a file, so each asking gets
// another one, and a place kept in the one is wrong in the other.
package listen

import (
	"bufio"
	"bytes"
	"encoding/xml"
	"errors"
	"fmt"
	"io"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"

	"golang.org/x/text/encoding"
	"golang.org/x/text/encoding/htmlindex"
	xunicode "golang.org/x/text/encoding/unicode"
	"golang.org/x/text/transform"

	"github.com/roxy-media/roxy/server/internal/model"
)

// Reading a feed. What it is taken through, and why, was measured on fourteen real feeds
// and taken from what other readers had to learn: a control character or a byte that is no
// UTF-8 stops encoding/xml, so a cleaning reader stands in front; a page of HTML or a feed
// cut off half way reads as "no episodes" to a careless one, so both are errors here.

var (
	// ErrNotAFeed: what came is no RSS or Atom feed (a web page, as a rule).
	ErrNotAFeed = errors.New("listen: not a podcast feed")
	// ErrCutOff: the feed ended in the middle of itself.
	ErrCutOff = errors.New("listen: the feed was cut off")
	// ErrTooLarge: more than any podcast's feed is (see feedMost, episodesMost).
	ErrTooLarge = errors.New("listen: the feed is too large")
)

const (
	feedMost     = 64 << 20 // bytes, unpacked (the largest met was 21 MB)
	episodesMost = 20000
	depthMost    = 64        // elements in each other: encoding/xml has no bound of its own
	notesMost    = 256 << 10 // of one episode's notes
	wordsMost    = 4 << 10   // of a title, a name, an address
)

// Feed is what a feed says of its show.
type Feed struct {
	Title, Author, Description, Link, Language, Image string
	// Serial: told in order, so its first episode comes first.
	Serial     bool
	NewAddress string // where the feed says it has moved to
	Episodes   []Episode
}

// Episode is one of a feed's.
type Episode struct {
	GUID, Media, MediaType string
	Title, Link, Image     string
	Published              time.Time // zero: none, or not readable
	Season                 int
	Number                 string // as it is written ("60.3")
	Kind                   string // "full", "trailer", "bonus"
	DurationMs             int64
	Notes                  string // HTML, or plain text
	ChaptersURL            string
	Chapters               []Chapter
}

// Chapter begins at StartMs and lasts until the next one.
type Chapter = model.ListenChapter

// The names the podcast tags come under. Each was met under more than one address.
func space(s string) string {
	l := strings.ToLower(s)
	switch {
	case l == "itunes" || strings.Contains(l, "itunes.com/dtds/podcast") || strings.Contains(l, "itunes.com/dtds"):
		return "itunes"
	case l == "podcast" || strings.Contains(l, "podcastindex.org/namespace") || strings.Contains(l, "podcast-namespace"):
		return "podcast"
	case l == "psc" || strings.Contains(l, "podlove.org/simple-chapters"):
		return "psc"
	case l == "content" || strings.Contains(l, "purl.org/rss/1.0/modules/content"):
		return "content"
	case l == "media" || strings.Contains(l, "search.yahoo.com/mrss"):
		return "media"
	case l == "atom" || strings.Contains(l, "w3.org/2005/atom"):
		return "atom"
	}
	return l
}

func attr(e xml.StartElement, name string) string {
	for _, a := range e.Attr {
		if strings.EqualFold(a.Name.Local, name) {
			return strings.TrimSpace(a.Value)
		}
	}
	return ""
}

// ParseFeed reads a feed. base is where it came from (addresses in it may be relative).
func ParseFeed(r io.Reader, base *url.URL) (*Feed, error) {
	capped := &capped{r: r, left: feedMost}
	d := xml.NewDecoder(utf8Of(capped))
	d.Strict = false
	d.Entity = xml.HTMLEntity
	d.CharsetReader = func(_ string, in io.Reader) (io.Reader, error) { return in, nil } // (read already: utf8Of)
	p := &parser{d: d, base: base}
	f, err := p.feed()
	if capped.over {
		return nil, ErrTooLarge
	}
	return f, err
}

type parser struct {
	d     *xml.Decoder
	base  *url.URL
	depth int
}

func (p *parser) next() (xml.Token, error) {
	t, err := p.d.Token()
	if err != nil {
		if errors.Is(err, io.EOF) {
			return nil, io.EOF
		}
		var bad *xml.SyntaxError
		if errors.As(err, &bad) && !strings.Contains(bad.Msg, "unexpected EOF") {
			return nil, fmt.Errorf("%w: %s", ErrNotAFeed, oneLine(bad.Msg))
		}
		return nil, ErrCutOff // (the line broke, or its end is missing; what broke it may name an address)
	}
	switch t.(type) {
	case xml.StartElement:
		if p.depth++; p.depth > depthMost {
			return nil, ErrTooLarge
		}
	case xml.EndElement:
		p.depth--
	}
	return t, nil
}

// text is the words in the element just begun, those of what lies in it too; no more than
// most bytes of them are kept.
func (p *parser) text(most int) (string, error) {
	var b strings.Builder
	for from := p.depth; ; {
		t, err := p.next()
		if err != nil {
			if err == io.EOF {
				err = ErrCutOff
			}
			return "", err
		}
		switch t := t.(type) {
		case xml.CharData:
			if room := most - b.Len(); room > 0 {
				b.WriteString(cutText(string(t), room))
			}
		case xml.StartElement:
			if n := strings.ToLower(t.Name.Local); n == "br" || n == "p" {
				b.WriteString("\n")
			}
		case xml.EndElement:
			if p.depth < from {
				return strings.TrimSpace(b.String()), nil
			}
		}
	}
}

func (p *parser) skip() error {
	_, err := p.text(0)
	return err
}

// address is what an element says as an address: whole, http or https; "" for anything else.
func (p *parser) address(s string) string { return resolve(p.base, s) }

// strayPercent is a percent sign that is only itself ("100%.mp3").
var strayPercent = regexp.MustCompile(`%([^0-9A-Fa-f]|[0-9A-Fa-f][^0-9A-Fa-f]|[0-9A-Fa-f]?$)`)

func resolve(base *url.URL, s string) string {
	s = strings.TrimSpace(s)
	if s == "" || len(s) > wordsMost {
		return ""
	}
	u, err := url.Parse(s)
	if err != nil {
		if u, err = url.Parse(strayPercent.ReplaceAllString(s, "%25$1")); err != nil {
			return ""
		}
	}
	if base != nil {
		u = base.ResolveReference(u)
	}
	if u.Scheme = strings.ToLower(u.Scheme); (u.Scheme != "http" && u.Scheme != "https") || u.Host == "" {
		return ""
	}
	return u.String()
}

func (p *parser) feed() (*Feed, error) {
	f := &Feed{}
	inFeed, atom, seen := false, false, map[string]bool{}
	add := func(e *Episode) error {
		if e == nil || seen["g"+e.GUID] && e.GUID != "" || seen["m"+e.Media] {
			return nil // (nothing to hear in it, or the same one twice)
		}
		if len(f.Episodes) >= episodesMost {
			return ErrTooLarge
		}
		seen["g"+e.GUID], seen["m"+e.Media] = true, true
		f.Episodes = append(f.Episodes, *e)
		return nil
	}
	for {
		t, err := p.next()
		if err == io.EOF {
			switch {
			case !inFeed:
				return nil, ErrNotAFeed
			case p.depth > 0:
				return nil, ErrCutOff
			}
			f.Title = oneLine(f.Title)
			return f, nil
		}
		if err != nil {
			return nil, err
		}
		e, ok := t.(xml.StartElement)
		if !ok {
			continue
		}
		name, ns := strings.ToLower(e.Name.Local), space(e.Name.Space)
		if !inFeed {
			switch {
			case name == "channel":
				inFeed = true
			case name == "feed" && (ns == "atom" || ns == ""):
				inFeed, atom = true, true
			case name == "html":
				return nil, ErrNotAFeed
			}
			continue
		}
		switch {
		case name == "item" || atom && name == "entry":
			ep, err := p.episode()
			if err == nil {
				err = add(ep)
			}
			if err != nil {
				return nil, err
			}
			continue
		case ns == "itunes" && name == "image":
			if a := p.address(attr(e, "href")); a != "" {
				f.Image = a
			}
		case name == "image" && ns == "":
			a, err := p.rssImage()
			if err != nil {
				return nil, err
			}
			if f.Image == "" {
				f.Image = a
			}
			continue
		case name == "link" && attr(e, "href") != "":
			if rel := strings.ToLower(attr(e, "rel")); f.Link == "" && atom && (rel == "" || rel == "alternate") {
				f.Link = p.address(attr(e, "href"))
			}
		default:
			into := map[string]*string{"title": &f.Title, "description": &f.Description, "subtitle": &f.Description, "link": &f.Link, "language": &f.Language, "logo": &f.Image}[name]
			switch ns {
			case "itunes":
				into = map[string]*string{"author": &f.Author, "summary": &f.Description, "new-feed-url": &f.NewAddress}[name]
				if name == "title" && f.Title == "" {
					into = &f.Title
				}
			case "podcast", "media", "content", "psc":
				into = nil
			}
			words, err := p.text(notesMost)
			if err != nil {
				return nil, err
			}
			switch {
			case ns == "itunes" && name == "type":
				f.Serial = strings.EqualFold(words, "serial")
			case into == nil || words == "":
			case into == &f.NewAddress || into == &f.Link || into == &f.Image:
				if *into == "" {
					*into = p.address(words)
				}
			case into == &f.Description:
				if len(words) > len(f.Description) {
					f.Description = words
				}
			case *into == "":
				*into = oneLine(words)
			}
			continue
		}
		if err := p.skip(); err != nil {
			return nil, err
		}
	}
}

// rssImage is the address in an <image><url>.
func (p *parser) rssImage() (found string, err error) {
	for from := p.depth; p.depth >= from; {
		t, err := p.next()
		if err != nil {
			if err == io.EOF {
				err = ErrCutOff
			}
			return "", err
		}
		if e, ok := t.(xml.StartElement); ok {
			words, err := p.text(wordsMost)
			if err != nil {
				return "", err
			}
			if strings.EqualFold(e.Name.Local, "url") {
				found = p.address(words)
			}
		}
	}
	return found, nil
}

// episode reads one item; nil for one with no sound in it.
func (p *parser) episode() (*Episode, error) {
	e := &Episode{Kind: "full"}
	var plainTitle, otherMedia, otherType string
	for from := p.depth; p.depth >= from; {
		t, err := p.next()
		if err != nil {
			if err == io.EOF {
				err = ErrCutOff
			}
			return nil, err
		}
		el, ok := t.(xml.StartElement)
		if !ok {
			continue
		}
		name, ns := strings.ToLower(el.Name.Local), space(el.Name.Space)
		took := true
		switch {
		case name == "enclosure", name == "link" && strings.EqualFold(attr(el, "rel"), "enclosure"):
			a := attr(el, "url")
			if a == "" {
				a = attr(el, "href")
			}
			a, kind := p.address(a), strings.ToLower(attr(el, "type"))
			switch {
			case a == "" || strings.HasPrefix(kind, "image/") || strings.HasPrefix(kind, "text/"):
			case strings.HasPrefix(kind, "video/"):
				if otherMedia == "" {
					otherMedia, otherType = a, kind
				}
			case e.Media == "":
				e.Media, e.MediaType = a, kind
			}
		case ns == "media" && name == "content":
			if kind := strings.ToLower(attr(el, "type")); otherMedia == "" && (strings.HasPrefix(kind, "audio/") || strings.EqualFold(attr(el, "medium"), "audio")) {
				otherMedia, otherType = p.address(attr(el, "url")), kind
			}
		case ns == "itunes" && name == "image":
			e.Image = p.address(attr(el, "href"))
		case ns == "podcast" && name == "chapters":
			e.ChaptersURL = p.address(attr(el, "url"))
		case ns == "psc" && name == "chapter":
			if at, ok := clock(attr(el, "start")); ok && len(e.Chapters) < chaptersMost {
				e.Chapters = append(e.Chapters, Chapter{StartMs: at, Title: oneLine(attr(el, "title"))})
			}
		case ns == "psc" && name == "chapters":
			continue // (its chapters are read as they come)
		case name == "link" && attr(el, "href") != "":
			if rel := strings.ToLower(attr(el, "rel")); rel == "" || rel == "alternate" {
				e.Link = p.address(attr(el, "href"))
			}
		default:
			took = false
		}
		if took {
			if err := p.skip(); err != nil {
				return nil, err
			}
			continue
		}
		words, err := p.text(notesMost)
		if err != nil {
			return nil, err
		}
		if words == "" {
			continue
		}
		short := oneLine(cutText(words, wordsMost))
		switch {
		case ns == "itunes":
			switch name {
			case "title":
				e.Title = short // (without the number, where the plain one has it)
			case "duration":
				e.DurationMs = duration(short)
			case "season":
				if n, err := strconv.Atoi(short); err == nil && n > 0 && n < 100000 {
					e.Season = n
				}
			case "episode":
				if _, err := strconv.ParseFloat(short, 64); err == nil && len(short) < 12 {
					e.Number = short
				}
			case "episodetype":
				if k := strings.ToLower(short); k == "trailer" || k == "bonus" {
					e.Kind = k
				}
			case "summary":
				if len(words) > len(e.Notes) {
					e.Notes = words
				}
			}
		case ns == "podcast" || ns == "media" || ns == "psc":
		case name == "guid" || name == "id":
			if len(short) <= 1024 {
				e.GUID = short
			}
		case name == "title":
			plainTitle = short
		case name == "link":
			if e.Link == "" {
				e.Link = p.address(short)
			}
		case name == "pubdate" || name == "published" || (name == "date" || name == "updated") && e.Published.IsZero():
			if at, ok := ParseDate(short); ok {
				e.Published = at
			}
		case name == "description" || name == "encoded" || name == "content" || name == "summary":
			if len(words) > len(e.Notes) {
				e.Notes = words
			}
		}
	}
	if e.Media == "" {
		e.Media, e.MediaType = otherMedia, otherType
	}
	if e.Media == "" {
		return nil, nil
	}
	if e.Title = plainOf(e.Title); e.Title == "" {
		e.Title = plainOf(plainTitle)
	}
	if e.Title == "" {
		if e.Title = cutText(plainOf(e.Notes), 90); e.Title == "" {
			e.Title = "Untitled episode"
		}
	}
	return e, nil
}

// duration is how long an episode says it is: seconds, M:S, H:M:S, or D:H:M:S; 0 for
// anything else.
func duration(s string) int64 {
	if at, ok := clock(s); ok {
		return at
	}
	return 0
}

// clock reads a time within a recording: "95", "95.5", "1:35", "01:01:35.250".
func clock(s string) (ms int64, ok bool) {
	s = strings.TrimSpace(strings.Replace(s, ",", ".", 1))
	if s == "" || len(s) > 24 {
		return 0, false
	}
	parts := strings.Split(s, ":")
	if len(parts) > 4 {
		return 0, false
	}
	var secs float64
	for i, part := range parts {
		v, err := strconv.ParseFloat(strings.TrimSpace(part), 64)
		if err != nil || v < 0 || !(v < 1e9) || i < len(parts)-1 && strings.Contains(part, ".") {
			return 0, false
		}
		by := 60.0
		if len(parts) == 4 && i == 1 {
			by = 24
		}
		secs = secs*by + v
	}
	if secs > longest.Seconds() {
		return 0, false
	}
	return int64(secs*1000 + 0.5), true
}

// longest is the longest a recording is taken to be (a book of 20 days is a typing error).
const longest = 20 * 24 * time.Hour

// oneLine is s on one line, with single spaces.
func oneLine(s string) string { return strings.Join(strings.Fields(s), " ") }

// cutText is the first n bytes of s, without half a letter at the end.
func cutText(s string, n int) string {
	if len(s) <= n {
		return s
	}
	for n > 0 && !utf8.RuneStart(s[n]) {
		n--
	}
	return s[:n]
}

// ---- the reader in front: whatever the feed is written in, clean UTF-8 comes out ----

// capped gives up past its bound, so that a small packed feed cannot unpack without end.
type capped struct {
	r    io.Reader
	left int64
	over bool
}

func (c *capped) Read(b []byte) (int, error) {
	if c.left <= 0 {
		c.over = true
		return 0, ErrTooLarge
	}
	if int64(len(b)) > c.left {
		b = b[:c.left]
	}
	n, err := c.r.Read(b)
	c.left -= int64(n)
	return n, err
}

var declared = regexp.MustCompile(`^\s*<\?xml[^>]*?encoding\s*=\s*["']([A-Za-z0-9._:-]{1,40})["']`)
var declaration = regexp.MustCompile(`^\s*<\?xml[^>]*\?>`)

// utf8Of is r as clean UTF-8, without its XML declaration: encoding/xml refuses a feed for a
// version it does not know ("1.1"), a charset's name it does not know, a control character, or
// one byte that is not UTF-8.
func utf8Of(r io.Reader) io.Reader {
	in := bufio.NewReaderSize(r, 64<<10)
	head, _ := in.Peek(1024)
	var from encoding.Encoding
	switch {
	case bytes.HasPrefix(head, []byte{0xFF, 0xFE}), bytes.HasPrefix(head, []byte{0xFE, 0xFF}), len(head) > 3 && (head[0] == 0 || head[1] == 0):
		little := len(head) > 1 && (head[0] == 0xFF || head[1] == 0)
		order := xunicode.BigEndian
		if little {
			order = xunicode.LittleEndian
		}
		from = xunicode.UTF16(order, xunicode.UseBOM)
		if head[0] == 0 || head[1] == 0 {
			from = xunicode.UTF16(order, xunicode.IgnoreBOM)
		}
	default:
		if m := declared.FindSubmatch(head); m != nil {
			// (One that says UTF-16 and has come this far is not: it is read as what it is.)
			if label := strings.ToLower(string(m[1])); label != "utf-8" && !strings.HasPrefix(label, "utf-16") && !strings.HasPrefix(label, "ucs-") {
				from, _ = htmlindex.Get(label)
			}
		}
	}
	var all io.Reader = in
	if from != nil {
		all = transform.NewReader(in, from.NewDecoder())
	}
	out := bufio.NewReaderSize(all, 64<<10)
	if b, _ := out.Peek(3); bytes.Equal(b, []byte("\uFEFF")) {
		_, _ = out.Discard(3)
	}
	head, _ = out.Peek(1024)
	if at := declaration.FindIndex(head); at != nil {
		_, _ = out.Discard(at[1])
	}
	return &cleaner{in: out}
}

// cleaner leaves out what XML may not hold: control characters, written plainly or as
// "&#11;", and bytes that are no letter of UTF-8.
type cleaner struct {
	in   *bufio.Reader
	rest []byte
}

func xmlRune(r rune) bool {
	return r == '\t' || r == '\n' || r == '\r' || r >= 0x20 && r <= 0xD7FF || r >= 0xE000 && r <= 0xFFFD || r >= 0x10000 && r <= 0x10FFFF
}

func (c *cleaner) Read(b []byte) (n int, err error) {
	for n < len(b) {
		if len(c.rest) > 0 {
			k := copy(b[n:], c.rest)
			n, c.rest = n+k, c.rest[k:]
			continue
		}
		r, size, err := c.in.ReadRune()
		if err != nil {
			if n > 0 {
				return n, nil // (the end, or the fault, is met again at the next reading)
			}
			return 0, err
		}
		switch {
		case r == utf8.RuneError && size == 1:
			c.rest = []byte("\uFFFD")
		case !xmlRune(r):
		case r == '&':
			if skip := badReference(c.in); skip > 0 {
				_, _ = c.in.Discard(skip)
				continue
			}
			b[n] = '&'
			n++
		case r < utf8.RuneSelf:
			b[n] = byte(r)
			n++
		default:
			c.rest = []byte(string(r))
		}
	}
	return n, nil
}

// badReference is how many bytes after an "&" belong to a numbered letter that XML may not
// hold ("#11;", "#x1F;"); 0 for anything else.
func badReference(in *bufio.Reader) int {
	head, _ := in.Peek(12)
	if len(head) < 3 || head[0] != '#' {
		return 0
	}
	end := bytes.IndexByte(head, ';')
	if end < 2 {
		return 0
	}
	digits, base := string(head[1:end]), 10
	if digits[0] == 'x' || digits[0] == 'X' {
		digits, base = digits[1:], 16
	}
	v, err := strconv.ParseInt(digits, base, 64)
	if err != nil || !xmlRune(rune(v)) || v > 0x10FFFF {
		return end + 1
	}
	return 0
}
