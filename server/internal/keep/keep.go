// Package keep keeps what a provider (TMDB) said about the library's own titles in the
// database, so that a title's page never waits for the provider twice. It was remembered
// for ten minutes to an hour in memory, which for a page somebody opens now and then is
// never: every opening of a film waited 0.2 to 3 s for who is in it.
package keep

import (
	"context"
	"errors"
	"sync"
	"time"

	"github.com/roxy-media/roxy/server/internal/safe"
)

// Settings is where answers are kept (store.Store).
type Settings interface {
	GetSetting(ctx context.Context, key string, out any) (bool, error)
	SetSetting(ctx context.Context, key string, v any) error
	DeleteSetting(ctx context.Context, key string) error
	SettingKeys(ctx context.Context, prefix string) ([]string, error)
}

// readLimit bounds one reading of the provider, which is on no caller's context: a page
// that was left does not stop the reading another one waits for.
const readLimit = 30 * time.Second

// Answers is one kind of answer, by key ("movie:603").
type Answers[T any] struct {
	store  Settings
	prefix string
	life   time.Duration
	read   func(ctx context.Context, key string) (T, error)

	mu    sync.Mutex
	doing map[string]*reading[T]
}

var errNoAnswer = errors.New("the reading ended without an answer")

type answer[T any] struct {
	At    time.Time `json:"at"`
	Value T         `json:"value"`
}

type reading[T any] struct {
	done  chan struct{}
	value T
	err   error
}

// New keeps answers under prefix (it ends with a colon) and reads one again, behind the
// answer it gives, once it is older than life.
func New[T any](s Settings, prefix string, life time.Duration, read func(ctx context.Context, key string) (T, error)) *Answers[T] {
	return &Answers[T]{store: s, prefix: prefix, life: life, read: read, doing: map[string]*reading[T]{}}
}

func (a *Answers[T]) saved(ctx context.Context, key string) (answer[T], bool) {
	var s answer[T]
	have, err := a.store.GetSetting(ctx, a.prefix+key, &s)
	return s, have && err == nil
}

// AtHand is the answer when there is one, however old: it never waits for the provider.
// One past its life is given and read again behind it.
func (a *Answers[T]) AtHand(ctx context.Context, key string) (T, bool) {
	v, _, ok := a.Since(ctx, key)
	return v, ok
}

// Since is AtHand with when the answer was read.
func (a *Answers[T]) Since(ctx context.Context, key string) (T, time.Time, bool) {
	s, ok := a.saved(ctx, key)
	if ok && time.Since(s.At) > a.life {
		a.start(ctx, key)
	}
	return s.Value, s.At, ok
}

// Fresh is the answer while it is within its life, with when it was read, and otherwise
// the provider's of now, waited for: for what is decided by it, not only shown.
func (a *Answers[T]) Fresh(ctx context.Context, key string) (T, time.Time, error) {
	if s, ok := a.saved(ctx, key); ok && time.Since(s.At) <= a.life {
		return s.Value, s.At, nil
	}
	v, err := a.wait(ctx, a.start(ctx, key))
	return v, time.Now(), err
}

// Ahead begins the reading of an answer there is none of yet and waits for nothing.
func (a *Answers[T]) Ahead(ctx context.Context, key string) {
	if _, ok := a.saved(ctx, key); !ok {
		a.start(ctx, key)
	}
}

// Drop takes one answer out.
func (a *Answers[T]) Drop(ctx context.Context, key string) error {
	return a.store.DeleteSetting(ctx, a.prefix+key)
}

// Sweep drops the answers wanted says no to.
func (a *Answers[T]) Sweep(ctx context.Context, wanted func(key string) bool) error {
	keys, err := a.store.SettingKeys(ctx, a.prefix)
	if err != nil {
		return err
	}
	for _, k := range keys {
		if key := k[len(a.prefix):]; !wanted(key) {
			if err := a.Drop(ctx, key); err != nil {
				return err
			}
		}
	}
	return nil
}

// Get is AtHand, and where there is no answer yet the provider's, waited for and kept.
func (a *Answers[T]) Get(ctx context.Context, key string) (T, error) {
	if v, ok := a.AtHand(ctx, key); ok {
		return v, nil
	}
	return a.wait(ctx, a.start(ctx, key))
}

// Renew reads the answer when there is none or it is past its life, and says until when
// the one there then is good.
func (a *Answers[T]) Renew(ctx context.Context, key string) (until time.Time, err error) {
	return a.RenewAfter(ctx, key, a.life)
}

// RenewAfter is Renew for an answer that may be another age before it is read again.
func (a *Answers[T]) RenewAfter(ctx context.Context, key string, age time.Duration) (until time.Time, err error) {
	if s, ok := a.saved(ctx, key); ok && time.Since(s.At) <= age {
		return s.At.Add(age), nil
	}
	_, err = a.wait(ctx, a.start(ctx, key))
	return time.Now().Add(age), err
}

func (a *Answers[T]) wait(ctx context.Context, r *reading[T]) (T, error) {
	select {
	case <-r.done:
		return r.value, r.err
	case <-ctx.Done():
		var none T
		return none, ctx.Err()
	}
}

// start begins the one reading of key there is at a time, or joins it.
func (a *Answers[T]) start(ctx context.Context, key string) *reading[T] {
	a.mu.Lock()
	defer a.mu.Unlock()
	if r := a.doing[key]; r != nil {
		return r
	}
	r := &reading[T]{done: make(chan struct{}), err: errNoAnswer} // (what a reading that panics leaves)
	a.doing[key] = r
	// Whether somebody waits (metadata.Background) goes with it; the asker's leaving does not.
	ctx, cancel := context.WithTimeout(context.WithoutCancel(ctx), readLimit)
	safe.Go("keeping "+a.prefix+key, func() {
		defer func() {
			cancel()
			a.mu.Lock()
			delete(a.doing, key)
			a.mu.Unlock()
			close(r.done)
		}()
		r.value, r.err = a.read(ctx, key)
		if r.err == nil {
			// (Not kept is not a failure: the answer is there, and read again next time.)
			_ = a.store.SetSetting(ctx, a.prefix+key, answer[T]{At: time.Now(), Value: r.value})
		}
	})
	return r
}
