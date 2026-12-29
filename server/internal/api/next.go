package api

import (
	"context"
	"net/http"
	"sort"
	"time"

	"github.com/go-chi/chi/v5"

	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/seasonlist"
)

// GET /v1/items/{id}/next -> {"item": Episode | null}: the episode a show's Play means for
// the caller (its profile), worked out here: the clients loaded every episode of the show
// (thousands for the longest) to pick one. A film answers itself. Same rule as the
// clients' nextToPlay / upNextOf (see nextToPlay).
func (s *Server) itemNext(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	it, err := s.store.GetItemOrMoved(ctx, chi.URLParam(r, "id"))
	if err != nil || it == nil {
		writeError(w, 404, "item not found")
		return
	}
	switch it.Type {
	case model.TypeMovie:
		one := []model.Item{*it}
		fillAvailability(one)
		s.attachUserData(ctx, one)
		writeJSON(w, 200, map[string]any{"item": one[0]})
		return
	case model.TypeSeries:
	default:
		writeError(w, 400, "a series or a film")
		return
	}
	eps, err := s.store.EpisodesOf(ctx, it.ID)
	if err != nil {
		serverError(w, r, err)
		return
	}
	writeJSON(w, 200, map[string]any{"item": s.nextOf(ctx, it.ID, eps)})
}

// nextOf is the episode Play means on the series' page, of all its episodes (which are
// given what can play and what the caller watched).
func (s *Server) nextOf(ctx context.Context, seriesID string, eps []model.Item) *model.Item {
	fillAvailability(eps)
	s.attachUserData(ctx, eps)
	// The order of watching (the season list's). Not read: the seasons' numbers alone.
	keys, err := s.store.WatchKeys(ctx, seriesID)
	if err != nil {
		keys = nil
	}
	return nextToPlay(eps, keys)
}

// nextToPlay is the episode a show's Play means: one in progress that is still where the
// show stands (see resumeIn), else the first unwatched one after the last watched, else
// the first unwatched, else the first (watch again). What cannot play (missing, unaired)
// never.
//
// "In order" is the order of watching, keys (the season list read from the top:
// seasonlist.Keys): after a season's last episode come the OVAs that came out before the
// next one, then that season. The extras at the list's foot count only when the show
// has nothing else. Without keys it is the seasons' numbers, specials only when there is
// nothing else: the rule the web's nextToPlay and the apps' upNextOf keep for when the
// server cannot be asked (the same cases in their tests).
func nextToPlay(eps []model.Item, keys map[string]seasonlist.Key) *model.Item {
	playable := []model.Item{}
	for _, e := range eps {
		if e.HasMedia && e.Availability != "missing" && e.Availability != "unaired" {
			playable = append(playable, e)
		}
	}
	season := func(e model.Item) int {
		if e.SeasonAired != nil {
			return *e.SeasonAired
		}
		return 1
	}
	number := func(e model.Item) int {
		switch {
		case e.IndexAired != nil:
			return *e.IndexAired
		case e.IndexAbsolute != nil:
			return *e.IndexAbsolute
		}
		return 0
	}
	// An episode's place: the season list's when it is known for every one of them.
	placed := keys != nil
	for _, e := range playable {
		if _, ok := keys[e.ID]; !ok {
			placed = false
		}
	}
	extra := func(e model.Item) bool {
		if placed {
			return keys[e.ID].Extra
		}
		return season(e) == 0
	}
	ordered := []model.Item{}
	for _, e := range playable {
		if !extra(e) {
			ordered = append(ordered, e)
		}
	}
	if len(ordered) == 0 {
		ordered = playable
	}
	sort.SliceStable(ordered, func(i, j int) bool {
		if placed {
			return keys[ordered[i].ID].Order < keys[ordered[j].ID].Order
		}
		if season(ordered[i]) != season(ordered[j]) {
			return season(ordered[i]) < season(ordered[j])
		}
		return number(ordered[i]) < number(ordered[j])
	})
	played := func(e model.Item) bool { return e.UserData != nil && e.UserData.Played }
	last := -1
	for i, e := range ordered {
		if played(e) {
			last = i
		}
	}
	if i := resumeIn(eps, ordered, last); i >= 0 {
		return &ordered[i]
	}
	for i := last + 1; i < len(ordered); i++ {
		if !played(ordered[i]) {
			return &ordered[i]
		}
	}
	for i := range ordered {
		if !played(ordered[i]) {
			return &ordered[i]
		}
	}
	if len(ordered) > 0 {
		return &ordered[0]
	}
	return nil
}

// resumeIn is the place in ordered of the episode in progress a show's Play resumes, or
// -1: Continue Watching's rule, so the two name the same episode. An episode in progress
// counts only when it was played at or after the show's latest finish (eps: every
// episode, the specials too) or, where either time is unknown, when it comes after the
// last watched one in order ([last], -1 for none). Of those, the one played last; on
// equal or unknown times the later in order. It took any episode in progress, however old
// and whatever was finished after it: one left part-way months ago made Play say "Resume
// E2" while Continue Watching offered E5. The web's nextToPlay and the apps' upNextOf
// keep the same rule (the same cases in their tests).
func resumeIn(eps, ordered []model.Item, last int) int {
	var finished *time.Time
	for _, e := range eps {
		if ud := e.UserData; ud != nil && ud.Played && ud.LastPlayedAt != nil && (finished == nil || ud.LastPlayedAt.After(*finished)) {
			finished = ud.LastPlayedAt
		}
	}
	best := -1
	for i, e := range ordered {
		ud := e.UserData
		if ud == nil || ud.PositionMs <= 0 {
			continue
		}
		if ud.LastPlayedAt != nil && finished != nil {
			if ud.LastPlayedAt.Before(*finished) {
				continue
			}
		} else if i < last {
			continue
		}
		if best < 0 || !playedBefore(e, ordered[best]) {
			best = i // ordered goes forward: on equal or unknown times the later wins
		}
	}
	return best
}

// playedBefore reports whether a was last played before b (an unknown time is the oldest).
func playedBefore(a, b model.Item) bool {
	ta, tb := a.UserData.LastPlayedAt, b.UserData.LastPlayedAt
	switch {
	case tb == nil:
		return false
	case ta == nil:
		return true
	}
	return ta.Before(*tb)
}
