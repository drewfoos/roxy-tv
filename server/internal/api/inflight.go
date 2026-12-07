package api

import (
	"net/http"
	"sync"
)

// maxUnderWay is how many requests one caller may have under way at the same time. A
// browser keeps six connections to a host, the apps five and a player's one or two, so
// a real client is far below it. It is for the one that is not: media is outside the
// rate limit (a page of covers, a film read in ranges), so a signed-in client could
// open requests without end and leave each waiting, and a waiting answer holds a
// connection, a handler and, in the kernel, as much of the answer as its buffer takes,
// for up to sendStall. With this a caller holds at most this many. A variable so tests
// can lower it.
var maxUnderWay = 64

// underWay counts each signed-in caller's requests in progress.
type underWay struct {
	mu sync.Mutex
	n  map[string]int
}

func newUnderWay() *underWay { return &underWay{n: map[string]int{}} }

// middleware goes after the sign-in check: a caller is a device (a media token's and
// the media cookie's requests count with the device they belong to), else a user.
func (u *underWay) middleware(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		who := conversionClient(r)
		u.mu.Lock()
		if u.n[who] >= maxUnderWay {
			u.mu.Unlock()
			w.Header().Set("Retry-After", "1")
			writeError(w, http.StatusTooManyRequests, "too many requests at once; wait for some to finish")
			return
		}
		u.n[who]++
		u.mu.Unlock()
		defer func() {
			u.mu.Lock()
			if u.n[who]--; u.n[who] <= 0 {
				delete(u.n, who)
			}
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
