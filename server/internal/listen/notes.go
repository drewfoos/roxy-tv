package listen

import (
	"encoding/json"
	"html"
	"net/url"
	"regexp"
	"sort"
	"strconv"
	"strings"
)

// The words beside an episode. They are HTML from strangers, and the page that shows them is
// a signed-in one: so no HTML goes to a client at all. It is read here into a short list of
// paragraphs with their links and times, and the clients draw that.

// Block is a paragraph, a heading or a point of a list.
type Block struct {
	Kind  string `json:"kind"` // "p", "h", "li"
	Spans []Span `json:"spans"`
}

// Span is a run of words: plain, a link (Href), or a time in the recording (AtMs).
type Span struct {
	Text string `json:"text"`
	Href string `json:"href,omitempty"`
	AtMs *int64 `json:"atMs,omitempty"`
	Bold bool   `json:"bold,omitempty"`
}

const blocksMost = 2000

var (
	// written is a tag or a comment, as loosely as browsers take them.
	written = regexp.MustCompile(`(?s)<!--.*?(?:-->|$)|</?[A-Za-z][^<>]*>`)
	tagName = regexp.MustCompile(`^</?([A-Za-z][A-Za-z0-9]*)`)
	hrefOf  = regexp.MustCompile(`(?i)\shref\s*=\s*("([^"]*)"|'([^']*)'|([^\s>]+))`)
	address = regexp.MustCompile(`https?://[^\s<>"']+`)
	// A time: 1:02:03, 62:03. Not a part of a longer number ("10:30:00:12"), nor of a word.
	timeIn = regexp.MustCompile(`\b(\d{1,2}:)?\d{1,3}:\d{2}\b`)
	spaces = regexp.MustCompile(`[ \t\r\f\v\x{00a0}]+`)
)

// silent are the elements whose words are not for reading.
var silent = map[string]bool{"script": true, "style": true, "iframe": true, "noscript": true, "template": true, "svg": true, "object": true, "title": true, "head": true}

// breaks are the elements a new paragraph begins at, and what it is.
var breaks = map[string]string{
	"p": "p", "div": "p", "br": "p", "li": "li", "ul": "p", "ol": "p", "blockquote": "p", "tr": "p", "table": "p", "hr": "p", "section": "p", "article": "p", "pre": "p",
	"h1": "h", "h2": "h", "h3": "h", "h4": "h", "h5": "h", "h6": "h",
}

// plainOf is the words of s alone, on one line.
func plainOf(s string) string {
	return oneLine(html.UnescapeString(written.ReplaceAllString(s, " ")))
}

// Notes reads an episode's notes. lengthMs (0: not known) is how long it is: a time past its
// end is no time in it.
func Notes(s string, lengthMs int64) []Block {
	var out []Block
	var now Block
	now.Kind = "p"
	href, bold, quiet := "", 0, ""
	flush := func(next string) {
		if b := trimmed(now); len(b.Spans) > 0 && len(out) < blocksMost {
			out = append(out, b)
		}
		now = Block{Kind: next}
	}
	say := func(words string) {
		if quiet != "" || words == "" {
			return
		}
		words = html.UnescapeString(words)
		if n := len(now.Spans); n > 0 && now.Spans[n-1].Href == href && now.Spans[n-1].Bold == (bold > 0) {
			now.Spans[n-1].Text += words
			return
		}
		now.Spans = append(now.Spans, Span{Text: words, Href: href, Bold: bold > 0})
	}
	marked := tagged(s)
	words := func(part string) {
		if marked {
			say(strings.ReplaceAll(part, "\n", " "))
			return
		}
		for i, line := range strings.Split(part, "\n") {
			if i > 0 {
				flush("p")
			}
			say(line)
		}
	}
	at := 0
	for _, m := range written.FindAllStringIndex(s, -1) {
		words(s[at:m[0]])
		tag := s[m[0]:m[1]]
		at = m[1]
		name := tagName.FindStringSubmatch(tag)
		if name == nil {
			continue // a comment
		}
		n, closing := strings.ToLower(name[1]), tag[1] == '/'
		switch {
		case quiet != "":
			if closing && n == quiet {
				quiet = ""
			}
		case silent[n]:
			if !closing && !strings.HasSuffix(tag, "/>") {
				quiet = n
			}
		case n == "a":
			href = ""
			if h := hrefOf.FindStringSubmatch(tag); !closing && h != nil {
				href = link(html.UnescapeString(h[2] + h[3] + h[4]))
			}
		case n == "b" || n == "strong":
			if !closing {
				bold++
			} else if bold > 0 {
				bold--
			}
		case breaks[n] != "":
			next := breaks[n]
			if closing {
				next = "p"
			}
			flush(next)
		}
	}
	words(s[at:])
	flush("p")
	times(out, lengthMs)
	return out
}

// tagged: the notes have marks of their own for where a line ends, and a line's end in the
// text is a space. Notes without any are plain text, and its lines are its paragraphs.
func tagged(s string) bool {
	for _, t := range written.FindAllString(s, 400) {
		if n := tagName.FindStringSubmatch(t); n != nil && breaks[strings.ToLower(n[1])] != "" {
			return true
		}
	}
	return false
}

// link is an address a listener may be sent to; "" for anything else ("javascript:").
func link(s string) string {
	s = strings.TrimSpace(s)
	u, err := url.Parse(s)
	if err != nil || len(s) > wordsMost {
		return ""
	}
	switch strings.ToLower(u.Scheme) {
	case "http", "https":
		if u.Host != "" {
			return u.String()
		}
	case "mailto":
		return u.String()
	}
	return ""
}

