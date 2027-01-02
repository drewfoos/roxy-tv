package listen

import (
	"encoding/json"
	"strings"
	"testing"
	"time"
	"unicode/utf8"
)

// Everything read here was written by strangers.

func FuzzParseFeed(f *testing.F) {
	f.Add([]byte(openFeed + item(`<title>One</title><pubDate>Thu, 31 Dec 2026 09:45:00 +0000</pubDate>`) + closeFeed))
	f.Add([]byte(`<?xml version="1.0" encoding="UTF-16"?><rss><channel><title>x&#11;</title></channel></rss>`))
	f.Add([]byte("\xff\xfe<\x00r\x00s\x00s\x00>\x00"))
	f.Add([]byte(`<feed xmlns="http://www.w3.org/2005/Atom"><entry><link rel="enclosure" href="https://a.example/1.mp3"/></entry></feed>`))
	f.Fuzz(func(t *testing.T, data []byte) {
		got, err := ParseFeed(strings.NewReader(string(data)), nil)
		if err != nil {
			return
		}
		for _, e := range got.Episodes {
			if e.Title == "" || !strings.HasPrefix(e.Media, "http") || e.DurationMs < 0 || e.Season < 0 {
				t.Errorf("an episode as no reader of it expects one: %+v", e)
			}
			if !utf8.ValidString(e.Title + e.Notes + e.GUID) {
				t.Errorf("words that are no UTF-8: %q %q %q", e.Title, e.Notes, e.GUID)
			}
		}
	})
}

func FuzzParseDate(f *testing.F) {
	for _, s := range []string{"Thu, 31 Dec 2026 09:45:00 +0000", "2022-09-01T09:45:00.123Z", "1 Sept 22 24:00 EST", ""} {
		f.Add(s)
	}
	f.Fuzz(func(t *testing.T, s string) {
		if at, ok := ParseDate(s); ok && (at.Year() < 1989 || at.Year() > 2201 || at.Location() != time.UTC) {
			t.Errorf("%q is %v", s, at)
		}
	})
}

func FuzzClock(f *testing.F) {
	for _, s := range []string{"95", "1:02:03", "1:2:3:4", "0.5", "1e9"} {
		f.Add(s)
	}
	f.Fuzz(func(t *testing.T, s string) {
		if at, _ := clock(s); at < 0 || at > longest.Milliseconds() {
			t.Errorf("%q is %d", s, at)
		}
	})
}

func FuzzNotes(f *testing.F) {
	f.Add(`<p>See <a href="https://a.example">this</a> at 12:30<br>https://b.example</p>`, int64(3600000))
	f.Add("0:00 a\n1:00 b\n2:00 c", int64(3600000))
	f.Add(`<script><p>x</script><a href=javascript:x>y`, int64(0))
	f.Fuzz(func(t *testing.T, s string, length int64) {
		blocks := Notes(s, length)
		for _, b := range blocks {
			if len(b.Spans) == 0 {
				t.Error("a paragraph with nothing in it")
			}
			for _, sp := range b.Spans {
				if l := strings.ToLower(sp.Href); l != "" && !strings.HasPrefix(l, "http://") && !strings.HasPrefix(l, "https://") && !strings.HasPrefix(l, "mailto:") {
					t.Errorf("a link to %q", sp.Href)
				}
				if sp.AtMs != nil && (*sp.AtMs < 0 || *sp.AtMs >= length) {
					t.Errorf("a time outside it: %d", *sp.AtMs)
				}
			}
		}
		if _, err := json.Marshal(blocks); err != nil {
			t.Error(err)
		}
		orderly(t, TidyChapters(ChaptersInNotes(blocks), length))
	})
}

func FuzzChaptersJSON(f *testing.F) {
	f.Add([]byte(`{"chapters":[{"startTime":0,"title":"A"},{"startTime":61.25,"title":"B","toc":true}]}`))
	f.Fuzz(func(t *testing.T, data []byte) {
		if c, err := ChaptersJSON(data); err == nil {
			orderly(t, TidyChapters(c, 0))
		}
	})
}

func orderly(t *testing.T, all []Chapter) {
	for i, c := range all {
		if c.Title == "" || i == 0 && c.StartMs != 0 || i > 0 && c.StartMs <= all[i-1].StartMs {
			t.Errorf("chapters no reader of them expects: %v", all)
		}
	}
}

func FuzzReadOPML(f *testing.F) {
	f.Add([]byte(`<opml><body><outline text="One" xmlUrl="https://one.example/feed"/></body></opml>`))
	f.Fuzz(func(t *testing.T, data []byte) {
		got, _ := ReadOPML(strings.NewReader(string(data)))
		for _, s := range got {
			if !strings.HasPrefix(s.Address, "http") {
				t.Errorf("a show at %q", s.Address)
			}
		}
	})
}
