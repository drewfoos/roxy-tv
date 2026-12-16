package api

import (
	"net/http"
	"strconv"
	"time"
	_ "time/tzdata" // a listener's zone by its name, whatever the server's system has
)

// GET /v1/music/wrapped?year=&tz= -> the profile's year in music (music.Wrapped)
// year: the year (the current one when left out); tz: the listener's time zone by its name
// ("America/Chicago"; the server's own when left out), for the days, the hours, the
// streaks and where the year begins.
func (s *Server) musicWrapped(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	loc := time.Local
	if name := r.URL.Query().Get("tz"); name != "" {
		l, err := time.LoadLocation(name)
		if err != nil || len(name) > 64 {
			writeErrorCode(w, 400, "unknown_time_zone", "tz must be a time zone's name, as America/Chicago")
			return
		}
		loc = l
	}
	year := 0
	if y := r.URL.Query().Get("year"); y != "" {
		n, err := strconv.Atoi(y)
		if err != nil || n < 1900 || n > 3000 {
			writeError(w, 400, "year must be a year")
			return
		}
		year = n
	}
	out, err := s.music.WrappedYear(r.Context(), p.ScopeID, year, loc)
	if err != nil {
		serverError(w, r, err)
		return
	}
	writeTagged(w, r, out)
}
