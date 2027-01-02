package listen

import (
	"bytes"
	"compress/flate"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"log/slog"
	"math/rand/v2"
	"net/http"
	"net/url"
	"regexp"
	"slices"
	"strings"
	"time"

	"github.com/google/uuid"

	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/safe"
	"github.com/roxy-media/roxy/server/internal/store"
)

// The shows: how a feed becomes one, and how it is kept up with.

// id is a thing's own: a letter for what it is and 32 more made of what it is known by. The
// same show added again is the same one, and a profile's places in it are found again.
func id(letter string, by ...string) string {
	sum := sha256.Sum256([]byte(strings.Join(by, "\x1f")))
	return letter + hex.EncodeToString(sum[:16])
}

// PictureKey is what a picture at an address is asked for by; "" for none.
func PictureKey(address string) string {
	if address == "" {
		return ""
	}
	sum := sha256.Sum256([]byte(address))
	return hex.EncodeToString(sum[:20])
}

// reading is what an address sent.
type reading struct {
	feed               *Feed
	same               bool // nothing new since etag and lastModified
	etag, lastModified string
}

const feedWait = time.Minute

func (s *Service) readFeed(ctx context.Context, address, etag, lastModified string) (r reading, page []byte, err error) {
	ctx, cancel := context.WithTimeout(ctx, feedWait)
	defer cancel()
	u, err := url.Parse(address)
	if err != nil {
		return r, nil, &Trouble{Kind: "no_feed", Host: "?", why: "is no address"}
	}
	h := http.Header{"Accept": {"application/rss+xml, application/atom+xml, application/xml;q=0.9, text/xml;q=0.9, */*;q=0.5"}}
	if etag != "" {
		h.Set("If-None-Match", etag)
	}
	if lastModified != "" {
		h.Set("If-Modified-Since", lastModified)
	}
	res, err := s.get(ctx, address, h)
	if err != nil {
		return r, nil, err
	}
	defer res.Body.Close()
	r.etag, r.lastModified = res.Header.Get("ETag"), res.Header.Get("Last-Modified")
	if res.StatusCode == http.StatusNotModified {
		if r.etag == "" {
			r.etag = etag
		}
		if r.lastModified == "" {
			r.lastModified = lastModified
		}
		r.same = true
		return r, nil, nil
	}
	head := &first{most: 512 << 10}
	r.feed, err = ParseFeed(io.TeeReader(res.Body, head), res.Request.URL)
	if err != nil {
		if errors.Is(err, ErrNotAFeed) {
			_, _ = io.CopyN(io.Discard, io.TeeReader(res.Body, head), int64(head.most))
		}
		return r, head.b, troubleOf(err, u.Hostname())
	}
	return r, nil, nil
}

// first keeps the beginning of what goes past.
type first struct {
	b    []byte
	most int
}

func (f *first) Write(b []byte) (int, error) {
	if room := f.most - len(f.b); room > 0 {
		f.b = append(f.b, b[:min(room, len(b))]...)
	}
	return len(b), nil
}

var (
	linkTag  = regexp.MustCompile(`(?is)<link\b[^>]*>`)
	feedType = regexp.MustCompile(`(?i)type\s*=\s*["']?application/(rss|atom)\+xml`)
)

// feedIn is the address of the feed a show's own page names; "" when it names none.
func feedIn(page []byte, base *url.URL) string {
	for _, tag := range linkTag.FindAll(page, 200) {
		if h := hrefOf.FindSubmatch(tag); h != nil && feedType.Match(tag) {
			if a := resolve(base, string(bytes.Join(h[2:], nil))); a != "" && a != base.String() {
				return a
			}
		}
	}
	return ""
}

// ErrNoAddress: what was given is no address of anything.
var ErrNoAddress = errors.New("listen: not an address")

