package listen

import (
	"bytes"
	"errors"
	"io"
	"net/url"
	"reflect"
	"strings"
	"testing"
	"time"

	xunicode "golang.org/x/text/encoding/unicode"
)

func parse(t *testing.T, s string) *Feed {
	t.Helper()
	f, err := ParseFeed(strings.NewReader(s), &url.URL{Scheme: "https", Host: "feeds.example", Path: "/show/feed.xml"})
	if err != nil {
		t.Fatalf("the feed was refused: %v", err)
	}
	return f
}

const openFeed = `<?xml version="1.0" encoding="UTF-8"?>
<rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd" xmlns:content="http://purl.org/rss/1.0/modules/content/" xmlns:podcast="https://podcastindex.org/namespace/1.0" xmlns:psc="http://podlove.org/simple-chapters" xmlns:atom="http://www.w3.org/2005/Atom" xmlns:media="http://search.yahoo.com/mrss/"><channel>`

const closeFeed = `</channel></rss>`

func item(words string) string {
	return `<item><enclosure url="https://cdn.example/a.mp3" type="audio/mpeg" length="0"/>` + words + `</item>`
}

func TestAFeedIsReadWhole(t *testing.T) {
	f := parse(t, openFeed+`
<title>The  Show &amp; Friends</title><link>https://show.example/</link><language>en-us</language>
<atom:link href="https://feeds.example/self" rel="self"/>
<description>Short.</description><itunes:summary>A longer description of it.</itunes:summary>
<itunes:author>Somebody</itunes:author><itunes:type>serial</itunes:type>
<image><url>https://show.example/small.jpg</url><title>Not the show's title</title><link>https://other.example</link></image>
<itunes:image href="/big.jpg"/><itunes:new-feed-url>https://new.example/feed</itunes:new-feed-url><podcast:guid>abc-123</podcast:guid>
<item><title>S2 E3.5: The Title</title><itunes:title>The Title</itunes:title><guid isPermaLink="false"> g-1 </guid>
<pubDate>Thu, 31 Dec 2026 09:45:00 -0500</pubDate><enclosure url="ep1.mp3" type="audio/mpeg" length="12"/>
<itunes:duration>1:02:03</itunes:duration><itunes:season>2</itunes:season><itunes:episode>3.5</itunes:episode><itunes:episodeType>Bonus</itunes:episodeType>
<description>short</description><content:encoded><![CDATA[<p>The long <b>notes</b></p>]]></content:encoded>
<itunes:image href="https://show.example/ep1.jpg"/><podcast:chapters url="https://show.example/ep1.json" type="application/json+chapters"/>
<psc:chapters><psc:chapter start="00:00:00.000" title="Intro"/><psc:chapter start="00:10:30.500" title="Middle"/></psc:chapters>
<link>https://show.example/ep1</link></item>
<item><title>No sound in this one</title></item>`+closeFeed)
	e := f.Episodes
	if f.Title != "The Show & Friends" || f.Author != "Somebody" || !f.Serial || f.Language != "en-us" || f.Link != "https://show.example/" || f.Description != "A longer description of it." {
		t.Errorf("the show was read as %+v", f)
	}
	if f.Image != "https://feeds.example/big.jpg" {
		t.Errorf("its picture is %q: a relative address is whole by the feed's own", f.Image)
	}
	if f.NewAddress != "https://new.example/feed" {
		t.Errorf("moved to %q", f.NewAddress)
	}
	if len(e) != 1 {
		t.Fatalf("%d episodes, want the one with something to hear", len(e))
	}
	want := Episode{GUID: "g-1", Media: "https://feeds.example/show/ep1.mp3", MediaType: "audio/mpeg", Title: "The Title", Link: "https://show.example/ep1", Image: "https://show.example/ep1.jpg",
		Published: time.Date(2026, 12, 31, 14, 45, 0, 0, time.UTC), Season: 2, Number: "3.5", Kind: "bonus", DurationMs: 3723000, Notes: "<p>The long <b>notes</b></p>", ChaptersURL: "https://show.example/ep1.json",
		Chapters: []Chapter{{StartMs: 0, Title: "Intro"}, {StartMs: 630500, Title: "Middle"}}}
	if !reflect.DeepEqual(e[0], want) {
		t.Errorf("the episode was read as\n%+v\nwant\n%+v", e[0], want)
	}
}

