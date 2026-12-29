// Package sourcetest is a stand-in music source for tests: an HTTP server that speaks
// protocol v1 (docs/api/music-source.md) from tables a test fills in, keeps a list of
// what it was asked, and "fetches" a song when the test says it arrived. It reaches
// nothing outside the test.
package sourcetest

import (
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/musicsource"
)

// Call is one request the stand-in was sent.
type Call struct {
	Method string
	Path   string // with its query
	Key    string // the X-Api-Key it carried
	Body   string
}

// Source is the stand-in. Its tables may be changed while it runs (under Lock / Unlock,
// or through the methods).
type Source struct {
	URL string
	Key string // the key it takes

	sync.Mutex
	Name string
	Can  []string
	// Longest: the longest song it says it fetches, in seconds (0: it does not say).
	Longest int
	// Later: a path that begins so answers "later, in a twentieth of a second" that many
	// more times before it answers (a source that reads at a pace).
	Later map[string]int
	// Similar: the songs like a seed, by the seed's title ("" for any other seed).
	Similar map[string][]musicsource.Song
	// Resolved: what the source knows of a song named by title ("" in no table: not known).
	Resolved map[string]*musicsource.Song
	Found    map[string]*musicsource.Found // by the words searched
	Artists  map[string]*musicsource.ArtistPage
	Albums   map[string]*musicsource.AlbumPage
	Pictures map[string][]byte
	// Raw: an answer sent as it is for a path (with its query), whatever the tables say.
	Raw map[string]string
	// Status: a refusal for every path that begins so ("/v1/similar": 503), with Refusal as its body.
	Status  map[string]int
	Refusal string
	// Slow: how long a path that begins so takes to answer.
	Slow map[string]time.Duration
	// Held: a path that begins so is answered only once this is closed (or its caller has gone).
	Held map[string]chan struct{}
	// OnFetch is called (outside the lock) when a fetch is asked for, with its id and ref.
	OnFetch func(id, ref, by string)

	fetches map[string]*musicsource.Fetch
	order   []string
	next    int
	calls   []Call
	server  *httptest.Server
}

// New starts a stand-in that takes the key "source-key" and can do everything.
func New(t testing.TB) *Source {
	s := &Source{
		Key: "source-key", Name: "Stand-in source",
		Can:     []string{"similar", "resolve", "search", "artist", "album", "art", "fetch"},
		Similar: map[string][]musicsource.Song{}, Resolved: map[string]*musicsource.Song{}, Found: map[string]*musicsource.Found{},
		Artists: map[string]*musicsource.ArtistPage{}, Albums: map[string]*musicsource.AlbumPage{}, Pictures: map[string][]byte{},
		Raw: map[string]string{}, Status: map[string]int{}, Slow: map[string]time.Duration{}, Held: map[string]chan struct{}{}, fetches: map[string]*musicsource.Fetch{},
		Later: map[string]int{},
	}
	s.server = httptest.NewServer(http.HandlerFunc(s.serve))
	s.URL = s.server.URL
	t.Cleanup(s.server.Close)
	return s
}

// Config is the address and key a client is made with.
func (s *Source) Config() musicsource.Config {
	return musicsource.Config{URL: s.URL, APIKey: s.Key}
}

// Calls are the requests sent so far whose path begins with prefix ("" for all).
func (s *Source) Calls(prefix string) []Call {
	s.Lock()
	defer s.Unlock()
	var out []Call
	for _, c := range s.calls {
		if strings.HasPrefix(c.Path, prefix) {
			out = append(out, c)
		}
	}
	return out
}

// Forget empties the list of requests.
func (s *Source) Forget() {
	s.Lock()
	defer s.Unlock()
	s.calls = nil
}

// FetchOf is the id of the newest fetch asked for ref ("" when there is none).
func (s *Source) FetchOf(ref string) string {
	s.Lock()
	defer s.Unlock()
	for i := len(s.order) - 1; i >= 0; i-- {
		if s.fetches[s.order[i]].Ref == ref {
			return s.order[i]
		}
	}
	return ""
}