func trimmed(b Block) Block {
	var spans []Span
	for _, s := range b.Spans {
		if s.Text = spaces.ReplaceAllString(strings.ReplaceAll(s.Text, "\n", " "), " "); s.Text == "" {
			continue
		}
		if len(spans) == 0 {
			s.Text = strings.TrimLeft(s.Text, " ")
		}
		if s.Text != "" {
			spans = append(spans, s)
		}
	}
	for n := len(spans); n > 0; n = len(spans) {
		if spans[n-1].Text = strings.TrimRight(spans[n-1].Text, " "); spans[n-1].Text != "" {
			break
		}
		spans = spans[:n-1]
	}
	b.Spans = spans
	return b
}

// times finds the times and the bare addresses in plain words, and makes spans of them.
func times(blocks []Block, lengthMs int64) {
	for i := range blocks {
		var out []Span
		for _, s := range blocks[i].Spans {
			if s.Href != "" {
				out = append(out, s)
				continue
			}
			type found struct {
				from, to int
				href     string
				at       *int64
			}
			var all []found
			for _, m := range address.FindAllStringIndex(s.Text, 50) {
				to := m[1]
				for to > m[0] && strings.ContainsRune(".,;:!?)]}", rune(s.Text[to-1])) {
					to--
				}
				if h := link(s.Text[m[0]:to]); h != "" {
					all = append(all, found{m[0], to, h, nil})
				}
			}
			for _, m := range timeIn.FindAllStringIndex(s.Text, 400) {
				if m[0] > 0 && s.Text[m[0]-1] == ':' || m[1] < len(s.Text) && s.Text[m[1]] == ':' {
					continue
				}
				at, ok := clock(s.Text[m[0]:m[1]])
				inside := false
				for _, a := range all {
					inside = inside || m[0] >= a.from && m[0] < a.to
				}
				if ok && !inside && lengthMs > 0 && at < lengthMs {
					all = append(all, found{m[0], m[1], "", &at})
				}
			}
			sort.Slice(all, func(a, b int) bool { return all[a].from < all[b].from })
			from := 0
			for _, f := range all {
				if f.from > from {
					out = append(out, Span{Text: s.Text[from:f.from], Bold: s.Bold})
				}
				out = append(out, Span{Text: s.Text[f.from:f.to], Href: f.href, AtMs: f.at, Bold: s.Bold})
				from = f.to
			}
			if from < len(s.Text) {
				out = append(out, Span{Text: s.Text[from:], Bold: s.Bold})
			}
		}
		blocks[i].Spans = out
	}
}

// ---- chapters ----

const chaptersMost = 2000

// TidyChapters puts chapters in order and leaves out what is none: one before the start or
// past the end, one at another's very place. The first is made to begin at the start. Fewer
// than two are no chapters.
func TidyChapters(in []Chapter, lengthMs int64) []Chapter {
	all := append([]Chapter{}, in...)
	sort.SliceStable(all, func(a, b int) bool { return all[a].StartMs < all[b].StartMs })
	var out []Chapter
	for _, c := range all {
		if c.StartMs < 0 || lengthMs > 0 && c.StartMs >= lengthMs || len(out) > 0 && c.StartMs-out[len(out)-1].StartMs < 100 || len(out) >= chaptersMost {
			continue
		}
		if c.Title = oneLine(cutText(c.Title, 300)); c.Title == "" {
			c.Title = "Chapter " + strconv.Itoa(len(out)+1)
		}
		out = append(out, c)
	}
	if len(out) < 2 {
		return nil
	}
	if out[0].StartMs < 5000 {
		out[0].StartMs = 0
	} else {
		out = append([]Chapter{{StartMs: 0, Title: "Start"}}, out...)
	}
	return out
}

// ChaptersInNotes takes the times in an episode's notes for its chapters: three or more, each
// at the head of its line and after the one before, the first within five minutes.
func ChaptersInNotes(blocks []Block) []Chapter {
	var out []Chapter
	for _, b := range blocks {
		first, title := (*int64)(nil), ""
		for i, s := range b.Spans {
			if s.AtMs != nil && first == nil && strings.Trim(title, " ([-–—•*") == "" && i < 3 {
				first, title = s.AtMs, ""
				continue
			}
			title += s.Text
		}
		if first == nil {
			continue
		}
		title = strings.TrimSpace(strings.TrimLeft(title, " )]-–—:|•."))
		if title == "" {
			continue
		}
		if n := len(out); n > 0 && *first <= out[n-1].StartMs {
			return nil
		}
		out = append(out, Chapter{StartMs: *first, Title: title})
	}
	if len(out) < 3 || out[0].StartMs > 5*60*1000 {
		return nil
	}
	return out
}

// ChaptersJSON reads the chapters of the file a feed's <podcast:chapters> names.
func ChaptersJSON(data []byte) ([]Chapter, error) {
	var f struct {
		Chapters []struct {
			StartTime float64 `json:"startTime"`
			Title     string  `json:"title"`
			TOC       *bool   `json:"toc"`
		} `json:"chapters"`
	}
	if err := json.Unmarshal(data, &f); err != nil {
		return nil, err
	}
	var out []Chapter
	for _, c := range f.Chapters {
		if c.TOC != nil && !*c.TOC || c.StartTime < 0 || !(c.StartTime < longest.Seconds()) || len(out) >= chaptersMost {
			continue // (toc false: a change of picture, not a chapter)
		}
		out = append(out, Chapter{StartMs: int64(c.StartTime * 1000), Title: plainOf(c.Title)})
	}
	return out, nil
}
