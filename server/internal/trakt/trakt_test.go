package trakt

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"reflect"
	"strings"
	"sync"
	"testing"
	"time"
)

// A stand-in for Trakt that answers the three calls as its published contract says, and
// keeps what it was asked.
type standIn struct {
	t      *testing.T
	mu     sync.Mutex
	asked  []string
	header http.Header
	status int               // answer everything with this instead, when set
	retry  string            // Retry-After for a 429
	limit  string            // X-Ratelimit for a 429
	shows  map[string]string // "tmdb/4242" -> JSON of the lookup answer
}

func (s *standIn) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	s.asked = append(s.asked, r.URL.RequestURI())
	s.header = r.Header.Clone()
	status, retry, limit := s.status, s.retry, s.limit
	s.mu.Unlock()
	if status != 0 {
		if retry != "" {
			w.Header().Set("Retry-After", retry)
		}
		if limit != "" {
			w.Header().Set("X-Ratelimit", limit)
		}
		w.WriteHeader(status)
		return
	}
	switch {
	case strings.HasPrefix(r.URL.Path, "/search/"):
		body, ok := s.shows[strings.TrimPrefix(r.URL.Path, "/search/")]
		if body == "404" {
			w.WriteHeader(404)
			return
		}
		if !ok {
			body = "[]"
		}
		_, _ = w.Write([]byte(body))
	case r.URL.Path == "/shows/7001/seasons/1/episodes/3/comments/likes":
		w.Header().Set("X-Pagination-Page", r.URL.Query().Get("page"))
		w.Header().Set("X-Pagination-Limit", r.URL.Query().Get("limit"))
		w.Header().Set("X-Pagination-Page-Count", "3")
		w.Header().Set("X-Pagination-Item-Count", "42")
		_, _ = w.Write([]byte(`[{"id":8,"parent_id":0,"created_at":"2019-01-25T08:30:00.000Z","updated_at":"2019-01-26T08:30:00.000Z",
			"comment":"The lead is the best. [spoiler]She wins.[/spoiler]","spoiler":false,"review":false,"replies":2,"likes":17,"language":"en",
			"user_rating":9,"user_stats":{"rating":9,"play_count":1,"completed_count":1},
			"user":{"username":"sean","private":false,"deleted":false,"name":"Sean R","vip":true,"ids":{"slug":"sean","trakt":1}}}]`))
	case r.URL.Path == "/comments/8/replies":
		_, _ = w.Write([]byte(`[{"id":9,"parent_id":8,"created_at":"2019-01-25T09:00:00.000Z","updated_at":"2019-01-25T09:00:00.000Z",
			"comment":"Agreed.","spoiler":true,"review":false,"replies":0,"likes":1,"user_stats":{"play_count":0,"completed_count":0},
			"user":{"username":"anon","private":true,"deleted":false,"ids":{"trakt":2}}}]`))
	default:
		w.WriteHeader(404)
	}
}

func newStandIn(t *testing.T) (*standIn, *Client) {
	s := &standIn{t: t, shows: map[string]string{}}
	srv := httptest.NewServer(s)
	t.Cleanup(srv.Close)
	return s, New("the-client-id", "Roxy/test").At(srv.URL)
}

func ctx(t *testing.T) context.Context {
	c, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	t.Cleanup(cancel)
	return c
}

// Trakt's guide calls four headers required: every call carries them, and the key is the
// owner's own.
func TestEveryCallCarriesTheRequiredHeaders(t *testing.T) {
	s, c := newStandIn(t)
	if _, _, err := c.EpisodeComments(ctx(t), 7001, 1, 3, "likes", 1, 20); err != nil {
		t.Fatal(err)
	}
	want := map[string]string{"Trakt-Api-Key": "the-client-id", "Trakt-Api-Version": "2", "Content-Type": "application/json", "User-Agent": "Roxy/test"}
	for name, value := range want {
		if got := s.header.Get(name); got != value {
			t.Errorf("%s = %q, want %q", name, got, value)
		}
	}
}

