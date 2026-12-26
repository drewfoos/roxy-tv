package api

import (
	"context"
	"log/slog"
	"net/http"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/roxy-media/roxy/server/internal/auth"
)

// conversions keeps one client from taking the server's conversions for itself.
//
// A conversion (a transcode, a remux, a song converted for a phone) is an ffmpeg run:
// by far the most a request can cost the server. The general API limit does not cover
// them well (twenty a second is nothing for a list call and far too many ffmpeg
// starts), and the stream paths are exempt from it altogether. Until now the only
// limit was how many may run at once on the whole server, so one signed-in device
// could hold every place, and held each for as long as it liked.
//
// Two rules of their own, per client (the device, else the login, else the address):
//
//   - starts are counted: startBurst at once, then startPerSecond. A player that seeks
//     about asks for a conversion per seek, which this allows; a loop does not get an
//     ffmpeg per turn.
//   - a client has at most half the server's places of a kind (clientShare: two of the
//     four transcodes, four of the eight remuxes). A player plays one stream, and a seek
//     or a change of quality asks for the next before the old one has gone, so a new
//     one past the share is not refused: it ends that client's oldest of the same film,
//     which the player has left behind anyway, or its oldest. (A browser with several tabs
//     is one client: half the places lets a few of them play at once; a share of two had a third tab's stream
//     end the first's, whose player reopened it and ended the second's, and so on.)
type conversions struct {
	mu      sync.Mutex
	running map[string][]*runningConversion // kind|client -> oldest first
	starts  *rateLimiter
}

type runningConversion struct {
	cancel context.CancelFunc
	source string // the file it is made of
	// ending: it was told to end, and holds its place until its ffmpeg has. It stays on the
	// list till then: a client's next conversion must see that a place of its own is on
	// its way to being free, also when it was the one before that ended it. (Under
	// conversions.mu.)
	ending bool
	// waiting is when its stream began to wait for the player to take the next piece
	// (unix nanoseconds), 0 while it is not waiting for the player (see stalledFor).
	waiting atomic.Int64
}

// stalledFor is how long the conversion has been waiting for its player to read (0 when
// it is not waiting for it): a paused player whose buffer is full, or one that is gone
// without a word (a phone that changed network, a laptop shut).
func (rc *runningConversion) stalledFor(now time.Time) time.Duration {
	at := rc.waiting.Load()
	if at == 0 {
		return 0
	}
	return now.Sub(time.Unix(0, at))
}

// stop ends the conversion for another's sake. Under conversions.mu.
func (rc *runningConversion) stop() {
	rc.ending = true
	rc.cancel()
}

// writing is told when the stream begins to wait for its player (true) and when the
// player has taken the piece (false).
func (rc *runningConversion) writing(on bool) {
	if rc == nil {
		return
	}
	if on {
		rc.waiting.Store(time.Now().UnixNano())
	} else {
		rc.waiting.Store(0)
	}
}

// Stalled conversions give way (A9). A paused player holds its conversion's place for
// up to pipeStall (a player that comes back goes on where it was), and so does one that
// vanished without closing the connection: four of those and every new viewer was told
// the server was busy, for up to ten minutes.
//   - giveWayOwn: a client's new conversion ends its own that has waited this long for
//     its player, even within its share (a phone back on another network asks again;
//     its old stream, on the old address, is not coming back).
//   - giveWayFull: with every place taken, a new conversion ends the one that has
//     waited longest for its player, once that is this long, instead of being refused.
//     Its player, if it is only paused, asks again when it plays on (every Roxy player
//     reopens a stream that ended before the end of its file).
//
// Variables for tests.
var (
	giveWayOwn  = 30 * time.Second
	giveWayFull = 60 * time.Second
)

// conversionKey carries a conversion's entry in its context, for the stream to say when
// it waits for its player (see runningConversion.writing).
type conversionKey struct{}

// conversionOf is the conversion ctx belongs to, or nil.
func conversionOf(ctx context.Context) *runningConversion {
	rc, _ := ctx.Value(conversionKey{}).(*runningConversion)
	return rc
}

const (
	conversionStartBurst = 30
	conversionStartRate  = 1 // a second, after the burst
	// supersededWait is how long a new conversion waits for a place its own client's
	// ended one is giving up (ffmpeg has to be stopped first).
	supersededWait = 3 * time.Second
)

func newConversions() *conversions {
	return &conversions{running: map[string][]*runningConversion{}, starts: newRateLimiter(conversionStartRate, conversionStartBurst)}
}

// conversionClient names who a conversion is for: the device (its own login's, or the
// one a media token was made for), else the login, else the address.
func conversionClient(r *http.Request) string {
	p := auth.PrincipalFrom(r.Context())
	if d := playDevice(p); d != "" {
		return "device|" + d
	}
	if p != nil && p.UserID != "" {
		return "user|" + p.UserID
	}
	ip := r.RemoteAddr
	if i := strings.LastIndex(ip, ":"); i > 0 {
		ip = ip[:i]
	}
	return "ip|" + ip
}

// mayStart counts a conversion's start against its client; false means too many, too fast.
func (c *conversions) mayStart(client string) bool {
	return c.starts.allow(client)
}

