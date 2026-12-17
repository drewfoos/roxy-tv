package metadata

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"sort"
	"strings"
	"testing"
	"time"
)

// fakeAniList answers by-id queries from a graph of entries: id -> (format, title, year,
// edges as relation type -> ids).
type aniNode struct {
	format, title string
	year          int
	edges         map[string][]int
}

func fakeAniList(t *testing.T, nodes map[int]aniNode) (*AniList, *int) {
	t.Helper()
	return fakeAniListAnswering(t, nodes, 0)
}

// fakeAniListAnswering is fakeAniList that refuses the query for an entry with its
// related entries in full with this HTTP status (0: answers it), as AniList might for a
// query it finds too large.
func fakeAniListAnswering(t *testing.T, nodes map[int]aniNode, refuseAround int) (*AniList, *int) {
	t.Helper()
	calls := 0
	var media func(id int, around bool) map[string]any
	media = func(id int, around bool) map[string]any {
		n := nodes[id]
		var edges []map[string]any
		for rel, ids := range n.edges {
			for _, to := range ids {
				m := nodes[to]
				node := map[string]any{
					"id": to, "type": "ANIME", "format": m.format, "title": map[string]any{"english": m.title}, "startDate": map[string]any{"year": m.year}, "coverImage": map[string]any{},
				}
				if around { // asked for the related entries in full, as AniList answers it
					node = media(to, false)
					node["type"] = "ANIME"
				}
				edges = append(edges, map[string]any{"relationType": rel, "node": node})
			}
		}
		eps := 13
		return map[string]any{"id": id, "format": n.format, "title": map[string]any{"english": n.title}, "startDate": map[string]any{"year": n.year},
			"status": "FINISHED", "episodes": eps, "relations": map[string]any{"edges": edges}}
	}
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		calls++
		var req struct {
			Query     string         `json:"query"`
			Variables map[string]any `json:"variables"`
		}
		b, _ := io.ReadAll(r.Body)
		_ = json.Unmarshal(b, &req)
		id := int(req.Variables["id"].(float64))
		if _, ok := nodes[id]; !ok {
			t.Errorf("asked for unknown id %d", id)
		}
		around := strings.Contains(req.Query, "relations { edges { relationType node { type ")
		if around && refuseAround != 0 {
			w.WriteHeader(refuseAround)
			_ = json.NewEncoder(w).Encode(map[string]any{"data": nil, "errors": []map[string]any{{"message": "Max query complexity exceeded", "status": refuseAround}}})
			return
		}
		_ = json.NewEncoder(w).Encode(map[string]any{"data": map[string]any{"Media": media(id, around)}})
	}))
	t.Cleanup(srv.Close)
	a := NewAniList()
	a.endpoint = srv.URL
	a.lim = newLimiter(1000, time.Second) // a fake server: no need to pace
	return a, &calls
}

// Bunny Girl Senpai: AniList links Season 1 to Season 2 only through three films
// (Dreaming Girl, Sister Venturing Out, Knapsack Kid). The chain walk went through TV
// entries only, so it stopped at Season 1 and knew one film. It now passes through the
// films: both seasons, all three films marked as story; a side-story film and a recap
// are related but not story.
func TestChainWalksThroughStoryFilms(t *testing.T) {
	const s1, dream, sister, knap, s2, side, recap = 1, 2, 3, 4, 5, 6, 7
	nodes := map[int]aniNode{
		s1:     {"TV", "Bunny Girl Senpai", 2018, map[string][]int{"SEQUEL": {dream}, "SIDE_STORY": {side}, "SUMMARY": {recap}}},
		dream:  {"MOVIE", "Dreaming Girl", 2019, map[string][]int{"PREQUEL": {s1}, "SEQUEL": {sister}}},
		sister: {"MOVIE", "Sister Venturing Out", 2023, map[string][]int{"PREQUEL": {dream}, "SEQUEL": {knap}}},
		knap:   {"MOVIE", "Knapsack Kid", 2023, map[string][]int{"PREQUEL": {sister}, "SEQUEL": {s2}}},
		s2:     {"TV", "Santa Claus", 2025, map[string][]int{"PREQUEL": {knap}}},
		side:   {"MOVIE", "Beach Side Story", 2020, map[string][]int{"PARENT": {s1}}},
		recap:  {"SPECIAL", "Recap", 2018, nil},
	}
	for _, from := range []int{s1, s2} { // from either season the same result
		a, _ := fakeAniList(t, nodes)
		start, err := a.query(context.Background(), anilistByIDQuery, map[string]any{"id": from})
		if err != nil {
			t.Fatal(err)
		}
		r, err := a.followChain(context.Background(), start.Data.Media)
		if err != nil {
			t.Fatal(err)
		}
		if len(r.Seasons) != 2 {
			t.Fatalf("from %d: %d seasons, want 2 (through the films)", from, len(r.Seasons))
		}
		var story, other []string
		for _, rel := range r.Related {
			if rel.Story {
				story = append(story, rel.Title)
			} else {
				other = append(other, rel.Title)
			}
		}
		sort.Strings(story)
		sort.Strings(other)
		if got := fmtList(story); got != "Dreaming Girl, Knapsack Kid, Sister Venturing Out" {
			t.Errorf("from %d: story films %s", from, got)
		}
		if got := fmtList(other); got != "Beach Side Story, Recap" {
			t.Errorf("from %d: other relations %s", from, got)
		}
	}
}

