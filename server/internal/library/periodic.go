package library

import (
	"context"
	"log/slog"
	"time"

	"github.com/roxy-media/roxy/server/internal/ffmpeg"
	"github.com/roxy-media/roxy/server/internal/safe"
)

// fullScanEvery is how long the libraries may go without a full scan before one runs by
// itself (ScanPeriodically), as Jellyfin's scheduled library scan does every 12 hours.
var fullScanEvery = 12 * time.Hour

// fullScanCheck is how often ScanPeriodically looks whether one is due.
var fullScanCheck = 10 * time.Minute

// quietKey marks the context of a scan nobody asked for (see quietly).
type quietKey struct{}

// quietly marks a scan nobody asked for: its ffmpeg runs (probes of new files) start at a
// low priority and take turns with the rest of the work nobody waits for.
func quietly(ctx context.Context) context.Context {
	return context.WithValue(ffmpeg.Background(ctx), quietKey{}, true)
}

// scanIsQuiet says whether ctx is a scan's that nobody asked for.
func scanIsQuiet(ctx context.Context) bool {
	q, _ := ctx.Value(quietKey{}).(bool)
	return q
}

// ScanPeriodically scans every library once none has been scanned in full for
// fullScanEvery (counted from its own start when none has been yet), until ctx ends. It is
// the safety net under the folder watcher, which cannot see everything: a network share
// sends no events for changes made at its other end, a folder may be refused a watch (the
// system's limit), events are lost when the kernel's queue overflows or a drive is
// mounted again. A file arriving so, with no webhook, was found only at the next restart.
// It is skipped while a scan runs (never queued behind one) and runs quietly; a scan asked
// for meanwhile (the watcher's, an admin's) runs after it as usual.
func (l *Library) ScanPeriodically(ctx context.Context) {
	started := time.Now()
	tick := time.NewTicker(fullScanCheck)
	defer tick.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-tick.C:
		}
		l.scanMu.Lock()
		last := l.lastScan
		if last.IsZero() {
			last = started
		}
		if l.scanning || time.Since(last) < fullScanEvery {
			l.scanMu.Unlock()
			continue
		}
		l.scanning = true
		l.scanMu.Unlock()
		slog.Info("periodic scan: looking for changes the folder watcher did not report", "last full scan", last.Round(time.Second))
		if err := safe.DoErr("library: the periodic scan", nil, func() error { return l.scanPasses(quietly(ctx), ctx, false) }); err != nil && ctx.Err() == nil {
			slog.Warn("periodic scan", "err", err)
		}
	}
}
