package api

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"image"
	"image/jpeg"
	"image/png"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"

	"github.com/go-chi/chi/v5"
	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/discover"
	"github.com/roxy-media/roxy/server/internal/metadata"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/room"
	"github.com/roxy-media/roxy/server/internal/safefs"
	"github.com/roxy-media/roxy/server/internal/store"
)

// picturesOf answers image.tmdb.org itself (one picture for any path) and counts the reads.
type picturesOf struct {
	reads   atomic.Int32
	picture []byte
}

func (p *picturesOf) RoundTrip(r *http.Request) (*http.Response, error) {
	if r.URL.Host != "image.tmdb.org" {
		return http.DefaultTransport.RoundTrip(r)
	}
	p.reads.Add(1)
	return &http.Response{StatusCode: 200, Body: io.NopCloser(bytes.NewReader(p.picture)), Header: http.Header{"Content-Type": {"image/png"}}, Request: r}, nil
}

// A Discover title page's vertical banner is served from the server's own copy, at the
// server's widths, kept for good by a client that asks for it by its ?v= (another
// picture is another address); asked again, TMDB is not asked again. A title whose
// posters all carry words has none (404).
func TestDiscoverServesTheVerticalBannerFromItsOwnCopy(t *testing.T) {
	var pic bytes.Buffer
	if err := png.Encode(&pic, image.NewRGBA(image.Rect(0, 0, 2000, 3000))); err != nil {
		t.Fatal(err)
	}
	pics := &picturesOf{picture: pic.Bytes()}
	var calls atomic.Int32
	tmdb := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if strings.HasPrefix(r.URL.Path, "/genre/") {
			w.Write([]byte(`{"genres":[]}`))
			return
		}
		calls.Add(1)
		lang := "null"
		if r.URL.Path == "/movie/2" {
			lang = `"en"`
		}
		fmt.Fprintf(w, `{"id":1,"title":"Film","backdrop_path":"/b.jpg","images":{"backdrops":[],"logos":[],"posters":[{"aspect_ratio":0.667,"height":3000,"iso_639_1":%s,"file_path":"/p.jpg","vote_average":5.3,"vote_count":4,"width":2000}]}}`, lang)
	}))
	defer tmdb.Close()
	st, err := store.Open(filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	data := t.TempDir()
	safefs.Init(data)
	floor := room.Floor
	room.Floor = 0
	defer func() { room.Floor = floor }()
	s := &Server{store: st, discover: discover.New(st, &config.Config{DataDir: data}, metadata.NewTMDBThrough("k", tmdb.URL, pics))}
	member := &model.Principal{User: &model.User{ID: "m", Name: "member"}, UserID: "m"}
	ask := func(handler http.HandlerFunc, id, query string) *httptest.ResponseRecorder {
		req := httptest.NewRequest(http.MethodGet, "/v1/discover/movie/"+id+query, nil)
		rc := chi.NewRouteContext()
		rc.URLParams.Add("type", "movie")
		rc.URLParams.Add("tmdbId", id)
		req = req.WithContext(context.WithValue(auth.WithPrincipal(req.Context(), member), chi.RouteCtxKey, rc))
		rec := httptest.NewRecorder()
		handler(rec, req)
		return rec
	}

	rec := ask(s.discoverDetail, "1", "")
	var d struct {
		Hero string `json:"hero"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &d); err != nil || !strings.HasPrefix(d.Hero, "/v1/discover/movie/1/images/hero?v=") {
		t.Fatalf("the detail names no vertical banner of the server's own: %q (%v)", d.Hero, err)
	}
	u, _ := url.Parse(d.Hero)
	for i := 0; i < 2; i++ {
		rec = ask(s.discoverHero, "1", "?"+u.RawQuery+"&w=600")
		if rec.Code != 200 || rec.Header().Get("Content-Type") != "image/jpeg" {
			t.Fatalf("the banner: %d %s", rec.Code, rec.Header().Get("Content-Type"))
		}
		if cc := rec.Header().Get("Cache-Control"); !strings.Contains(cc, "immutable") {
			t.Errorf("asked by its own address, it is kept %q", cc)
		}
		cfg, err := jpeg.DecodeConfig(rec.Body)
		if err != nil || cfg.Width != 640 {
			t.Errorf("asked at 600 px, it came %d wide (%v), want the server's 640 copy", cfg.Width, err)
		}
	}
	if n := pics.reads.Load(); n != 1 {
		t.Errorf("TMDB's picture was read %d times, want once", n)
	}
	if n := calls.Load(); n != 1 {
		t.Errorf("TMDB was asked %d times, want once (the details)", n)
	}
	if cc := ask(s.discoverHero, "1", "?v=another").Header().Get("Cache-Control"); strings.Contains(cc, "immutable") {
		t.Errorf("asked by an old address, it is kept for good: %q", cc)
	}
	if rec := ask(s.discoverHero, "2", ""); rec.Code != 404 {
		t.Errorf("a title whose posters carry words answered %d, want 404", rec.Code)
	}
}
