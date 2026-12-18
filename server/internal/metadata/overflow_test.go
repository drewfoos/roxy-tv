package metadata

import (
	"context"
	"fmt"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// films adds n films beside the fixture's series and returns every title's id.
func (f *svcFixture) films(n int) []string {
	f.t.Helper()
	ids := []string{f.series.ID}
	for i := 0; i < n; i++ {
		id := fmt.Sprintf("film%03d", i)
		f.upsert(&model.Item{ID: id, GUID: "path:film:" + id, LibraryID: f.lib.ID, Type: model.TypeMovie, Title: "Film " + id})
		ids = append(ids, id)
	}
	return ids
}

// drainQueue takes every waiting lookup the way the worker does, and lists them.
func (f *svcFixture) drainQueue() []job {
	f.t.Helper()
	var got []job
	for f.svc.QueueLength() > 0 {
		j, ok := f.svc.take(f.ctx)
		if !ok {
			f.t.Fatal("take ended")
		}
		f.svc.working.Store(0)
		got = append(got, j)
		if len(got) > 10000 {
			f.t.Fatal("the queue does not empty")
		}
	}
	return got
}

// A sweep of more titles than the queue holds reaches every title, in the order asked:
// after every scan the library asks for every series and film at once, and past the
// queue's room (1,024 here) the rest was dropped, the same oldest titles each time, whose
// weekly refresh then never came.
func TestASweepOfMoreTitlesThanTheQueueHoldsReachesEveryTitle(t *testing.T) {
	f := newFixture(t, false)
	ids := f.films(3 * cap(f.svc.queue))
	for _, id := range ids {
		f.svc.Enqueue(id) // what library.ScanAll does for each title
	}
	for _, id := range ids[:5] {
		f.svc.Enqueue(id) // asked again while waiting: not twice
	}
	if n := f.svc.QueueLength(); n != len(ids) {
		t.Fatalf("%d lookups waiting, want %d", n, len(ids))
	}
	got := f.drainQueue()
	if len(got) != len(ids) {
		t.Fatalf("the worker was handed %d lookups, want %d", len(got), len(ids))
	}
	for i, j := range got {
		if j.itemID != ids[i] {
			t.Fatalf("lookup %d is %s, want %s: not in the order asked", i, j.itemID, ids[i])
		}
	}
	// And the queue works as before once it has room again.
	f.svc.Enqueue(ids[0])
	if got := f.drainQueue(); len(got) != 1 || got[0].itemID != ids[0] {
		t.Errorf("after the queue emptied: %+v", got)
	}
}

// Library > Refresh with "all" titles asks for each by itself (Refresh): none is lost
// past the queue's room. RefreshAll the same.
func TestRefreshAllTitlesLosesNone(t *testing.T) {
	f := newFixture(t, false)
	ids := f.films(2 * cap(f.svc.queue))
	for _, id := range ids {
		f.svc.Refresh(id) // api/manage.go, for every title chosen
	}
	if got := f.drainQueue(); len(got) != len(ids) {
		t.Fatalf("Refresh of %d titles reached %d", len(ids), len(got))
	}
	if err := f.svc.RefreshAll(f.ctx, false); err != nil {
		t.Fatal(err)
	}
	got := f.drainQueue()
	if len(got) != len(ids) {
		t.Fatalf("RefreshAll of %d titles reached %d", len(ids), len(got))
	}
	for _, j := range got {
		if !j.force {
			t.Errorf("%s was not a forced refresh", j.itemID)
		}
	}
}

// The fanart.tv sweep is marked done only once every title is queued: it was marked
// first, and the titles the full queue dropped were never swept again for that key.
func TestTheFanartSweepIsDoneOnlyWhenEveryTitleWasQueued(t *testing.T) {
	f, _ := fanartFixture(t)
	ids := f.films(2 * cap(f.svc.queue))
	f.svc.SweepArt(f.ctx)
	got := f.drainQueue()
	if len(got) != len(ids) {
		t.Fatalf("the sweep queued %d of %d titles", len(got), len(ids))
	}
	for _, j := range got {
		if !j.art {
			t.Errorf("%s: not an art job", j.itemID)
		}
	}
	var mark string
	if ok, err := f.st.GetSetting(f.ctx, "fanart:swept", &mark); err != nil || !ok || mark == "" {
		t.Fatalf("the sweep is not marked done: %q %v %v", mark, ok, err)
	}
	// A sweep the server stops in the middle is not marked: the next start sweeps again.
	if err := f.st.SetSetting(f.ctx, "fanart:swept", ""); err != nil {
		t.Fatal(err)
	}
	stopped, cancel := contextWithCancel(f)
	cancel()
	f.svc.SweepArt(stopped)
	if _, err := f.st.GetSetting(f.ctx, "fanart:swept", &mark); err != nil || mark != "" {
		t.Errorf("a stopped sweep was marked done: %q %v", mark, err)
	}
}

func contextWithCancel(f *svcFixture) (context.Context, context.CancelFunc) {
	return context.WithCancel(f.ctx)
}
