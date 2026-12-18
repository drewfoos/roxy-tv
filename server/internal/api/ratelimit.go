package api

import (
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"net/http"
	"strings"
	"sync"
	"time"

	"github.com/roxy-media/roxy/server/internal/safe"
)

// rateLimiter is a per-client token bucket for the JSON API: a misbehaving client
// (a loop of list calls, a reconnect storm) gets 429s instead of starving playback.
// Media bytes (/v1/stream, images, trickplay, attachments, music covers and songs) are
// exempt: a player legitimately issues many range requests, and images are fetched in bursts.
// Only reading them is, and only the routes named in unmeteredRoutes (routes.go): which
// route a request is for is the router's word, not the look of its path. What costs an
// ffmpeg run has limits of its own (see conversions).
//
// Defaults: 20 requests/s sustained with a burst of 60 per client IP. A client is
// identified by its remote IP (behind RealIP middleware) plus the bearer token when
// present, so two users on one NAT do not share a bucket.
//
// What it keeps can be made to grow by anyone who reaches the port, signed in or not
// (the limiter runs before the sign-in), so it is bounded three ways: a client is kept
// under a hash of its token, never the header itself (a bucket per made-up 16 KB header
// took a 2 GB server down in ten seconds); a request its address refuses makes no bucket
// at all (every refused request with a new header used to leave one); and the map holds
// at most maxBuckets, emptied first of the buckets that are full again (which are the
// same as none), then of any.
type rateLimiter struct {
	mu      sync.Mutex
	buckets map[string]*bucket
	rate    float64 // tokens per second
	burst   float64
	max     int // most buckets kept; 0 is maxBuckets
}

// maxBuckets bounds the limiter's memory (some 200 bytes a bucket). A house has a few
// dozen clients; a flood from one address makes at most rate new ones a second.
const maxBuckets = 16384

type bucket struct {
	tokens float64
	last   time.Time
	scale  float64 // its size against a client's: it holds burst*scale, and refills at rate*scale
}

func newRateLimiter(perSecond, burst float64) *rateLimiter {
	rl := &rateLimiter{buckets: map[string]*bucket{}, rate: perSecond, burst: burst}
	safe.Go("rate limiter sweep", rl.sweep)
	return rl
}

// allowBoth takes one token from the client's own bucket and one from its address's
// (three times the size), or none at all: a request refused by one bucket costs nothing
// in the other. Taking them one after the other drained a well-behaved client's own
// bucket while its address was over the limit (and the other way round).
//
// The address is looked at first, and a client's bucket is made only for a request that
// is let through: a refused request leaves nothing behind.
func (rl *rateLimiter) allowBoth(key, ipKey string) bool {
	rl.mu.Lock()
	defer rl.mu.Unlock()
	now := time.Now()
	rl.makeRoom(now)
	if ipKey == key { // cannot happen with the "ip|" prefix; one bucket is not charged twice
		return rl.take(rl.refill(key, 1, now))
	}
	addr := rl.refill(ipKey, 3, now)
	if addr.tokens < 1 {
		return false
	}
	own, kept := rl.peek(key, 1, now)
	if own.tokens < 1 {
		return false
	}
	if !kept {
		rl.buckets[key] = own
	}
	own.tokens--
	addr.tokens--
	return true
}

// allow takes one token from key's bucket alone.
func (rl *rateLimiter) allow(key string) bool {
	rl.mu.Lock()
	defer rl.mu.Unlock()
	now := time.Now()
	rl.makeRoom(now)
	return rl.take(rl.refill(key, 1, now))
}

// take takes a token from b if it has one.
func (rl *rateLimiter) take(b *bucket) bool {
	if b.tokens < 1 {
		return false
	}
	b.tokens--
	return true
}

// refill returns key's bucket topped up to now, made (and kept) if there was none. Call
// with the lock held, after makeRoom.
func (rl *rateLimiter) refill(key string, scale float64, now time.Time) *bucket {
	b, kept := rl.peek(key, scale, now)
	if !kept {
		rl.buckets[key] = b
	}
	return b
}

// peek is key's bucket topped up to now, and whether the map has it: a bucket key does
// not have yet is a full one, not kept. Call with the lock held.
func (rl *rateLimiter) peek(key string, scale float64, now time.Time) (*bucket, bool) {
	b := rl.buckets[key]
	if b == nil {
		return &bucket{tokens: rl.burst * scale, last: now, scale: scale}, false
	}
	b.tokens += now.Sub(b.last).Seconds() * rl.rate * b.scale
	if b.tokens > rl.burst*b.scale {
		b.tokens = rl.burst * b.scale
	}
	b.last = now
	return b, true
}

