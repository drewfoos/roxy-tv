package api

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/listen"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/safefs"
)

// listenWorld is a music world whose podcasts come from a host of its own.
type listenWorld struct {
	*musicWorld
	host *httptest.Server
	feed string // where the show is: a key in it, as paid ones have
	all  []byte // what its first episode sends
}

const listenKey = "s3cr3t"

type listenHomeAnswer struct {
	Continue, Next, New, Books []model.ListenItem
	Shows                      []model.ListenShow
}

func newListenWorld(t *testing.T) *listenWorld {
	w := &listenWorld{}
	w.all = append(append([]byte("ID3"), bytes.Repeat([]byte("s"), 50_000)...), "end"...)
	w.host = httptest.NewServer(http.HandlerFunc(func(rw http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/" + listenKey + "/feed":
			fmt.Fprintf(rw, `<rss xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"><channel><title>The Show</title><description>&lt;p&gt;About &lt;b&gt;it&lt;/b&gt;&lt;/p&gt;</description>`)
			for i := 3; i > 0; i-- {
				fmt.Fprintf(rw, `<item><guid>g%d</guid><title>Episode %d</title><pubDate>%s</pubDate><itunes:duration>600</itunes:duration><description>Notes</description><enclosure url="%s/%s/%d.mp3" type="audio/mpeg"/></item>`,
					i, i, time.Now().Add(-time.Duration(4-i)*24*time.Hour).UTC().Format(time.RFC1123Z), w.host.URL, listenKey, i)
			}
			_, _ = io.WriteString(rw, `</channel></rss>`)
		case "/" + listenKey + "/3.mp3":
			_, _ = rw.Write(w.all)
		case "/" + listenKey + "/2.mp3":
			_, _ = io.WriteString(rw, "<html>Sorry</html>")
		case "/page":
			_, _ = io.WriteString(rw, "<html>Hi</html>")
		default:
			http.NotFound(rw, r)
		}
	}))
	t.Cleanup(w.host.Close)
	listenMade = func(s *listen.Service) { s.Allow = func(net.IP) bool { return true } }
	t.Cleanup(func() { listenMade = func(*listen.Service) {} })
	w.musicWorld = newMusicWorld(t)
	w.feed = w.host.URL + "/" + listenKey + "/feed"
	return w
}

func listenGet[T any](t *testing.T, w *listenWorld, path, token string) T {
	t.Helper()
	rec := w.do("GET", path, token, nil)
	if rec.Code != 200 {
		t.Fatalf("GET %s: %d %s", path, rec.Code, rec.Body)
	}
	if strings.Contains(rec.Body.String(), listenKey) || strings.Contains(rec.Body.String(), w.host.URL) {
		t.Errorf("GET %s tells where the show is: %s", path, rec.Body)
	}
	var v T
	if err := json.Unmarshal(rec.Body.Bytes(), &v); err != nil {
		t.Fatal(err)
	}
	return v
}

func (w *listenWorld) send(method, path string, body any, want int) map[string]any {
	w.t.Helper()
	rec := w.do(method, path, w.aliceTok, body)
	if rec.Code != want {
		w.t.Fatalf("%s %s: %d %s, want %d", method, path, rec.Code, rec.Body, want)
	}
	if strings.Contains(rec.Body.String(), listenKey) {
		w.t.Errorf("%s %s tells where the show is: %s", method, path, rec.Body)
	}
	var v map[string]any
	_ = json.Unmarshal(rec.Body.Bytes(), &v)
	return v
}

func listenTitles(items []model.ListenItem) string {
	var out []string
	for _, m := range items {
		out = append(out, strings.TrimPrefix(m.Title, "Episode "))
	}
	return strings.Join(out, " ")
}