func TestEpisodeCommentsAreReadWithWhereTheListStands(t *testing.T) {
	s, c := newStandIn(t)
	got, page, err := c.EpisodeComments(ctx(t), 7001, 1, 3, "likes", 2, 20)
	if err != nil {
		t.Fatal(err)
	}
	if want := "/shows/7001/seasons/1/episodes/3/comments/likes?limit=20&page=2"; s.asked[0] != want {
		t.Errorf("asked %s, want %s", s.asked[0], want)
	}
	if page != (Page{Page: 2, Limit: 20, Pages: 3, Items: 42}) {
		t.Errorf("page = %+v", page)
	}
	if len(got) != 1 {
		t.Fatalf("%d comments", len(got))
	}
	cm := got[0]
	if cm.ID != 8 || cm.Likes != 17 || cm.Replies != 2 || cm.Spoiler || cm.User.Name != "Sean R" || !cm.User.VIP || cm.UserRating == nil || *cm.UserRating != 9 {
		t.Errorf("comment read as %+v", cm)
	}
	if !cm.CreatedAt.Equal(time.Date(2019, 1, 25, 8, 30, 0, 0, time.UTC)) {
		t.Errorf("created %v", cm.CreatedAt)
	}
}

func TestRepliesAreRead(t *testing.T) {
	_, c := newStandIn(t)
	got, _, err := c.Replies(ctx(t), 8, 1, 50)
	if err != nil {
		t.Fatal(err)
	}
	if len(got) != 1 || got[0].ParentID != 8 || !got[0].Spoiler || !got[0].User.Private || got[0].UserRating != nil {
		t.Errorf("replies read as %+v", got)
	}
}

// A show is found by the ids other providers know it by, TMDB's first; an id Trakt does
// not have is passed over for the next.
func TestAShowIsFoundByTheIdsOthersKnowItBy(t *testing.T) {
	s, c := newStandIn(t)
	s.shows["tvdb/5151"] = `[{"type":"movie","score":1000},{"type":"show","score":1000,"show":{"title":"x","ids":{"trakt":7001,"slug":"the-show","tmdb":4242}}}]`
	show, err := c.FindShow(ctx(t), map[string]string{"tmdb": "4242", "tvdb": "5151", "imdb": "tt0004242", "anilist": "6161"})
	if err != nil {
		t.Fatal(err)
	}
	if show != (Show{ID: 7001, Slug: "the-show"}) {
		t.Errorf("found %+v", show)
	}
	if want := []string{"/search/tmdb/4242?type=show", "/search/tvdb/5151?type=show"}; !reflect.DeepEqual(s.asked, want) {
		t.Errorf("asked %v, want %v", s.asked, want)
	}
	// An id Trakt answers 404 for is passed over like one it finds nothing for.
	s.shows["tmdb/7"], s.shows["imdb/tt7"] = "404", `[{"type":"show","show":{"ids":{"trakt":77,"slug":"seven"}}}]`
	if show, err := c.FindShow(ctx(t), map[string]string{"tmdb": "7", "imdb": "tt7"}); err != nil || show.ID != 77 {
		t.Errorf("after a 404 for the first id: %+v, %v", show, err)
	}
	// Only a show is the show: an episode that names its show, or a show without an id, is not it.
	s.shows["tmdb/9"] = `[{"type":"episode","show":{"ids":{"trakt":555,"slug":"an-episodes-show"}}},{"type":"show","show":{"ids":{"trakt":0,"slug":"no-id"}}},{"type":"show","show":{"ids":{"trakt":99,"slug":"nine"}}}]`
	if show, err := c.FindShow(ctx(t), map[string]string{"tmdb": "9"}); err != nil || show != (Show{ID: 99, Slug: "nine"}) {
		t.Errorf("among other kinds of answer: %+v, %v", show, err)
	}
	if _, err := c.FindShow(ctx(t), map[string]string{"tmdb": "1", "anilist": "5"}); !errors.Is(err, ErrNotFound) {
		t.Errorf("a show Trakt does not have: %v", err)
	}
	if _, err := c.FindShow(ctx(t), map[string]string{}); !errors.Is(err, ErrNotFound) {
		t.Errorf("a show with no ids: %v", err)
	}
}

