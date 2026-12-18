package main

import (
	"context"
	"log/slog"
	"os"
	"time"

	"github.com/roxy-media/roxy/server/internal/ffmpeg"
	"github.com/roxy-media/roxy/server/internal/library"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

// Files read by an older prober are read again, in the background.
//
// What the probe reads of a file grows (the picture as it is shown, a video's field
// order: migrations 0065, 0066), and a file already in the library kept what the older
// prober read until a forced scan, which nobody remembers to run. A rollback made it
// worse: an older build reads an imported or changed file without the new facts, and the
// newer build, back, never read it again (an interlaced file probed then was never
// deinterlaced). Each source now records the prober's revision that read it
// (model.ProbeRevision, store.SourcesToProbeAgain), and after the start's scan the
// server reads the older ones again, one at a time, at the background's priority, the
// way a forced scan reads a file. ROXY_REPROBE=0 turns it off.

// reprobePause is the rest between two files: the files are read again with the room
// left by everything else.
var reprobePause = 500 * time.Millisecond

// reprobeOlder reads again every file read by an older prober (add: the library's
// ingest of one file, given a context marked as background work). Each is tried once a
// start; one that fails is left for the next.
func reprobeOlder(ctx context.Context, db *store.Store, add func(ctx context.Context, lib model.Library, path string) error) {
	if os.Getenv("ROXY_REPROBE") == "0" {
		return
	}
	n, err := db.CountSourcesToProbeAgain(ctx)
	if err != nil || n == 0 {
		return
	}
	slog.Info("probe: files read by an older prober are read again in the background", "files", n, "revision", model.ProbeRevision)
	libs, err := db.ListLibraries(ctx)
	if err != nil {
		slog.Warn("probe: the libraries could not be read; the files are read again at the next start", "err", err)
		return
	}
	byID := map[int64]model.Library{}
	for _, l := range libs {
		byID[l.ID] = l
	}
	done, failed, after := 0, 0, ""
	for ctx.Err() == nil {
		next, err := db.SourcesToProbeAgain(ctx, after, 50)
		if err != nil {
			if ctx.Err() == nil {
				slog.Warn("probe: the files to read again could not be listed", "err", err)
			}
			return
		}
		if len(next) == 0 {
			break
		}
		for _, f := range next {
			after = f.SourceID
			lib, ok := byID[f.LibraryID]
			if !ok {
				continue
			}
			if err := add(ctx, lib, f.Path); err != nil {
				if ctx.Err() != nil {
					return
				}
				failed++
				slog.Debug("probe: a file could not be read again", "path", f.Path, "err", err)
			} else {
				done++
			}
			select {
			case <-ctx.Done():
				return
			case <-time.After(reprobePause):
			}
		}
	}
	slog.Info("probe: files read again", "read", done, "not read", failed)
}

// readAgain is the library's ingest of one file, as background work.
func readAgain(l *library.Library) func(ctx context.Context, lib model.Library, path string) error {
	return func(ctx context.Context, lib model.Library, path string) error {
		return l.AddFile(ffmpeg.Background(ctx), lib, path)
	}
}