func TestAnAtomFeed(t *testing.T) {
	f := parse(t, `<feed xmlns="http://www.w3.org/2005/Atom"><title>Atom show</title><link href="https://show.example/"/>
<entry><title>One</title><id>a1</id><updated>2026-12-01T10:00:00Z</updated><published>2026-11-30T10:00:00Z</published><link rel="alternate" href="https://show.example/1"/><link rel="enclosure" type="audio/mpeg" href="https://cdn.example/1.mp3"/><summary>Words</summary></entry></feed>`)
	if f.Title != "Atom show" || f.Link != "https://show.example/" || len(f.Episodes) != 1 {
		t.Fatalf("read as %+v", f)
	}
	if e := f.Episodes[0]; e.GUID != "a1" || e.Media != "https://cdn.example/1.mp3" || e.Link != "https://show.example/1" || e.Published.Day() != 30 || e.Notes != "Words" {
		t.Errorf("read as %+v", e)
	}
}

// Each of these stops encoding/xml as it comes, or is read by it as something else.
func TestBrokenFeedsAreReadAllTheSame(t *testing.T) {
	inner := `<title>Show</title>` + item(`<title>One</title>`)
	rest := strings.SplitN(openFeed, "?>", 2)[1] + inner + closeFeed
	u16 := func(e xunicode.Endianness, bom xunicode.BOMPolicy, s string) string {
		b, err := xunicode.UTF16(e, bom).NewEncoder().String(s)
		if err != nil {
			t.Fatal(err)
		}
		return b
	}
	for name, s := range map[string]string{
		"a mark in front":               "\xEF\xBB\xBF" + openFeed + inner + closeFeed,
		"blank lines in front":          "\n\n  " + openFeed + inner + closeFeed,
		"XML 1.1":                       `<?xml version="1.1" encoding="UTF-8"?>` + rest,
		"no declaration":                rest,
		"says UTF-16 and is UTF-8":      `<?xml version="1.0" encoding="UTF-16"?>` + rest,
		"UTF-16, little":                u16(xunicode.LittleEndian, xunicode.UseBOM, `<?xml version="1.0" encoding="UTF-16"?>`+rest),
		"UTF-16, big":                   u16(xunicode.BigEndian, xunicode.UseBOM, `<?xml version="1.0" encoding="UTF-16"?>`+rest),
		"UTF-16 without its mark":       u16(xunicode.LittleEndian, xunicode.IgnoreBOM, `<?xml version="1.0" encoding="UTF-16"?>`+rest),
		"a charset nobody knows":        `<?xml version="1.0" encoding="x-made-up"?>` + rest,
		"a control character":           openFeed + "<description>a\x0bb\x00c</description>" + inner + closeFeed,
		"a control character by number": openFeed + "<description>a&#11;b&#x1F;c&#0;d</description>" + inner + closeFeed,
		"bytes of another charset":      openFeed + "<description>caf\xe9</description>" + inner + closeFeed,
		"HTML's entities":               openFeed + "<description>a&nbsp;b &eacute; &bogus; &</description>" + inner + closeFeed,
		"no namespaces said":            `<rss><channel>` + inner + `<itunes:author>A</itunes:author>` + closeFeed,
	} {
		t.Run(name, func(t *testing.T) {
			f := parse(t, s)
			if f.Title != "Show" || len(f.Episodes) != 1 || f.Episodes[0].Title != "One" {
				t.Errorf("read as %+v", f)
			}
		})
	}
	latin := `<?xml version="1.0" encoding="ISO-8859-1"?><rss><channel><title>Caf` + "\xe9 \x93quoted\x94" + `</title></channel></rss>`
	if got := parse(t, latin).Title; got != "Café “quoted”" {
		t.Errorf("Latin-1 was read as %q", got)
	}
	if got := parse(t, `<rss><channel><itunes:author>A</itunes:author></channel></rss>`).Author; got != "A" {
		t.Errorf("a tag whose namespace is not said anywhere: %q", got)
	}
}

