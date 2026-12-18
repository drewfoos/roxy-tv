package store

import (
	"context"
	"database/sql"
	"sort"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/seasonlist"
)

// missingMayStillCome is how long after it aired an episode the library has no file of
// may still be on its way (a download under way, a request being filled): until then
// Continue Watching waits for it rather than offering the episode after it. Two weeks: a
// grab is made within a day or two of an episode airing, so one missing for longer is
// taken as not coming and skipped, as before.
const missingMayStillCome = 14 * 24 * time.Hour

// continueMaxAge is how long a show (or a film left part-way) stays in Continue Watching
// with nothing played: a year, as Jellyfin's web client keeps Next Up.
const continueMaxAge = 365 * 24 * time.Hour

// continueChunk is how many shows' "what comes next" is worked out in one go. A variable
// so that a test can show the answer does not depend on it.
var continueChunk = 40

// ContinueItems is Home's Continue Watching: one entry per show, most recent first.
// A show whose latest activity is a half-watched episode offers that episode (the
// resume list); a show whose latest activity is a finished episode offers the next
// unwatched episode after it, as Crunchyroll does, so finishing E3 brings up E4 rather
// than dropping the show. Films appear while half-watched.
//
// What it asks of the database does not grow with how much was watched: the shows are
// taken a chunk at a time, most recent first (their episodes in one read, the episodes
// that come next in another), and it stops as soon as the list is full of entries more
// recent than every show not yet looked at. It asked five times and more for each of up
// to 300 shows before (1,515 statements for a profile with 600 series behind it).
func (s *Store) ContinueItems(ctx context.Context, scopeID string, limit int) ([]model.Item, error) {
	if limit <= 0 {
		limit = 20
	}
	type entry struct {
		item   model.Item
		at     string
		series string // the show it is an episode of; "" for a film
	}
	var entries []entry
	seriesAt := map[string]string{} // series id -> latest activity already represented
	// Nothing played for longer than continueMaxAge is offered (see continueMaxAge).
	cutoff := time.Now().Add(-continueMaxAge).UTC().Format(TimeFormat)

	// 1. Half-watched items (one episode per series), with when they were played.
	resume, err := s.ResumeItems(ctx, scopeID, limit)
	if err != nil {
		return nil, err
	}
	if len(resume) > 0 {
		args := []any{scopeID}
		for _, it := range resume {
			args = append(args, it.ID)
		}

		type played struct{ at, series string }
		when := map[string]played{}
		if err := each(ctx, s.db, func(rows row) error {
			var id string
			var p played
			if err := rows.Scan(&id, &p.at, &p.series); err != nil {
				return err
			}
			when[id] = p
			return nil
		}, `SELECT i.id, COALESCE(u.last_played_at, ''), COALESCE(se.parent_id, '')
			FROM items i JOIN user_item_data u ON u.item_guid = i.guid AND u.scope_id = ?
			LEFT JOIN items se ON se.id = i.parent_id AND i.type = 'episode'
			WHERE i.id IN (`+placeholders(len(resume))+`)`, args...); err != nil {
			return nil, err
		}

		for _, it := range resume {
			p := when[it.ID]
			if p.at < cutoff {
				continue // left long ago: a finish since would be newer still, and is kept
			}
			entries = append(entries, entry{it, p.at, p.series})
			if p.series != "" {
				seriesAt[p.series] = p.at
			}
		}
	}

	// 2. The latest finished episode of each series, picked per series in the query: a
	// limit over all finished episodes first let one long show (a 300-episode series
	// marked watched) fill the window and hide every other show's next episode. Episodes
	// finished at the same moment (one "mark all") give the last in order. A show whose
	// latest finish is older than the cutoff, or than the moment the profile took it off
	// Continue Watching (HideFromContinue), is left out.

	type finished struct {
		series, item string
		at           string
		marked       bool // the latest thing done to it was a "mark as watched", not a viewing
		plays        int  // the viewings it counts, this one included
	}
	var done []finished
	if err := each(ctx, s.db, func(rows row) error {
		var f finished
		var marked string
		if err := rows.Scan(&f.series, &f.item, &f.at, &marked, &f.plays); err != nil {
			return err
		}
		f.marked = marked != "" && marked >= f.at
		done = append(done, f)
		return nil
	}, `SELECT series, item, at, marked, plays FROM (
			SELECT se.parent_id AS series, i.id AS item,
				u.last_played_at AS at, COALESCE(u.marked_at, '') AS marked, u.play_count AS plays,
				ROW_NUMBER() OVER (PARTITION BY se.parent_id
					ORDER BY u.last_played_at DESC, COALESCE(se.index_aired, 0) DESC, COALESCE(i.index_aired, 0) DESC, i.id DESC) AS rn
			FROM user_item_data u
			JOIN items i ON i.guid = u.item_guid AND i.type = 'episode'
			JOIN items se ON se.id = i.parent_id
			WHERE u.scope_id = ? AND u.played = 1 AND u.last_played_at IS NOT NULL AND u.last_played_at <> ''
		) WHERE rn = 1 AND at >= ?
		  AND NOT EXISTS (SELECT 1 FROM items sr JOIN user_item_data h ON h.item_guid = sr.guid AND h.scope_id = ?
			WHERE sr.id = series AND h.continue_hidden_at >= at)
		ORDER BY at DESC LIMIT 300`, scopeID, cutoff, scopeID); err != nil {
		return nil, err
	}

	// 3. For each, the next episode not yet watched, when the finish is the series' latest
	// activity. The shows come most recent first, so once the list holds limit entries
	// more recent than the next show's finish, no later show can change it: its entry
	// would come after them, and a half-watched episode it replaced is older still.
	full := func(nextAt string) bool {
		n := 0
		for _, e := range entries {
			if e.at > nextAt {
				n++
			}
		}
		return n >= limit
	}
	today := time.Now()
	chunk := continueChunk
	if chunk < 1 {
		chunk = 1
	}
	for start := 0; start < len(done) && !full(done[start].at); start += chunk {
		part := done[start:min(len(done), start+chunk)]
		var ask []string
		for _, f := range part {
			if at, ok := seriesAt[f.series]; ok && at >= f.at {
				continue // a half-watched episode of this show is more recent
			}
			ask = append(ask, f.series)
		}
		episodes, err := s.watchEpisodesOf(ctx, scopeID, ask)
		if err != nil {
			return nil, err
		}
		next := map[string]string{} // series -> the episode that comes up
		var ids []string
		for _, f := range part {
			eps, asked := episodes[f.series]
			if !asked {
				continue
			}
			id := nextIn(eps, f.item, true)
			// Nothing unwatched after it. On a rewatch (every episode already watched)
			// the next one in order still comes up; otherwise this was the last there is.
			// A rewatch is a viewing: an episode that was only marked watched ("mark all
			// as watched" on a series) is not one, and used to bring up an episode the
			// profile had just marked.
			if id == "" && !f.marked && f.plays >= 2 && regularIn(eps, f.item) && allPlayedIn(eps) {
				id = nextIn(eps, f.item, false)
			} else if id != "" && onItsWay(eps, f.item, id, today) {
				id = "" // the episode before it may still come: wait for it
			}
			if id != "" {
				next[f.series] = id
				ids = append(ids, id)
			}
		}
		items, err := s.itemsByID(ctx, ids)
		if err != nil {
			return nil, err
		}
		for _, f := range part {
			it, ok := items[next[f.series]]
			if !ok {
				continue
			}
			// Replaces an older half-watched episode of the same show.
			if _, had := seriesAt[f.series]; had {
				for i := range entries {
					if entries[i].series == f.series {
						entries = append(entries[:i], entries[i+1:]...)
						break
					}
				}
			}
			seriesAt[f.series] = f.at
			entries = append(entries, entry{it, f.at, f.series})
		}
	}
	sort.SliceStable(entries, func(a, b int) bool { return entries[a].at > entries[b].at })
	out := make([]model.Item, 0, min(len(entries), limit))
	for _, e := range entries {
		if len(out) == limit {
			break
		}
		out = append(out, e.item)
	}
	return out, nil
}

