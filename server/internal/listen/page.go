package listen

import (
	"context"
	"log/slog"
	"net/url"
	"strings"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

// Page is all there is to an episode or a book: what a player needs, and what is read.
type Page struct {
	model.ListenItem
	Link     string               `json:"link,omitempty"`
	Free     bool                 `json:"free,omitempty"` // a book that was taken in, and can be taken out again
	Files    []model.ListenFile   `json:"files"`
	Chapters []Chapter            `json:"chapters"`
	Notes    []Block              `json:"notes"`
	Choices  *model.ListenChoices `json:"choices,omitempty"` // of its show, or of the book
}

// PageOf reads it for a profile; nil when there is no such item.
func (s *Service) PageOf(ctx context.Context, scope, id string) (*Page, error) {
	items, err := s.store.ListenItems(ctx, scope, []string{id})
	if err != nil || len(items) == 0 {
		return nil, err
	}
	in, err := s.store.ListenInsideOf(ctx, id)
	if err != nil || in == nil {
		return nil, err
	}
	p := &Page{ListenItem: items[0], Link: in.Link, Files: in.Files}
	if in.Source != "" {
		p.Free, p.Link = true, archivePage+url.PathEscape(strings.TrimPrefix(in.Source, archivePrefix))
	}
	words := in.Description
	if p.Kind == "episode" {
		words = Unpack(in.Notes)
	}
	p.Notes = Notes(words, p.LengthMs)
	// The chapters inside the file fit it. Those the feed has were made for the episode
	// without what a host puts in, and those in its notes as well: better than none.
	for _, have := range [][]Chapter{in.CutChapters, in.Chapters, ChaptersInNotes(p.Notes)} {
		if p.Chapters = TidyChapters(have, p.LengthMs); len(p.Chapters) > 0 {
			break
		}
	}
	p.Place = PlaceIn(p.Place, p.LengthMs, p.Measured)
	about := p.ShowID
	if about == "" {
		about = p.ID
	}
	choices, err := s.store.ListenChoicesOf(ctx, scope, about)
	p.Choices = &choices
	p.Chapters, p.Notes = append([]Chapter{}, p.Chapters...), append([]Block{}, p.Notes...)
	return p, err
}

// PlaceIn is a place in the copy there is now. One fetched anew may have fewer adverts in it:
// then what was heard lies earlier, and going on at the same minute would leave words out. With
// more of them a little is heard twice, which harms nobody.
func PlaceIn(p *model.ListenPlace, length int64, measured bool) *model.ListenPlace {
	if p == nil || !measured || p.OfMs <= 0 || length <= 0 || p.OfMs <= length {
		return p
	}
	now := *p
	now.PositionMs = max(0, p.PositionMs-(p.OfMs-length))
	now.OfMs = length
	return &now
}

// Heard is what a player says of where it is.
type Heard struct {
	PositionMs int64
	OfMs       int64         // how long it is, as the player knows it
	Finished   *bool         // nil: told by how much is left
	Ago        time.Duration // how long ago that was (a phone that was offline)
}

// atTheEnd reports whether so little is left that it has been heard: half a minute of an
// episode, ten seconds of a book, and never more than a twentieth of either.
func atTheEnd(kind string, position, length int64) bool {
	if length <= 0 {
		return false
	}
	left := int64(30_000)
	if kind == "book" {
		left = 10_000
	}
	return length-position <= min(left, length/20)
}

// Hear notes it, unless something later is known, and answers what is known now; nil when
// there is no such item.
func (s *Service) Hear(ctx context.Context, scope, id string, h Heard) (*model.ListenPlace, error) {
	items, err := s.store.ListenItems(ctx, scope, []string{id})
	if err != nil || len(items) == 0 {
		return nil, err
	}
	m := items[0]
	length := m.LengthMs
	if !m.Measured && h.OfMs > 0 {
		length = min(h.OfMs, longest.Milliseconds())
	}
	p := model.ListenPlace{PositionMs: max(0, h.PositionMs), OfMs: length, HeardAt: s.Now().Add(-max(0, h.Ago))}
	if length > 0 {
		p.PositionMs = min(p.PositionMs, length)
	}
	p.Finished = atTheEnd(m.Kind, p.PositionMs, length)
	if h.Finished != nil {
		p.Finished = *h.Finished
	}
	now, err := s.store.SaveListenPlace(ctx, scope, id, p)
	return &now, err
}

// chapters asks for the chapters a feed has in a file of their own, and keeps them.
func (s *Service) chapters(ctx context.Context, episode, address string) {
	data, err := s.read(ctx, address, 2<<20)
	if err == nil {
		var all []Chapter
		if all, err = ChaptersJSON(data); err == nil && len(all) > 1 {
			err = s.store.SaveListenChapters(ctx, episode, all)
		}
	}
	if err != nil && ctx.Err() == nil {
		// (A fault in the file's own text is said without that text.)
		slog.Info("podcasts: an episode's chapters were not read", "episode", episode, "why", troubleOf(err, "its chapters").Error())
	}
}
