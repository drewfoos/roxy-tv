package auth

import (
	"context"
	"log/slog"
	"sync"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

// What the sign-in remembers. Every request used to ask the database who it was from:
// the device by its token, the device's user, the profile it named, and a write of when
// the device was last seen: four statements, one of them a write, before the request's
// own work began, and two for every picture a browser loads by cookie.
//
// The answers are remembered for a few seconds, and only while nothing they were read
// from has changed: the store counts every write to users, devices, profiles and API
// keys (store.SignInGeneration), and an answer read at one count is not used at another.
// So a sign-out, a password change, an account disabled or deleted, a role changed or a
// profile removed holds from the very next request, exactly as before; the time limit is
// only a second fence. What is remembered is a token's HASH, never the token.

const (
	// whoKept is how long an answer is used when nothing changed.
	whoKept = 10 * time.Second
	// whoMax is how many answers are remembered; past it all are forgotten (a server
	// has a handful of devices; this only bounds what made-up requests could pile up,
	// and those are not remembered in the first place: only answers that were "yes").
	whoMax = 4096
	// seenEvery is how often a device's "last seen" is written at most. A new address
	// is written at once.
	seenEvery = time.Minute
)

// known is one remembered answer.
type known struct {
	gen    uint64 // the store's count when it was read
	at     time.Time
	device model.Device // a token's device
	user   model.User   // its user, or a media credential's
	scope  string       // a profile question's answer
	gone   bool         // … or that the profile named is not the user's
}

// seen is when and from where a device's "last seen" was last written.
type seen struct {
	at time.Time
	ip string
}

type who struct {
	mu    sync.Mutex
	known map[string]known
	seen  map[string]seen
	now   func() time.Time // (tests move it)
	// looked, when set, is called once a lookup has read the database and before its
	// answer is remembered (tests: something changes while a lookup is under way).
	looked func()
}

func newWho() *who {
	return &who{known: map[string]known{}, seen: map[string]seen{}, now: time.Now}
}

// get is the answer remembered under key, if it was read at the store's count gen and is
// not too old.
func (w *who) get(key string, gen uint64) (known, bool) {
	w.mu.Lock()
	defer w.mu.Unlock()
	k, ok := w.known[key]
	if !ok {
		return known{}, false
	}
	if k.gen != gen || w.now().Sub(k.at) >= whoKept {
		delete(w.known, key)
		return known{}, false
	}
	return k, true
}

// put remembers an answer. gen is the store's count from BEFORE the answer was read: if
// something changed while it was being read, the answer is already out of date and is
// never used.
func (w *who) put(key string, gen uint64, k known) {
	k.gen, k.at = gen, w.now()
	w.mu.Lock()
	defer w.mu.Unlock()
	if len(w.known) >= whoMax {
		w.known = map[string]known{}
	}
	w.known[key] = k
}

// seenDue reports whether a device's "last seen" is to be written now (it was not for a
// minute, or the device comes from a new address), and notes that it is being written.
func (w *who) seenDue(device, ip string) bool {
	now := w.now()
	w.mu.Lock()
	defer w.mu.Unlock()
	last, ok := w.seen[device]
	if ok && now.Sub(last.at) < seenEvery && (ip == "" || ip == last.ip) {
		return false
	}
	if len(w.seen) >= whoMax {
		w.seen = map[string]seen{}
	}
	if ip == "" {
		ip = last.ip
	}
	w.seen[device] = seen{at: now, ip: ip}
	return true
}

// seenFailed takes the note back: the write did not happen, the next request tries again.
func (w *who) seenFailed(device string) {
	w.mu.Lock()
	delete(w.seen, device)
	w.mu.Unlock()
}

// noteSeen writes when and from where a device was last seen, once a minute at most (and
// at once from a new address). It was a write at every request, the only one most
// requests made; Device Management shows the time to the minute anyway, and the 180 days
// a device may be idle do not turn on one.
func (s *Service) noteSeen(ctx context.Context, deviceID, ip string) {
	if !s.who.seenDue(deviceID, ip) {
		return
	}
	// The note of when the device was last seen is not what the request came for: a
	// failure to write it is said, and the request goes on.
	if err := s.store.TouchDevice(ctx, deviceID, ip); err != nil {
		s.who.seenFailed(deviceID)
		if ctx.Err() == nil {
			slog.Warn("auth: when the device was last seen could not be written", "device", deviceID, "err", err)
		}
	}
}

// deviceUser is the user a device is signed in for: nil when the device is not signed in
// (any more), or not for userID. What a media token and the media cookie are checked by
// (signing the device out ends them), remembered like a token's answer.
func (s *Service) deviceUser(ctx context.Context, userID, deviceID string) (*model.User, error) {
	key := "m\x00" + userID + "\x00" + deviceID
	gen := s.store.SignInGeneration()
	if k, ok := s.who.get(key, gen); ok {
		u := k.user
		return &u, nil
	}
	if ok, err := s.store.DeviceSignedIn(ctx, userID, deviceID); err != nil || !ok {
		return nil, err
	}
	u, err := s.store.GetUser(ctx, userID)
	if err != nil || u == nil {
		return nil, err
	}
	s.who.put(key, gen, known{user: *u})
	return u, nil
}
