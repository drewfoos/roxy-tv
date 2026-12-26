package api

import (
	"bufio"
	"context"
	"fmt"
	"os"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/music"
	"github.com/roxy-media/roxy/server/internal/search"
	"github.com/roxy-media/roxy/server/internal/store"
)

// What a real library answers: ROXY_LIVE_COPY=<a copy of roxy.db> ROXY_SEARCHES=<a file, a
// search a line> go test ./internal/api -run LiveSearches -v
func TestLiveSearches(t *testing.T) {
	path, file := os.Getenv("ROXY_LIVE_COPY"), os.Getenv("ROXY_SEARCHES")
	if path == "" || file == "" {
		t.Skip("set ROXY_LIVE_COPY and ROXY_SEARCHES")
	}
	st, err := store.Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	ctx := context.Background()
	start := time.Now()
	titles, err := st.SearchTitles(ctx)
	if err != nil {
		t.Fatal(err)
	}
	eps, err := st.SearchEpisodes(ctx)
	if err != nil {
		t.Fatal(err)
	}
	songs, albums, artists, err := st.SearchMusic(ctx)
	if err != nil {
		t.Fatal(err)
	}
	tix := &titleIndex{titles: search.New(titleDocs(titles)), episodes: search.New(episodeDocs(eps, titles)), shows: map[string][]store.SearchEpisode{}}
	named := map[string]string{}
	for _, e := range eps {
		tix.shows[e.SeriesID] = append(tix.shows[e.SeriesID], e)
		named[e.ID] = fmt.Sprintf("%s S%dE%d", e.Title, e.Season, e.Episode)
	}
	for _, e := range titles {
		named[e.ID] = e.Title
	}
	si, al, ar := search.New(songDocs(songs)), search.New(albumDocs(albums)), search.New(artistDocs(artists))
	fmt.Printf("%d titles, %d episodes, %d songs, %d albums, %d artists: read and indexed in %v\n", len(titles), len(eps), len(songs), len(albums), len(artists), time.Since(start))
	f, err := os.Open(file)
	if err != nil {
		t.Fatal(err)
	}
	defer f.Close()
	for in := bufio.NewScanner(f); in.Scan(); {
		q := music.Fold(in.Text())
		start := time.Now()
		show := func(what string, hits []search.Hit, name func(int) string) {
			var out []string
			for _, h := range hits {
				out = append(out, fmt.Sprintf("%s %.2f", name(h.Doc), h.Score))
			}
			if len(out) > 0 {
				fmt.Printf("   %-8s %s\n", what, strings.Join(out, " · "))
			}
		}
		got := tix.find(q)
		sh, lh, rh := si.Search(q, 5, nil), al.Search(q, 4, nil), ar.Search(q, 4, nil)
		took := time.Since(start)
		fmt.Printf("== %s   (%v)\n", in.Text(), took.Round(10*time.Microsecond))
		list := func(what string, ids []string) {
			var out []string
			for _, id := range ids {
				text := named[id]
				if by := got.why[id]; by.By != "" {
					text += " (" + by.By + ": " + by.Text + ")"
				}
				out = append(out, text)
			}
			if len(out) > 0 {
				fmt.Printf("   %-8s %s\n", what, strings.Join(out, " · "))
			}
		}
		if got.corrected != "" {
			fmt.Printf("   read as  %s\n", got.corrected)
		}
		list("titles", upTo(got.titles, 6))
		list("episodes", upTo(got.episodes, 4))
		show("songs", sh, func(i int) string { return songs[i].Title + " / " + songs[i].Artist })
		show("albums", lh, func(i int) string { return albums[i].Title + " / " + albums[i].Artist })
		show("artists", rh, func(i int) string { return artists[i].Name })
	}
}
