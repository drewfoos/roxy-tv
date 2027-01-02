package listen

import (
	"bytes"
	"encoding/json"
	"reflect"
	"strings"
	"testing"
)

// shown is the blocks as one string: kind, then its spans, links as [words](address), times
// as {words=ms}, bold as *words*.
func shown(blocks []Block) string {
	var b strings.Builder
	for _, k := range blocks {
		b.WriteString(k.Kind + ":")
		for _, s := range k.Spans {
			w := s.Text
			if s.Bold {
				w = "*" + w + "*"
			}
			switch {
			case s.Href != "":
				w = "[" + w + "](" + s.Href + ")"
			case s.AtMs != nil:
				n, _ := json.Marshal(*s.AtMs)
				w = "{" + w + "=" + string(n) + "}"
			}
			b.WriteString(w)
		}
		b.WriteString("\n")
	}
	return b.String()
}

func TestNotes(t *testing.T) {
	const hour = 3600000
	for _, c := range []struct{ name, in, want string }{
		{"paragraphs", "<p>One\n  two</p><p>Three &amp; four</p>", "p:One two\np:Three & four\n"},
		{"plain text keeps its lines", "One\nTwo\n\nThree", "p:One\np:Two\np:Three\n"},
		{"plain text with a link in it keeps its lines", "One <a href=\"https://a.example\">a</a>\nTwo", "p:One [a](https://a.example)\np:Two\n"},
		{"lists and headings", "<h2>Links</h2><ul><li>A</li><li>B</li></ul>after", "h:Links\nli:A\nli:B\np:after\n"},
		{"line breaks", "a<br>b<br/>c", "p:a\np:b\np:c\n"},
		{"bold", "<p>a <strong>b</strong> c</p>", "p:a *b* c\n"},
		{"a link", `<p>See <a class="x" href='https://a.example/?a=1&amp;b=2'>this</a>.</p>`, "p:See [this](https://a.example/?a=1&b=2).\n"},
		{"a bare address", "see https://a.example/x.\nok", "p:see [https://a.example/x](https://a.example/x).\np:ok\n"},
		{"no script is a link", `<p><a href="javascript:alert(1)">x</a><a href=" JAVA&#09;script:alert(1)">y</a><a href="data:text/html,x">z</a></p>`, "p:xyz\n"},
		{"what is not for reading", "<p>a</p><script>alert('<p>x</p>')</script><style>p{}</style><!-- <p>no</p> --><p>b</p>", "p:a\np:b\n"},
		{"a script that never ends", "<p>a</p><script>alert(1)", "p:a\n"},
		{"times", "<p>0:00 Start, 12:30 then 1:02:03 and 59:59</p>", "p:{0:00=0} Start, {12:30=750000} then 1:02:03 and {59:59=3599000}\n"},
		{"not a time", "<p>10:30:00:12 and https://a.example/12:30 and 12:345</p>", "p:10:30:00:12 and [https://a.example/12:30](https://a.example/12:30) and 12:345\n"},
		{"less than", "<p>1 < 2 and 3 > 2</p>", "p:1 < 2 and 3 > 2\n"},
		{"nothing", "<p> </p><br>&nbsp;", ""},
	} {
		if got := shown(Notes(c.in, hour)); got != c.want {
			t.Errorf("%s: %q\nwant %q", c.name, got, c.want)
		}
	}
	if got := shown(Notes("12:30 x", 0)); got != "p:12:30 x\n" {
		t.Errorf("a time in an episode whose length is not known: %q", got)
	}
}

