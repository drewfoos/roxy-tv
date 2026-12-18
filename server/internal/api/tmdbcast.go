package api

import (
	"cmp"
	"context"
	"net/url"
	"slices"
	"strings"

	"github.com/roxy-media/roxy/server/internal/metadata"
)

// tmdbPerson is one of a TMDB cast: a person and the character they play.
type tmdbPerson struct {
	ID          int    `json:"id"`
	Name        string `json:"name"`
	Character   string `json:"character"`
	ProfilePath string `json:"profile_path"`
	// roles: the other characters the person played in a series (aggregate_credits).
	roles []string
}

// tmdbAggregate is TMDB's cast of a series' whole run (aggregate_credits): each person
// once, with every character they played and in how many episodes.
type tmdbAggregate struct {
	Cast []tmdbRunPerson `json:"cast"`
}

type tmdbRunPerson struct {
	ID                int        `json:"id"`
	Name              string     `json:"name"`
	ProfilePath       string     `json:"profile_path"`
	Roles             []tmdbRole `json:"roles"`
	TotalEpisodeCount int        `json:"total_episode_count"`
	Order             int        `json:"order"`
}

type tmdbRole struct {
	Character    string `json:"character"`
	EpisodeCount int    `json:"episode_count"`
}

// seriesCast is a series' cast: its whole run's (aggregate_credits), those in the most
// episodes first, each person as the character they played in the most episodes (their
// others are kept as roles); flat, TMDB's other list, only where there is none. The flat
// list is the latest season's cast, with a person's characters run together in one
// string ("Korra / Avatar Korra").
func seriesCast(agg tmdbAggregate, flat []tmdbPerson) []tmdbPerson {
	if len(agg.Cast) == 0 {
		return flat
	}
	people := slices.Clone(agg.Cast)
	slices.SortStableFunc(people, func(a, b tmdbRunPerson) int {
		return cmp.Or(cmp.Compare(b.TotalEpisodeCount, a.TotalEpisodeCount), cmp.Compare(a.Order, b.Order))
	})
	out := make([]tmdbPerson, 0, len(people))
	for _, p := range people {
		roles := slices.Clone(p.Roles)
		slices.SortStableFunc(roles, func(a, b tmdbRole) int { return cmp.Compare(b.EpisodeCount, a.EpisodeCount) })
		person := tmdbPerson{ID: p.ID, Name: p.Name, ProfilePath: p.ProfilePath}
		for _, r := range roles {
			if c := strings.TrimSpace(r.Character); c == "" {
				continue
			} else if person.Character == "" {
				person.Character = c
			} else {
				person.roles = append(person.roles, c)
			}
		}
		out = append(out, person)
	}
	return out
}

// tmdbSeriesCast reads a series' cast from TMDB (seriesCast): the whole run's, or the
// latest season's where TMDB has no other.
func tmdbSeriesCast(ctx context.Context, t *metadata.TMDB, tmdbID string) ([]tmdbPerson, error) {
	var agg tmdbAggregate
	if err := t.Get(ctx, "/tv/"+tmdbID+"/aggregate_credits", url.Values{}, &agg); err == nil && len(agg.Cast) > 0 {
		return seriesCast(agg, nil), nil
	}
	var credits struct {
		Cast []tmdbPerson `json:"cast"`
	}
	if err := t.Get(ctx, "/tv/"+tmdbID+"/credits", url.Values{}, &credits); err != nil {
		return nil, err
	}
	return credits.Cast, nil
}
