package safe

import (
	"bytes"
	"errors"
	"log/slog"
	"strings"
	"sync"
	"testing"
	"time"
)

func captureLog(t *testing.T) *syncBuffer {
	t.Helper()
	b := &syncBuffer{}
	old := slog.Default()
	slog.SetDefault(slog.New(slog.NewTextHandler(b, nil)))
	t.Cleanup(func() { slog.SetDefault(old) })
	return b
}

type syncBuffer struct {
	mu sync.Mutex
	b  bytes.Buffer
}

func (s *syncBuffer) Write(p []byte) (int, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.b.Write(p)
}

func (s *syncBuffer) String() string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.b.String()
}

// A panic in one item is that item's error, said in the log with the item and where it
// happened; the loop goes on with the next.
func TestDoAnswersAPanicAsTheItemsError(t *testing.T) {
	log := captureLog(t)
	before := Recovered()
	var done []int
	for i := 0; i < 3; i++ {
		err := Do("a loop", i, func() {
			if i == 1 {
				var m map[string]int
				m["x"] = 1 // assignment to a nil map
			}
			done = append(done, i)
		})
		if (err != nil) != (i == 1) || (err != nil && !errors.Is(err, ErrPanicked)) {
			t.Errorf("item %d: %v", i, err)
		}
	}
	if len(done) != 2 || done[0] != 0 || done[1] != 2 {
		t.Errorf("the items done: %v", done)
	}
	if Recovered() != before+1 {
		t.Errorf("recovered %d panics, want 1", Recovered()-before)
	}
	text := log.String()
	for _, want := range []string{"a loop: a panic was recovered", "item=1", "nil map", "safe_test.go"} {
		if !strings.Contains(text, want) {
			t.Errorf("the log does not say %q:\n%s", want, text)
		}
	}
	if err := DoErr("a step", nil, func() error { return errors.New("plain") }); err == nil || errors.Is(err, ErrPanicked) {
		t.Errorf("DoErr hands its own error back as it is: %v", err)
	}
}

// A goroutine that panics ends by itself: the process goes on (a panic nothing recovered,
// in any goroutine, ended the server), and Work is counted until it ends.
func TestAGoroutineThatPanicsEndsAlone(t *testing.T) {
	captureLog(t)
	ended := make(chan struct{})
	Go("a goroutine", func() {
		defer close(ended)
		panic("out of range")
	})
	<-ended
	release := make(chan struct{})
	Work("some work", func() { <-release })
	Work("work that panics", func() { panic("boom") })
	if WaitForWork(50 * time.Millisecond) {
		t.Error("WaitForWork said all work ended while some still ran")
	}
	close(release)
	if !WaitForWork(5 * time.Second) {
		t.Errorf("work that ended (one by a panic) is still counted: %d", Working())
	}
}