// makeRoom keeps the map under its limit with room for the two buckets a request may
// add: first the buckets that are full again go (a full bucket and none are the same
// thing), and if every bucket is in use (as many clients spending at once as the map
// holds) an eighth goes, whichever: a client whose bucket went starts again full. The
// limit gives way a little; the memory does not. Call with the lock held.
func (rl *rateLimiter) makeRoom(now time.Time) {
	limit := rl.max
	if limit <= 0 {
		limit = maxBuckets
	}
	if len(rl.buckets)+2 <= limit {
		return
	}
	rl.dropFull(now)
	if len(rl.buckets)+2 <= limit {
		return
	}
	n := limit/8 + 2
	for k := range rl.buckets {
		if n <= 0 {
			break
		}
		delete(rl.buckets, k)
		n--
	}
}

// dropFull removes the buckets that have filled up again. Call with the lock held.
func (rl *rateLimiter) dropFull(now time.Time) {
	for k, b := range rl.buckets {
		if b.tokens+now.Sub(b.last).Seconds()*rl.rate*b.scale >= rl.burst*b.scale {
			delete(rl.buckets, k)
		}
	}
}

// sweep drops the buckets that are full again, so the map does not hold what it no
// longer needs.
func (rl *rateLimiter) sweep() {
	for range time.Tick(time.Minute) {
		_ = safe.Do("rate limiter sweep", nil, rl.forgetFull)
	}
}

// forgetFull drops the buckets that are full again.
func (rl *rateLimiter) forgetFull() {
	rl.mu.Lock()
	defer rl.mu.Unlock()
	rl.dropFull(time.Now())
}

// size is how many buckets are kept (tests).
func (rl *rateLimiter) size() int {
	rl.mu.Lock()
	defer rl.mu.Unlock()
	return len(rl.buckets)
}

// clientKey names a client for the limiter: its address, and a hash of the credential
// it sent (whatever its length, the name is the same short size).
func clientKey(ip, credential string) string {
	if credential == "" {
		return ip
	}
	sum := sha256.Sum256([]byte(credential))
	return ip + "|" + hex.EncodeToString(sum[:12])
}

// addressOf is the request's address without its port, as the limiter keys it.
func addressOf(r *http.Request) string {
	ip := r.RemoteAddr
	if i := strings.LastIndex(ip, ":"); i > 0 {
		ip = ip[:i]
	}
	return ip
}

// signInFailed charges a request the sign-in refused to its address's own bucket of
// failures. The media routes are outside the limit for players that are signed in; one
// that is not used them to ask without end (27,000 requests a second from one address,
// each a hash and two reads of the database), so its failures count, and an address
// out of them is refused the media routes until they come back (see middleware).
func (rl *rateLimiter) signInFailed(r *http.Request) {
	rl.allow("fail|" + addressOf(r))
}

// failuresLeft: the address may still fail a sign-in (its failures' bucket is not
// empty). Takes nothing.
func (rl *rateLimiter) failuresLeft(ip string) bool {
	rl.mu.Lock()
	defer rl.mu.Unlock()
	b, _ := rl.peek("fail|"+ip, 1, time.Now())
	return b.tokens >= 1
}

// humanWait: "30 seconds", "2 minutes".
func humanWait(secs int) string {
	if secs < 90 {
		return fmt.Sprintf("%d seconds", secs)
	}
	return fmt.Sprintf("%d minutes", (secs+59)/60)
}

func (rl *rateLimiter) middleware(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		ip := addressOf(r)
		if unmeteredRoutes[routeOf(r)] {
			// Signed-in players are not counted here; an address whose requests keep
			// failing the sign-in is, once it has failed too often (signInFailed).
			if !rl.failuresLeft(ip) {
				w.Header().Set("Retry-After", "1")
				writeErrorCode(w, http.StatusTooManyRequests, "rate_limited", "too many requests; slow down")
				return
			}
			next.ServeHTTP(w, r)
			return
		}
		credential := r.Header.Get("Authorization")
		if credential == "" {
			credential = r.URL.Query().Get("api_key")
		}
		// Each token has its own bucket (two people behind one router don't share), and
		// the address as a whole is capped at three times that, so inventing a new token
		// per request doesn't escape the limit.
		if !rl.allowBoth(clientKey(ip, credential), "ip|"+ip) {
			w.Header().Set("Retry-After", "1")
			writeErrorCode(w, http.StatusTooManyRequests, "rate_limited", "too many requests; slow down")
			return
		}
		next.ServeHTTP(w, r)
	})
}
