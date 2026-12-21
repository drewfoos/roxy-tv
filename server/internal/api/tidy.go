package api

import (
	"context"
	"log/slog"
	"time"

	"github.com/roxy-media/roxy/server/internal/safe"
	"github.com/roxy-media/roxy/server/internal/store"
)

// What is forgotten on a timer rather than when somebody looks: "Play on"'s players that
// stopped polling (the hub's Tidy, every minute) and devices whose sign-in nobody has
// used for DeviceIdleExpiry (daily). Both were forgotten only when looked at: the players
// when somebody opened "Play on", a device when its token was used again, so one never
// used again stayed in Device Management for good.

// When the devices are first looked at after a start, and how often after that.
// (Variables for the tests' sake: read once, when the router is made.)
var (
	deviceSweepFirst = 10 * time.Minute
	deviceSweepEvery = 24 * time.Hour
)

// sweepIdleDevices signs out the devices nobody has used for DeviceIdleExpiry, first
// after first and then every every, until ctx ends.
func (s *Server) sweepIdleDevices(ctx context.Context, first, every time.Duration) {
	wait := first
	for {
		select {
		case <-ctx.Done():
			return
		case <-time.After(wait):
		}
		wait = every
		_ = safe.Do("devices nobody uses", nil, func() { s.signOutIdleDevices(ctx) })
	}
}

// signOutIdleDevices signs out the devices nobody has used for DeviceIdleExpiry.
func (s *Server) signOutIdleDevices(ctx context.Context) {
	n, err := s.store.DeleteIdleDevices(ctx, time.Now().Add(-store.DeviceIdleExpiry))
	switch {
	case err != nil && ctx.Err() == nil:
		slog.Warn("devices: the ones nobody uses could not be signed out", "err", err)
	case n > 0:
		slog.Info("devices: signed out the ones nobody had used for half a year", "devices", n)
	}
	// Why a sign-in ended is kept a while for the device that comes back (store.EndedSignInsKept).
	if _, err := s.store.ForgetEndedSignIns(ctx, time.Now()); err != nil && ctx.Err() == nil {
		slog.Warn("devices: old notes of ended sign-ins could not be dropped", "err", err)
	}
}