// What is no feed, or not all of one, is never read as a show without episodes: everything
// it had would look taken away.
func TestWhatIsNoFeedIsAnError(t *testing.T) {
	whole := openFeed + item(`<title>One</title>`) + item(`<title>Two</title>`) + closeFeed
	for name, c := range map[string]struct {
		s    string
		want error
	}{
		"nothing":                  {"", ErrNotAFeed},
		"a page":                   {"<!DOCTYPE html><html><head><title>Sign in</title></head><body><p>Hi</body></html>", ErrNotAFeed},
		"words":                    {"Just a moment...", ErrNotAFeed},
		"another kind of XML":      {"<opml><body/></opml>", ErrNotAFeed},
		"cut off between episodes": {whole[:strings.LastIndex(whole, "<item>")], ErrCutOff},
		"cut off in an episode":    {whole[:len(whole)-40], ErrCutOff},
		"cut off in a tag":         {whole[:strings.LastIndex(whole, "mpeg")], ErrCutOff},
		"deeper than any feed":     {openFeed + strings.Repeat("<a>", 200), ErrTooLarge},
	} {
		if f, err := ParseFeed(strings.NewReader(c.s), nil); !errors.Is(err, c.want) {
			t.Errorf("%s: %v (%+v), want %v", name, err, f, c.want)
		}
	}
	more := io.MultiReader(strings.NewReader(openFeed+"<description>"), io.LimitReader(endless{}, feedMost+10))
	if _, err := ParseFeed(more, nil); !errors.Is(err, ErrTooLarge) {
		t.Errorf("a feed without an end: %v", err)
	}
}

type endless struct{}

func (endless) Read(b []byte) (int, error) { return copy(b, bytes.Repeat([]byte("x"), len(b))), nil }

func TestWhatAnEpisodesPartsMean(t *testing.T) {
	one := func(words string) Episode {
		f := parse(t, openFeed+item(words)+closeFeed)
		if len(f.Episodes) != 1 {
			t.Fatalf("%d episodes of %s", len(f.Episodes), words)
		}
		return f.Episodes[0]
	}
	if e := one(`<title>Plain &amp;amp; &lt;b&gt;bold&lt;/b&gt;</title>`); e.Title != "Plain & bold" {
		t.Errorf("a title written in HTML: %q", e.Title)
	}
	if e := one(`<description>What it is about</description>`); e.Title != "What it is about" {
		t.Errorf("no title: %q", e.Title)
	}
	if e := one(``); e.Title == "" {
		t.Error("an episode that says nothing has no name at all")
	}
	if e := one(`<title>x</title><media:title>Another</media:title><media:description>y</media:description><pubDate>never</pubDate>`); e.Title != "x" || e.Notes != "" || !e.Published.IsZero() {
		t.Errorf("read as %+v", e)
	}
	if e := one(`<title>x</title><itunes:episode>twelve</itunes:episode><itunes:season>-1</itunes:season><itunes:duration>soon</itunes:duration>`); e.Number != "" || e.Season != 0 || e.DurationMs != 0 {
		t.Errorf("read as %+v", e)
	}

	f := parse(t, openFeed+
		`<item><title>Picture first</title><enclosure url="https://cdn.example/p.jpg" type="image/jpeg"/><enclosure url="https://cdn.example/s.mp3" type="audio/mpeg"/></item>`+
		`<item><title>In media</title><media:content url="https://cdn.example/m.mp3" type="audio/mpeg"/></item>`+
		`<item><title>A video</title><enclosure url="https://cdn.example/v.mp4" type="video/mp4"/></item>`+
		`<item><title>No type</title><enclosure url="https://cdn.example/n.mp3"/></item>`+
		`<item><title>Not an address</title><enclosure url="file:///etc/passwd" type="audio/mpeg"/></item>`+
		`<item><title>A percent sign</title><enclosure url="https://cdn.example/100%.mp3"/></item>`+
		`<item><title>Same sound</title><enclosure url="https://cdn.example/n.mp3"/></item>`+closeFeed)
	var got []string
	for _, e := range f.Episodes {
		got = append(got, e.Title+" "+e.Media)
	}
	want := []string{"Picture first https://cdn.example/s.mp3", "In media https://cdn.example/m.mp3", "A video https://cdn.example/v.mp4", "No type https://cdn.example/n.mp3", "A percent sign https://cdn.example/100%25.mp3"}
	if !reflect.DeepEqual(got, want) {
		t.Errorf("the sound of each: %q\nwant %q", got, want)
	}
}

