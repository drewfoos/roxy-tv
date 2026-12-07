package api

import (
	"net/http"
	"sync"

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

// underWay counts the requests in progress of each signed-in caller: of each device, and
// of each account.
type underWay struct {
	mu sync.Mutex
	n  map[string]int
}

func newUnderWay() *underWay { return &underWay{n: map[string]int{}} }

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
		u.mu.Lock()
		if u.n[who] >= maxUnderWay || (account != "" && u.n[account] >= maxUnderWayAccount) {
			u.mu.Unlock()
			w.Header().Set("Retry-After", "1")
			writeError(w, http.StatusTooManyRequests, "too many requests at once; wait for some to finish")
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
