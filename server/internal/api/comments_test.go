package api

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/go-chi/chi/v5"

	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

// A stand-in for Trakt, answering as its published contract says: one show (TMDB 4242),
// whose season 1 episode 3 has three comments, and whose comment 8 has a reply.
type fakeTrakt struct {
	mu      sync.Mutex
	asked   []string
	keys    map[string]bool // the last API key seen on each kind of call
	status  int             // answer comment calls with this instead, when set
	retry   string
	goodKey string
}

func (f *fakeTrakt) calls(prefix string) int {
	f.mu.Lock()
	defer f.mu.Unlock()
	n := 0
	for _, a := range f.asked {
		if strings.HasPrefix(a, prefix) {
			n++
		}
	}
	return n
}

func (f *fakeTrakt) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	f.mu.Lock()
	f.asked = append(f.asked, r.URL.RequestURI())
	status, retry := f.status, f.retry
	f.mu.Unlock()
	if r.Header.Get("trakt-api-key") != f.goodKey || r.Header.Get("trakt-api-version") != "2" {
		w.WriteHeader(403)
		return
	}
	one := func(id int, text string, spoiler bool, likes, replies int, name string) string {
		return fmt.Sprintf(`{"id":%d,"parent_id":0,"created_at":"2019-01-25T08:30:00.000Z","updated_at":"2019-01-25T08:30:00.000Z","comment":%q,
			"spoiler":%v,"review":false,"replies":%d,"likes":%d,"user_rating":8,"user_stats":{"play_count":1,"completed_count":1},
			"user":{"username":"user%d","private":false,"deleted":false,"name":%q,"vip":false,"ids":{"slug":"u","trakt":%d}}}`, id, text, spoiler, replies, likes, id, name, id)
	}
	switch {
	case r.URL.Path == "/search/tmdb/4242":
		_, _ = w.Write([]byte(`[{"type":"show","score":1000,"show":{"title":"The Show","ids":{"trakt":7001,"slug":"the-show","tmdb":4242}}}]`))
	case strings.HasPrefix(r.URL.Path, "/search/"):
		_, _ = w.Write([]byte(`[]`))
	case status != 0:
		if retry != "" {
			w.Header().Set("Retry-After", retry)
		}
		w.WriteHeader(status)
	case strings.HasPrefix(r.URL.Path, "/shows/7001/seasons/1/episodes/3/comments/"):
		w.Header().Set("X-Pagination-Page", r.URL.Query().Get("page"))
		w.Header().Set("X-Pagination-Page-Count", "1")
		w.Header().Set("X-Pagination-Item-Count", "3")
		_, _ = w.Write([]byte("[" + one(8, "The best episode. [spoiler]She wins.[/spoiler]", false, 17, 1, "Sean R") + "," +
			one(9, "What an ending!", true, 4, 0, "") + "," + one(10, "<b>bold</b> & *markdown*", false, 0, 0, "Kim") + "]"))
	case r.URL.Path == "/comments/8/replies":
		_, _ = w.Write([]byte("[" + one(11, "Agreed.", false, 1, 0, "Lee") + "]"))
	default:
		w.WriteHeader(404)
	}
}

type commentsWorld struct {
	st    *store.Store
	s     *Server
	trakt *fakeTrakt
	user  *model.User
	admin *model.User
	scope string
}

