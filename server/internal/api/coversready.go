package api

import (
	"context"
	"log/slog"
	"slices"
	"time"

	"github.com/roxy-media/roxy/server/internal/music"
	"github.com/roxy-media/roxy/server/internal/room"
)

// The covers of the music's lists, and manga's, are made ahead too, at the widths this house's devices
// ask for. A copy takes 17-23 ms to make and two are made at a time, and a list walked
// with a remote or a thumb shows thirty covers a second: of a library of 583 covers fewer
// than half had been made at the TV's width after two weeks, and every other one was
// waited for on the screen.

const (
	musicCoverAsk     = "music-cover" // the lists' covers, among the sizes asked for
	mangaCoverAsk     = "manga-cover"
	coversReadyWidest = 640  // wider is the one cover of what plays, or of a page's head
	coversReadyMax    = 4000 // covers copies are made of ahead (some 100 MB for each width)
	coversReadyGap    = 20 * time.Millisecond
)

// coverAsked takes note of the widths covers of a kind are asked for at.
func (s *Server) coverAsked(kind string) func(width int) {
	return func(width int) {
		if width <= coversReadyWidest {
			s.asked.always(askedPicture{Type: kind, W: width})
		}
	}
}

func (s *Server) makeMusicCovers(ctx context.Context, gap time.Duration) {
	if s.music != nil {
		s.makeCovers(ctx, gap, musicCoverAsk, s.music.Art(), s.store.MusicArtInUse)
	}
}

func (s *Server) makeMangaCovers(ctx context.Context, gap time.Duration) {
	if s.manga != nil {
		s.makeCovers(ctx, gap, mangaCoverAsk, s.manga.Art(), s.store.MangaCoversInUse)
	}
}

// makeCovers makes the covers in use at the widths they are asked for, one at a time with
// a moment between them, and none on a disk that is nearly full.
func (s *Server) makeCovers(ctx context.Context, gap time.Duration, kind string, art *music.ArtStore, used func(context.Context) (map[string]bool, error)) {
	var widths []int
	for _, a := range s.asked.sizes() {
		if a.Type == kind {
			widths = append(widths, a.W)
		}
	}
	if len(widths) == 0 {
		return // nobody looks at them here
	}
	inUse, err := used(ctx)
	if err != nil {
		slog.Warn("pages made ready: the covers", "of", kind, "err", err)
		return
	}
	covers := make([]string, 0, len(inUse))
	for hash := range inUse {
		covers = append(covers, hash)
	}
	slices.Sort(covers) // (the same ones every round, where there are too many)
	covers = covers[:min(len(covers), coversReadyMax)]
	made := 0
	for _, hash := range covers {
		path := art.Path(hash)
		for _, width := range widths {
			variant := coverCopy(path, width)
			if variantFresh(variant, path) {
				continue
			}
			if ctx.Err() != nil || room.Check(art.Dir()) != nil {
				return
			}
			if !musicCovers.smaller(ctx, path, variant, width) {
				continue
			}
			if made++; !pause(ctx, gap) {
				return
			}
		}
	}
	if made > 0 {
		slog.Info("pages made ready: the covers", "of", kind, "copies", made)
	}
}

// coverCopy is where the copy of a cover at one of the server's widths is.
func coverCopy(path string, width int) string { return music.CopyPath(path, width) }