// itemsByID reads items by their ids, with what a card shows of them (fillItemExtras).
func (s *Store) itemsByID(ctx context.Context, ids []string) (map[string]model.Item, error) {
	out := make(map[string]model.Item, len(ids))
	var items []model.Item
	for start := 0; start < len(ids); start += 500 {
		part := ids[start:min(len(ids), start+500)]
		args := make([]any, len(part))
		for i, id := range part {
			args[i] = id
		}

		if err := each(ctx, s.db, func(rows row) error {
			it, err := scanItem(rows)
			if err != nil {
				return err
			}
			items = append(items, *it)
			return nil
		}, `SELECT `+itemCols+` FROM items WHERE id IN (`+placeholders(len(part))+`)`, args...); err != nil {
			return nil, err
		}
	}
	if err := s.fillItemExtras(ctx, items); err != nil {
		return nil, err
	}
	for _, it := range items {
		out[it.ID] = it
	}
	return out, nil
}

// seriesEpisodes joins a series' seasons (se) to their episodes (i), both found by
// parent. Left to SQLite, "the next episode" read every episode in the library for each
// show on Continue Watching (it starts from the type index), one such read per show.
const seriesEpisodes = `items se INDEXED BY items_parent JOIN items i INDEXED BY items_parent ON i.parent_id = se.id`

