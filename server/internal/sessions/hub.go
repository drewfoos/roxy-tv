// Package sessions is "Play on": the players signed in to a login that are open right
// now, and a command channel to each of them. A phone picks a TV from the list and the
// server hands the TV "play this, from here"; the TV plays with its own player (libmpv
// and libass), so everything that works locally works there. Plex's player picker and
// Jellyfin's "Play on" do the same.
//
// Players long-poll for commands, which also keeps them on the list; a player that
// stops polling drops off after a minute. Everything lives in memory: a restart only
// means the players reconnect on their next poll.
package sessions

import (
	"context"
	"sort"
	"sync"
	"time"

	"github.com/roxy-media/roxy/server/internal/safe"
)

// Command is what a sender asks a player to do.
type Command struct {
	// play | pause | resume | toggle | seek | seekBy | next | stop, and from the server
	// itself watchState (see Nudge).
	Type string `json:"type"`
	// play: the item; the player resumes from the server's saved position unless
	// PositionMs is set, which the sender sets when handing over mid-episode.
	ItemID     string `json:"itemId,omitempty"`
	PositionMs int64  `json:"positionMs,omitempty"`
	// FromStart: play from the beginning, even if the player already has this item open.
	FromStart bool `json:"fromStart,omitempty"`
	// Handoff identifies this "play" (a phone handing playback over). A player that lists
	// "handoff" in its caps reports it back in NowPlaying once it is playing for it, so the
	// sender can tell its own request apart from the same item already playing there.
	Handoff string `json:"handoff,omitempty"`
	// seek: an absolute position; seekBy: an offset.
	Seconds int `json:"seconds,omitempty"`
	// From is the sender's device name, for the player's "Playing from <phone>" line.
	From string `json:"from,omitempty"`
}

// NowPlaying is what a player reports it is doing.
type NowPlaying struct {
	ItemID     string `json:"itemId"`
	Title      string `json:"title,omitempty"`
	PositionMs int64  `json:"positionMs"`
	Paused     bool   `json:"paused"`
	// Handoff is the last handed-over "play" this player answered for this item
	// (Command.Handoff): once playback has really started, or with HandoffError set when it
	// could not play it.
	Handoff      string `json:"handoff,omitempty"`
	HandoffError string `json:"handoffError,omitempty"`
}

// Player is one connected client as the list shows it.
type Player struct {
	DeviceID   string      `json:"deviceId"`
	Name       string      `json:"name"`
	Client     string      `json:"client,omitempty"`
	LastSeen   time.Time   `json:"lastSeen"`
	NowPlaying *NowPlaying `json:"nowPlaying,omitempty"`
	// Caps lists what the player supports beyond the basics ("handoff": it echoes
	// Command.Handoff in NowPlaying). Sent with every poll.
	Caps []string `json:"caps,omitempty"`
}

type player struct {
	Player
	userID  string
	scopeID string // the profile its poll is for (Nudge)
	// The newest poll's: what Send and Nudge give the player go here, and only that poll
	// reads them (see touch).
	nudge    chan struct{} // a watch state change waiting to be told: one at most
	cmds     chan queued
	poll     chan struct{} // closed when a newer poll of the device begins: ends this one
	gone     chan struct{} // closed when the device is signed out (Remove): ends its poll
	stateSeq int64         // the newest SetNowPlaying sequence number accepted
}

// pollChans are what one poll waits on.
type pollChans struct {
	cmds     <-chan queued
	nudge    <-chan struct{}
	replaced <-chan struct{}
	gone     <-chan struct{}
}

type Hub struct {
	mu      sync.Mutex
	players map[string]*player
}

// Stale is how long after its last poll a player is still listed.
const Stale = 60 * time.Second

// CommandTTL is how long a queued command stays good. A connected player picks commands up
// within a poll; one still queued after this was sent while the player was away, and
// "pause", "seek" or "play this" from then must not run when it comes back.
const CommandTTL = 30 * time.Second

// queued is a command and when it was sent.
type queued struct {
	cmd Command
	at  time.Time
}

// nowFn is the hub's clock; tests move it.
var nowFn = time.Now

func New() *Hub { return &Hub{players: map[string]*player{}} }