// Add makes sure of the show at an address, of its feed or of a page that names it, and
// answers the show's id.
func (s *Service) Add(ctx context.Context, address string) (string, error) {
	address = Address(address)
	if address == "" {
		return "", ErrNoAddress
	}
	defer s.turns.take("add " + address)()
	if known, err := s.store.ListenShowsByFeed(ctx, []string{address}); err != nil || known[address] != "" {
		return known[address], err
	}
	given := address
	r, page, err := s.readFeed(ctx, address, "", "")
	if err != nil {
		u, _ := url.Parse(address)
		if t := troubleOf(err, ""); t.Kind != "no_feed" || u == nil {
			return "", err
		}
		next := feedIn(page, u)
		if next == "" {
			return "", err
		}
		address = next
		if known, err := s.store.ListenShowsByFeed(ctx, []string{address}); err != nil || known[address] != "" {
			return known[address], err
		}
		if r, _, err = s.readFeed(ctx, address, "", ""); err != nil {
			return "", err
		}
	}
	show := id("s", address)
	marks, err := s.store.ListenEpisodeMarks(ctx, show)
	if err != nil {
		return "", err
	}
	return show, s.keep(ctx, show, address, r, marks, len(marks) == 0, given)
}

// Refresh reads a show's feed again and keeps what has changed.
func (s *Service) Refresh(ctx context.Context, show string) error {
	defer s.turns.take("show " + show)()
	f, err := s.store.ListenFeedOf(ctx, show)
	if err != nil || f == nil {
		return err
	}
	if s.Now().Sub(f.AskedAt) < time.Minute {
		return nil // (somebody else just did)
	}
	return s.refresh(ctx, *f)
}

func (s *Service) refresh(ctx context.Context, f store.ListenFeed) error {
	r, _, err := s.readFeed(ctx, f.URL, f.ETag, f.LastModified)
	if err != nil {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		t := troubleOf(err, "")
		wait := max(t.RetryAfter, min(time.Hour<<min(f.Failures, 5), 24*time.Hour))
		return errors.Join(err, s.store.NoteListenAsked(ctx, f.ID, store.ListenAsked{At: s.Now(), NextAt: s.Now().Add(spread(wait)), Trouble: t.Kind}))
	}
	marks, err := s.store.ListenEpisodeMarks(ctx, f.ID)
	if err != nil {
		return err
	}
	if r.same {
		var days []time.Time
		for _, m := range marks {
			days = append(days, m.PublishedAt)
		}
		return s.store.NoteListenAsked(ctx, f.ID, store.ListenAsked{At: s.Now(), NextAt: s.Now().Add(every(days)), ETag: r.etag, LastModified: r.lastModified})
	}
	return s.keep(ctx, f.ID, f.URL, r, marks, false)
}

// keep writes what a feed says: the show, its episodes that are new, and those that say
// something else than they did.
func (s *Service) keep(ctx context.Context, show, address string, r reading, marks []store.ListenEpisodeMark, first bool, also ...string) error {
	f := r.feed
	also = append(also, address)
	address = s.moved(ctx, address, f, marks)
	out := store.ListenReading{FeedURL: address, Also: also, Pictures: map[string]string{}, Show: model.ListenShow{ID: show, Title: f.Title, Author: f.Author, Description: f.Description, Link: f.Link, Language: f.Language, Serial: f.Serial}}
	if out.Show.Title == "" {
		u, _ := url.Parse(address)
		out.Show.Title = u.Hostname()
	}
	picture := func(at string) string {
		k := PictureKey(at)
		if k != "" {
			out.Pictures[k] = at
		}
		return k
	}
	out.Show.Image = picture(f.Image)
	known := marksOf(marks)
	var days []time.Time
	for i := range f.Episodes {
		e := &f.Episodes[i]
		days = append(days, e.Published)
		row := store.ListenEpisodeRow{GUID: e.GUID, Media: e.Media, Title: e.Title, Number: e.Number, Part: e.Kind, Link: e.Link, ChaptersURL: e.ChaptersURL, PublishedAt: e.Published, Season: e.Season, FeedMs: e.DurationMs, Chapters: e.Chapters}
		if e.Image != f.Image {
			row.Image = picture(e.Image)
		}
		row.Said = said(e, row.Image)
		if m := known.find(e); m != nil {
			if m.Said != row.Said {
				row.ID, row.Notes = m.ID, pack(e.Notes)
				out.Changed = append(out.Changed, row)
			}
			continue
		}
		by := e.GUID
		if by == "" {
			by = e.Media
		}
		if row.ID = id("e", show, by); known.taken[row.ID] {
			row.ID = "e" + strings.ReplaceAll(uuid.NewString(), "-", "")
		}
		known.taken[row.ID] = true
		row.Notes = pack(e.Notes)
		row.Fresh = !first && known.fresh(e.Published, s.Now())
		out.New = append(out.New, row)
	}
	out.Asked = store.ListenAsked{At: s.Now(), NextAt: s.Now().Add(every(days)), ETag: r.etag, LastModified: r.lastModified}
	return s.store.SaveListenReading(ctx, out)
}

