package manga

import (
	"context"
	"log/slog"
	"slices"
	"time"

	"github.com/roxy-media/roxy/server/internal/metadata"
	"github.com/roxy-media/roxy/server/internal/safe"
	"github.com/roxy-media/roxy/server/internal/store"
)

const (
	askAgainFailed  = 6 * time.Hour       // the question got no answer
	askAgainUnknown = 30 * 24 * time.Hour // AniList did not know it
	givesUpAfter    = 3                   // questions in a row without an answer: AniList is away
)

// askDetails looks up the series nothing is known of. Nobody waits for it, so it gives
// way to the pages that ask AniList too (metadata.Background).
func (s *Service) askDetails(ctx context.Context) error {
	if s.details == nil {
		return nil
	}
	ctx = metadata.Background(ctx)
	if err := s.askForLostPictures(ctx); err != nil {
		return err
	}
	now := time.Now()
	list, err := s.store.MangaUnasked(ctx, now.Add(-askAgainFailed), now.Add(-askAgainUnknown))
	if err != nil {
		return err
	}
	failures := 0
	for _, m := range list {
		if err := ctx.Err(); err != nil {
			return err
		}
		err := safe.DoErr("manga: a series' details", m.Name, func() error { return s.askOne(ctx, m) })
		if ctx.Err() != nil {
			return ctx.Err()
		}
		if err == nil {
			failures = 0
			continue
		}
		slog.Warn("manga: details not looked up", "series", m.Name, "err", err)
		if err := s.store.SaveMangaDetails(ctx, m.ID, nil, false); err != nil {
			return err
		}
		if failures++; failures >= givesUpAfter {
			return nil
		}
	}
	return nil
}

// askForLostPictures puts the series whose pictures are not in the picture store among those
// to ask for: a backup has the database alone, and after a restore nothing else would fetch
// them again. One that is asked for in vain waits like any other (askAgainFailed).
func (s *Service) askForLostPictures(ctx context.Context) error {
	pictures, err := s.store.MangaPictures(ctx)
	if err != nil {
		return err
	}
	for id, hashes := range pictures {
		if slices.ContainsFunc(hashes, func(h string) bool { return !s.art.Has(h) }) {
			if err := s.store.MangaAskAgain(ctx, id); err != nil {
				return err
			}
		}
	}
	return nil
}

func (s *Service) askOne(ctx context.Context, m store.MangaSeriesRow) error {
	found, err := s.details.Manga(ctx, m.Name, m.Year)
	if err != nil {
		return err
	}
	if found == nil {
		slog.Info("manga: AniList has no manga of this name", "series", m.Name)
		return s.store.SaveMangaDetails(ctx, m.ID, nil, true)
	}
	d := &store.MangaDetails{AniListID: found.ID, Title: found.Title, OtherTitle: found.OriginalTitle, Overview: found.Overview, Status: found.Status, Color: found.Color,
		Authors: found.Authors, Genres: found.Genres, Year: found.Year, Score: found.Score, Anime: found.Anime}
	if found.Borrowed {
		// Another edition of it keeps the name that says so.
		d.Title, d.OtherTitle = m.Name, ""
	}
	d.Sort = sortTitle(d.Title)
	d.Banner = s.keep(ctx, found.Banner)
	if !found.Borrowed { // another series' cover would make the two look the same
		d.Cover = s.keep(ctx, found.Cover)
	}
	return s.store.SaveMangaDetails(ctx, m.ID, d, true)
}

// keep downloads a picture and answers its hash; "" when there is none or it did not come
// (the page draws the volumes' own cover instead).
func (s *Service) keep(ctx context.Context, address string) string {
	if address == "" {
		return ""
	}
	data, err := s.details.Picture(ctx, address)
	if err == nil {
		var hash string
		if hash, err = s.art.Put(data); err == nil {
			return hash
		}
	}
	slog.Warn("manga: a picture was not kept", "err", err)
	return ""
}