// A sequel film after the last season (no further TV) is story; the walk through films
// stops after a few hops and never loops.
func TestChainStoryFilmAfterTheLastSeason(t *testing.T) {
	const s1, film, film2 = 1, 2, 3
	nodes := map[int]aniNode{
		s1:    {"TV", "Show", 2016, map[string][]int{"SEQUEL": {film}}},
		film:  {"MOVIE", "Show: The Movie", 2019, map[string][]int{"PREQUEL": {s1}, "SEQUEL": {film2}}},
		film2: {"MOVIE", "Show: Movie 2", 2021, map[string][]int{"PREQUEL": {film}, "SEQUEL": {film}}}, // a loop back
	}
	a, calls := fakeAniList(t, nodes)
	start, _ := a.query(context.Background(), anilistByIDQuery, map[string]any{"id": s1})
	r, err := a.followChain(context.Background(), start.Data.Media)
	if err != nil {
		t.Fatal(err)
	}
	if len(r.Seasons) != 1 || *calls > 6 {
		t.Fatalf("%d seasons, %d calls", len(r.Seasons), *calls)
	}
	n := 0
	for _, rel := range r.Related {
		if rel.Story {
			n++
		}
	}
	if n != 2 {
		t.Fatalf("%d story films, want 2: %+v", n, r.Related)
	}
}

func fmtList(xs []string) string {
	out := ""
	for i, x := range xs {
		if i > 0 {
			out += ", "
		}
		out += x
	}
	return out
}

// A series is walked two entries a query: each answer brings the related entries in
// full (AniList allows 30 queries a minute while degraded: a long series' films took
// 20-40 s one entry at a time). Six seasons, three queries; the same graph.
func TestAWalkReadsTwoEntriesAQuery(t *testing.T) {
	nodes := map[int]aniNode{}
	for i := 1; i <= 6; i++ {
		e := map[string][]int{}
		if i > 1 {
			e["PREQUEL"] = []int{i - 1}
		}
		if i < 6 {
			e["SEQUEL"] = []int{i + 1}
		}
		nodes[i] = aniNode{"TV", fmt.Sprint("Season ", i), 2010 + i, e}
	}
	a, calls := fakeAniList(t, nodes)
	g, err := a.StoryGraph(context.Background(), 1, "", 0)
	if err != nil || g == nil || len(g.Seasons) != 6 {
		t.Fatalf("graph %+v, %v: want six seasons", g, err)
	}
	if *calls != 3 {
		t.Errorf("%d queries for six seasons, want 3", *calls)
	}
	// Started from the last season (the library's match can be any of them): back and
	// forth, still half.
	a, calls = fakeAniList(t, nodes)
	w, err := a.walkChain(context.Background(), &anilistMedia{ID: 6, Format: "TV", Relations: struct {
		Edges []anilistRelationEdge `json:"edges"`
	}{Edges: edgesOf(t, a, 6)}}, nil)
	if err != nil || len(w.chain) != 6 {
		t.Fatalf("walk from the last season: %v, %v", w, err)
	}
	if *calls > 4 {
		t.Errorf("%d queries walking back from season 6", *calls)
	}
}

// edgesOf is an entry's relations as a by-id query answers them.
func edgesOf(t *testing.T, a *AniList, id int) []anilistRelationEdge {
	t.Helper()
	resp, err := a.query(context.Background(), anilistByIDQuery, map[string]any{"id": id})
	if err != nil || resp.Data.Media == nil {
		t.Fatalf("entry %d: %v", id, err)
	}
	return resp.Data.Media.Relations.Edges
}

// Should AniList refuse the larger query (too complex, say), each entry is asked for
// alone: the walk is as slow as before, never wrong or empty.
func TestAWalkGoesOnWhenTheLargerQueryIsRefused(t *testing.T) {
	nodes := map[int]aniNode{
		1: {"TV", "One", 2011, map[string][]int{"SEQUEL": {2}}},
		2: {"TV", "Two", 2012, map[string][]int{"PREQUEL": {1}, "SEQUEL": {3}}},
		3: {"TV", "Three", 2013, map[string][]int{"PREQUEL": {2}}},
	}
	for _, status := range []int{http.StatusBadRequest, http.StatusOK} {
		a, _ := fakeAniListAnswering(t, nodes, status)
		g, err := a.StoryGraph(context.Background(), 1, "", 0)
		if err != nil || g == nil || len(g.Seasons) != 3 {
			t.Errorf("refused with %d: graph %+v, %v; want three seasons", status, g, err)
		}
	}
}