// Set changes how a fetch stands.
func (s *Source) Set(id string, change func(*musicsource.Fetch)) {
	s.Lock()
	defer s.Unlock()
	if f := s.fetches[id]; f != nil {
		change(f)
	}
}

// Lose makes the source forget a fetch (it was restarted).
func (s *Source) Lose(id string) {
	s.Lock()
	defer s.Unlock()
	delete(s.fetches, id)
}

func (s *Source) serve(w http.ResponseWriter, r *http.Request) {
	body, _ := io.ReadAll(io.LimitReader(r.Body, 4<<20))
	path := r.URL.Path
	full := path
	if r.URL.RawQuery != "" {
		full += "?" + r.URL.RawQuery
	}
	s.Lock()
	s.calls = append(s.calls, Call{Method: r.Method, Path: full, Key: r.Header.Get("X-Api-Key"), Body: string(body)})
	var slow time.Duration
	for prefix, d := range s.Slow {
		if strings.HasPrefix(path, prefix) {
			slow = d
		}
	}
	var held chan struct{}
	for prefix, c := range s.Held {
		if strings.HasPrefix(path, prefix) {
			held = c
		}
	}
	status := 0
	for prefix, code := range s.Status {
		if strings.HasPrefix(path, prefix) {
			status = code
		}
	}
	refusal := s.Refusal
	for prefix, left := range s.Later {
		if left > 0 && strings.HasPrefix(path, prefix) && r.Header.Get("X-Api-Key") == s.Key {
			s.Later[prefix] = left - 1
			status, refusal = 503, `{"error":"not read yet: ask again","code":"later","retryAfter":0.05}`
		}
	}
	raw, hasRaw := s.Raw[full]
	if !hasRaw {
		raw, hasRaw = s.Raw[path]
	}
	key := s.Key
	s.Unlock()
	if slow > 0 {
		select {
		case <-time.After(slow):
		case <-r.Context().Done():
			return
		}
	}
	if held != nil {
		select {
		case <-held:
		case <-r.Context().Done():
			return
		}
	}
	if r.Header.Get("X-Api-Key") != key {
		answer(w, 401, map[string]any{"error": "wrong key", "code": "unauthorized"})
		return
	}
	if status != 0 {
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(status)
		_, _ = io.WriteString(w, refusal)
		return
	}
	if hasRaw {
		w.Header().Set("Content-Type", "application/json")
		_, _ = io.WriteString(w, raw)
		return
	}
	s.Lock()
	out, code := s.answerLocked(r, path, body)
	var told func()
	if f, ok := out.(asked); ok {
		out = map[string]any{"id": f.id}
		if s.OnFetch != nil {
			hook := s.OnFetch
			told = func() { hook(f.id, f.ref, f.by) }
		}
	}
	s.Unlock()
	if told != nil {
		told()
	}
	if pic, ok := out.([]byte); ok {
		w.Header().Set("Content-Type", http.DetectContentType(pic))
		_, _ = w.Write(pic)
		return
	}
	answer(w, code, out)
}

type asked struct{ id, ref, by string }