// watchEpisode is one episode of a series as the order of watching needs it.
type watchEpisode struct {
	seasonlist.Episode
	played bool
}

// watchEpisodes reads every episode of a series (placeholders included: a season starts
// when its first episode came out, held or not), with whether the profile watched it
// ("" for nobody's).
func (s *Store) watchEpisodes(ctx context.Context, scopeID, seriesID string) ([]watchEpisode, error) {
	of, err := s.watchEpisodesOf(ctx, scopeID, []string{seriesID})
	return of[seriesID], err
}

// watchEpisodesOf is watchEpisodes for several series in one read. Every series asked
// for has an entry, an empty one when it has no episodes.
func (s *Store) watchEpisodesOf(ctx context.Context, scopeID string, seriesIDs []string) (map[string][]watchEpisode, error) {
	out := make(map[string][]watchEpisode, len(seriesIDs))
	for _, id := range seriesIDs {
		out[id] = nil
	}
	for start := 0; start < len(seriesIDs); start += 500 {
		part := seriesIDs[start:min(len(seriesIDs), start+500)]
		args := []any{scopeID}
		for _, id := range part {
			args = append(args, id)
		}

		if err := each(ctx, s.db, func(rows row) error {
			var e watchEpisode
			var series string
			var season, bs, be, as sql.NullInt64
			var virtual, played int
			if err := rows.Scan(&series, &e.ID, &e.SeasonID, &season, &e.Number, &e.Title, &e.Date, &e.RuntimeMs, &virtual, &bs, &be, &as, &played); err != nil {
				return err
			}
			e.Season = seasonlist.Unnumbered
			if season.Valid {
				e.Season = int(season.Int64)
			}
			e.Virtual, e.played = virtual == 1, played == 1
			e.BeforeSeason, e.BeforeEpisode, e.AfterSeason = ptrInt(bs), ptrInt(be), ptrInt(as)
			out[series] = append(out[series], e)
			return nil
		}, `SELECT se.parent_id, i.id, se.id, se.index_aired, COALESCE(i.index_aired, i.index_absolute, 0),
			COALESCE(i.title, ''), COALESCE(i.premiere_date, ''), COALESCE(i.runtime_ms, 0), i.is_virtual,
			i.airs_before_season, i.airs_before_episode, i.airs_after_season, COALESCE(u.played, 0)
			FROM `+seriesEpisodes+`
			LEFT JOIN user_item_data u ON u.item_guid = i.guid AND u.scope_id = ?
			WHERE se.parent_id IN (`+placeholders(len(part))+`) AND i.type = 'episode'`, args...); err != nil {
			return nil, err
		}
	}
	return out, nil
}

