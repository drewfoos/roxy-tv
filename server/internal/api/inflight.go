package api

import (
	"context"
	"net/http"
	"sync"
	"time"

	"github.com/roxy-media/roxy/server/internal/auth"
)

// maxUnderWay is how many requests one device may have under way at the same time. A
// browser keeps six connections to a host, the apps five and a player's one or two, so
// a real client is far below it. It is for the one that is not: media is outside the
// rate limit (a page of covers, a film read in ranges), so a signed-in client could
// open requests without end and leave each waiting, and a waiting answer holds a
// connection, a handler and, in the kernel, as much of the answer as its buffer takes,
// for up to sendStall. A variable so tests can lower it.
var maxUnderWay = 64

// maxUnderWayAccount is how many one account may have under way on all its devices
// together. Counting by device alone, as this did first, is no limit for somebody with a
// password: every sign-in is a new device, and each had 64 of its own. An account is
// often a household (a TV, phones, a browser or two at once), so it is three devices'
// worth, not one.
var maxUnderWayAccount = 3 * 64

// underWayWait is how long a request that finds its caller at the limit waits for one of
// the caller's others to end before it is refused. Refused at once, as it was, a page of
// more pictures than the limit asked for all at once (over HTTP/2, behind a proxy that
// speaks it: a browser's own six connections never get there) lost every picture past
// the limit, though each of the ones before it took a few milliseconds. The limit is on
// how many are worked on at once; the ones that wait cost a goroutine each, for this
// long at most, and only maxWaitingUnderWay of them wait at all. Variables so tests can
// lower them.
var (
	underWayWait       = 2 * time.Second
	maxWaitingUnderWay = 4 * 64
)

// underWay counts the requests in progress of each signed-in caller: of each device, and
// of each account.
type underWay struct {
	mu      sync.Mutex
	n       map[string]int
	waiting map[string]int // requests of a caller waiting for one of its others to end
	freed   *sync.Cond     // a request ended (or a wait's time is up: see middleware)
}

func newUnderWay() *underWay {
	u := &underWay{n: map[string]int{}, waiting: map[string]int{}}
	u.freed = sync.NewCond(&u.mu)
	return u
}

// middleware goes after the sign-in check: a device's requests count with the device
// (a media token's and the media cookie's with the device they belong to), and with
// the account that device is signed in to.
func (u *underWay) middleware(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		who, account := conversionClient(r), ""
		if p := auth.PrincipalFrom(r.Context()); p != nil && p.UserID != "" {
			account = "user|" + p.UserID
		}
		if account == who {
			account = "" // a caller known only by its account is counted once
		}
		full := func() bool {
			return u.n[who] >= maxUnderWay || (account != "" && u.n[account] >= maxUnderWayAccount)
		}
		u.mu.Lock()
		if full() && u.waiting[who] < maxWaitingUnderWay {
			// Woken when one of them ends, when the time is up and when the asker leaves
			// (each takes the lock to say so: a word said between the look below and the
			// wait would otherwise be missed).
			wake := func() {
				u.mu.Lock()
				u.freed.Broadcast()
				u.mu.Unlock()
			}
			until := time.Now().Add(underWayWait)
			timer := time.AfterFunc(underWayWait, wake)
			left := context.AfterFunc(r.Context(), wake)
			u.waiting[who]++
			for full() && time.Now().Before(until) && r.Context().Err() == nil {
				u.freed.Wait()
			}
			if u.waiting[who]--; u.waiting[who] <= 0 {
				delete(u.waiting, who)
			}
			timer.Stop()
			left()
		}
		if full() {
			u.mu.Unlock()
			w.Header().Set("Retry-After", "1")
			writeErrorCode(w, http.StatusTooManyRequests, "too_many_at_once", "too many requests at once; wait for some to finish")
			return
		}
		u.n[who]++
		if account != "" {
			u.n[account]++
		}
		u.mu.Unlock()
		defer func() {
			u.mu.Lock()
			for _, k := range []string{who, account} {
				if k == "" {
					continue
				}
				if u.n[k]--; u.n[k] <= 0 {
					delete(u.n, k)
				}
			}
			u.freed.Broadcast()
			u.mu.Unlock()
		}()
		next.ServeHTTP(w, r)
	})
}

// held is how many requests who has under way (tests).
func (u *underWay) held(who string) int {
	u.mu.Lock()
	defer u.mu.Unlock()
	return u.n[who]
}
