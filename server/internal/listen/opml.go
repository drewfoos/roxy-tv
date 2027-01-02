package listen

import (
	"encoding/xml"
	"errors"
	"io"
	"strings"
)

// The list of shows every podcast app can write and read.

// Followed is one show of such a list.
type Followed struct{ Title, Address, Link string }

const followedMost = 5000

// ReadOPML is every show named in an OPML file, at whatever depth of its folders.
func ReadOPML(r io.Reader) ([]Followed, error) {
	d := xml.NewDecoder(utf8Of(&capped{r: r, left: 8 << 20}))
	d.Strict = false
	d.Entity = xml.HTMLEntity
	var out []Followed
	seen, isOPML := map[string]bool{}, false
	for {
		t, err := d.Token()
		if errors.Is(err, io.EOF) {
			break
		}
		if err != nil {
			if len(out) > 0 {
				break // (broken further on: what was read stands)
			}
			return nil, ErrNotAFeed
		}
		e, ok := t.(xml.StartElement)
		if !ok {
			continue
		}
		isOPML = isOPML || strings.EqualFold(e.Name.Local, "opml")
		if !strings.EqualFold(e.Name.Local, "outline") {
			continue
		}
		a := Address(attr(e, "xmlUrl"))
		if a == "" || seen[a] || len(out) >= followedMost {
			continue
		}
		seen[a] = true
		title := attr(e, "title")
		if title == "" {
			title = attr(e, "text")
		}
		out = append(out, Followed{Title: oneLine(cutText(title, wordsMost)), Address: a, Link: resolve(nil, attr(e, "htmlUrl"))})
	}
	if !isOPML && len(out) == 0 {
		return nil, ErrNotAFeed
	}
	return out, nil
}

// WriteOPML writes such a list.
func WriteOPML(w io.Writer, shows []Followed) error {
	type outline struct {
		XMLName xml.Name `xml:"outline"`
		Type    string   `xml:"type,attr"`
		Text    string   `xml:"text,attr"`
		Title   string   `xml:"title,attr"`
		XMLURL  string   `xml:"xmlUrl,attr"`
		HTMLURL string   `xml:"htmlUrl,attr,omitempty"`
	}
	doc := struct {
		XMLName xml.Name  `xml:"opml"`
		Version string    `xml:"version,attr"`
		Title   string    `xml:"head>title"`
		Shows   []outline `xml:"body>outline"`
	}{Version: "2.0", Title: "Podcasts in Roxy"}
	for _, s := range shows {
		doc.Shows = append(doc.Shows, outline{Type: "rss", Text: s.Title, Title: s.Title, XMLURL: s.Address, HTMLURL: s.Link})
	}
	if _, err := io.WriteString(w, xml.Header); err != nil {
		return err
	}
	e := xml.NewEncoder(w)
	e.Indent("", "  ")
	return e.Encode(doc)
}

// Address is a feed's address as somebody typed or pasted it, made whole: with no scheme, or
// one of the podcast apps' own ("feed://", "itpc://"). "" for what is none.
func Address(s string) string {
	s = strings.TrimSpace(s)
	if s == "" || strings.ContainsAny(s, " \t\n\"<>") {
		return ""
	}
	l := strings.ToLower(s)
	for _, own := range []string{"feed:https://", "feed:http://"} {
		if strings.HasPrefix(l, own) {
			return resolve(nil, s[len("feed:"):])
		}
	}
	for _, own := range []string{"feed://", "itpc://", "pcast://", "podcast://"} {
		if strings.HasPrefix(l, own) {
			return resolve(nil, "https://"+s[len(own):])
		}
	}
	if !strings.Contains(s, "://") {
		if !strings.Contains(s, ".") || strings.HasPrefix(s, ".") || strings.HasPrefix(s, "/") {
			return ""
		}
		s = "https://" + s
	}
	return resolve(nil, s)
}