// touch registers or refreshes a player and returns what its poll waits on (read under
// the lock: a player coming back after going stale gets a new, empty queue, so commands
// queued while it was away are never run).
//
// Each poll gets channels of its own, and the device's poll before it ends (replaced): a
// player whose network changed polls again from its new connection while its old poll
// is still open on the server (the old connection is half-open: the server cannot see
// it is gone). Both waited on one queue, and Go hands a value to the receiver that has
// waited longest, so the OLD poll took the command, wrote it into a connection nobody
// read, and the sender had its 202: a pause, a seek or a stop was never done. Now
// commands and nudges go to the newest poll only, and what was queued for the old one
// is moved to it.
func (h *Hub) touch(deviceID, userID, scopeID, name, client string, caps []string) pollChans {
	h.mu.Lock()
	defer h.mu.Unlock()
	p := h.players[deviceID]
	if p == nil {
		p = &player{cmds: make(chan queued, 8), gone: make(chan struct{}), nudge: make(chan struct{}, 1), poll: make(chan struct{})}
		p.DeviceID = deviceID
		h.players[deviceID] = p
	} else {
		stale := nowFn().Sub(p.LastSeen) > Stale
		close(p.poll) // the poll before this one, if it is still open, ends
		cmds, nudge := make(chan queued, 8), make(chan struct{}, 1)
		if stale {
			// Back after going stale: a fresh queue (see above), and no "now playing"
			// from before the absence; the player reports what it is doing now on its own.
			p.NowPlaying = nil
		} else {
			for moved := false; !moved; {
				select {
				case q := <-p.cmds:
					cmds <- q // (both hold 8: a full queue moves whole)
				default:
					moved = true
				}
			}
		}
		select {
		case <-p.nudge:
			nudge <- struct{}{}
		default:
		}
		p.cmds, p.nudge, p.poll = cmds, nudge, make(chan struct{})
	}
	p.userID, p.scopeID = userID, scopeID
	if name = Short(name, MaxName); name != "" {
		p.Name = name
	}
	if client = Short(client, MaxClient); client != "" {
		p.Client = client
	}
	p.Caps = caps
	p.LastSeen = nowFn()
	return pollChans{cmds: p.cmds, nudge: p.nudge, replaced: p.poll, gone: p.gone}
}

// Remove forgets a device that was signed out: it is no longer listed, commands to it
// fail, and a poll it has open ends at once. It used to stay "connected" until it went
// stale (60 s), so another device could still drive a TV that had just been signed out.
func (h *Hub) Remove(deviceID string) {
	if h == nil {
		return
	}
	h.mu.Lock()
	defer h.mu.Unlock()
	h.removeLocked(deviceID)
}

// RemoveUser is Remove for every device of a login except keep (a password change keeps
// the device it was made on; "" removes all).
func (h *Hub) RemoveUser(userID, keep string) {
	if h == nil {
		return
	}
	h.mu.Lock()
	defer h.mu.Unlock()
	for id, p := range h.players {
		if p.userID == userID && id != keep {
			h.removeLocked(id)
		}
	}
}

func (h *Hub) removeLocked(deviceID string) {
	if p := h.players[deviceID]; p != nil {
		delete(h.players, deviceID)
		close(p.gone)
	}
}

// Wait registers the player (or refreshes it) and returns its next command. ok is false
// when ctx ends first (the long poll's deadline, or the client going away), when the
// device is signed out, or when a newer poll of the same device began (replaced: that
// poll gets the device's commands from then on). Commands older than CommandTTL are
// dropped, not returned.
func (h *Hub) Wait(ctx context.Context, deviceID, userID, scopeID, name, client string, caps []string) (cmd Command, ok, replaced bool) {
	c := h.touch(deviceID, userID, scopeID, name, client, caps)
	for {
		select {
		case <-c.gone:
			return Command{}, false, false // signed out
		case <-c.replaced:
			return Command{}, false, true
		case <-c.nudge:
			return Command{Type: WatchState}, true, false
		case q := <-c.cmds:
			if nowFn().Sub(q.at) > CommandTTL {
				continue // sent while the player was away
			}
			return q.cmd, true, false
		case <-ctx.Done():
			return Command{}, false, false
		}
	}
}

// Send queues a command for a player of the same login. False when the player is not
// connected (or is someone else's), or its queue is full.
//
// The checks and the queueing happen under h.mu: touch and SetNowPlaying write the same
// player fields from the player's own poll. The send never blocks (a full queue returns
// false), so holding the lock for it is safe.
func (h *Hub) Send(deviceID, userID string, c Command) bool {
	c.From = Short(c.From, MaxName) // (shown by the player: "Playing from <phone>")
	h.mu.Lock()
	defer h.mu.Unlock()
	p := h.players[deviceID]
	if p == nil || p.userID != userID || nowFn().Sub(p.LastSeen) > Stale {
		return false
	}
	select {
	case p.cmds <- queued{c, nowFn()}:
		return true
	default:
		return false
	}
}

