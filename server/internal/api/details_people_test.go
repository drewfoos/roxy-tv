package api

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"reflect"
	"testing"

	"github.com/go-chi/chi/v5"

	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/metadata"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

// A title its .nfo describes (no provider knows it) answers the .nfo's cast, directors and
// writers on its details page; it had no cast at all, and no title had a director or a
// writer (interop audit 2026-12-20, META-2). A title with no one in its .nfo answers none.
func TestDetailsOfATitleItsNFODescribesHaveItsPeople(t *testing.T) {
	st, err := store.Open(filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
	ctx := context.Background()
	lib := &model.Library{Name: "Movies", Kind: model.KindMovies, Root: t.TempDir()}
	if err := st.CreateLibrary(ctx, lib); err != nil {
		t.Fatal(err)
	}
	for _, id := range []string{"home", "bare"} {
		if err := st.UpsertItem(ctx, &model.Item{ID: id, GUID: "g:" + id, LibraryID: lib.ID, Type: model.TypeMovie, Title: id}); err != nil {
			t.Fatal(err)
		}
	}
	if err := st.ReplaceItemPeople(ctx, "home", []store.ItemPerson{
		{Kind: "actor", Name: "Bride Person", Role: "Bride"}, {Kind: "actor", Name: "Groom Person", Role: "Groom"},
		{Kind: "director", Name: "Uncle Bob"}, {Kind: "writer", Name: "Aunt Sue"},
	}); err != nil {
		t.Fatal(err)
	}
	s := &Server{cfg: &config.Config{}, store: st}
	r := chi.NewRouter()
	r.Get("/v1/items/{id}/details", s.itemDetails)
	details := func(id string) (d detailsResponse) {
		t.Helper()
		rec := httptest.NewRecorder()
		r.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/v1/items/"+id+"/details", nil))
		if rec.Code != 200 {
			t.Fatalf("%d %s", rec.Code, rec.Body.String())
		}
		if err := json.Unmarshal(rec.Body.Bytes(), &d); err != nil {
			t.Fatal(err)
		}
		return d
	}
	d := details("home")
	if want := []castMember{{Name: "Bride Person", Character: "Bride"}, {Name: "Groom Person", Character: "Groom"}}; !reflect.DeepEqual(d.Cast, want) {
		t.Errorf("cast %+v, want %+v", d.Cast, want)
	}
	if !reflect.DeepEqual(d.Directors, []string{"Uncle Bob"}) || !reflect.DeepEqual(d.Writers, []string{"Aunt Sue"}) {
		t.Errorf("directors %q, writers %q", d.Directors, d.Writers)
	}
	if d := details("bare"); d.Cast != nil || d.Directors != nil || d.Writers != nil {
		t.Errorf("a title with no one named: %+v %q %q", d.Cast, d.Directors, d.Writers)
	}
}

// The .nfo's cast stands in only where TMDB gives none: one cast on the page. Its directors
// and writers win over TMDB's, as its other fields do.
func TestTheNFOsCastStandsInOnlyForTMDBs(t *testing.T) {
	tm := &tmdbExtras{Cast: []castMember{{TMDBID: 1, Name: "Real Actor", Character: "Hero"}}, directors: []string{"TMDB Director"}, writers: []string{"TMDB Writer"}}
	people := []store.ItemPerson{{Kind: "actor", Name: "NFO Actor"}, {Kind: "director", Name: "NFO Director"}}
	resp := detailsResponse{TMDB: tm}
	crewOf(&resp)
	localPeople(&resp, people)
	if resp.Cast != nil || !reflect.DeepEqual(resp.Directors, []string{"NFO Director"}) || !reflect.DeepEqual(resp.Writers, []string{"TMDB Writer"}) {
		t.Errorf("cast %+v, directors %q, writers %q", resp.Cast, resp.Directors, resp.Writers)
	}
	resp = detailsResponse{TMDB: &tmdbExtras{}}
	localPeople(&resp, people)
	if len(resp.Cast) != 1 || resp.Cast[0].Name != "NFO Actor" {
		t.Errorf("TMDB with no cast: %+v", resp.Cast)
	}
}

// A film's directors and writers come with its credits from TMDB (the same answer as its
// cast): each once, the first few, in TMDB's order. No title had a director or a writer.
func TestAFilmsCrewFromTMDB(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Write([]byte(`{"title":"Film","credits":{"cast":[],"crew":[
			{"name":"Dee Rector","job":"Director","department":"Directing"},
			{"name":"Pro Ducer","job":"Producer","department":"Production"},
			{"name":"Dee Rector","job":"Screenplay","department":"Writing"},
			{"name":"Nove List","job":"Novel","department":"Writing"},
			{"name":"Dee Rector","job":"Story","department":"Writing"},
			{"name":"Dee Rector","job":"Director","department":"Directing"}]}}`))
	}))
	t.Cleanup(srv.Close)
	x := readTMDBExtras(context.Background(), metadata.NewTMDBAt("k", srv.URL), true, 7)
	if x == nil {
		t.Fatal("no answer")
	}
	resp := detailsResponse{TMDB: x}
	crewOf(&resp)
	if !reflect.DeepEqual(resp.Directors, []string{"Dee Rector"}) || !reflect.DeepEqual(resp.Writers, []string{"Dee Rector", "Nove List"}) {
		t.Errorf("directors %q, writers %q", resp.Directors, resp.Writers)
	}
	b, _ := json.Marshal(x)
	var sent map[string]any
	_ = json.Unmarshal(b, &sent)
	if _, ok := sent["directors"]; ok {
		t.Error("the crew is sent inside tmdb as well as on its own")
	}
}