func TestTraktsRefusalsAreToldApart(t *testing.T) {
	s, c := newStandIn(t)
	s.status = 404
	if _, _, err := c.EpisodeComments(ctx(t), 1, 1, 1, "likes", 1, 10); !errors.Is(err, ErrNotFound) {
		t.Errorf("404: %v", err)
	}
	for _, code := range []int{401, 403} {
		s.status = code
		if _, _, err := c.EpisodeComments(ctx(t), 1, 1, 1, "likes", 1, 10); !errors.Is(err, ErrKey) {
			t.Errorf("%d: %v", code, err)
		}
	}
	s.status, s.retry, s.limit = 429, "37", `{"name":"UNAUTHED_API_GET_LIMIT","period":300,"limit":500,"remaining":0}`
	var limited *RateLimited
	if _, _, err := c.EpisodeComments(ctx(t), 1, 1, 1, "likes", 1, 10); !errors.As(err, &limited) || limited.RetryAfter != 37*time.Second || !strings.Contains(limited.Limit, "UNAUTHED_API_GET_LIMIT") {
		t.Errorf("429: %v (%+v)", err, limited)
	}
	s.status, s.retry = 502, ""
	if _, _, err := c.EpisodeComments(ctx(t), 1, 1, 1, "likes", 1, 10); err == nil || errors.Is(err, ErrNotFound) || errors.Is(err, ErrKey) {
		t.Errorf("502: %v", err)
	}
}

// Nothing is asked of Trakt without a key, or in an order it does not have.
func TestNothingIsAskedWithoutAKeyOrInAnUnknownOrder(t *testing.T) {
	s, c := newStandIn(t)
	if _, _, err := c.EpisodeComments(ctx(t), 1, 1, 1, "best", 1, 10); err == nil {
		t.Error("an order Trakt does not have was asked for")
	}
	none := New("  ", "Roxy/test").At(c.base)
	if none.Enabled() {
		t.Error("a blank key counts as a key")
	}
	if _, _, err := none.EpisodeComments(ctx(t), 1, 1, 1, "likes", 1, 10); !errors.Is(err, ErrKey) {
		t.Errorf("without a key: %v", err)
	}
	if len(s.asked) != 0 {
		t.Errorf("Trakt was asked %v", s.asked)
	}
	var nobody *Client
	if nobody.Enabled() {
		t.Error("no client counts as enabled")
	}
}

// The key goes to Trakt and nowhere else: an answer that points elsewhere is not followed.
func TestARedirectIsNotFollowedWithTheKey(t *testing.T) {
	var elsewhere int
	other := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { elsewhere++ }))
	defer other.Close()
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { http.Redirect(w, r, other.URL+"/x", http.StatusFound) }))
	defer srv.Close()
	var asked int
	gated := New("the-client-id", "Roxy/test").At(srv.URL).Gated(func(context.Context) error { asked++; return nil })
	if _, _, err := gated.Replies(ctx(t), 8, 1, 10); err == nil {
		t.Error("a redirect was taken for an answer")
	}
	if asked != 1 {
		t.Errorf("the request went out %d times, want once", asked)
	}
	if elsewhere != 0 {
		t.Errorf("the other server was asked %d times", elsewhere)
	}
}

func TestSpoilerTagsCutACommentIntoParts(t *testing.T) {
	cases := []struct {
		text string
		want []Part
	}{
		{"Plain words.", []Part{{Text: "Plain words."}}},
		{"The lead is the best. [spoiler]She wins.[/spoiler]", []Part{{Text: "The lead is the best. "}, {Text: "She wins.", Spoiler: true}}},
		{"[spoiler]All of it[/spoiler]", []Part{{Text: "All of it", Spoiler: true}}},
		{"a [SPOILER]b[/Spoiler] c [spoiler]d[/spoiler]", []Part{{Text: "a "}, {Text: "b", Spoiler: true}, {Text: " c "}, {Text: "d", Spoiler: true}}},
		{"never closed [spoiler]the rest", []Part{{Text: "never closed "}, {Text: "the rest", Spoiler: true}}},
		{"empty [spoiler][/spoiler] tags", []Part{{Text: "empty "}, {Text: " tags"}}},
		{"a stray [/spoiler] is text", []Part{{Text: "a stray [/spoiler] is text"}}},
		{"", nil},
	}
	for _, c := range cases {
		if got := Parts(c.text); !reflect.DeepEqual(got, c.want) {
			t.Errorf("Parts(%q) = %+v, want %+v", c.text, got, c.want)
		}
	}
}