func TestListeningFromEndToEnd(t *testing.T) {
	w := newListenWorld(t)
	home := func(token string) listenHomeAnswer { return listenGet[listenHomeAnswer](t, w, "/v1/listen", token) }
	if h := home(w.aliceTok); h.Shows == nil || h.New == nil || h.Continue == nil || h.Next == nil || h.Books == nil {
		t.Errorf("an empty front page has lists that are none: %+v", h)
	}
	show, _ := w.send("POST", "/v1/listen/shows", map[string]any{"url": w.feed, "follow": true}, 200)["id"].(string)
	h := home(w.aliceTok)
	if len(h.Shows) != 1 || h.Shows[0].Title != "The Show" || h.Shows[0].Episodes != 3 || h.Shows[0].New != 1 || !h.Shows[0].Following || listenTitles(h.New) != "3" {
		t.Fatalf("the front page: %+v", h)
	}
	if other := home(w.adminTok); len(other.Shows) != 0 || len(other.New) != 0 {
		t.Errorf("somebody else's: %+v", other)
	}
	page := listenGet[struct {
		Show  model.ListenShow
		About []listen.Block
	}](t, w, "/v1/listen/shows/"+show, w.aliceTok)
	if !page.Show.Following || len(page.About) != 1 || page.About[0].Spans[1].Text != "it" {
		t.Errorf("the show's page: %+v", page)
	}
	list := listenGet[struct {
		Episodes []model.ListenItem
		Total    int
	}](t, w, "/v1/listen/shows/"+show+"/episodes?order=oldest&limit=2&offset=1", w.aliceTok)
	if list.Total != 3 || listenTitles(list.Episodes) != "2 3" {
		t.Errorf("its episodes: %+v", list)
	}
	two, three := list.Episodes[0].ID, list.Episodes[1].ID

	// Heard: a part, from the middle, and its place.
	req := httptest.NewRequest("GET", "/v1/listen/files/"+three, nil)
	req.Header.Set("Authorization", "Bearer "+w.aliceTok)
	req.Header.Set("Range", "bytes=50000-")
	rec := httptest.NewRecorder()
	// (The stand-in ffprobe says what lies beside the file: here nothing, so it is no sound
	// when all of it has come. What came before that was sent.)
	w.h.ServeHTTP(rec, req)
	if rec.Code != http.StatusPartialContent || rec.Header().Get("Content-Range") != fmt.Sprintf("bytes 50000-%d/%d", len(w.all)-1, len(w.all)) || !bytes.Equal(rec.Body.Bytes(), w.all[50_000:]) || rec.Header().Get("Content-Type") != "audio/mpeg" || rec.Header().Get("X-Accel-Buffering") != "no" {
		t.Errorf("from the middle: %d %v, %d bytes", rec.Code, rec.Header(), rec.Body.Len())
	}
	place := w.send("PUT", "/v1/listen/items/"+three+"/place", map[string]any{"positionMs": 60_000, "ofMs": 600_000, "state": "playing"}, 200)
	if place["positionMs"] != 60_000.0 {
		t.Errorf("the place: %v", place)
	}
	if old := w.send("PUT", "/v1/listen/items/"+three+"/place", map[string]any{"positionMs": 1000, "ofMs": 600_000, "agoMs": 60_000}, 200); old["positionMs"] != 60_000.0 {
		t.Errorf("an older word is answered with %v", old)
	}
	if h = home(w.aliceTok); listenTitles(h.Continue) != "3" || h.Continue[0].Place.PositionMs != 60_000 || len(h.New) != 0 {
		t.Errorf("to go on with: %+v", h)
	}
	rec = w.do("GET", "/v1/sessions/active", w.adminTok, nil)
	var active struct{ Sessions []ActiveSession }
	if err := json.Unmarshal(rec.Body.Bytes(), &active); err != nil || len(active.Sessions) != 1 || active.Sessions[0].Kind != "listen" || active.Sessions[0].Listen.Title != "Episode 3" || active.Sessions[0].State != "playing" || active.Sessions[0].User.Name != "alice" || active.Sessions[0].DurationMs != 600_000 {
		t.Errorf("what the owner sees: %s", rec.Body)
	}
	w.send("PUT", "/v1/listen/items/"+three+"/place", map[string]any{"positionMs": 61_000, "state": "stopped"}, 200)
	if rec = w.do("GET", "/v1/sessions/active", w.adminTok, nil); strings.Contains(rec.Body.String(), "Episode 3") {
		t.Errorf("stopped, the owner still sees %s", rec.Body)
	}

	// What comes next: no more than so many.
	was := listenQueueMax
	t.Cleanup(func() { listenQueueMax = was })
	listenQueueMax = 2
	next := func(v map[string]any) string {
		var out []string
		for _, m := range v["next"].([]any) {
			out = append(out, strings.TrimPrefix(m.(map[string]any)["title"].(string), "Episode "))
		}
		return strings.Join(out, " ")
	}
	w.send("POST", "/v1/listen/next", map[string]any{"id": three}, 200)
	if got := next(w.send("POST", "/v1/listen/next", map[string]any{"id": two, "first": true}, 200)); got != "2 3" {
		t.Errorf("next: %q", got)
	}
	if got := next(w.send("POST", "/v1/listen/next", map[string]any{"id": two}, 200)); got != "3 2" {
		t.Errorf("put at the end: %q", got)
	}
	one := list.Episodes[0].ID
	listenQueueMax = 1
	w.send("PUT", "/v1/listen/next", map[string]any{"ids": []string{three}}, 200)
	if got := next(w.send("POST", "/v1/listen/next", map[string]any{"id": one}, 200)); got != "3" {
		t.Errorf("with the line full: %q", got)
	}
	listenQueueMax = 10
	if got := next(w.send("PUT", "/v1/listen/next", map[string]any{"ids": []string{two, "nothing", three, two}}, 200)); got != "2 3" {
		t.Errorf("ordered: %q", got)
	}
	w.send("PUT", "/v1/listen/items/"+three+"/place", map[string]any{"positionMs": 61_000, "finished": true}, 200)
	if h = home(w.aliceTok); listenTitles(h.Next) != "2" || len(h.Continue) != 0 {
		t.Errorf("after finishing one: %+v", h)
	}
	if got := next(w.send("DELETE", "/v1/listen/next/"+two, nil, 200)); got != "" {
		t.Errorf("taken out: %q", got)
	}
	w.send("POST", "/v1/listen/next", map[string]any{"id": "nothing"}, 404)
	w.send("DELETE", "/v1/listen/items/"+three+"/place", nil, 204)
	if h = home(w.aliceTok); listenTitles(h.New) != "3" {
		t.Errorf("taken back, it is new again: %+v", h.New)
	}

	// How it is heard.
	c := w.send("PATCH", "/v1/listen/choices/"+show, map[string]any{"speed": 1.5, "skipStartMs": 30_000}, 200)
	if c["speed"] != 1.5 || c["skipStartMs"] != 30_000.0 {
		t.Errorf("choices: %v", c)
	}
	if c = w.send("PATCH", "/v1/listen/choices/"+show, map[string]any{"oldestFirst": false}, 200); c["speed"] != 1.5 || c["oldestFirst"] != false {
		t.Errorf("one more choice: %v", c)
	}
	w.send("PATCH", "/v1/listen/choices/"+show, map[string]any{"speed": 9}, 400)
	w.send("PATCH", "/v1/listen/choices/"+show, map[string]any{"skipEndMs": -1}, 400)
	w.send("PATCH", "/v1/listen/choices/nothing", map[string]any{"speed": 1}, 404)
	if p := listenGet[listen.Page](t, w, "/v1/listen/items/"+two, w.aliceTok); p.Choices.Speed != 1.5 || len(p.Notes) != 1 || p.Chapters == nil {
		t.Errorf("an episode's page: %+v", p)
	}

	// Away with it.
	rec = w.do("GET", "/v1/listen/export", w.aliceTok, nil)
	if rec.Code != 200 || !strings.Contains(rec.Body.String(), w.feed) || !strings.Contains(rec.Header().Get("Content-Disposition"), "podcasts.opml") || !strings.Contains(rec.Header().Get("Cache-Control"), "no-store") {
		t.Errorf("the list to take away: %d %s", rec.Code, rec.Body)
	}
	req = httptest.NewRequest("POST", "/v1/listen/import", bytes.NewReader(rec.Body.Bytes()))
	req.Header.Set("Authorization", "Bearer "+w.aliceTok)
	back := httptest.NewRecorder()
	w.h.ServeHTTP(back, req)
	if back.Code != 200 || !strings.Contains(back.Body.String(), `"title":"The Show"`) {
		t.Errorf("brought back: %d %s", back.Code, back.Body)
	}
	w.send("DELETE", "/v1/listen/shows/"+show+"/follow", nil, 204)
	if h = home(w.aliceTok); len(h.Shows) != 0 {
		t.Errorf("followed still: %+v", h.Shows)
	}
	w.send("PUT", "/v1/listen/shows/"+show+"/follow", nil, 204)
	if h = home(w.aliceTok); len(h.Shows) != 1 {
		t.Errorf("not followed again: %+v", h.Shows)
	}
}