func TestChapters(t *testing.T) {
	got := TidyChapters([]Chapter{{StartMs: 60000, Title: "B"}, {StartMs: 1000, Title: " A  a "}, {StartMs: 60050, Title: "the same place"}, {StartMs: -5, Title: "before"}, {StartMs: 7200000, Title: "after the end"}, {StartMs: 90000, Title: ""}}, 3600000)
	if want := []Chapter{{StartMs: 0, Title: "A a"}, {StartMs: 60000, Title: "B"}, {StartMs: 90000, Title: "Chapter 3"}}; !reflect.DeepEqual(got, want) {
		t.Errorf("tidied to %v, want %v", got, want)
	}
	if got := TidyChapters([]Chapter{{StartMs: 0, Title: "All of it"}}, 1000); got != nil {
		t.Errorf("one chapter is none: %v", got)
	}
	if got := TidyChapters([]Chapter{{StartMs: 60000, Title: "A"}, {StartMs: 90000, Title: "B"}}, 0); len(got) != 3 || got[0] != (Chapter{StartMs: 0, Title: "Start"}) {
		t.Errorf("what comes before the first chapter belongs to none: %v", got)
	}

	in := func(s string) []Chapter { return ChaptersInNotes(Notes(s, 3600000)) }
	if got, want := in("About it.\n00:00 Intro\n(12:30) - The middle\n<b>40:00</b>: The end\nThanks"), []Chapter{{StartMs: 0, Title: "Intro"}, {StartMs: 750000, Title: "The middle"}, {StartMs: 2400000, Title: "The end"}}; !reflect.DeepEqual(got, want) {
		t.Errorf("in the notes: %v, want %v", got, want)
	}
	for name, s := range map[string]string{
		"two are no list":        "0:00 a\n10:00 b",
		"not in order":           "0:00 a\n10:00 b\n5:00 c",
		"in the middle of words": "we said at 0:10 a\nand at 1:00 b\nand at 2:00 c",
		"begins far in":          "10:00 a\n11:00 b\n12:00 c",
	} {
		if got := in(s); got != nil {
			t.Errorf("%s: %v", name, got)
		}
	}

	got, err := ChaptersJSON([]byte(`{"version":"1.2.0","chapters":[{"startTime":0,"title":"A"},{"startTime":30.5,"title":"a picture","toc":false},{"startTime":61.25,"title":"B &amp; C"},{"startTime":1e300,"title":"D"}]}`))
	if want := []Chapter{{StartMs: 0, Title: "A"}, {StartMs: 61250, Title: "B & C"}}; err != nil || !reflect.DeepEqual(got, want) {
		t.Errorf("from the file: %v %v, want %v", got, err, want)
	}
	if _, err := ChaptersJSON([]byte("<html>")); err == nil {
		t.Error("a page was read as chapters")
	}
}

func TestOPML(t *testing.T) {
	got, err := ReadOPML(strings.NewReader(`<?xml version="1.0"?><opml version="1.0"><head><title>x</title></head><body>
<outline text="News"><outline type="rss" text="One &amp; only" xmlUrl="https://one.example/feed" htmlUrl="https://one.example"/></outline>
<outline text="Two" XMLURL="feed://two.example/rss"/><outline text="again" xmlUrl="https://one.example/feed"/><outline text="bad" xmlUrl="file:///etc/passwd"/></body></opml>`))
	want := []Followed{{"One & only", "https://one.example/feed", "https://one.example"}, {"Two", "https://two.example/rss", ""}}
	if err != nil || !reflect.DeepEqual(got, want) {
		t.Fatalf("read as %q %v", got, err)
	}
	var b bytes.Buffer
	if err := WriteOPML(&b, got); err != nil {
		t.Fatal(err)
	}
	if back, err := ReadOPML(&b); err != nil || !reflect.DeepEqual(back, want) {
		t.Errorf("written and read again: %q %v", back, err)
	}
	if _, err := ReadOPML(strings.NewReader("<html><body>no</body></html>")); err == nil {
		t.Error("a page was read as a list of shows")
	}
}

func TestAddresses(t *testing.T) {
	for in, want := range map[string]string{
		"https://a.example/feed":      "https://a.example/feed",
		" http://a.example/feed ":     "http://a.example/feed",
		"a.example/feed":              "https://a.example/feed",
		"feed://a.example/feed":       "https://a.example/feed",
		"feed:https://a.example/feed": "https://a.example/feed",
		"itpc://a.example/feed":       "https://a.example/feed",
		"the daily":                   "", "daily": "", "": "", "file:///etc/passwd": "", "/etc/passwd": "", "javascript:alert(1)": "", "ftp://a.example/x": "",
	} {
		if got := Address(in); got != want {
			t.Errorf("%q is %q, want %q", in, got, want)
		}
	}
}