// moved is the address a feed is to be read at from now on: where it says it has moved to,
// when that is a feed, and the same show's: it holds one of the episodes this one does. (A
// feed names itself there as a rule; one copied from another show named that one's.)
func (s *Service) moved(ctx context.Context, address string, f *Feed, marks []store.ListenEpisodeMark) string {
	next := f.NewAddress
	if next == "" || next == address || len(f.Episodes) == 0 {
		return address
	}
	if known, err := s.store.ListenShowsByFeed(ctx, []string{next}); err != nil || known[next] != "" {
		return address // another show's here, or one this show had before
	}
	r, _, err := s.readFeed(ctx, next, "", "")
	if err != nil {
		return address
	}
	guids := map[string]bool{}
	for _, e := range f.Episodes {
		guids[e.GUID] = true
	}
	for _, m := range marks {
		guids[m.GUID] = true
	}
	delete(guids, "")
	for _, e := range r.feed.Episodes {
		if guids[e.GUID] {
			return next
		}
	}
	return address
}

// said is a hash of all a feed says of an episode.
func said(e *Episode, image string) string {
	all, err := json.Marshal([]any{e, image})
	if err != nil {
		return ""
	}
	sum := sha256.Sum256(all)
	return hex.EncodeToString(sum[:12])
}

// marks tells which known episode one of a feed's is: by its guid, else by where its sound
// is, else by its title and day (a show that changed hosts has new guids and addresses for
// all of them).
type marks struct {
	guid, media, day map[string]*store.ListenEpisodeMark
	used, taken      map[string]bool
	newest           time.Time
	none             bool
}

func dayOf(title string, at time.Time) string {
	if at.IsZero() {
		return ""
	}
	return strings.ToLower(title) + "\x1f" + at.UTC().Format(time.DateOnly)
}

func marksOf(known []store.ListenEpisodeMark) *marks {
	m := &marks{guid: map[string]*store.ListenEpisodeMark{}, media: map[string]*store.ListenEpisodeMark{}, day: map[string]*store.ListenEpisodeMark{}, used: map[string]bool{}, taken: map[string]bool{}, none: len(known) == 0}
	for i := range known {
		k := &known[i]
		m.taken[k.ID] = true
		m.guid[k.GUID], m.media[k.Media], m.day[dayOf(k.Title, k.PublishedAt)] = k, k, k
		if k.PublishedAt.After(m.newest) {
			m.newest = k.PublishedAt
		}
	}
	delete(m.guid, "")
	delete(m.day, "")
	return m
}

func (m *marks) find(e *Episode) *store.ListenEpisodeMark {
	for _, k := range []*store.ListenEpisodeMark{m.guid[e.GUID], m.media[e.Media], m.day[dayOf(e.Title, e.Published)]} {
		if k != nil && !m.used[k.ID] {
			m.used[k.ID] = true
			return k
		}
	}
	return nil
}

// fresh: an episode that was not there is news, unless it is an old one (a show that puts
// its archive back, or moved to a host that gives everything a new name).
func (m *marks) fresh(at, now time.Time) bool {
	switch {
	case at.IsZero():
		return true
	case m.newest.IsZero():
		return now.Sub(at) < 30*24*time.Hour
	}
	return at.After(m.newest.Add(-7 * 24 * time.Hour))
}