func TestWhatCannotBeHeardIsSaid(t *testing.T) {
	w := newListenWorld(t)
	code := func(method, path string, body any, want int) any {
		t.Helper()
		return w.send(method, path, body, want)["code"]
	}
	for _, c := range []struct {
		url, code string
		status    int
	}{
		{"the daily", "listen_address", 400},
		{w.host.URL + "/page", "listen_no_podcast", 422},
		{w.host.URL + "/nowhere", "listen_gone", 404},
		{"http://127.0.0.1:1/feed", "listen_away", 502},
	} {
		if got := code("POST", "/v1/listen/shows", map[string]any{"url": c.url}, c.status); got != c.code {
			t.Errorf("%s: %v, want %s", c.url, got, c.code)
		}
	}
	show := w.send("POST", "/v1/listen/shows", map[string]any{"url": w.feed}, 200)["id"].(string)
	list := listenGet[struct{ Episodes []model.ListenItem }](t, w, "/v1/listen/shows/"+show+"/episodes", w.aliceTok).Episodes
	if got := code("GET", "/v1/listen/files/"+list[1].ID, nil, 422); got != "listen_no_sound" {
		t.Errorf("a page in place of a sound: %v", got)
	}
	if got := code("GET", "/v1/listen/files/"+list[2].ID, nil, 404); got != "listen_gone" {
		t.Errorf("an episode that is gone: %v", got)
	}
	for _, path := range []string{"/v1/listen/files/e0", "/v1/listen/files/f0", "/v1/listen/items/e0", "/v1/listen/items/b0", "/v1/listen/shows/s0", "/v1/listen/art/zz"} {
		w.send("GET", path, nil, 404)
	}
	w.send("PUT", "/v1/listen/items/e0/place", map[string]any{"positionMs": 1}, 404)
	w.send("POST", "/v1/listen/books", map[string]any{"ref": "archive:../x"}, 404)
	w.send("DELETE", "/v1/listen/books/b0", nil, 404)
	w.send("PUT", "/v1/listen/shows/s0/follow", nil, 404)
	if got := code("POST", "/v1/listen/import", "no list", 422); got != "listen_no_list" {
		t.Errorf("no list: %v", got)
	}
	if rec := w.do("GET", "/v1/listen?"+url.Values{}.Encode(), "", nil); rec.Code != 401 {
		t.Errorf("nobody: %d", rec.Code)
	}
}

