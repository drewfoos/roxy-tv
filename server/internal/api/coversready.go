package api

import (
	"context"
	"log/slog"
	"slices"
	"time"

	"github.com/roxy-media/roxy/server/internal/music"
	"github.com/roxy-media/roxy/server/internal/room"
)

// The covers of the music's lists are made ahead too, at the widths this house's devices
// ask for. A copy takes 17-23 ms to make and two are made at a time, and a list walked
// with a remote or a thumb shows thirty covers a second: of a library of 583 covers fewer
// than half had been made at the TV's width after two weeks, and every other one was
// waited for on the screen.

const (
	musicCoverAsk     = "music-cover" // the lists' covers, among the sizes asked for
	coversReadyWidest = 640           // wider is the one cover of what plays, or of a page's head
	coversReadyMax    = 4000          // covers copies are made of ahead (some 100 MB for each width)
	coversReadyGap    = 20 * time.Millisecond
)

// coverAsked takes note that a cover was asked for at width.
func (s *Server) coverAsked(width int) {
	if width <= coversReadyWidest {
		s.asked.always(askedPicture{Type: musicCoverAsk, W: width})
	}
}

// makeMusicCovers makes the covers in use at the widths they are asked for, one at a time
// with a moment between them, and none on a disk that is nearly full.
func (s *Server) makeMusicCovers(ctx context.Context, gap time.Duration) {
	if s.music == nil {
		return
	}
	var widths []int
	for _, a := range s.asked.sizes() {
		if a.Type == musicCoverAsk {
			widths = append(widths, a.W)
		}
	}
	if len(widths) == 0 {
		return // nobody looks at music here
	}
	inUse, err := s.store.MusicArtInUse(ctx)
	if err != nil {
		slog.Warn("pages made ready: the music's covers", "err", err)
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
		path := s.music.Art().Path(hash)
		for _, width := range widths {
			variant := coverCopy(path, width)
			if variantFresh(variant, path) {
				continue
			}
			if ctx.Err() != nil || room.Check(s.music.Art().Dir()) != nil {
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
		slog.Info("pages made ready: the music's covers", "copies", made)
	}
}

// coverCopy is where the copy of a cover at one of the server's widths is.
func coverCopy(path string, width int) string { return music.CopyPath(path, width) }