func newCommentsWorld(t *testing.T, key string) *commentsWorld {
	t.Helper()
	ctx := context.Background()
	st, err := store.Open(filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
	lib := &model.Library{Name: "Anime", Kind: model.KindSeries, Root: "/a"}
	if err := st.CreateLibrary(ctx, lib); err != nil {
		t.Fatal(err)
	}
	admin := &model.User{ID: "a1", Name: "owner", IsAdmin: true}
	user := &model.User{ID: "u1", Name: "somebody"}
	for _, u := range []*model.User{admin, user} {
		if err := st.CreateUser(ctx, u); err != nil {
			t.Fatal(err)
		}
	}
	scope, err := st.DefaultProfileID(ctx, user.ID)
	if err != nil {
		t.Fatal(err)
	}
	up := func(it *model.Item) {
		t.Helper()
		if err := st.UpsertItem(ctx, it); err != nil {
			t.Fatal(err)
		}
	}
	series, season, n1, n3, n4 := "show", "sea1", 1, 3, 4
	up(&model.Item{ID: series, GUID: "g-show", LibraryID: lib.ID, Type: model.TypeSeries, Title: "The Show",
		ProviderIDs: map[string]string{"tmdb": "4242", "tvdb": "5151", "anilist": "6161"}})
	up(&model.Item{ID: "nowhere", GUID: "g-nowhere", LibraryID: lib.ID, Type: model.TypeSeries, Title: "A Fan Edit", ProviderIDs: map[string]string{"tmdb": "5"}})
	up(&model.Item{ID: season, GUID: "g-sea1", LibraryID: lib.ID, Type: model.TypeSeason, ParentID: &series, IndexAired: &n1, Title: "Season 1"})
	nowhere := "nowhere"
	up(&model.Item{ID: "sea-n", GUID: "g-sea-n", LibraryID: lib.ID, Type: model.TypeSeason, ParentID: &nowhere, IndexAired: &n1, Title: "Season 1"})
	seaN := "sea-n"
	up(&model.Item{ID: "e3", GUID: "g-e3", LibraryID: lib.ID, Type: model.TypeEpisode, ParentID: &season, SeasonAired: &n1, IndexAired: &n3, Title: "Three"})
	up(&model.Item{ID: "e4", GUID: "g-e4", LibraryID: lib.ID, Type: model.TypeEpisode, ParentID: &season, SeasonAired: &n1, IndexAired: &n4, Title: "Four"})
	up(&model.Item{ID: "en", GUID: "g-en", LibraryID: lib.ID, Type: model.TypeEpisode, ParentID: &seaN, SeasonAired: &n1, IndexAired: &n1, Title: "Elsewhere"})
	ft := &fakeTrakt{goodKey: "good-key"}
	srv := httptest.NewServer(ft)
	t.Cleanup(srv.Close)
	s := &Server{store: st, comments: &commentBoard{base: srv.URL}}
	if key != "" {
		if err := st.SetSetting(ctx, "trakt", TraktSettings{ClientID: key}); err != nil {
			t.Fatal(err)
		}
	}
	return &commentsWorld{st: st, s: s, trakt: ft, user: user, admin: admin, scope: scope}
}

func (w *commentsWorld) call(t *testing.T, as *model.User, method string, handler http.HandlerFunc, url, id string, body any) (int, []byte) {
	t.Helper()
	var rd *bytes.Reader
	if body != nil {
		b, _ := json.Marshal(body)
		rd = bytes.NewReader(b)
	} else {
		rd = bytes.NewReader(nil)
	}
	req := httptest.NewRequest(method, url, rd)
	rc := chi.NewRouteContext()
	rc.URLParams.Add("id", id)
	req = req.WithContext(context.WithValue(req.Context(), chi.RouteCtxKey, rc))
	req = req.WithContext(auth.WithPrincipal(req.Context(), &model.Principal{UserID: as.ID, User: as, ScopeID: w.scope, IsAdmin: as.IsAdmin}))
	rec := httptest.NewRecorder()
	handler(rec, req)
	return rec.Code, rec.Body.Bytes()
}

func (w *commentsWorld) comments(t *testing.T, id, query string) commentsJSON {
	t.Helper()
	code, body := w.call(t, w.user, http.MethodGet, w.s.itemComments, "/v1/items/"+id+"/comments"+query, id, nil)
	if code != 200 {
		t.Fatalf("comments of %s: %d %s", id, code, body)
	}
	var out commentsJSON
	if err := json.Unmarshal(body, &out); err != nil {
		t.Fatal(err)
	}
	return out
}

// Off until the owner enters a key: nothing is asked of Trakt, so it never learns what
// is being watched here.
func TestCommentsAreOffWithoutAKeyAndNothingIsAsked(t *testing.T) {
	w := newCommentsWorld(t, "")
	out := w.comments(t, "e3", "")
	if out.Enabled || len(out.Comments) != 0 || out.Source != "" {
		t.Errorf("without a key: %+v", out)
	}
	code, body := w.call(t, w.user, http.MethodGet, w.s.commentReplies, "/v1/comments/8/replies", "8", nil)
	if code != 200 || !strings.Contains(string(body), `"enabled":false`) {
		t.Errorf("replies without a key: %d %s", code, body)
	}
	if n := len(w.trakt.asked); n != 0 {
		t.Errorf("Trakt was asked %d times: %v", n, w.trakt.asked)
	}
}

func TestAnEpisodesCommentsAreRead(t *testing.T) {
	w := newCommentsWorld(t, "good-key")
	out := w.comments(t, "e3", "")
	if !out.Enabled || !out.Known || out.Source != "trakt" || out.Sort != "likes" || out.Page != 1 || out.Pages != 1 || out.Total != 3 || out.Problem != "" {
		t.Fatalf("answer: %+v", out)
	}
	if out.URL != "https://trakt.tv/shows/the-show/seasons/1/episodes/3" {
		t.Errorf("the episode's page at Trakt: %q", out.URL)
	}
	if len(out.Comments) != 3 {
		t.Fatalf("%d comments", len(out.Comments))
	}
	first := out.Comments[0]
	if first.ID != 8 || first.User != "Sean R" || first.Likes != 17 || first.Replies != 1 || first.Spoiler || first.Rating == nil || *first.Rating != 8 {
		t.Errorf("first comment: %+v", first)
	}
	// Trakt's inline tags are cut out here, so no client has to know them.
	if len(first.Parts) != 2 || first.Parts[0].Text != "The best episode. " || first.Parts[0].Spoiler || first.Parts[1].Text != "She wins." || !first.Parts[1].Spoiler {
		t.Errorf("parts: %+v", first.Parts)
	}
	if second := out.Comments[1]; !second.Spoiler || second.User != "user9" {
		t.Errorf("a comment marked as a spoiler, by somebody with no name set: %+v", second)
	}
	// Text is handed on as text: what a browser makes of it is the page's business, and it makes nothing of it.
	if third := out.Comments[2]; len(third.Parts) != 1 || third.Parts[0].Text != "<b>bold</b> & *markdown*" {
		t.Errorf("text is not handed on as it is: %+v", third.Parts)
	}
	if w.trakt.calls("/shows/7001/seasons/1/episodes/3/comments/likes?") != 1 {
		t.Errorf("asked: %v", w.trakt.asked)
	}
}

// A page that several people open, or one person opens again, is one ask; and a show is
// looked up at Trakt once, not for every episode.
func TestWhatWasReadIsKeptForAWhile(t *testing.T) {
	w := newCommentsWorld(t, "good-key")
	for i := 0; i < 4; i++ {
		w.comments(t, "e3", "")
	}
	w.comments(t, "e3", "?sort=newest")
	w.comments(t, "e4", "") // another episode of the same show
	if n := w.trakt.calls("/search/"); n != 1 {
		t.Errorf("the show was looked up %d times", n)
	}
	if n := w.trakt.calls("/shows/7001/seasons/1/episodes/3/comments/likes"); n != 1 {
		t.Errorf("the same page was asked for %d times", n)
	}
	if n := w.trakt.calls("/shows/7001/seasons/1/episodes/3/comments/newest"); n != 1 {
		t.Errorf("another order is another page: asked %d times", n)
	}
	// Past its time a page is asked for again.
	w.s.comments.mu.Lock()
	for k, p := range w.s.comments.pages {
		p.at = time.Now().Add(-commentsKept - time.Second)
		w.s.comments.pages[k] = p
	}
	w.s.comments.mu.Unlock()
	w.comments(t, "e3", "")
	if n := w.trakt.calls("/shows/7001/seasons/1/episodes/3/comments/likes"); n != 2 {
		t.Errorf("an old page was not asked for again: %d", n)
	}
}

// An episode Trakt does not have (a fan edit, a number that is not Trakt's), or a show it
// does not have: an answer, not a failure, and the show is not looked up again and again.
func TestWhatTraktDoesNotHaveIsAnAnswer(t *testing.T) {
	w := newCommentsWorld(t, "good-key")
	out := w.comments(t, "e4", "")
	if !out.Enabled || out.Known || out.Problem != "" || len(out.Comments) != 0 {
		t.Errorf("an episode Trakt does not have: %+v", out)
	}
	for i := 0; i < 3; i++ {
		out = w.comments(t, "en", "")
	}
	if !out.Enabled || out.Known || out.Problem != "" || out.URL != "" {
		t.Errorf("a show Trakt does not have: %+v", out)
	}
	if n := w.trakt.calls("/search/tmdb/5"); n != 1 {
		t.Errorf("a show Trakt does not have was looked up %d times", n)
	}
	// A series, a season: nothing to ask Trakt about here.
	for _, id := range []string{"show", "sea1"} {
		if out := w.comments(t, id, ""); !out.Enabled || out.Known || len(out.Comments) != 0 {
			t.Errorf("%s: %+v", id, out)
		}
	}
	code, _ := w.call(t, w.user, http.MethodGet, w.s.itemComments, "/v1/items/none/comments", "none", nil)
	if code != 404 {
		t.Errorf("an item that is not there: %d", code)
	}
}

// When Trakt will not answer, the page says why in a word and Trakt is left alone for a while.
func TestTraktsRefusalsAreSaidAndNotRepeated(t *testing.T) {
	w := newCommentsWorld(t, "good-key")
	w.trakt.status, w.trakt.retry = 429, "120"
	if out := w.comments(t, "e3", ""); out.Problem != "busy" || out.Known || len(out.Comments) != 0 {
		t.Errorf("429: %+v", out)
	}
	before := len(w.trakt.asked)
	w.trakt.status = 0
	for _, id := range []string{"e3", "e4"} {
		if out := w.comments(t, id, "?sort=newest"); out.Problem != "busy" {
			t.Errorf("while Trakt asked for a pause, %s: %+v", id, out)
		}
	}
	if len(w.trakt.asked) != before {
		t.Errorf("Trakt was asked during the pause it asked for: %v", w.trakt.asked[before:])
	}
	w.s.comments.mu.Lock()
	w.s.comments.quiet = time.Time{}
	w.s.comments.pages = nil
	w.s.comments.mu.Unlock()
	w.trakt.status = 502
	if out := w.comments(t, "e3", ""); out.Problem != "down" {
		t.Errorf("502: %+v", out)
	}
	w.trakt.status = 0
	if out := w.comments(t, "e3", ""); out.Problem != "down" {
		t.Errorf("a failed ask is not repeated at once: %+v", out)
	}

	bad := newCommentsWorld(t, "a-key-trakt-deleted")
	if out := bad.comments(t, "e3", ""); out.Problem != "key" || !out.Enabled {
		t.Errorf("a key Trakt refuses: %+v", out)
	}
}

func TestRepliesAreRead(t *testing.T) {
	w := newCommentsWorld(t, "good-key")
	code, body := w.call(t, w.user, http.MethodGet, w.s.commentReplies, "/v1/comments/8/replies", "8", nil)
	var out commentsJSON
	if err := json.Unmarshal(body, &out); err != nil || code != 200 {
		t.Fatalf("%d %s", code, body)
	}
	if len(out.Comments) != 1 || out.Comments[0].User != "Lee" || out.Comments[0].Parts[0].Text != "Agreed." {
		t.Errorf("replies: %+v", out)
	}
	for _, id := range []string{"0", "-3", "eight", "8/../9"} {
		if code, _ := w.call(t, w.user, http.MethodGet, w.s.commentReplies, "/v1/comments/x/replies", id, nil); code != 400 {
			t.Errorf("replies of %q: %d", id, code)
		}
	}
}

func TestOnlyOrdersAndPagesThatExistAreAskedFor(t *testing.T) {
	w := newCommentsWorld(t, "good-key")
	for _, q := range []string{"?sort=plays", "?sort=likes%2F..%2F..", "?page=501"} {
		if code, _ := w.call(t, w.user, http.MethodGet, w.s.itemComments, "/v1/items/e3/comments"+q, "e3", nil); code != 400 {
			t.Errorf("%s: %d", q, code)
		}
	}
	if len(w.trakt.asked) != 0 {
		t.Errorf("Trakt was asked: %v", w.trakt.asked)
	}
}

// The key is the owner's: only an admin sets or sees it (masked), one Trakt refuses is
// not kept, and an empty one turns comments off.
func TestTheTraktKeyIsTheOwners(t *testing.T) {
	w := newCommentsWorld(t, "")
	put := func(as *model.User, key string) (int, string) {
		code, body := w.call(t, as, http.MethodPut, w.s.traktSettingsPut, "/v1/settings/trakt", "", TraktSettings{ClientID: key})
		return code, string(body)
	}
	if code, _ := put(w.user, "good-key"); code != 403 {
		t.Errorf("somebody who is not an admin set the key: %d", code)
	}
	if code, _ := w.call(t, w.user, http.MethodGet, w.s.traktSettingsGet, "/v1/settings/trakt", "", nil); code != 403 {
		t.Errorf("somebody who is not an admin read the setting: %d", code)
	}
	if code, body := put(w.admin, "wrong-key"); code != 400 || !strings.Contains(body, "trakt_key") {
		t.Errorf("a key Trakt refuses: %d %s", code, body)
	}
	if out := w.comments(t, "e3", ""); out.Enabled {
		t.Error("a refused key was kept")
	}
	if code, body := put(w.admin, "  good-key "); code != 200 || !strings.Contains(body, `"enabled":true`) || strings.Contains(body, "good-key") {
		t.Errorf("a good key: %d %s", code, body)
	}
	if out := w.comments(t, "e3", ""); !out.Enabled || len(out.Comments) != 3 {
		t.Errorf("after the key was set: %+v", out)
	}
	code, body := w.call(t, w.admin, http.MethodGet, w.s.traktSettingsGet, "/v1/settings/trakt", "", nil)
	if code != 200 || strings.Contains(string(body), "good-key") || !strings.Contains(string(body), maskedKey) {
		t.Errorf("the setting shows the key: %d %s", code, body)
	}
	// Saved again as the dots it was shown as: the key stays.
	if code, _ := put(w.admin, maskedKey); code != 200 {
		t.Fatalf("saving the masked key: %d", code)
	}
	if out := w.comments(t, "e3", ""); !out.Enabled {
		t.Error("saving the page again lost the key")
	}
	if code, body := put(w.admin, ""); code != 200 || !strings.Contains(body, `"enabled":false`) {
		t.Errorf("an empty key: %d %s", code, body)
	}
	if out := w.comments(t, "e3", ""); out.Enabled {
		t.Error("comments stayed on without a key")
	}
}

// A client has the comments section only where the server says comments are on: the
// login's own answer carries it, so nothing has to be asked of Trakt to know.
func TestTheLoginSaysWhetherCommentsAreOn(t *testing.T) {
	w := newCommentsWorld(t, "")
	w.s.cfg = &config.Config{}
	on := func() bool {
		t.Helper()
		code, body := w.call(t, w.user, http.MethodGet, w.s.me, "/v1/auth/me", "", nil)
		if code != 200 {
			t.Fatalf("auth/me: %d %s", code, body)
		}
		var out struct {
			Comments *bool `json:"comments"`
		}
		if err := json.Unmarshal(body, &out); err != nil || out.Comments == nil {
			t.Fatalf("auth/me does not say whether comments are on: %s (%v)", body, err)
		}
		return *out.Comments
	}
	if on() {
		t.Error("comments are said to be on without a key")
	}
	if err := w.st.SetSetting(context.Background(), "trakt", TraktSettings{ClientID: "good-key"}); err != nil {
		t.Fatal(err)
	}
	if !on() {
		t.Error("comments are not said to be on with a key")
	}
	if n := w.trakt.calls("/"); n != 0 {
		t.Errorf("Trakt was asked %d times to answer who the login is", n)
	}
}