func TestDates(t *testing.T) {
	for s, want := range map[string]string{
		"Thu, 31 Dec 2026 09:45:00 +0000":       "2026-12-31T09:45:00Z",
		"Thu, 13 Sep 2018 10:24:00 +0000":       "2018-09-13T10:24:00Z", // (10:24:00 is not midnight)
		"Mon, 18 Feb 2013 00:24:00 -0000":       "2013-02-18T00:24:00Z",
		"Thu, 31 Dec 2026 24:00:00 +0000":       "2027-01-01T00:00:00Z",
		"31 Dec 2026 09:45 EST":                 "2026-12-31T14:45:00Z",
		"Thu, 31 Dec 2026 09:45:00 CEST":        "2026-12-31T07:45:00Z",
		"Thu, 31 Dec 2026 09:45:00 Z":           "2026-12-31T09:45:00Z",
		"Thurs, 1 Sept 2022 09:45:00 GMT":       "2022-09-01T09:45:00Z",
		"Thursday, 01 September 2022 9:45":      "2022-09-01T09:45:00Z",
		"Tue, 01 September 2022 09:45 PDT":      "2022-09-01T16:45:00Z", // (a Thursday: the day counts)
		"Thu, 1 Sep 22 09:45:00 +0100":          "2022-09-01T08:45:00Z",
		"September 1, 2022":                     "2022-09-01T00:00:00Z",
		"2022-09-01T09:45:00+02:00":             "2022-09-01T07:45:00Z",
		"2022-09-01T09:45:00.123Z":              "2022-09-01T09:45:00Z",
		"2022-09-01":                            "2022-09-01T00:00:00Z",
		"Thu, 31 Dec 2026 09:45:00 +0000 (UTC)": "2026-12-31T09:45:00Z",
		"":                                      "",
		"yesterday":                             "",
		"0001-01-01T00:00:00Z":                  "",
		"Thu, 32 Dec 2026 09:45:00 +0000":       "",
	} {
		at, ok := ParseDate(s)
		if got := at.Truncate(time.Second).Format(time.RFC3339); ok != (want != "") || ok && got != want {
			t.Errorf("%q is %v %s, want %q", s, ok, got, want)
		}
	}
}

func TestLengths(t *testing.T) {
	for s, want := range map[string]int64{
		"95": 95000, "95.5": 95500, "1:35": 95000, "62:03": 3723000, "1:02:03": 3723000, "01:02:03.250": 3723250, "01:02:03,250": 3723250, "1:00:00:01": 86401000,
		"": 0, "-5": 0, "1:-5": 0, "abc": 0, "1:2:3:4:5": 0, "NaN": 0, "1e300": 0, "Inf": 0, "999999999": 0, "1.5:30": 0,
	} {
		if got := duration(s); got != want {
			t.Errorf("%q is %d ms, want %d", s, got, want)
		}
	}
}