func (s *Source) answerLocked(r *http.Request, path string, body []byte) (any, int) {
	notFound := map[string]any{"error": "not known", "code": "not_found"}
	switch {
	case r.Method == http.MethodGet && path == "/v1/about":
		about := map[string]any{"name": s.Name, "version": "test", "protocol": 1, "can": s.Can}
		if s.Longest > 0 {
			about["limits"] = map[string]any{"seconds": s.Longest}
		}
		return about, 200
	case r.Method == http.MethodPost && path == "/v1/similar":
		var in struct {
			Seeds []musicsource.Seed `json:"seeds"`
			Limit int                `json:"limit"`
		}
		_ = json.Unmarshal(body, &in)
		songs := s.Similar[""]
		if len(in.Seeds) > 0 {
			if of, ok := s.Similar[in.Seeds[0].Title]; ok {
				songs = of
			}
		}
		if in.Limit > 0 && len(songs) > in.Limit {
			songs = songs[:in.Limit]
		}
		return map[string]any{"songs": orNone(songs)}, 200
	case r.Method == http.MethodPost && path == "/v1/resolve":
		var in struct {
			Songs []musicsource.Seed `json:"songs"`
		}
		_ = json.Unmarshal(body, &in)
		out := make([]*musicsource.Song, len(in.Songs))
		for i, seed := range in.Songs {
			out[i] = s.Resolved[seed.Title]
		}
		return map[string]any{"songs": out}, 200
	case r.Method == http.MethodGet && path == "/v1/search":
		if f := s.Found[r.URL.Query().Get("q")]; f != nil {
			return f, 200
		}
		return &musicsource.Found{Songs: []musicsource.Song{}, Albums: []musicsource.Album{}, Artists: []musicsource.Artist{}}, 200
	case r.Method == http.MethodGet && strings.HasPrefix(path, "/v1/artists/"):
		if p := s.Artists[strings.TrimPrefix(path, "/v1/artists/")]; p != nil {
			return p, 200
		}
		return notFound, 404
	case r.Method == http.MethodGet && strings.HasPrefix(path, "/v1/albums/"):
		if p := s.Albums[strings.TrimPrefix(path, "/v1/albums/")]; p != nil {
			return p, 200
		}
		return notFound, 404
	case r.Method == http.MethodGet && strings.HasPrefix(path, "/v1/art/"):
		if pic := s.Pictures[strings.TrimPrefix(path, "/v1/art/")]; pic != nil {
			return pic, 200
		}
		return notFound, 404
	case r.Method == http.MethodPost && path == "/v1/fetches":
		var in struct {
			Ref string `json:"ref"`
			By  string `json:"by"`
		}
		_ = json.Unmarshal(body, &in)
		s.next++
		id := fmt.Sprintf("f%d", s.next)
		s.fetches[id] = &musicsource.Fetch{ID: id, Ref: in.Ref, State: musicsource.FetchWaiting}
		s.order = append(s.order, id)
		return asked{id: id, ref: in.Ref, by: in.By}, 202
	case r.Method == http.MethodGet && path == "/v1/fetches":
		out := []musicsource.Fetch{}
		for _, id := range strings.Split(r.URL.Query().Get("ids"), ",") {
			if f := s.fetches[id]; f != nil {
				out = append(out, *f)
			}
		}
		return map[string]any{"fetches": out}, 200
	case r.Method == http.MethodDelete && strings.HasPrefix(path, "/v1/fetches/"):
		id := strings.TrimPrefix(path, "/v1/fetches/")
		if s.fetches[id] == nil {
			return notFound, 404
		}
		delete(s.fetches, id)
		return map[string]any{}, 200
	}
	return notFound, 404
}

func orNone(songs []musicsource.Song) []musicsource.Song {
	if songs == nil {
		return []musicsource.Song{}
	}
	return songs
}

func answer(w http.ResponseWriter, code int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(v)
}

// Song is a song of the stand-in, with one artist: its ref is "s-" and its title in
// lower case with dashes, its artist's "a-" and the name likewise.
func Song(title, artist string, seconds int) musicsource.Song {
	return musicsource.Song{Ref: "s-" + Slug(title), Title: title, Artists: musicsource.NamedList{{Name: artist, Ref: "a-" + Slug(artist)}}, Seconds: musicsource.Number(seconds), Art: "p-" + Slug(title)}
}

// Slug is a name as a ref: lower case, anything but letters and digits a dash.
func Slug(name string) string {
	var b strings.Builder
	for _, r := range strings.ToLower(name) {
		if r >= 'a' && r <= 'z' || r >= '0' && r <= '9' {
			b.WriteRune(r)
		} else {
			b.WriteByte('-')
		}
	}
	return b.String()
}
