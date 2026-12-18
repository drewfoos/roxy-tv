package metadata

import (
	"context"
	"net/http"
	"net/http/httptest"
	"testing"
)

// TMDB marks a picture with no words on it "xx" ("No Language") as well as with no
// language at all, and has been sending "xx" for some since 2025: such a backdrop, Home
// picture or logo was passed over as one with a title on it.
func TestTMDBsXXIsAPictureWithNoWords(t *testing.T) {
	p := NewTMDB("k")
	r := &Result{Images: map[string]string{}}
	p.setImages(r, "/poster.jpg", "/backdrop.jpg", &tmdbImages{
		Backdrops: []tmdbImage{{FilePath: "/b-en.jpg", Lang: "en"}, {FilePath: "/b-xx.jpg", Lang: "xx"}},
		Posters:   []tmdbImage{{FilePath: "/p-ja.jpg", Lang: "ja"}, {FilePath: "/p-xx.jpg", Lang: "xx"}},
		Logos:     []tmdbImage{{FilePath: "/l-fr.png", Lang: "fr"}, {FilePath: "/l-xx.png", Lang: "xx"}},
	})
	for k, want := range map[string]string{
		"backdrop": "https://image.tmdb.org/t/p/original/b-xx.jpg",
		"hero":     "https://image.tmdb.org/t/p/original/p-xx.jpg",
		"logo":     "https://image.tmdb.org/t/p/w500/l-xx.png",
	} {
		if r.Images[k] != want {
			t.Errorf("%s = %q, want %q", k, r.Images[k], want)
		}
	}

	// The art picker's Home pictures (posters with no words) count it too, and say "no language".
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Write([]byte(`{"posters":[{"file_path":"/p-ja.jpg","iso_639_1":"ja"},{"file_path":"/p-xx.jpg","iso_639_1":"xx"},{"file_path":"/p-none.jpg","iso_639_1":null}]}`))
	}))
	defer srv.Close()
	p.base = srv.URL
	got, err := p.Candidates(context.Background(), false, 7, "hero")
	if err != nil {
		t.Fatal(err)
	}
	if len(got) != 2 || got[0].URL != "https://image.tmdb.org/t/p/original/p-xx.jpg" || got[0].Lang != "" || got[1].Lang != "" {
		t.Errorf("Home pictures: %+v, want the two with no words, neither with a language", got)
	}
}
