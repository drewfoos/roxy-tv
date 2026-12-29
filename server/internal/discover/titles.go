package discover

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"strconv"
	"strings"
	"time"
)

// TMDB's facts of a title are kept in the database (keptTitle), in front of them the ones
// used lately in memory. They were in memory alone, for three hours: a title opened from
// the front page waited for TMDB after every start of the server, and one opened now and
// then always did (0.1 to 1 s; measured on 15 titles).
//
// What is decided by them (a request, its seasons) goes by facts at most detailsLife old,
// waited for (detailBase). What is only shown takes them however old (baseAtHand), says so
// (Detail.Stale), and has them read again behind the answer.

// keptTitle is a Detail as it is kept: with what no answer carries, and with no word of
// the library or the requests, which every answer reads anew (withLocalState).
type keptTitle struct {
	Detail   *Detail           `json:"detail"`
	LastAir  string            `json:"lastAir,omitempty"`
	Episodes map[int][]Episode `json:"episodes,omitempty"` // Detail.groupEpisodes
	Hero     string            `json:"hero,omitempty"`     // the vertical banner chosen: TMDB's path
}

func (s *Service) keepTitle(ctx context.Context, key string) (keptTitle, error) {
	kind, id, _ := strings.Cut(key, ":")
	n, _ := strconv.Atoi(id)
	d, err := s.readTitle(ctx, kind, n)
	if err != nil {
		return keptTitle{}, err
	}
	s.details.put(key, d)
	hero, _ := s.heroPicks.get(key)
	return keptTitle{Detail: d, LastAir: d.lastAir, Episodes: d.groupEpisodes, Hero: hero}, nil
}

// unpack is what was kept, read at at, as the rest of the package has it.
func (s *Service) unpack(key string, k keptTitle, at time.Time) *Detail {
	d := *k.Detail
	d.lastAir, d.groupEpisodes = k.LastAir, k.Episodes
	// (Kept before the banner was the original: at once, not when it is next read.)
	d.Backdrop = strings.Replace(d.Backdrop, "/t/p/w1280/", "/t/p/original/", 1)
	if _, known := s.heroPicks.get(key); !known {
		s.heroPicks.put(key, k.Hero) // (a server started again knows no choice)
	}
	if time.Since(at) < detailsLife {
		s.details.putOf(key, &d, at)
	}
	return &d
}

// detailBase is TMDB's facts of a title, at most detailsLife old.
func (s *Service) detailBase(ctx context.Context, kind string, tmdbID int) (*Detail, error) {
	if kind != "tv" && kind != "movie" {
		return nil, errors.New("type must be tv or movie")
	}
	key := titleKey(kind, tmdbID)
	if base, ok := s.details.get(key); ok {
		return base, nil
	}
	k, at, err := s.titles.Fresh(ctx, key)
	if err != nil {
		return nil, err
	}
	if k.Detail == nil {
		return nil, fmt.Errorf("discover: nothing kept of %s", key)
	}
	return s.unpack(key, k, at), nil
}

// baseAtHand is TMDB's facts of a title however old, without ever waiting for TMDB; false
// when there are none.
func (s *Service) baseAtHand(ctx context.Context, kind string, tmdbID int) (base *Detail, stale, ok bool) {
	key := titleKey(kind, tmdbID)
	if base, ok := s.details.get(key); ok {
		return base, false, true
	}
	k, at, ok := s.titles.Since(ctx, key)
	if !ok || k.Detail == nil {
		return nil, false, false
	}
	return s.unpack(key, k, at), time.Since(at) > detailsLife, true
}

// DetailAtHand is Detail for a page that waits for nobody: false when TMDB was never
// asked about the title.
func (s *Service) DetailAtHand(ctx context.Context, kind string, tmdbID int) (*Detail, bool) {
	base, stale, ok := s.baseAtHand(ctx, kind, tmdbID)
	if !ok {
		return nil, false
	}
	d := s.withLocalState(ctx, kind, tmdbID, base)
	d.Stale = stale
	return d, true
}

// readyLife is how old the facts may be that a page is given at once. They are read again
// whenever a page shows them, so this is for the titles nobody opens.
const readyLife = 3 * 24 * time.Hour

// RenewDetail reads a title's facts ahead of whoever opens it, and says until when they
// are good (keep.Answers.Renew).
func (s *Service) RenewDetail(ctx context.Context, kind string, tmdbID int) (time.Time, error) {
	return s.titles.RenewAfter(ctx, titleKey(kind, tmdbID), readyLife)
}

// forget: what is known of a title is wrong; it is read again.
func (s *Service) forget(ctx context.Context, key string) {
	s.details.drop(key)
	if err := s.titles.Drop(ctx, key); err != nil {
		slog.Warn("discover: dropping a kept title", "title", key, "err", err)
	}
}

// SweepKept drops what is kept about titles wanted says no to ("tv:1399").
func (s *Service) SweepKept(ctx context.Context, wanted func(key string) bool) error {
	return errors.Join(s.titles.Sweep(ctx, wanted), s.similar.Sweep(ctx, wanted))
}

// FrontTitle is a title that is opened from Discover's front page.
type FrontTitle struct {
	Kind   string
	TMDBID int
	Head   bool // among the first of its row: what is opened most
}

// frontPageLife is how old the front page is let become while nobody opens it. (It is
// given as it is to whoever does, and made again behind the answer.)
const frontPageLife = 24 * time.Hour

// FrontPage is the titles of the front page and of the requests shown on it, each once,
// the first of each row before the others.
func (s *Service) FrontPage(ctx context.Context) ([]FrontTitle, error) {
	s.mu.Lock()
	rows := s.rows
	var job *rowsJob
	if rows == nil || time.Since(s.rowsAt) > frontPageLife {
		job = s.makeRowsLocked(true)
	}
	s.mu.Unlock()
	if job != nil {
		select {
		case <-job.done:
		case <-ctx.Done():
			return nil, ctx.Err()
		}
		if job.err != nil {
			return nil, job.err
		}
		rows = job.rows
	}
	reqs, err := s.store.ListRequests(ctx)
	if err != nil {
		return nil, err
	}
	var head, rest []FrontTitle
	for _, r := range rows {
		for i, it := range r.Items {
			if i < warmFilmsPerRow {
				head = append(head, FrontTitle{it.Type, it.TMDBID, true})
			} else {
				rest = append(rest, FrontTitle{it.Type, it.TMDBID, false})
			}
		}
	}
	for _, r := range reqs {
		rest = append(rest, FrontTitle{r.MediaType, r.TMDBID, false})
	}
	seen := map[string]bool{}
	var out []FrontTitle
	for _, t := range append(head, rest...) {
		if key := titleKey(t.Kind, t.TMDBID); !seen[key] {
			seen[key] = true
			out = append(out, t)
		}
	}
	return out, nil
}