func TestFoldersOfAudiobooks(t *testing.T) {
	w := newListenWorld(t)
	root := filepath.Join(t.TempDir(), "books")
	if err := os.MkdirAll(filepath.Join(root, "Austen"), 0o755); err != nil {
		t.Fatal(err)
	}
	if rec := w.do("POST", "/v1/listen/folders", w.aliceTok, map[string]string{"path": root}); rec.Code != 403 {
		t.Errorf("somebody who is no admin: %d", rec.Code)
	}
	type folder struct {
		ID        int64
		Name      string
		Root      string
		Reachable bool
	}
	var f folder
	rec := w.do("POST", "/v1/listen/folders", w.adminTok, map[string]string{"path": root + "/"})
	if err := json.Unmarshal(rec.Body.Bytes(), &f); rec.Code != 201 || err != nil || f.Name != "books" || f.Root != root || f.ID == 0 {
		t.Fatalf("%d %s", rec.Code, rec.Body)
	}
	for _, p := range []string{"", "books", root, filepath.Join(root, "Austen"), filepath.Dir(root), "/etc", filepath.Join(root, "none")} {
		if rec := w.do("POST", "/v1/listen/folders", w.adminTok, map[string]string{"path": p}); rec.Code != 400 {
			t.Errorf("%q: %d", p, rec.Code)
		}
	}
	if !slices.Contains(safefs.MediaRoots(), root) {
		t.Error("the folder is none that is only read")
	}
	if rec := w.do("POST", "/v1/listen/scan", w.adminTok, nil); rec.Code != 202 {
		t.Errorf("reading it: %d", rec.Code)
	}
	var list struct {
		Folders []folder
		Scan    listen.Status
	}
	if rec := w.do("GET", "/v1/listen/folders", w.adminTok, nil); json.Unmarshal(rec.Body.Bytes(), &list) != nil || len(list.Folders) != 1 || !list.Folders[0].Reachable || list.Scan.Folders == nil {
		t.Errorf("the folders: %s", rec.Body)
	}
	if rec := w.do("DELETE", "/v1/listen/folders/77", w.adminTok, nil); rec.Code != 404 {
		t.Errorf("one that is not there: %d", rec.Code)
	}
	if rec := w.do("DELETE", fmt.Sprintf("/v1/listen/folders/%d", f.ID), w.adminTok, nil); rec.Code != 204 {
		t.Errorf("taking it out: %d", rec.Code)
	}
	if removed, _ := w.st.RemovedRoots(context.Background()); !removed[root] {
		t.Error("it would be back at the next start")
	}
}
