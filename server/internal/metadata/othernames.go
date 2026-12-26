package metadata

import (
	"context"
	"net/url"
	"strconv"
	"strings"
	"unicode/utf8"

	"github.com/roxy-media/roxy/server/internal/model"
)

// Bounds of what is kept of a title's other names: TMDB's list is written by its users.
const (
	maxOtherNames   = 60
	maxOtherNameLen = 200
)

// OtherNames asks TMDB what else a series or a film is called: its original title, and
// every alternative one (in Latin letters, in other countries, nicknames). A title TMDB
// no longer has is one with none.
func (t *TMDB) OtherNames(ctx context.Context, id string, movie bool) ([]string, error) {
	if !model.ProviderIDValid("tmdb", id) {
		return nil, nil
	}
	n, err := strconv.Atoi(id)
	if err != nil {
		return nil, nil
	}
	var d struct {
		Name             string `json:"name"`
		Title            string `json:"title"`
		OriginalName     string `json:"original_name"`
		OriginalTitle    string `json:"original_title"`
		AlternativeNames struct {
			Results []struct {
				Title string `json:"title"`
			} `json:"results"` // a series'
			Titles []struct {
				Title string `json:"title"`
			} `json:"titles"` // a film's
		} `json:"alternative_titles"`
	}
	kind := "/tv/"
	if movie {
		kind = "/movie/"
	}
	if err := t.get(ctx, kind+strconv.Itoa(n), url.Values{"append_to_response": {"alternative_titles"}}, &d); err != nil {
		if isNotFound(err) {
			return nil, nil
		}
		return nil, err
	}
	var out []string
	seen := map[string]bool{}
	add := func(name string) {
		name = strings.TrimSpace(name)
		key := strings.ToLower(name)
		if name == "" || len(name) > maxOtherNameLen || !utf8.ValidString(name) || seen[key] || len(out) == maxOtherNames {
			return
		}
		seen[key] = true
		out = append(out, name)
	}
	add(d.OriginalName)
	add(d.OriginalTitle)
	add(d.Name)
	add(d.Title)
	for _, a := range d.AlternativeNames.Results {
		add(a.Title)
	}
	for _, a := range d.AlternativeNames.Titles {
		add(a.Title)
	}
	return out, nil
}
