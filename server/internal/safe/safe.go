// Package safe runs the server's background work so that a panic in it does not end the
// server. Go has no net under a goroutine: a panic that nothing recovers, in any of them,
// ends the whole process; and the same file is met again at the next start (the music
// scan, the preview and intro sweeps run right after it), so one bad file made a loop of
// starts and crashes. Requests have net/http's recovery and chi's; everything started
// with `go` had none.
//
// Every goroutine of the server is started through Go or Work (TestEveryGoroutineIsGuarded
// keeps it so), and a goroutine's loop runs each of its items through Do, so that one item
// that panics is logged with the item, noted as failed by its caller, and the loop goes on.
package safe

import (
	"errors"
	"fmt"
	"log/slog"
	"runtime/debug"
	"sync"
	"sync/atomic"
	"time"
)

// ErrPanicked is what Do answers for an item that panicked.
var ErrPanicked = errors.New("panicked")

// panicked is a recovered panic as an error (errors.Is(err, ErrPanicked)).
type panicked struct{ value any }

func (p panicked) Error() string        { return fmt.Sprintf("panicked: %v", p.value) }
func (p panicked) Is(target error) bool { return target == ErrPanicked }

// recovered counts the panics recovered since the server started.
var recovered atomic.Int64

// Recovered is how many panics were recovered since the server started.
func Recovered() int64 { return recovered.Load() }

// note logs a recovered panic with what was being done, the item (when there is one) and
// the stack, and counts it.
func note(what string, item any, value any) error {
	recovered.Add(1)
	attrs := []any{"panic", fmt.Sprint(value), "stack", string(debug.Stack())}
	if item != nil {
		attrs = append([]any{"item", item}, attrs...)
	}
	slog.Error(what+": a panic was recovered; the server goes on", attrs...)
	return panicked{value}
}

// Go starts fn in a goroutine of its own. A panic in it is recovered and logged with what
// and the stack: the goroutine ends, the server goes on. For work that ends with its
// request, and for the server's own housekeeping that lives as long as it does; work that
// writes to the database under the server's context is started with Work.
func Go(what string, fn func()) {
	go func() {
		defer func() {
			if r := recover(); r != nil {
				_ = note(what, nil, r)
			}
		}()
		fn()
	}()
}

// workers counts the goroutines started with Work that have not ended.
var (
	workers sync.WaitGroup
	running atomic.Int64
)

// Work is Go for the server's background work (scans, lookups, previews, sweeps): what
// runs under the server's context and writes to the database. A stopping server tells it
// so (its context ends) and waits for it (WaitForWork) before it closes the database.
func Work(what string, fn func()) {
	workers.Add(1)
	running.Add(1)
	Go(what, func() {
		defer workers.Done()
		defer running.Add(-1)
		fn()
	})
}

// WaitForWork waits up to limit for every goroutine started with Work to end, and says
// whether they all did.
func WaitForWork(limit time.Duration) bool {
	done := make(chan struct{})
	go func() { workers.Wait(); close(done) }() // the one goroutine not started through Go: it only waits
	t := time.NewTimer(limit)
	defer t.Stop()
	select {
	case <-done:
		return true
	case <-t.C:
		return false
	}
}

// Working is how many goroutines started with Work have not ended.
func Working() int64 { return running.Load() }

// Do runs one item of a background loop. A panic in it is recovered, logged with what,
// the item and the stack, and answered as an error (errors.Is(err, ErrPanicked)): the
// loop notes the item failed, so that it is not tried again at every start, and goes on
// with the next.
func Do(what string, item any, fn func()) (err error) {
	defer func() {
		if r := recover(); r != nil {
			err = note(what, item, r)
		}
	}()
	fn()
	return nil
}

// DoErr is Do for an item whose work answers an error: that error, or the panic's.
func DoErr(what string, item any, fn func() error) (err error) {
	defer func() {
		if r := recover(); r != nil {
			err = note(what, item, r)
		}
	}()
	return fn()
}
