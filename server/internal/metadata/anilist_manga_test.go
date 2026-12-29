package metadata

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestMangaIsTakenByItsVeryName(t *testing.T) {
	score := 84
	entry := func(id int, english, romaji string, year, popularity int, synonyms ...string) anilistManga {
		m := anilistManga{ID: id, Synonyms: synonyms, Popularity: popularity, AverageScore: &score}
		m.Title.English, m.Title.Romaji, m.StartDate.Year = english, romaji, year
		return m
	}
	all := []anilistManga{
		entry(1, "Tokyo Ghoul", "Tokyo Ghoul", 2011, 100),
		entry(2, "Tokyo Ghoul:re", "Tokyo Ghoul:re", 2014, 90),
		entry(3, "", "Tokyo Ghoul Zakki", 2014, 5, "Tokyo Ghoul"),
		entry(4, "Tokyo Ghoul", "Tokyo Ghoul", 2020, 500),
	}
	for _, c := range []struct {
		title string
		year  int
		want  int
	}{{"Tokyo Ghoul re", 2014, 2}, {"Tokyo Ghoul", 2011, 1}, {"Tokyo Ghoul", 0, 4}, {"TOKYO GHOUL ZAKKI", 0, 3}, {"Tokyo", 0, 0}, {"---", 0, 0}} {
		got := 0
		if m := pickManga(all, c.title, c.year); m != nil {
			got = m.ID
		}
		if got != c.want {
			t.Errorf("%s (%d): %d, want %d", c.title, c.year, got, c.want)
		}
	}
}

func TestMangaIsAskedByTheFirstPartOfItsName(t *testing.T) {
	var asked []string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		body, _ := io.ReadAll(r.Body)
		var q struct {
			Variables struct {
				Search string `json:"search"`
			} `json:"variables"`
		}
		_ = json.Unmarshal(body, &q)
		asked = append(asked, q.Variables.Search)
		media := `[]`
		if q.Variables.Search == "Akira" {
			media = `[{"id":7,"title":{"english":"Akira","romaji":"AKIRA"},"description":"Neo<br>Tokyo","averageScore":84,"status":"FINISHED","coverImage":{"extraLarge":"https://x/c.jpg","color":"#aa0000"},
				"staff":{"edges":[{"role":"Story & Art","node":{"name":{"full":"Katsuhiro Otomo"}}},{"role":"Art Assistant","node":{"name":{"full":"Someone"}}}]},
				"relations":{"edges":[{"relationType":"ADAPTATION","node":{"id":47,"type":"ANIME"}},{"relationType":"ADAPTATION","node":{"id":48,"type":"MANGA"}}]}}]`
		}
		_, _ = io.WriteString(w, `{"data":{"Page":{"media":`+media+`}}}`)
	}))
	defer srv.Close()
	a := NewAniList()
	a.endpoint = srv.URL
	m, err := a.Manga(context.Background(), "Akira - Epic Colored Edition", 0)
	if err != nil || m == nil {
		t.Fatal(m, err)
	}
	if strings.Join(asked, "|") != "Akira - Epic Colored Edition|Akira" {
		t.Errorf("asked %q", asked)
	}
	if !m.Borrowed || m.ID != 7 || m.Score != 8.4 || m.Status != "Finished" || m.Color != "#aa0000" || len(m.Authors) != 1 || len(m.Anime) != 1 || m.Anime[0] != 47 || strings.Contains(m.Overview, "<") {
		t.Errorf("%+v", m)
	}
	if m, err := a.Manga(context.Background(), "Nothing Like It", 0); m != nil || err != nil {
		t.Errorf("unknown: %+v %v", m, err)
	}
}
