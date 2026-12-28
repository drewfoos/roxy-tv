package api

import (
	"net/http"
	"strconv"

	"github.com/go-chi/chi/v5"

	"github.com/roxy-media/roxy/server/internal/discover"
	"github.com/roxy-media/roxy/server/internal/model"
)

// filmPage is all a film's page shows. Similar and Details are null when TMDB or AniList
// was not asked for them yet: the page asks for that one by its own address, which waits.
type filmPage struct {
	Item    *model.Item      `json:"item"`
	PartOf  []model.Item     `json:"partOf"`
	Similar []discover.Item  `json:"similar"`
	Extras  []model.Item     `json:"extras"`
	Details *detailsResponse `json:"details"`
}

// GET /v1/items/{id}/page[?audio=]: a film's page in one answer that waits for nobody.
// The page asked for the film and then for four things beside it: two trips to the server
// one after the other, which away from home is most of what its opening took.
func (s *Server) itemPage(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	it, err := s.wholeItem(ctx, chi.URLParam(r, "id"))
	if err != nil {
		serverError(w, r, err)
		return
	}
	if it == nil {
		writeError(w, 404, "item not found")
		return
	}
	if it.Type != model.TypeMovie {
		writeError(w, 404, "only a film has this page")
		return
	}
	s.asked.opened(it.ID)
	out := filmPage{Item: it, PartOf: s.partOf(ctx, it), Similar: []discover.Item{}}
	if out.Extras, err = s.extrasOf(ctx, it.ID); err != nil {
		serverError(w, r, err)
		return
	}
	if id, _ := strconv.Atoi(it.ProviderIDs["tmdb"]); s.discover != nil && id != 0 {
		if similar, ok := s.discover.SimilarAtHand(ctx, "movie", id); ok {
			out.Similar = similar
		} else {
			out.Similar = nil
		}
	}
	if d, ok := s.detailsOf(ctx, it, r.URL.Query().Get("audio"), false); ok {
		d.Item.Sources = nil // (the film itself has them)
		out.Details = d
	}
	writeJSON(w, 200, out)
}
