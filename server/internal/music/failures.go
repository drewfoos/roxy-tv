package music

import (
	"sync"
	"time"
)

// failures remembers what could not be done with a file as it is now, so that it is not
// tried again every time it is asked for. A file ffmpeg cannot read fails the same way
// each time, and each try is an ffmpeg run of up to minutes: a song that cannot be
// converted was converted again for every request, one whose shape cannot be drawn was
// read again for every look at it. A key names the file as it is (its size and time are
// in it), so a replaced file is tried afresh; and what is remembered is let go after
// forget, so that a failure that was not the file's fault (the machine was out of
// memory) mends by itself.
type failures struct {
	mu     sync.Mutex
	at     map[string]time.Time
	forget time.Duration
	max    int
	now    func() time.Time // tests
}

func newFailures(forget time.Duration, max int) *failures {
	return &failures{at: map[string]time.Time{}, forget: forget, max: max, now: time.Now}
}

// has reports a failure of key that is still remembered.
func (f *failures) has(key string) bool {
	f.mu.Lock()
	defer f.mu.Unlock()
	at, ok := f.at[key]
	if !ok {
		return false
	}
	if f.now().Sub(at) > f.forget {
		delete(f.at, key)
		return false
	}
	return true
}

// add remembers that key failed now.
func (f *failures) add(key string) {
	f.mu.Lock()
	defer f.mu.Unlock()
	if len(f.at) >= f.max {
		// Full: room is made. The ones past their time go, and a quarter of the rest,
		// whichever the walk meets (not the oldest: nothing here is kept in order).
		now, drop := f.now(), len(f.at)/4+1
		for k, at := range f.at {
			if now.Sub(at) > f.forget || drop > 0 {
				delete(f.at, k)
				drop--
			}
		}
	}
	f.at[key] = f.now()
}

// len is how many failures are remembered (tests).
func (f *failures) len() int {
	f.mu.Lock()
	defer f.mu.Unlock()
	return len(f.at)
}

// rememberFailures is how long a file that could not be converted, or whose shape could
// not be drawn, is left alone before it is tried again.
const rememberFailures = 6 * time.Hour
