package keep

import (
	"context"
	"encoding/json"
	"errors"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

type memory struct {
	mu   sync.Mutex
	rows map[string][]byte
}

func (m *memory) GetSetting(_ context.Context, key string, out any) (bool, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	b, ok := m.rows[key]
	if !ok {
		return false, nil
	}
	return true, json.Unmarshal(b, out)
}

func (m *memory) SetSetting(_ context.Context, key string, v any) error {
	b, err := json.Marshal(v)
	m.mu.Lock()
	defer m.mu.Unlock()
	m.rows[key] = b
	return err
}

func (m *memory) age(t *testing.T, key string, by time.Duration) {
	t.Helper()
	var a answer[string]
	if have, err := m.GetSetting(context.Background(), key, &a); !have || err != nil {
		t.Fatalf("%s is not kept (%v)", key, err)
	}
	a.At = a.At.Add(-by)
	_ = m.SetSetting(context.Background(), key, a)
}

// provider answers "<key> <n>", n the number of the question, once let go.
type provider struct {
	asked atomic.Int64
	hold  chan struct{}
	err   error
}

func (p *provider) read(ctx context.Context, key string) (string, error) {
	n := p.asked.Add(1)
	if p.hold != nil {
		select {
		case <-p.hold:
		case <-ctx.Done():
			return "", ctx.Err()
		}
	}
	return key + " " + string(rune('0'+n)), p.err
}

func world(p *provider) (*memory, *Answers[string]) {
	m := &memory{rows: map[string][]byte{}}
	return m, New(m, "k:", time.Hour, p.read)
}

func settled(t *testing.T, a *Answers[string]) {
	t.Helper()
	for end := time.Now().Add(5 * time.Second); ; time.Sleep(time.Millisecond) {
		a.mu.Lock()
		n := len(a.doing)
		a.mu.Unlock()
		if n == 0 {
			return
		}
		if time.Now().After(end) {
			t.Fatal("a reading never ended")
		}
	}
}

// What was read once is never waited for again: an old answer is given at once, and the
// provider asked behind it.
func TestAnAnswerIsWaitedForOnce(t *testing.T) {
	ctx := context.Background()
	p := &provider{}
	m, a := world(p)
	if v, ok := a.AtHand(ctx, "x"); ok || p.asked.Load() != 0 {
		t.Fatalf("nothing was read, and at hand is %q (asked %d times)", v, p.asked.Load())
	}
	if v, err := a.Get(ctx, "x"); err != nil || v != "x 1" {
		t.Fatalf("the first: %q, %v", v, err)
	}
	if v, err := a.Get(ctx, "x"); err != nil || v != "x 1" || p.asked.Load() != 1 {
		t.Fatalf("again: %q, %v, asked %d times", v, err, p.asked.Load())
	}
	// (Another start of the server.)
	p.hold = make(chan struct{})
	a = New(m, "k:", time.Hour, p.read)
	m.age(t, "k:x", 2*time.Hour)
	for range 3 {
		if v, ok := a.AtHand(ctx, "x"); !ok || v != "x 1" {
			t.Fatalf("an old answer: %q, %v", v, ok)
		}
	}
	close(p.hold)
	settled(t, a)
	if v, ok := a.AtHand(ctx, "x"); !ok || v != "x 2" || p.asked.Load() != 2 {
		t.Fatalf("after the reading behind it: %q, asked %d times", v, p.asked.Load())
	}
}

// Two who ask at once are one question, and one who leaves does not stop it.
func TestOneReadingAtATime(t *testing.T) {
	p := &provider{hold: make(chan struct{})}
	_, a := world(p)
	gone, leave := context.WithCancel(context.Background())
	left := make(chan error, 1)
	go func() { _, err := a.Get(gone, "x"); left <- err }()
	got := make(chan string, 4)
	for range 4 {
		go func() { v, _ := a.Get(context.Background(), "x"); got <- v }()
	}
	for p.asked.Load() == 0 {
		time.Sleep(time.Millisecond)
	}
	leave()
	if err := <-left; !errors.Is(err, context.Canceled) {
		t.Fatalf("the one who left: %v", err)
	}
	close(p.hold)
	for range 4 {
		if v := <-got; v != "x 1" {
			t.Fatalf("one who stayed got %q", v)
		}
	}
}

// Whoever asked first may leave (a page closed again): the reading goes on for the others,
// and is kept.
func TestTheAskersLeavingDoesNotEndTheReading(t *testing.T) {
	p := &provider{hold: make(chan struct{})}
	m, a := world(p)
	ctx, leave := context.WithCancel(context.Background())
	left := make(chan error)
	go func() { _, err := a.Get(ctx, "x"); left <- err }()
	for end := time.Now().Add(5 * time.Second); p.asked.Load() == 0; time.Sleep(time.Millisecond) {
		if time.Now().After(end) {
			t.Fatal("never asked")
		}
	}
	leave()
	if err := <-left; !errors.Is(err, context.Canceled) {
		t.Fatalf("who left was told %v", err)
	}
	close(p.hold)
	settled(t, a)
	if have, _ := m.GetSetting(context.Background(), "k:x", &answer[string]{}); !have || p.asked.Load() != 1 {
		t.Fatalf("kept: %v, asked %d times", have, p.asked.Load())
	}
}

// A provider that is away leaves nothing behind, and takes nothing away.
func TestAFailedReadingIsNotKept(t *testing.T) {
	ctx := context.Background()
	p := &provider{err: errors.New("away")}
	m, a := world(p)
	if _, err := a.Get(ctx, "x"); err == nil {
		t.Fatal("no error")
	}
	if _, ok := a.AtHand(ctx, "x"); ok {
		t.Fatal("a failure was kept")
	}
	p.err = nil
	_, _ = a.Get(ctx, "x")
	m.age(t, "k:x", 2*time.Hour)
	p.err = errors.New("away")
	if _, err := a.Renew(ctx, "x"); err == nil {
		t.Fatal("Renew said nothing of it")
	}
	if v, ok := a.AtHand(ctx, "x"); !ok || v != "x 2" {
		t.Fatalf("the old answer is gone: %q", v)
	}
	settled(t, a)
}

// Renew asks for what is missing or old, and says until when it is good.
func TestRenew(t *testing.T) {
	ctx := context.Background()
	p := &provider{}
	m, a := world(p)
	until, err := a.Renew(ctx, "x")
	if err != nil || time.Until(until) < 59*time.Minute {
		t.Fatalf("until %v, %v", until, err)
	}
	m.age(t, "k:x", 30*time.Minute)
	if until, _ = a.Renew(ctx, "x"); p.asked.Load() != 1 || time.Until(until) > 31*time.Minute {
		t.Fatalf("half its life left: asked %d times, until %v", p.asked.Load(), until)
	}
	m.age(t, "k:x", 31*time.Minute)
	if until, _ = a.Renew(ctx, "x"); p.asked.Load() != 2 || time.Until(until) < 59*time.Minute {
		t.Fatalf("past its life: asked %d times, until %v", p.asked.Load(), until)
	}
}

// A reading that panics is one without an answer, not one nobody ever hears of.
func TestAReadingThatPanics(t *testing.T) {
	m := &memory{rows: map[string][]byte{}}
	a := New(m, "k:", time.Hour, func(context.Context, string) (string, error) { panic("no") })
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	if _, err := a.Get(ctx, "x"); !errors.Is(err, errNoAnswer) {
		t.Fatalf("got %v", err)
	}
	if _, ok := a.AtHand(ctx, "x"); ok {
		t.Fatal("nothing was read, and something is kept")
	}
}
