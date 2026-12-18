package metadata

import (
	"context"
	"sync/atomic"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// panicProvider panics on every lookup and counts them.
type panicProvider struct{ asked atomic.Int32 }

func (p *panicProvider) Name() string { return "tmdb" }
func (p *panicProvider) Match(ctx context.Context, it *model.Item, hints Hints) (*Result, error) {
	p.asked.Add(1)
	panic("index out of range in a provider's answer")
}
func (p *panicProvider) Episodes(ctx context.Context, r *Result, n int) (*Season, error) {
	return nil, nil
}

// A title whose lookup panics is noted, across restarts: the sweeps at every start and
// after every scan do not ask about it again (they would meet the same panic every
// time), while a forced refresh does.
func TestALookupThatPanicsIsLeftAlone(t *testing.T) {
	f := newFixture(t, false)
	p := &panicProvider{}
	f.svc.providers = []Provider{p}
	f.svc.processSafe(f.ctx, job{itemID: f.series.ID})
	if p.asked.Load() != 1 {
		t.Fatalf("asked %d times", p.asked.Load())
	}
	// The next start: a new service over the same database.
	again := newFixture(t, false)
	again.st, again.svc.store = f.st, f.st
	again.svc.providers = []Provider{p}
	again.svc.processSafe(f.ctx, job{itemID: f.series.ID})
	if n := p.asked.Load(); n != 1 {
		t.Errorf("a sweep after a restart asked again about the title whose lookup panicked (%d asks)", n)
	}
	again.svc.processSafe(f.ctx, job{itemID: f.series.ID, force: true})
	if n := p.asked.Load(); n != 2 {
		t.Errorf("a forced refresh did not try again (%d asks)", n)
	}
}
