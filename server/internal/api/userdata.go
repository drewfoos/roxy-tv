package api

import (
	"context"
	"encoding/json"
	"log/slog"
	"net/http"
	"strconv"
	"time"

	"github.com/go-chi/chi/v5"
	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

// Watch state (docs/api/native.md "Watch state").

// playedThreshold: a position at or beyond this fraction of the runtime counts as
// watched (Jellyfin's default MaxResumePct is 90).
const playedThreshold = 0.90

func userFrom(w http.ResponseWriter, r *http.Request) *model.Principal {
	p := auth.PrincipalFrom(r.Context())
	if p == nil || p.User == nil {
		writeError(w, 401, "a user login is required")
		return nil
	}
	return p
}

// GET /v1/me/resume?limit=
func (s *Server) resume(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	limit, _ := strconv.Atoi(r.URL.Query().Get("limit"))
	items, err := s.store.ResumeItems(r.Context(), p.ScopeID, limit)
	if err != nil {
		serverError(w, r, err)
		return
	}
	if items == nil {
		items = []model.Item{}
	}
	s.fillSeriesRefs(r.Context(), items)
	s.attachUserData(r.Context(), items)
	writeJSON(w, 200, map[string]any{"items": items})
}

// GET /v1/me/history?limit= -> {items}: what the profile played, most recent first.
func (s *Server) history(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	limit, _ := strconv.Atoi(r.URL.Query().Get("limit"))
	items, err := s.store.HistoryItems(r.Context(), p.ScopeID, limit)
	if err != nil {
		serverError(w, r, err)
		return
	}
	if items == nil {
		items = []model.Item{}
	}
	s.fillSeriesRefs(r.Context(), items)
	s.attachUserData(r.Context(), items)
	writeJSON(w, 200, map[string]any{"items": items})
}

// SubtitlesOff is the subtitleIndex a client sends, and gets back in userData, for
// "subtitles turned off". It is never a stream index.
const SubtitlesOff = -1

// POST /v1/me/progress {itemId, positionMs, audioIndex?, subtitleIndex?} -> 204
func (s *Server) progress(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	var body struct {
		ItemID        string `json:"itemId"`
		PositionMs    int64  `json:"positionMs"`
		AudioIndex    *int   `json:"audioIndex"`
		SubtitleIndex *int   `json:"subtitleIndex"`
		// When the position was reached (Unix ms), sent by a phone replaying reports it
		// made offline. Live reports leave it out.
		At int64 `json:"at"`
		// How long ago the position was reached, by the sender's own clock (ms). Preferred
		// over At: only an elapsed time crosses, so a phone whose clock is off by minutes
		// is not believed about which came first. Sent with live reports too: a player
		// left paused that reports (stop, close) after the episode was finished on another
		// device is then older than the finish, and no longer marks it unwatched.
		AgeMs *int64 `json:"ageMs"`
		// The version (media source) playing. Its own length decides "watched" (Jellyfin
		// does the same): the item's runtime is whichever version was scanned last, so a
		// theatrical cut never reached 90% of the extended one's length.
		SourceID string `json:"sourceId"`
		// The size of the file playing (bytes), as the player was told it: with sourceId it
		// says which file the track numbers are of (store.PlayedFile). A file replaced while
		// it plays, and one written over under the same name, plays on.
		SourceSize int64 `json:"sourceSize"`
		// The length of what is playing (ms), as the player knows it. Used only when
		// sourceId no longer names one of the item's versions (an offline report sent after
		// the item was recreated: new item, new source ids): the version of that length is
		// then taken, never the number itself.
		DurationMs int64 `json:"durationMs"`
		// What the player is doing, for "Now playing": playing | paused | stopped (the
		// player closed). Left out by players that do not say; the position is saved the
		// same either way.
		State string `json:"state"`
		// Whether the sender's copy of the item said it was watched when this viewing
		// began (a phone playing its download from what it had last read). False on an
		// item the server has as watched: it was finished elsewhere, unknown to the sender,
		// and a position that is not itself a finish leaves it watched unless it is past
		// half its length (store.UnknowingRewatchMs). Left out: as before (a position past
		// the minimum begins a rewatch).
		KnewPlayed *bool `json:"knewPlayed"`
	}
	if err := json.NewDecoder(r.Body).Decode(&body); err != nil || body.ItemID == "" {
		writeError(w, 400, "invalid request body")
		return
	}
	// subtitleIndex -1 means "subtitles off" and is stored as such, so the choice sticks
	// (omitting it keeps the saved one, which used to bring subtitles back next time).
	// Any other negative is read as off too, so a stored index is a real stream or -1.
	if body.SubtitleIndex != nil && *body.SubtitleIndex < 0 {
		off := SubtitlesOff
		body.SubtitleIndex = &off
	}
	it, err := s.store.GetItemOrMoved(r.Context(), body.ItemID)
	if err != nil {
		serverError(w, r, err)
		return
	}
	if it == nil {
		writeError(w, 404, "item not found")
		return
	}
	if body.PositionMs < 0 {
		body.PositionMs = 0
	}
	s.nowPlaying(p, it.ID, body.SourceID, body.PositionMs, body.DurationMs, body.AudioIndex, body.SubtitleIndex, body.State, body.At != 0)
	// A position at 0 or below says nothing of where the viewer is (a player that lost its
	// clock, a stream stalled at its start: Jellyfin met one sending a negative position):
	// it changes no watch state. Taken as 0, it was under the minimum resume point and
	// cleared the item's resume point. Roxy's own players never send one.
	if body.PositionMs == 0 {
		w.WriteHeader(http.StatusNoContent)
		return
	}
	runtime := int64(0)
	if it.RuntimeMs != nil {
		runtime = *it.RuntimeMs
	}
	var segs []model.MediaSegment
	if v := s.playedVersion(r.Context(), it.ID, body.SourceID, body.DurationMs); v != nil {
		runtime, segs = v.DurationMs, v.Segments
	}
	played, minMs := playStateEnding(body.PositionMs, runtime, endingStart(runtime, segs))
	// A replayed offline report (At set) from before the item's latest activity (finished
	// or watched further on another device since) would wind it back, and on a watched
	// episode leave it watched and part-way at once. The AsOf writes drop it, checking in
	// the same statement as the write: a separate read first let a live report from another
	// device land in between and then be overwritten by the older one.
	applied := true
	asOf, hasAsOf := reportTime(body.At, body.AgeMs, time.Now())
	switch {
	case hasAsOf && played:
		applied, err = s.store.FinishPlayAsOf(r.Context(), p.ScopeID, it.GUID, asOf)
	case played:
		err = s.store.FinishPlay(r.Context(), p.ScopeID, it.GUID)
	default:
		var at *time.Time
		if hasAsOf {
			at = &asOf
		}
		rewatchMs := minMs
		if body.KnewPlayed != nil && !*body.KnewPlayed {
			rewatchMs = store.UnknowingRewatchMs(runtime, minMs)
		}
		applied, err = s.store.SetProgressMinFrom(r.Context(), p.ScopeID, it.GUID, store.PlayedFile{SourceID: body.SourceID, Size: body.SourceSize}, at, body.PositionMs, minMs, rewatchMs, body.AudioIndex, body.SubtitleIndex)
	}
	if err != nil {
		serverError(w, r, err)
		return
	}
	switch {
	case !applied:
		slog.Info("progress: older than the item's latest activity, ignored", "item", it.Title, "positionMs", body.PositionMs)
	case played:
		slog.Info("playback finished", "user", p.User.Name, "item", it.Title, "positionMs", body.PositionMs)
		s.hub.Nudge(p.UserID, p.ScopeID, p.DeviceID) // the profile's other players read their lists again
	}
	w.WriteHeader(http.StatusNoContent)
}

// playedVersion is the version a report was made from, with its segments: the source it
// names, when that is one of the item's; else the item's version whose length matches the
// one the player reported (within 5%, the closest); else nil (the item's runtime decides).
func (s *Server) playedVersion(ctx context.Context, itemID, sourceID string, reportedMs int64) *model.MediaSource {
	if sourceID != "" {
		if src, err := s.store.GetSource(ctx, sourceID); err == nil && src != nil && src.ItemID == itemID && src.DurationMs > 0 {
			return src
		}
	}
	if reportedMs <= 0 {
		return nil
	}
	srcs, err := s.store.SourcesForItem(ctx, itemID)
	if err != nil {
		return nil
	}
	var best *model.MediaSource
	bestDiff := int64(-1)
	for i := range srcs {
		src := &srcs[i]
		if src.DurationMs <= 0 {
			continue
		}
		diff := src.DurationMs - reportedMs
		if diff < 0 {
			diff = -diff
		}
		if diff*20 <= src.DurationMs && (bestDiff < 0 || diff < bestDiff) {
			best, bestDiff = src, diff
		}
	}
	return best
}

// endingMinFraction: an outro segment starting before this fraction of the runtime is
// not taken for the ending (an insert song, a mis-detection).
const endingMinFraction = 0.60

// endingStart is where the version's ending (its outro: the ED, the credits) starts, or
// 0 when none is known: the earliest outro segment in the back 40% of [runtimeMs].
func endingStart(runtimeMs int64, segs []model.MediaSegment) int64 {
	if runtimeMs <= 0 {
		return 0
	}
	start := int64(0)
	for _, sg := range segs {
		if sg.Type != "outro" || sg.StartMs >= runtimeMs || float64(sg.StartMs) < float64(runtimeMs)*endingMinFraction {
			continue
		}
		if start == 0 || sg.StartMs < start {
			start = sg.StartMs
		}
	}
	return start
}

// playStateEnding is playState with the version's ending known ([endMs] > 0): watched
// once the ending starts, not at 90%. Found on Alya S1E9 (25:11): 90% is 22:40, a minute
// before its ED at 23:40, so stopping in the last scene counted it watched and it reopened
// from the start. Without a known ending, 90% as before.
func playStateEnding(positionMs, runtimeMs, endMs int64) (played bool, minMs int64) {
	if endMs <= 0 || runtimeMs <= 0 {
		return playState(positionMs, runtimeMs)
	}
	played, minMs = playState(positionMs, runtimeMs)
	if runtimeMs < store.ShortItemMs {
		return played, minMs // a short item's own rule (no resume point) stands
	}
	return positionMs >= endMs || positionMs >= runtimeMs-1000, minMs
}

// playState is what a position means for an item [runtimeMs] long, after Jellyfin's
// rules: from 90% on (or within the last second) it is watched; before the minimum
// resume point (store.MinResumeMs: 5%, at most 2 minutes, at least 30 s) it is a peek
// that keeps no resume point; an item under 5 minutes keeps no resume point at all, so
// past its minimum it is watched. Unknown length: never watched by position (Jellyfin
// calls it watched, which with reports every 10 s would mark everything at once).
func playState(positionMs, runtimeMs int64) (played bool, minMs int64) {
	minMs = store.MinResumeMs(runtimeMs)
	if runtimeMs <= 0 {
		return false, minMs
	}
	if float64(positionMs) >= float64(runtimeMs)*playedThreshold || positionMs >= runtimeMs-1000 {
		return true, minMs
	}
	if runtimeMs < store.ShortItemMs && positionMs >= minMs {
		return true, minMs
	}
	return false, minMs
}

// reportTime is when a report's position (or mark) happened, by the server's clock: now
// less ageMs when the sender gave it, else at (the sender's clock, older clients), else
// nothing (a report of now, applied always).
func reportTime(at int64, ageMs *int64, now time.Time) (time.Time, bool) {
	switch {
	case ageMs != nil && *ageMs >= 0:
		return now.Add(-time.Duration(*ageMs) * time.Millisecond), true
	case at > 0:
		return time.UnixMilli(at), true
	}
	return time.Time{}, false
}

// POST|DELETE /v1/me/played/{itemId}[?at=unixMs|?age=ms]
//
// at: when a phone replays a watched mark it made offline, the time it was made. The mark
// is then dropped if the item saw activity since (rewatched on another device), as with
// the at of POST /v1/me/progress; without it an old mark always won and flipped the item
// back to watched. For one item, watched (POST) or unwatched (DELETE); a series or season
// is marked as it is asked, now.
func (s *Server) played(w http.ResponseWriter, r *http.Request) {
	var at int64
	if v := r.URL.Query().Get("at"); v != "" {
		n, err := strconv.ParseInt(v, 10, 64)
		if err != nil || n <= 0 {
			writeError(w, 400, "invalid at")
			return
		}
		at = n
	}
	// age: how long ago the mark was made, by the sender's clock (see reportTime).
	var age *int64
	if v := r.URL.Query().Get("age"); v != "" {
		n, err := strconv.ParseInt(v, 10, 64)
		if err != nil || n < 0 {
			writeError(w, 400, "invalid age")
			return
		}
		age = &n
	}
	asOf, hasAsOf := reportTime(at, age, time.Now())
	s.setFlag(w, r, func(ctx context.Context, userID string, it *model.Item, on bool) error {
		// A series or season stands for its episodes ("mark all as watched").
		if it.Type == model.TypeSeries || it.Type == model.TypeSeason {
			return s.store.MarkPlayedUnder(ctx, userID, it.ID, on)
		}
		if hasAsOf {
			mark := s.store.MarkPlayedAsOf
			if !on {
				mark = s.store.UnmarkPlayedAsOf
			}
			ok, err := mark(ctx, userID, it.GUID, asOf)
			if err == nil && !ok {
				slog.Info("played: older than the item's latest activity, ignored", "item", it.Title, "watched", on)
			}
			return err
		}
		return s.store.MarkPlayed(ctx, userID, it.GUID, on)
	})
}

// DELETE /v1/me/continue/{itemId} -> 204: "Remove from Continue Watching". An episode or a
// season stands for its show, a show or a film for itself. It stays off the caller's
// profile's Continue Watching until something of it is played again
// (store.HideFromContinue). Anything else is refused (400).
func (s *Server) removeFromContinue(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	ctx := r.Context()
	it, err := s.store.GetItemOrMoved(ctx, chi.URLParam(r, "itemId"))
	if err != nil {
		serverError(w, r, err)
		return
	}
	for it != nil && (it.Type == model.TypeEpisode || it.Type == model.TypeSeason) && it.ParentID != nil {
		if it, err = s.store.GetItem(ctx, *it.ParentID); err != nil {
			serverError(w, r, err)
			return
		}
	}
	if it == nil {
		writeError(w, 404, "item not found")
		return
	}
	if it.Type != model.TypeSeries && it.Type != model.TypeMovie {
		writeError(w, 400, "a show, an episode or a film")
		return
	}
	if err := s.store.HideFromContinue(ctx, p.ScopeID, it.GUID); err != nil {
		serverError(w, r, err)
		return
	}
	s.hub.Nudge(p.UserID, p.ScopeID, p.DeviceID)
	w.WriteHeader(http.StatusNoContent)
}

// POST|DELETE /v1/me/favorite/{itemId}
// favorite puts a show or a film on the profile's Watchlist (POST) or takes it off
// (DELETE). The Watchlist is titles: every client lists `type=series,movie&favorites=1`,
// and an episode's menu saves its show. A favourite set on an episode, a season or an
// extra (another server's history brought in, a script) was taken and kept where no
// client shows it or can clear it; such a POST is refused now (400 not_a_title). A DELETE
// is taken for any item, so one set before can be cleared.
func (s *Server) favorite(w http.ResponseWriter, r *http.Request) {
	s.setFlagOf(w, r, onTheWatchlist, func(ctx context.Context, userID string, it *model.Item, on bool) error {
		return s.store.SetFavorite(ctx, userID, it.GUID, on)
	})
}

// onTheWatchlist: a POST of a favourite is for a show or a film (a DELETE for anything).
func onTheWatchlist(w http.ResponseWriter, r *http.Request, it *model.Item) bool {
	if r.Method != http.MethodPost || it.Type == model.TypeSeries || it.Type == model.TypeMovie {
		return true
	}
	writeErrorCode(w, 400, "not_a_title", "Only a show or a film can be on the Watchlist.")
	return false
}

func (s *Server) setFlag(w http.ResponseWriter, r *http.Request, set func(ctx context.Context, userID string, it *model.Item, on bool) error) {
	s.setFlagOf(w, r, nil, set)
}

// setFlagOf is setFlag with may, which looks at the item first and answers the refusal
// itself (false) when the flag is not for that item.
func (s *Server) setFlagOf(w http.ResponseWriter, r *http.Request, may func(http.ResponseWriter, *http.Request, *model.Item) bool, set func(ctx context.Context, userID string, it *model.Item, on bool) error) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	it, err := s.store.GetItemOrMoved(r.Context(), chi.URLParam(r, "itemId"))
	if err != nil {
		serverError(w, r, err)
		return
	}
	if it == nil {
		writeError(w, 404, "item not found")
		return
	}
	if may != nil && !may(w, r, it) {
		return
	}
	if err := set(r.Context(), p.ScopeID, it, r.Method == http.MethodPost); err != nil {
		serverError(w, r, err)
		return
	}
	// The profile's other players ("Play on"'s poll) read what they show of it again.
	s.hub.Nudge(p.UserID, p.ScopeID, p.DeviceID)
	d, err := s.store.GetUserItemData(r.Context(), p.ScopeID, it.GUID)
	if err != nil {
		serverError(w, r, err)
		return
	}
	writeJSON(w, 200, map[string]any{"itemId": it.ID, "userData": d.Native()})
}