// clientShare is how many of a kind's places one client may hold: half of them, and
// never fewer than the two a seek needs (the stream being played and its replacement).
func clientShare(slots chan struct{}) int {
	return max(2, cap(slots)/2)
}

// begin registers a running conversion of kind, of a source, for client, which may hold
// share of them.
// ctx is the conversion's own: it ends when the request does, or when a later conversion
// of the same client and kind takes its place. superseded says whether this call ended
// an older one (its place on the server is on its way to being free). end must be called
// when the conversion is over.
func (c *conversions) begin(parent context.Context, kind, client, source string, share int) (ctx context.Context, superseded bool, end func()) {
	ctx, cancel := context.WithCancel(parent)
	mine := &runningConversion{cancel: cancel, source: source}
	ctx = context.WithValue(ctx, conversionKey{}, mine)
	key := kind + "|" + client
	now := time.Now()
	c.mu.Lock()
	list := c.running[key]
	live := 0
	for _, rc := range list {
		if rc.ending {
			continue
		}
		// Its own that waited long for the player give way at once (giveWayOwn).
		if d := rc.stalledFor(now); d >= giveWayOwn {
			slog.Info("conversions: a stalled stream gave way to its client's next", "kind", kind, "stalled", d.Round(time.Second))
			rc.stop()
			superseded = true
			continue
		}
		live++
	}
	for ; live >= share; live-- {
		var leave *runningConversion // the oldest, but for one of the same source: that is the one being left
		for _, rc := range list {
			if !rc.ending && (leave == nil || rc.source == source && leave.source != source) {
				leave = rc
			}
		}
		leave.stop()
		superseded = true
	}
	c.running[key] = append(list, mine)
	c.mu.Unlock()
	return ctx, superseded, func() {
		cancel()
		c.mu.Lock()
		defer c.mu.Unlock()
		list := c.running[key]
		for i, rc := range list {
			if rc == mine {
				list = append(list[:i:i], list[i+1:]...)
				break
			}
		}
		if len(list) == 0 {
			delete(c.running, key)
		} else {
			c.running[key] = list
		}
	}
}

// count is how many conversions of kind the client has that were not told to end (for tests).
func (c *conversions) count(kind, client string) (n int) {
	c.mu.Lock()
	defer c.mu.Unlock()
	for _, rc := range c.running[kind+"|"+client] {
		if !rc.ending {
			n++
		}
	}
	return n
}

// makeRoom is asked when every place of kind is taken and the client's new conversion (ctx's)
// has none: is one on its way to being free? The client's own other conversions are looked
// at first. One of the same source is the stream the player is leaving for this one (another
// quality, another place in the film), whether or not its connection's end has reached the
// server: it is ended. One of another source may be another tab's, and is not; but a player
// that goes on to the next episode closes it in this same moment, so it is waited for. Else
// a stalled conversion of anybody's gives way.
func (c *conversions) makeRoom(ctx context.Context, kind, client string) bool {
	mine := conversionOf(ctx)
	if mine == nil {
		return c.giveWay(kind)
	}
	c.mu.Lock()
	others, ended := false, false
	for _, rc := range c.running[kind+"|"+client] {
		switch {
		case rc == mine:
		case rc.ending:
			ended = true
		case rc.source == mine.source:
			rc.stop()
			ended = true
		default:
			others = true
		}
	}
	c.mu.Unlock()
	return ended || c.giveWay(kind) || others
}

// giveWay ends the conversion of kind that has waited longest for its player, when that
// is at least giveWayFull (see the comment there), and says whether one was ended: its
// place is on its way to being free.
func (c *conversions) giveWay(kind string) bool {
	now := time.Now()
	c.mu.Lock()
	defer c.mu.Unlock()
	var longest time.Duration
	var stalled *runningConversion
	for k, list := range c.running {
		if !strings.HasPrefix(k, kind+"|") {
			continue
		}
		for _, rc := range list {
			if d := rc.stalledFor(now); !rc.ending && d >= giveWayFull && d > longest {
				longest, stalled = d, rc
			}
		}
	}
	if stalled == nil {
		return false
	}
	stalled.stop()
	slog.Info("conversions: every place was taken; the longest-stalled stream gave way to a new one", "kind", kind, "stalled", longest.Round(time.Second))
	return true
}

// takeSlot takes one of the server's places for a kind of conversion. With wait (the
// client has just ended a conversion of its own, whose place is being given up) it
// waits a moment for one instead of failing at once. With every place taken, makeRoom may
// say that one is on its way to being free (conversions.makeRoom), and then it waits too.
func takeSlot(ctx context.Context, slots chan struct{}, wait bool, makeRoom func() bool) bool {
	select {
	case slots <- struct{}{}:
		return true
	default:
	}
	if !wait {
		wait = makeRoom()
	}
	if !wait {
		return false
	}
	t := time.NewTimer(supersededWait)
	defer t.Stop()
	select {
	case slots <- struct{}{}:
		return true
	case <-t.C:
		return false
	case <-ctx.Done():
		return false
	}
}

// tooManyConversions answers a client that starts conversions faster than a player does
// (logged and referenced as every refused start is: refuseStart).
func tooManyConversions(w http.ResponseWriter, r *http.Request) {
	refuseStart(w, r, http.StatusTooManyRequests, "too_many_conversions", "Too many conversions were started on this device at once. Wait a moment.", 2)
}
