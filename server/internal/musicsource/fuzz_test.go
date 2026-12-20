package musicsource

import (
	"bytes"
	"context"
	"io"
	"net/http"
	"testing"
)

// answering is a transport that answers every request with the same bytes.
type answering struct {
	status int
	body   []byte
}

func (a answering) RoundTrip(r *http.Request) (*http.Response, error) {
	return &http.Response{StatusCode: a.status, Header: http.Header{"Content-Type": {"application/json"}}, Body: io.NopCloser(bytes.NewReader(a.body)), Request: r}, nil
}

// Whatever a source answers, to any call: nothing panics, and what is read is held to
// what it may be (every ref one that may go into a path, every string clean and short,
// every list short, every number sane).
func FuzzAnswer(f *testing.F) {
	for _, seed := range []string{
		`{"name":"S","version":"1","protocol":1,"can":["similar","fetch"]}`,
		`{"can":{"similar":true}}`,
		`{"songs":[{"ref":"a","title":"T","artists":[{"name":"A","ref":"x"},"B"],"album":{"title":"Al","ref":"b"},"seconds":200,"year":2020,"art":"k"}]}`,
		`{"songs":[null,{"ref":"a","title":"T","artists":"One","album":"Al","seconds":"1e3","year":"2020"}]}`,
		`{"songs":[{"ref":"../x","title":"T"}],"albums":[{"ref":"b","title":"B","kind":"EP","songs":3}],"artists":[{"ref":"c","name":"C","art":"a/b"}]}`,
		`{"artist":{"ref":"a","name":"N"},"songs":[],"albums":[],"singles":[{"ref":"s","title":"S","year":1e99}],"similar":[{"ref":"z","name":"Z"}]}`,
		`{"album":{"ref":"a","title":"N","artists":[1,2,{}]},"songs":[{"ref":"r","title":"t","artists":[[]]}]}`,
		`{"fetches":[{"id":"f1","ref":"r","state":"later","when":"2026-12-20T03:00:00Z","reason":"refused","error":"x","progress":0.4,"arrived":{"title":"T","artists":["A"],"album":"B","seconds":3,"codec":"opus"}}]}`,
		`{"fetches":[{"id":"f1","state":"done","when":12,"progress":"half","arrived":null}]}`,
		`{"id":"f1"}`, `{"id":"../f1"}`, `[]`, `null`, `{"songs":"none"}`, `{"songs":[{"ref":{},"title":[]}]}`, "\xff\xfe", ``,
	} {
		f.Add(200, []byte(seed))
		f.Add(503, []byte(seed))
	}
	f.Fuzz(func(t *testing.T, status int, body []byte) {
		if status < 100 || status > 599 {
			status = 200
		}
		c := New(Config{URL: "http://source.invalid", APIKey: "k"})
		c.hc.Transport = answering{status: status, body: body}
		ctx := context.Background()
		text := func(what, s string) {
			if s != Text(s) {
				t.Fatalf("%s was kept as it came: %q", what, s)
			}
		}
		ref := func(what, s string) {
			if s != "" && !ValidRef(s) {
				t.Fatalf("%s is no ref and was kept: %q", what, s)
			}
		}
		named := func(list NamedList) {
			if len(list) > 20 {
				t.Fatalf("%d artists kept", len(list))
			}
			for _, n := range list {
				text("an artist's name", n.Name)
				ref("an artist's ref", n.Ref)
				if n.Name == "" {
					t.Fatal("an artist with no name was kept")
				}
			}
		}
		songs := func(list []Song) {
			if len(list) > MaxList {
				t.Fatalf("%d songs kept", len(list))
			}
			for _, s := range list {
				if !ValidRef(s.Ref) || s.Title == "" {
					t.Fatalf("a song with no ref or no title was kept: %+v", s)
				}
				text("a title", s.Title)
				ref("a picture key", s.Art)
				named(s.Artists)
				if s.Album != nil {
					text("an album's title", s.Album.Title)
					ref("an album's ref", s.Album.Ref)
				}
				if s.Seconds < 0 || s.Seconds > 86400 || s.Year < 0 || s.Year > 9999 {
					t.Fatalf("a song's numbers were kept as they came: %+v", s)
				}
			}
		}
		albums := func(list []Album) {
			if len(list) > MaxList {
				t.Fatalf("%d albums kept", len(list))
			}
			for _, a := range list {
				if !ValidRef(a.Ref) || a.Title == "" || (a.Kind != "album" && a.Kind != "single" && a.Kind != "ep") {
					t.Fatalf("an album was kept as it came: %+v", a)
				}
				text("an album's title", a.Title)
				ref("an album's picture", a.Art)
				named(a.Artists)
			}
		}
		artists := func(list []Artist) {
			if len(list) > MaxList {
				t.Fatalf("%d artists kept", len(list))
			}
			for _, a := range list {
				if !ValidRef(a.Ref) || a.Name == "" {
					t.Fatalf("an artist was kept as it came: %+v", a)
				}
				text("an artist's name", a.Name)
				ref("an artist's picture", a.Art)
			}
		}
		if about, err := c.About(ctx); err == nil {
			text("the source's name", about.Name)
			text("the source's version", about.Version)
			for w := range about.Can {
				if !canWords[w] {
					t.Fatalf("a thing the source can do that is none: %q", w)
				}
			}
		}
		if list, err := c.Similar(ctx, []Seed{{Title: "t"}}, 10); err == nil {
			songs(list)
		}
		if list, err := c.Resolve(ctx, []Seed{{Title: "a"}, {Title: "b"}}); err == nil {
			if len(list) != 2 {
				t.Fatalf("two songs asked, %d answered", len(list))
			}
			for _, s := range list {
				if s != nil {
					songs([]Song{*s})
				}
			}
		}
		if found, err := c.Search(ctx, "q", 10); err == nil {
			songs(found.Songs)
			albums(found.Albums)
			artists(found.Artists)
		}
		if page, err := c.Artist(ctx, "a"); err == nil {
			artists([]Artist{page.Artist})
			songs(page.Songs)
			albums(page.Albums)
			albums(page.Singles)
			artists(page.Similar)
		}
		if page, err := c.Album(ctx, "a"); err == nil {
			albums([]Album{page.Album})
			songs(page.Songs)
		}
		if id, err := c.Fetch(ctx, "a", "who"); err == nil && !ValidRef(id) {
			t.Fatalf("a fetch id that is none was taken: %q", id)
		}
		if list, err := c.Fetches(ctx, []string{"f1"}); err == nil {
			if len(list) > MaxList {
				t.Fatalf("%d fetches kept", len(list))
			}
			for _, f := range list {
				ref("a fetch's ref", f.Ref)
				text("a fetch's error", f.Error)
				if !ValidRef(f.ID) || f.Reason != word(f.Reason) || f.Progress < 0 || f.Progress > 1 {
					t.Fatalf("a fetch was kept as it came: %+v", f)
				}
				switch f.State {
				case FetchWaiting, FetchFetching, FetchDone, FetchFailed, FetchLater:
				default:
					t.Fatalf("a state that is none was kept: %q", f.State)
				}
				if a := f.Arrived; a != nil {
					text("what arrived", a.Title)
					text("what arrived", a.Album)
					for _, n := range a.Artists {
						text("what arrived", n)
					}
					if a.Codec != word(a.Codec) || a.Seconds < 0 || a.Seconds > 86400 || len(a.Artists) > 20 {
						t.Fatalf("what arrived was kept as it came: %+v", a)
					}
				}
			}
		}
		_ = c.GiveUp(ctx, "f1")
		_, _ = c.Picture(ctx, "k")
	})
}
