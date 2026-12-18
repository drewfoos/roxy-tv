package stills

import (
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

// One item's grabs never run together: a taker that arrives as the holder lets go still
// waits for the one that was already waiting. The lock was a sync.Map entry deleted on
// release: the waiter kept the old mutex, the newcomer made a new one, and after a grab
// that saved nothing both decoded the file into the same thumb.frame.tmp.jpg.
func TestStillsLockHoldsWhileAnyoneWaits(t *testing.T) {
	var holders, most atomic.Int32
	hold := func(d time.Duration) {
		n := holders.Add(1)
		for m := most.Load(); n > m && !most.CompareAndSwap(m, n); m = most.Load() {
		}
		time.Sleep(d)
		holders.Add(-1)
	}
	first := lockItem("item")
	var wg sync.WaitGroup
	wg.Add(1)
	go func() { // already waiting when the first lets go
		defer wg.Done()
		release := lockItem("item")
		hold(100 * time.Millisecond)
		release()
	}()
	time.Sleep(50 * time.Millisecond)
	first()
	time.Sleep(10 * time.Millisecond) // the waiter is in
	wg.Add(1)
	go func() { // a newcomer, after the hand-over
		defer wg.Done()
		release := lockItem("item")
		hold(50 * time.Millisecond)
		release()
	}()
	wg.Wait()
	if m := most.Load(); m != 1 {
		t.Errorf("%d grabs of one item ran together", m)
	}
}