// every is how long until a feed is asked again: a sixth of the usual time between its
// episodes, an hour at the least and a day at the most.
func every(days []time.Time) time.Duration {
	days = slices.DeleteFunc(slices.Clone(days), time.Time.IsZero)
	slices.SortFunc(days, func(a, b time.Time) int { return b.Compare(a) })
	days = days[:min(len(days), 11)]
	if len(days) < 3 {
		return spread(6 * time.Hour)
	}
	gaps := make([]time.Duration, 0, 10)
	for i := 1; i < len(days); i++ {
		gaps = append(gaps, days[i-1].Sub(days[i]))
	}
	slices.Sort(gaps)
	return spread(min(max(gaps[len(gaps)/2]/6, time.Hour), 24*time.Hour))
}

// spread moves a time by up to a seventh either way, so that what was added together is not
// asked for together for ever.
func spread(d time.Duration) time.Duration {
	return d + time.Duration((rand.Float64()-0.5)*0.3*float64(d))
}

// pack and Unpack: notes as they are kept.
func pack(s string) []byte {
	var b bytes.Buffer
	w, _ := flate.NewWriter(&b, flate.DefaultCompression)
	_, _ = io.WriteString(w, s)
	_ = w.Close()
	return b.Bytes()
}

// Unpack is the notes that were kept.
func Unpack(b []byte) string {
	if len(b) == 0 {
		return ""
	}
	out, err := io.ReadAll(io.LimitReader(flate.NewReader(bytes.NewReader(b)), notesMost+1))
	if err != nil {
		return ""
	}
	return string(out)
}

// ---- keeping up ----

const (
	lookEvery  = time.Minute
	feedsAtOne = 4
)

// Run keeps up with the shows that are followed, and tidies up, until ctx ends.
func (s *Service) Run(ctx context.Context) {
	s.cuts.begin(ctx)
	look := time.NewTicker(lookEvery)
	defer look.Stop()
	var tidied time.Time
	for {
		_ = safe.Do("podcasts: looking for new episodes", nil, func() { s.refreshDue(ctx) })
		if s.Now().Sub(tidied) > 24*time.Hour {
			tidied = s.Now()
			_ = safe.Do("podcasts: tidying up", nil, func() { s.tidy(ctx) })
		}
		select {
		case <-ctx.Done():
			return
		case <-look.C:
		}
	}
}

// refreshDue reads the feeds whose time has come: a few at once, and one at a time from
// each host.
func (s *Service) refreshDue(ctx context.Context) {
	due, err := s.store.ListenFeedsDue(ctx, s.Now())
	if err != nil {
		if ctx.Err() == nil {
			slog.Warn("podcasts: the feeds to read could not be listed", "err", err)
		}
		return
	}
	hosts := map[string][]string{}
	for _, f := range due {
		u, err := url.Parse(f.URL)
		if err != nil {
			continue
		}
		hosts[u.Hostname()] = append(hosts[u.Hostname()], f.ID)
	}
	lanes, done := make(chan struct{}, feedsAtOne), make(chan struct{})
	for host, shows := range hosts {
		safe.Go("podcasts: one host's feeds", func() {
			lanes <- struct{}{}
			defer func() { <-lanes; done <- struct{}{} }()
			for _, show := range shows {
				if ctx.Err() != nil {
					return
				}
				_ = safe.Do("podcasts: a feed", show, func() {
					if err := s.Refresh(ctx, show); err != nil && ctx.Err() == nil {
						slog.Info("podcasts: a feed was not read", "show", show, "host", host, "err", err)
					}
				})
			}
		})
	}
	for range hosts {
		<-done
	}
}

func (s *Service) tidy(ctx context.Context) {
	if err := s.store.TidyListen(ctx, s.Now().Add(-7*24*time.Hour)); err != nil && ctx.Err() == nil {
		slog.Warn("podcasts: tidying up failed", "err", err)
	}
	s.pics.sweep(s.Now().Add(-120 * 24 * time.Hour))
}
