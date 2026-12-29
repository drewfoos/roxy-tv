package metadata

import (
	"context"
	"errors"
	"net/http"
	"strings"
	"unicode"

	"encoding/json"

	"github.com/roxy-media/roxy/server/internal/model"
)

// Manga is what AniList says of a manga.
type Manga struct {
	ID            int
	Title         string // in English where there is one
	OriginalTitle string // in Latin letters, when it is another
	Overview      string
	Year          int
	Status        string
	Score         float64 // of 10
	Color         string  // of its cover, "#rrggbb"
	Cover, Banner string  // addresses
	Genres        []string
	Authors       []model.MangaPerson
	Anime         []int // AniList ids of the anime made of it, and of those that go on from it
	Borrowed      bool  // found by the first part of the name asked for: another edition of this
}

const anilistMangaQuery = `query ($search: String) {
  Page(perPage: 10) {
    media(search: $search, type: MANGA, format_in: [MANGA, ONE_SHOT], sort: SEARCH_MATCH) {
	id
	title { romaji english native }
	synonyms
	description(asHtml: false)
	coverImage { extraLarge color }
	bannerImage
	genres
	averageScore
	popularity
	startDate { year }
	status
	staff(perPage: 8, sort: RELEVANCE) { edges { role node { name { full } } } }
	relations { edges { relationType node { id type } } }
    }
  }
}`

type anilistManga struct {
	ID    int `json:"id"`
	Title struct {
		Romaji  string `json:"romaji"`
		English string `json:"english"`
		Native  string `json:"native"`
	} `json:"title"`
	Synonyms    []string `json:"synonyms"`
	Description string   `json:"description"`
	CoverImage  struct {
		ExtraLarge string `json:"extraLarge"`
		Color      string `json:"color"`
	} `json:"coverImage"`
	BannerImage  string      `json:"bannerImage"`
	Genres       []string    `json:"genres"`
	AverageScore *int        `json:"averageScore"`
	Popularity   int         `json:"popularity"`
	StartDate    anilistDate `json:"startDate"`
	Status       string      `json:"status"`
	Staff        struct {
		Edges []struct {
			Role string `json:"role"`
			Node struct {
				Name struct {
					Full string `json:"full"`
				} `json:"name"`
			} `json:"node"`
		} `json:"edges"`
	} `json:"staff"`
	Relations struct {
		Edges []struct {
			RelationType string `json:"relationType"`
			Node         struct {
				ID   int    `json:"id"`
				Type string `json:"type"`
			} `json:"node"`
		} `json:"edges"`
	} `json:"relations"`
}

// Manga finds a manga by the name of its folder; nil without an error when AniList knows
// none by that very name (a near miss would put another story's words and pictures on
// it). "Akira - Epic Colored Edition" is asked for as "Akira" when it is not known whole.
func (a *AniList) Manga(ctx context.Context, title string, year int) (*Manga, error) {
	asked := []string{title}
	if first, _, ok := strings.Cut(title, " - "); ok {
		asked = append(asked, first)
	}
	for i, name := range asked {
		m, err := a.mangaNamed(ctx, name, year)
		if err != nil {
			return nil, err
		}
		if m != nil {
			m.Borrowed = i > 0
			return m, nil
		}
	}
	return nil, nil
}

func (a *AniList) mangaNamed(ctx context.Context, title string, year int) (*Manga, error) {
	body, err := json.Marshal(map[string]any{"query": anilistMangaQuery, "variables": map[string]any{"search": cleanSearchTitle(title)}})
	if err != nil {
		return nil, err
	}
	var resp struct {
		Data struct {
			Page *struct {
				Media []anilistManga `json:"media"`
			} `json:"Page"`
		} `json:"data"`
		Errors []struct {
			Message string `json:"message"`
			Status  int    `json:"status"`
		} `json:"errors"`
	}
	if err := getJSON(ctx, a.client, a.lim, http.MethodPost, a.endpoint, map[string]string{"Content-Type": "application/json"}, body, &resp); err != nil {
		if isNotFound(err) {
			return nil, nil
		}
		return nil, err
	}
	if len(resp.Errors) > 0 && resp.Errors[0].Status != http.StatusNotFound {
		return nil, errors.New("anilist: " + resp.Errors[0].Message)
	}
	if resp.Data.Page == nil {
		return nil, nil
	}
	return pickManga(resp.Data.Page.Media, title, year), nil
}

