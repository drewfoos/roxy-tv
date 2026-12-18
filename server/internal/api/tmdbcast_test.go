package api

import (
	"context"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/metadata"
)

// A series' cast as TMDB gives it for the whole run: the latest season's (credits) runs a
// person's characters together and leaves out whoever was not in it.
const aggregateJSON = `{"cast":[
	{"id":3,"name":"Guest Star","profile_path":"/g.jpg","total_episode_count":2,"order":0,"roles":[{"character":"A Guest","episode_count":2}]},
	{"id":1,"name":"Janet Varney","profile_path":"/j.jpg","total_episode_count":52,"order":1,"roles":[{"character":"Avatar Korra (young)","episode_count":3},{"character":"Korra","episode_count":52}]},
	{"id":2,"name":"P. J. Byrne","profile_path":"/p.jpg","total_episode_count":40,"order":2,"roles":[{"character":"Bolin","episode_count":40}]}]}`

const flatJSON = `{"cast":[{"id":1,"name":"Janet Varney","character":"Korra / Avatar Korra (young)","profile_path":"/j.jpg"},{"id":9,"name":"Last Season Only","character":"Someone","profile_path":"/l.jpg"}]}`

func castServer(t *testing.T, aggregate bool) (*httptest.Server, *[]string) {
	var asked []string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		asked = append(asked, r.URL.Path+"?"+r.URL.Query().Get("append_to_response"))
		switch {
		case r.URL.Path == "/tv/7" || r.URL.Path == "/movie/7":
			extra := `"credits":` + flatJSON
			if aggregate && strings.Contains(r.URL.Query().Get("append_to_response"), "aggregate_credits") {
				extra += `,"aggregate_credits":` + aggregateJSON
			}
			w.Write([]byte(`{"name":"The Legend of Korra",` + extra + `}`))
		case r.URL.Path == "/tv/7/aggregate_credits" && aggregate:
			w.Write([]byte(aggregateJSON))
		case r.URL.Path == "/tv/7/credits":
			w.Write([]byte(flatJSON))
		default:
			w.WriteHeader(404)
			w.Write([]byte(`{"status_message":"not found"}`))
		}
	}))
	t.Cleanup(srv.Close)
	return srv, &asked
}

func castLine(cast []castMember) string {
	var parts []string
	for _, c := range cast {
		parts = append(parts, c.Name+" as "+c.Character)
	}
	return strings.Join(parts, ", ")
}

// A series' cast on its page is the whole run's, those in the most episodes first, each
// person as the character they played most; a film's is its credits, as before.
func TestASeriesCastIsTheWholeRuns(t *testing.T) {
	srv, _ := castServer(t, true)
	x := readTMDBExtras(context.Background(), metadata.NewTMDBAt("k", srv.URL), false, 7)
	if x == nil {
		t.Fatal("no answer")
	}
	if got, want := castLine(x.Cast), "Janet Varney as Korra, P. J. Byrne as Bolin, Guest Star as A Guest"; got != want {
		t.Errorf("cast: %s; want %s", got, want)
	}
	if x.byRole[foldName("Avatar Korra (young)")] != 1 || x.byRole["bolin"] != 2 {
		t.Errorf("a person's other characters are not found by name: %v", x.byRole)
	}
	if m := readTMDBExtras(context.Background(), metadata.NewTMDBAt("k", srv.URL), true, 7); m == nil || castLine(m.Cast) != "Janet Varney as Korra / Avatar Korra (young), Last Season Only as Someone" {
		t.Errorf("a film's cast: %+v", m)
	}
	// TMDB with no whole-run list: the latest season's, as before.
	bare, _ := castServer(t, false)
	if x := readTMDBExtras(context.Background(), metadata.NewTMDBAt("k", bare.URL), false, 7); x == nil || castLine(x.Cast) != "Janet Varney as Korra / Avatar Korra (young), Last Season Only as Someone" {
		t.Errorf("no aggregate list: %+v", x)
	}
}

// The characters offered as profile pictures for a series come from the whole run too.
func TestASeriesCharactersAreTheWholeRuns(t *testing.T) {
	srv, _ := castServer(t, true)
	cast, err := tmdbSeriesCast(context.Background(), metadata.NewTMDBAt("k", srv.URL), "7")
	if err != nil || len(cast) != 3 || cast[0].Character != "Korra" || cast[1].Character != "Bolin" {
		t.Errorf("whole run: %+v %v; want Korra, Bolin, A Guest", cast, err)
	}
	bare, _ := castServer(t, false)
	cast, err = tmdbSeriesCast(context.Background(), metadata.NewTMDBAt("k", bare.URL), "7")
	if err != nil || len(cast) != 2 || cast[1].Name != "Last Season Only" {
		t.Errorf("no aggregate list: %+v %v; want the latest season's", cast, err)
	}
}
