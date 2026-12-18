package api

import (
	"net/http"

	"github.com/roxy-media/roxy/server/internal/safe"
)

// POST /v1/segments/detect?season=<id>&dry=1
//
// Runs intro/outro detection by audio fingerprint for one season and returns the report
// (what was found per episode next to what the chapter markers said). `dry=1` reports
// without writing. Without `season`, every season still missing segments is queued in
// the background (202).
func (s *Server) detectSegments(w http.ResponseWriter, r *http.Request) {
	// Who may ask first, then whether it can be done: a non-admin used to learn the
	// service's state (503) before being refused.
	if !s.requireAdmin(w, r) {
		return
	}
	if s.segs == nil {
		writeError(w, 503, "segment detection not running")
		return
	}
	season := r.URL.Query().Get("season")
	if season == "" {
		safe.Work("intro detection sweep", func() { s.segs.SweepAll(s.life()) })
		w.WriteHeader(http.StatusAccepted)
		return
	}
	dry := r.URL.Query().Get("dry") == "1"
	rep, err := s.segs.DetectSeason(r.Context(), season, dry)
	if err != nil {
		serverError(w, r, err)
		return
	}
	writeJSON(w, 200, rep)
}
