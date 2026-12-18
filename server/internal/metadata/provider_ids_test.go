package metadata

import (
	"context"
	"net/http"
	"net/http/httptest"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// A TMDB id that is not one (a tool's "-5") is no id: the title is searched for. It was
// looked up as it was, TMDB answered 404, and the title ended as "no match".
func TestTMDBSearchesPastAnIDThatIsNone(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/search/movie":
			w.Write([]byte(`{"results":[{"id":129,"title":"Spirited Away","original_title":"千と千尋の神隠し","release_date":"2001-07-20"}]}`))
		case "/movie/129":
			w.Write([]byte(`{"id":129,"title":"Spirited Away","release_date":"2001-07-20"}`))
		default:
			w.WriteHeader(404)
			w.Write([]byte(`{"status_message":"not found"}`))
		}
	}))
	defer srv.Close()
	p := NewTMDB("k")
	p.base = srv.URL
	year := 2001
	r, err := p.Match(context.Background(), &model.Item{Type: model.TypeMovie, Title: "Spirited Away", Year: &year, ProviderIDs: map[string]string{"tmdb": "-5"}}, Hints{})
	if err != nil || r == nil || r.ID != "129" {
		t.Fatalf("match = %+v, %v; want TMDB 129, found by searching", r, err)
	}
}

// An id saved before ids were checked ("0" from an .nfo) is dropped at the next lookup, so
// the title stops failing the same way at every refresh.
func TestAnIDNotOfItsProvidersShapeIsDropped(t *testing.T) {
	f := newFixture(t, false)
	if err := f.st.SetProviderIDs(f.ctx, "series", map[string]string{"tmdb": "0", "tvdb": "75886", "imdb": "nm0000123"}); err != nil {
		t.Fatal(err)
	}
	if err := f.run(false); err != nil {
		t.Fatal(err)
	}
	it, _ := f.st.GetItem(f.ctx, "series")
	if it.ProviderIDs["tmdb"] != "" || it.ProviderIDs["imdb"] != "" || it.ProviderIDs["tvdb"] != "75886" {
		t.Errorf("ids after the lookup: %v; want only tvdb 75886", it.ProviderIDs)
	}
}