func watchKeys(eps []watchEpisode) map[string]seasonlist.Key {
	plain := make([]seasonlist.Episode, len(eps))
	for i := range eps {
		plain[i] = eps[i].Episode
	}
	return seasonlist.Keys(plain)
}

// WatchKeys gives every episode of a series its place in the order the series is
// watched in: the season list read from the top (seasonlist.Keys).
func (s *Store) WatchKeys(ctx context.Context, seriesID string) (map[string]seasonlist.Key, error) {
	eps, err := s.watchEpisodes(ctx, "", seriesID)
	if err != nil {
		return nil, err
	}
	return watchKeys(eps), nil
}

// nextIn is the first real episode of a series after the one just finished (afterID) in
// the order of watching: the season list read from the top, so the OVAs that came out
// between two seasons come between them (seasonlist.Keys; it went by the seasons'
// numbers before, and after a season's last episode came the next season's first). With
// unplayedOnly, the first the profile has not watched. The extras at the list's foot
// never come up; after one of them, what is next is counted from the top. "" for none.
func nextIn(eps []watchEpisode, afterID string, unplayedOnly bool) string {
	keys := watchKeys(eps)
	after := int64(-1)
	if k, ok := keys[afterID]; ok && !k.Extra {
		after = k.Order
	}
	best, bestAt := "", int64(0)
	for _, e := range eps {
		k := keys[e.ID]
		if e.ID == afterID || e.Virtual || k.Extra || k.Order <= after || (unplayedOnly && e.played) {
			continue
		}
		if best == "" || k.Order < bestAt || (k.Order == bestAt && e.ID < best) {
			best, bestAt = e.ID, k.Order
		}
	}
	return best
}

// onItsWay reports whether, between the episode just finished (afterID) and the one
// that would come up (nextID) in the order of watching, a regular episode the profile has
// not watched aired in the last [missingMayStillCome] and has no file: it may still be on
// its way, and offering nextID would have it watched first. A special is not waited for
// (the library rarely holds them all), nor one with no date (announced, not aired) or not
// aired yet. Jellyfin and Roxy both skipped past it.
func onItsWay(eps []watchEpisode, afterID, nextID string, now time.Time) bool {
	keys := watchKeys(eps)
	after := int64(-1)
	if k, ok := keys[afterID]; ok && !k.Extra {
		after = k.Order
	}
	before := keys[nextID].Order
	today, since := now.Format("2006-01-02"), now.Add(-missingMayStillCome).Format("2006-01-02")
	for _, e := range eps {
		k := keys[e.ID]
		if !e.Virtual || e.played || k.Extra || e.Season <= 0 || e.Season == seasonlist.Unnumbered || k.Order <= after || k.Order >= before {
			continue
		}
		if len(e.Date) >= 10 && e.Date[:10] < today && e.Date[:10] >= since {
			return true
		}
	}
	return false
}

// regularIn reports whether the episode id of a series is a regular one: in a numbered
// season, and not one of the extras at the foot of the season list. Only the second
// viewing of one starts a rewatch (ContinueItems: plays >= 2): a special or an OVA
// watched for the first time after the finale, or the last gap of a show watched out of
// order filled in, offered the first episode again, the season after the OVA, or the
// episode after the gap, as if the show were being watched again (Jellyfin leaves the
// specials out of its rewatch too). A watched row brought in from elsewhere that counts
// no play is one viewing: its rewatch begins at one play (setProgress), so finishing it
// counts the second.
func regularIn(eps []watchEpisode, id string) bool {
	for _, e := range eps {
		if e.ID == id {
			return e.Season > 0 && e.Season != seasonlist.Unnumbered && !watchKeys(eps)[id].Extra
		}
	}
	return false
}

// allPlayedIn reports whether the profile has watched every real regular episode of a
// series (so finishing one again is a rewatch): the episodes of its numbered seasons,
// the specials' season (0) and one without a number left out.
func allPlayedIn(eps []watchEpisode) bool {
	for _, e := range eps {
		if !e.Virtual && e.Season > 0 && e.Season != seasonlist.Unnumbered && !e.played {
			return false
		}
	}
	return true
}