// The key is in one header of the request to Trakt and nowhere else: not in the address
// asked for, and not in any error (errors are logged, and shown to the owner).
func TestTheKeyIsInNoAddressAndNoError(t *testing.T) {
	const key = "a-secret-client-id-0123456789"
	s := &standIn{t: t, shows: map[string]string{}}
	srv := httptest.NewServer(s)
	t.Cleanup(srv.Close)
	c := New(key, "Roxy/test").At(srv.URL)
	var errs []error
	for _, status := range []int{0, 401, 403, 404, 429, 500} {
		s.mu.Lock()
		s.status = status
		s.mu.Unlock()
		_, _, err := c.EpisodeComments(ctx(t), 7001, 1, 3, "likes", 1, 20)
		errs = append(errs, err)
		_, err = c.FindShow(ctx(t), map[string]string{"tmdb": "4242"})
		errs = append(errs, err)
	}
	_, _, err := New(key, "Roxy/test").At("http://127.0.0.1:1").Replies(ctx(t), 8, 1, 10) // nobody listens there
	if err == nil {
		t.Fatal("an ask of nobody succeeded")
	}
	errs = append(errs, err)
	for _, err := range errs {
		if err != nil && strings.Contains(err.Error(), key) {
			t.Errorf("an error names the key: %v", err)
		}
	}
	if s.header.Get("trakt-api-key") != key {
		t.Error("the key did not go out in its header")
	}
	for _, a := range s.asked {
		if strings.Contains(a, key) {
			t.Errorf("an address holds the key: %s", a)
		}
	}
}

// Only something shaped like a client id is ever sent: a line break or a space in it
// could not be a key, and is not put into a request.
func TestOnlySomethingShapedLikeAKeyIsSent(t *testing.T) {
	s, _ := newStandIn(t)
	for _, odd := range []string{"short", "has a space in it", "a-key\r\nX-Evil: 1", "a-key\x00more", "ключ-ключ-ключ", strings.Repeat("a", 201)} {
		if ValidKey(odd) {
			t.Errorf("%q passes for a key", odd)
		}
		srv := httptest.NewServer(s)
		_, _, err := New(odd, "Roxy/test").At(srv.URL).Replies(ctx(t), 8, 1, 10)
		srv.Close()
		if !errors.Is(err, ErrKey) {
			t.Errorf("%q: %v", odd, err)
		}
	}
	if len(s.asked) != 0 {
		t.Errorf("something was sent: %v", s.asked)
	}
	for _, good := range []string{"the-client-id", "Abc123_-.xyzABC0123456789abcdefghijklmnopqrs", strings.Repeat("0123456789abcdef", 4)} {
		if !ValidKey(good) {
			t.Errorf("%q does not pass for a key", good)
		}
	}
}

// A gate stands before every request: what it refuses is not sent, and each id a show is
// looked up by passes it on its own.
func TestAGateStandsBeforeEveryRequest(t *testing.T) {
	s, c := newStandIn(t)
	enough := errors.New("enough")
	passed := 0
	gated := c.Gated(func(context.Context) error {
		if passed >= 2 {
			return enough
		}
		passed++
		return nil
	})
	if _, err := gated.FindShow(ctx(t), map[string]string{"tmdb": "1", "tvdb": "2", "imdb": "tt3"}); !errors.Is(err, enough) {
		t.Errorf("the third lookup: %v", err)
	}
	if len(s.asked) != 2 {
		t.Errorf("%d requests went out, the gate let 2 pass: %v", len(s.asked), s.asked)
	}
	if _, _, err := gated.EpisodeComments(ctx(t), 7001, 1, 3, "likes", 1, 20); !errors.Is(err, enough) {
		t.Errorf("after the gate shut: %v", err)
	}
	if len(s.asked) != 2 {
		t.Errorf("a refused request was sent: %v", s.asked)
	}
}
