package api

import (
	"bytes"
	"io"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"
)

// deadlineWriter records the read deadlines it is given (http.ResponseController asks a
// writer that has the method).
type deadlineWriter struct {
	http.ResponseWriter
	set []time.Time
}

func (d *deadlineWriter) SetReadDeadline(t time.Time) error {
	d.set = append(d.set, t)
	return nil
}

// The deadline a body is given as it arrives: never before the one the request had, the
// grace after its last bytes at most (a body that sent much and stopped is not kept for
// what it sent), and no later than its average allows (one that crawls falls behind).
func TestTheTimeABodyIsGiven(t *testing.T) {
	const grace = 2 * time.Minute
	read := func(start time.Time, body []byte) []time.Time {
		w := &deadlineWriter{ResponseWriter: httptest.NewRecorder()}
		b := &bodyArriving{ReadCloser: io.NopCloser(bytes.NewReader(body)), rc: http.NewResponseController(w), start: start}
		buf := make([]byte, 64<<10)
		for {
			if _, err := b.Read(buf); err != nil {
				return w.set
			}
		}
	}
	now := time.Now()
	// A megabyte at once: the average would allow 17 minutes more; the grace from now is
	// the most.
	set := read(now, make([]byte, 1<<20))
	if len(set) == 0 {
		t.Fatal("no deadline was set while the body arrived")
	}
	for _, d := range set {
		if d.Before(now.Add(grace)) || d.After(time.Now().Add(grace)) {
			t.Errorf("a deadline of %v from the start for a body arriving at once; want the grace (%v) from its last bytes", d.Sub(now), grace)
		}
	}
	// A kilobyte in ten minutes: far behind the average; the deadline is already past.
	start := now.Add(-10 * time.Minute)
	set = read(start, make([]byte, 1<<10))
	for _, d := range set {
		if want := start.Add(grace + time.Second); !d.Equal(want) {
			t.Errorf("a crawling body: deadline %v from its start, want %v", d.Sub(start), want.Sub(start))
		}
	}
}