// SetNowPlaying records what a player is doing (nil when it stopped). seq is the
// player's own increasing number for its reports: one not newer than the last accepted
// is out of date (reports can overtake each other on the way) and is ignored, so a late
// "playing A" cannot undo the "stopped" sent after it. 0 means the client sends no
// numbers (older apps): always accepted. False when the report was ignored.
func (h *Hub) SetNowPlaying(deviceID string, now *NowPlaying, seq int64) bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	p := h.players[deviceID]
	if p == nil {
		return false
	}
	p.LastSeen = nowFn() // a late report still shows the player is there
	if seq > 0 {
		if seq <= p.stateSeq {
			return false
		}
		p.stateSeq = seq
	}
	if now != nil {
		kept := *now // (the caller's is not changed)
		kept.Title = Short(kept.Title, MaxTitle)
		kept.Handoff = Short(kept.Handoff, MaxHandoff)
		kept.HandoffError = Short(kept.HandoffError, MaxTitle)
		now = &kept
	}
	p.NowPlaying = now
	return true
}

// What a player says of itself is shown to the login's other devices ("Play on", the
// device list): each is kept to a length (in characters). A poll carried its name of any
// length: a 120 KB name came back in another device's list.
const (
	MaxName    = 128 // a player's name, and a command's sender (Command.From)
	MaxClient  = 64  // the app it is
	MaxTitle   = 256 // what it plays, and why a handover failed
	MaxHandoff = 64  // a handover's id
)

// Short is s cut to at most max characters (never inside one).
func Short(s string, max int) string {
	if len(s) <= max {
		return s
	}
	n := 0
	for i := range s {
		if n == max {
			return s[:i]
		}
		n++
	}
	return s
}

// Connected: the login's players polling right now (this one included), by device id.
func (h *Hub) Connected(userID string) map[string]Player {
	h.mu.Lock()
	defer h.mu.Unlock()
	out := map[string]Player{}
	for id, p := range h.players {
		if p.userID == userID && nowFn().Sub(p.LastSeen) <= Stale {
			out[id] = p.Player
		}
	}
	return out
}

// Prune forgets the players that stopped polling (gone longer than Stale) and says how
// many. They were forgotten only when somebody opened "Play on" (List) or signed them
// out: four thousand players that had polled once were still kept, 7.7 MB of a 26 MB
// heap, with their queues. Tidy runs it.
func (h *Hub) Prune() int {
	h.mu.Lock()
	defer h.mu.Unlock()
	n := 0
	for id, p := range h.players {
		if nowFn().Sub(p.LastSeen) > Stale {
			h.removeLocked(id)
			n++
		}
	}
	return n
}

// Tidy prunes the hub every so often until ctx ends.
func (h *Hub) Tidy(ctx context.Context, every time.Duration) {
	t := time.NewTicker(every)
	defer t.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-t.C:
			_ = safe.Do("play on: players that stopped polling", nil, func() { h.Prune() })
		}
	}
}

// List is the login's connected players other than the caller's own device, the ones
// playing something first, then by name. Players gone longer than Stale are dropped.
func (h *Hub) List(userID, exceptDevice string) []Player {
	h.mu.Lock()
	defer h.mu.Unlock()
	out := []Player{}
	for id, p := range h.players {
		if nowFn().Sub(p.LastSeen) > Stale {
			h.removeLocked(id)
			continue
		}
		if p.userID != userID || id == exceptDevice {
			continue
		}
		out = append(out, p.Player)
	}
	sort.Slice(out, func(i, j int) bool {
		pi, pj := out[i].NowPlaying != nil, out[j].NowPlaying != nil
		if pi != pj {
			return pi
		}
		return out[i].Name < out[j].Name
	})
	return out
}

// WatchState is the command a player's poll answers when Nudge was called for its
// profile: something was finished, marked or taken off Continue Watching elsewhere, so
// what it shows of watch state (Home, Continue Watching, the lists) is to be read again.
// An app that does not know the word passes it by.
const WatchState = "watchState"

// Nudge tells the login's players polling for the profile scopeID, except the device that
// made the change, that its watch state changed (a WatchState answer to their poll). It
// is sent for finishes and marks, not for every progress report. Nudges do not pile up:
// one waits at most, apart from the command queue, which they never fill; a nil hub
// nudges nobody.
func (h *Hub) Nudge(userID, scopeID, exceptDevice string) {
	if h == nil || scopeID == "" {
		return
	}
	h.mu.Lock()
	defer h.mu.Unlock()
	for id, p := range h.players {
		if id == exceptDevice || p.userID != userID || p.scopeID != scopeID || nowFn().Sub(p.LastSeen) > Stale {
			continue
		}
		select {
		case p.nudge <- struct{}{}:
		default: // one is waiting already
		}
	}
}