// pickManga takes the entry of that very name, spaces and marks apart ("Tokyo Ghoul re"
// is "Tokyo Ghoul:re"): by a title before a synonym, then of the folder's year, then the
// one most people know.
func pickManga(all []anilistManga, title string, year int) *Manga {
	want := bareTitle(title)
	if want == "" {
		return nil
	}
	var best *anilistManga
	rank := -1
	for i := range all {
		m := &all[i]
		r := -1
		for _, n := range []string{m.Title.English, m.Title.Romaji, m.Title.Native} {
			if bareTitle(n) == want {
				r = 2
			}
		}
		if r < 0 {
			for _, n := range m.Synonyms {
				if bareTitle(n) == want {
					r = 0
				}
			}
		}
		if r < 0 {
			continue
		}
		if year != 0 && m.StartDate.Year == year {
			r++
		}
		if r > rank || r == rank && m.Popularity > best.Popularity {
			best, rank = m, r
		}
	}
	if best == nil {
		return nil
	}
	out := &Manga{ID: best.ID, Title: firstNonEmpty(best.Title.English, best.Title.Romaji, best.Title.Native), Overview: StripHTML(best.Description), Year: best.StartDate.Year,
		Status: mangaStatus(best.Status), Cover: best.CoverImage.ExtraLarge, Banner: best.BannerImage, Genres: best.Genres}
	if best.Title.Romaji != out.Title {
		out.OriginalTitle = best.Title.Romaji
	}
	if best.AverageScore != nil {
		out.Score = float64(*best.AverageScore) / 10
	}
	if c := best.CoverImage.Color; len(c) == 7 && c[0] == '#' && strings.Trim(c[1:], "0123456789abcdefABCDEF") == "" {
		out.Color = c
	}
	for _, e := range best.Staff.Edges {
		role := strings.ToLower(e.Role)
		if name := e.Node.Name.Full; name != "" && (strings.HasPrefix(role, "story") || strings.HasPrefix(role, "art") || strings.HasPrefix(role, "original")) && !strings.Contains(role, "assist") && len(out.Authors) < 3 {
			out.Authors = append(out.Authors, model.MangaPerson{Name: name, Role: e.Role})
		}
	}
	for _, e := range best.Relations.Edges {
		if e.Node.Type == "ANIME" && e.RelationType != "CHARACTER" && e.RelationType != "OTHER" {
			out.Anime = append(out.Anime, e.Node.ID)
		}
	}
	return out
}

func mangaStatus(s string) string {
	switch s {
	case "FINISHED":
		return "Finished"
	case "RELEASING":
		return "Ongoing"
	case "HIATUS":
		return "On hiatus"
	case "CANCELLED":
		return "Cancelled"
	case "NOT_YET_RELEASED":
		return "Upcoming"
	}
	return ""
}

func bareTitle(s string) string {
	return strings.Map(func(r rune) rune {
		if unicode.IsLetter(r) || unicode.IsNumber(r) {
			return unicode.ToLower(r)
		}
		return -1
	}, s)
}

// Manga is AniList's answer about a manga (see AniList.Manga).
func (s *Service) Manga(ctx context.Context, title string, year int) (*Manga, error) {
	a := s.AniList()
	if a == nil {
		return nil, nil
	}
	return a.Manga(ctx, title, year)
}

// Picture downloads a picture a provider named.
func (s *Service) Picture(ctx context.Context, address string) ([]byte, error) {
	if !strings.HasPrefix(address, "https://") {
		return nil, errors.New("not a picture's address")
	}
	return s.readImageSource(ctx, address)
}
