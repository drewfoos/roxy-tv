package sessions

import (
	"context"
	"strconv"
	"strings"
	"sync"
	"testing"
	"time"
	"unicode/utf8"
)

// Polling (Wait refreshes the player) and command delivery (Send) run on different
// requests at once; run with -race to check they share the player fields safely.
func TestWaitAndSendConcurrently(t *testing.T) {
	h := New()
	var wg sync.WaitGroup
	stop := make(chan struct{})
	for i := 0; i < 4; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for {
				select {
				case <-stop:
					return
				default:
				}
				ctx, cancel := context.WithTimeout(context.Background(), time.Millisecond)
				h.Wait(ctx, "tv", "u1", "p1", "TV", "android", nil)
				cancel()
			}
		}()
	}
	for i := 0; i < 2; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for j := 0; j < 2000; j++ {
				h.Send("tv", "u1", Command{Type: "toggle"})
				h.SetNowPlaying("tv", &NowPlaying{ItemID: "x"}, int64(j+1))
				h.List("u1", "")
			}
		}()
	}
	time.Sleep(200 * time.Millisecond)
	close(stop)
	wg.Wait()
}

// Send only reaches a connected player of the same login.
func TestSendChecksLoginAndConnection(t *testing.T) {
	h := New()
	if h.Send("tv", "u1", Command{Type: "play"}) {
		t.Fatal("sent to a player that never connected")
	}
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	h.Wait(ctx, "tv", "u1", "p1", "TV", "android", nil) // registers it, returns at once
	if h.Send("tv", "u2", Command{Type: "play"}) {
		t.Fatal("sent to another login's player")
	}
	if !h.Send("tv", "u1", Command{Type: "play"}) {
		t.Fatal("did not send to a connected player of the same login")
	}
	h.mu.Lock()
	h.players["tv"].LastSeen = time.Now().Add(-2 * Stale)
	h.mu.Unlock()
	if h.Send("tv", "u1", Command{Type: "play"}) {
		t.Fatal("sent to a player that stopped polling")
	}
}

// Status reports can overtake each other on the way: a stale "playing" arriving after
// the "stopped" sent later must not bring the episode back.
func TestStaleStatusReportIsIgnored(t *testing.T) {
	h := New()
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	h.Wait(ctx, "tv", "u1", "p1", "TV", "android", nil)
	nowPlaying := func() *NowPlaying { return h.Connected("u1")["tv"].NowPlaying }

	if !h.SetNowPlaying("tv", nil, 2) { // stopped, sent second, arrives first
		t.Fatal("the stop report was refused")
	}
	if h.SetNowPlaying("tv", &NowPlaying{ItemID: "A"}, 1) { // playing A, sent first, arrives late
		t.Fatal("an older report was accepted")
	}
	if nowPlaying() != nil {
		t.Fatalf("stale report brought back %v", nowPlaying())
	}
	if !h.SetNowPlaying("tv", &NowPlaying{ItemID: "B"}, 3) || nowPlaying() == nil || nowPlaying().ItemID != "B" {
		t.Fatal("a newer report was not applied")
	}
	if h.SetNowPlaying("tv", &NowPlaying{ItemID: "B", PositionMs: 5}, 3) {
		t.Fatal("a repeated sequence number was accepted")
	}
	// Older apps send no numbers: always applied.
	if !h.SetNowPlaying("tv", nil, 0) || nowPlaying() != nil {
		t.Fatal("an unnumbered report was not applied")
	}
}

// A command sent while a player was away must not run when it comes back: after going
// stale it re-registers with an empty queue, and a command older than CommandTTL is
// dropped anyway (a short drop-out that never went stale).
func TestQueuedCommandsDoNotSurviveAnAbsence(t *testing.T) {
	clock := time.Now()
	nowFn = func() time.Time { return clock }
	t.Cleanup(func() { nowFn = time.Now })
	h := New()
	poll := func(d time.Duration) (Command, bool) {
		ctx, cancel := context.WithTimeout(context.Background(), d)
		defer cancel()
		c, ok, _ := h.Wait(ctx, "tv", "u1", "p1", "TV", "android", nil)
		return c, ok
	}
	poll(0) // the TV connects

	// It drops off; a phone sends "pause" while it still counts as connected.
	clock = clock.Add(20 * time.Second)
	if !h.Send("tv", "u1", Command{Type: "pause"}) {
		t.Fatal("pause not queued")
	}
	// The TV comes back much later (stale by then): the old pause must not run.
	clock = clock.Add(2 * Stale)
	if c, ok := poll(10 * time.Millisecond); ok {
		t.Fatalf("ran a command from before the absence: %+v", c)
	}

	// A short drop-out that never went stale: queued, then picked up after the TTL.
	if !h.Send("tv", "u1", Command{Type: "seek", Seconds: 600}) {
		t.Fatal("seek not queued")
	}
	clock = clock.Add(CommandTTL + time.Second)
	if c, ok := poll(10 * time.Millisecond); ok {
		t.Fatalf("ran an expired command: %+v", c)
	}

	// A fresh command still arrives.
	if !h.Send("tv", "u1", Command{Type: "toggle"}) {
		t.Fatal("toggle not queued")
	}
	if c, ok := poll(time.Second); !ok || c.Type != "toggle" {
		t.Fatalf("fresh command: %+v %v", c, ok)
	}
}

// A handed-over "play" carries an id that the player can report back, so the sender can
// tell its own request apart from the same item already playing; caps say who can.
func TestHandoffIdRoundTrip(t *testing.T) {
	h := New()
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	h.Wait(ctx, "tv", "u1", "p1", "TV", "android", []string{"handoff"})
	if !h.Send("tv", "u1", Command{Type: "play", ItemID: "A", Handoff: "h1"}) {
		t.Fatal("play not queued")
	}
	wctx, wcancel := context.WithTimeout(context.Background(), time.Second)
	defer wcancel()
	c, ok, _ := h.Wait(wctx, "tv", "u1", "p1", "TV", "android", []string{"handoff"})
	if !ok || c.Handoff != "h1" {
		t.Fatalf("command lost its handoff id: %+v %v", c, ok)
	}
	h.SetNowPlaying("tv", &NowPlaying{ItemID: "A", Handoff: "h1"}, 1)
	p := h.Connected("u1")["tv"]
	if p.NowPlaying == nil || p.NowPlaying.Handoff != "h1" {
		t.Fatalf("handoff id not reported back: %+v", p.NowPlaying)
	}
	if len(p.Caps) != 1 || p.Caps[0] != "handoff" {
		t.Fatalf("caps not kept: %v", p.Caps)
	}
}

// Signing a device out takes it off "Play on" at once: its open poll ends, it is no longer
// listed, and commands to it fail (it used to stay connected until it went stale).
func TestRemoveEndsPollAndCommands(t *testing.T) {
	h := New()
	polled := make(chan bool, 1)
	go func() {
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		_, ok, _ := h.Wait(ctx, "tv", "u1", "p1", "TV", "android", nil)
		polled <- ok
	}()
	for i := 0; len(h.Connected("u1")) == 0; i++ { // wait until it is registered
		if i > 200 {
			t.Fatal("player never registered")
		}
		time.Sleep(5 * time.Millisecond)
	}
	h.Remove("tv")
	select {
	case ok := <-polled:
		if ok {
			t.Fatal("the poll returned a command after sign-out")
		}
	case <-time.After(time.Second):
		t.Fatal("the open poll did not end on sign-out")
	}
	if len(h.Connected("u1")) != 0 || h.Send("tv", "u1", Command{Type: "pause"}) {
		t.Fatal("a signed-out device is still reachable")
	}
}

// A password change signs out every device of the login but the one it was made on.
func TestRemoveUserKeepsOneDevice(t *testing.T) {
	h := New()
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	for _, d := range []string{"tv", "phone", "laptop"} {
		h.Wait(ctx, d, "u1", "p1", d, "x", nil)
	}
	h.Wait(ctx, "other", "u2", "p1", "other", "x", nil)
	h.RemoveUser("u1", "phone")
	if c := h.Connected("u1"); len(c) != 1 || c["phone"].DeviceID != "phone" {
		t.Fatalf("left connected: %v", c)
	}
	if len(h.Connected("u2")) != 1 {
		t.Fatal("another login's device was removed")
	}
}

// A player back after going stale shows no "now playing" from before its absence.
func TestStaleReconnectClearsNowPlaying(t *testing.T) {
	clock := time.Now()
	nowFn = func() time.Time { return clock }
	t.Cleanup(func() { nowFn = time.Now })
	h := New()
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	h.Wait(ctx, "tv", "u1", "p1", "TV", "android", nil)
	h.SetNowPlaying("tv", &NowPlaying{ItemID: "A"}, 1)
	clock = clock.Add(2 * Stale)
	h.Wait(ctx, "tv", "u1", "p1", "TV", "android", nil) // back
	if np := h.Connected("u1")["tv"].NowPlaying; np != nil {
		t.Fatalf("stale state shown after reconnect: %+v", np)
	}
}

// A change of watch state (a finish, a mark, a show taken off Continue Watching) nudges the
// other players polling for the same profile: their poll answers "watchState" and they
// read their lists again. Nudges do not pile up (one waits at most), never fill the
// command queue, and do not reach the device that made the change, another profile or
// another login.
func TestNudgeReachesTheProfilesOtherPlayers(t *testing.T) {
	h := New()
	register := func(device, user, scope string) {
		ctx, cancel := context.WithCancel(context.Background())
		cancel()
		h.Wait(ctx, device, user, scope, device, "x", nil)
	}
	register("tv", "u1", "p1")
	register("phone", "u1", "p1")
	register("kids", "u1", "p2")
	register("other", "u2", "p1")
	for i := 0; i < 20; i++ {
		h.Nudge("u1", "p1", "phone")
	}
	poll := func(device, user, scope string) (Command, bool) {
		ctx, cancel := context.WithTimeout(context.Background(), 30*time.Millisecond)
		defer cancel()
		c, ok, _ := h.Wait(ctx, device, user, scope, device, "x", nil)
		return c, ok
	}
	if c, ok := poll("tv", "u1", "p1"); !ok || c.Type != "watchState" {
		t.Fatalf("the TV's poll: %+v %v, want a watchState nudge", c, ok)
	}
	if _, ok := poll("tv", "u1", "p1"); ok {
		t.Fatal("twenty nudges came as more than one")
	}
	for _, d := range [][3]string{{"phone", "u1", "p1"}, {"kids", "u1", "p2"}, {"other", "u2", "p1"}} {
		if c, ok := poll(d[0], d[1], d[2]); ok {
			t.Fatalf("%s was nudged: %+v", d[0], c)
		}
	}
	// The queue of real commands is untouched.
	for i := 0; i < 8; i++ {
		if !h.Send("tv", "u1", Command{Type: "toggle"}) {
			t.Fatalf("command %d refused after the nudges", i)
		}
	}
	var nilHub *Hub
	nilHub.Nudge("u1", "p1", "") // a server without the hub (tests) nudges nobody
}

// A player whose network changed polls again from its new connection while its old poll
// is still open on the server (the old connection is half-open: the server cannot know
// it is gone). A command must reach the NEW poll: the old one would write it into a dead
// connection and it would be lost, the sender holding a 202. (Found live: a pause sent
// then never arrived; this failed 3 of 3 before.) The old poll ends, saying why.
func TestACommandGoesToThePlayersNewestPoll(t *testing.T) {
	for _, kind := range []string{"command", "nudge"} {
		t.Run(kind, func(t *testing.T) {
			h := New()
			got := make(chan string, 2)
			poll := func(who string, ctx context.Context) {
				c, ok, replaced := h.Wait(ctx, "tv", "u1", "p1", "TV", "android", nil)
				switch {
				case ok:
					got <- who + ":" + c.Type
				case replaced:
					got <- who + ":replaced"
				}
			}
			oldCtx, cancelOld := context.WithTimeout(context.Background(), 2*time.Second)
			defer cancelOld()
			go poll("old", oldCtx) // the poll of the connection that died
			time.Sleep(50 * time.Millisecond)
			newCtx, cancelNew := context.WithTimeout(context.Background(), 2*time.Second)
			defer cancelNew()
			go poll("new", newCtx) // the same device, from its new connection
			time.Sleep(50 * time.Millisecond)
			want := "new:pause"
			if kind == "command" {
				if !h.Send("tv", "u1", Command{Type: "pause"}) {
					t.Fatal("not sent")
				}
			} else {
				h.Nudge("u1", "p1", "phone")
				want = "new:" + WatchState
			}
			seen := map[string]bool{}
			for len(seen) < 2 {
				select {
				case g := <-got:
					seen[g] = true
				case <-time.After(3 * time.Second):
					t.Fatalf("after the %s: %v; want %s, and the old poll ended as replaced", kind, seen, want)
				}
			}
			if !seen[want] || !seen["old:replaced"] {
				t.Fatalf("the %s went to %v: the old poll's connection is dead, so the player never gets it", kind, seen)
			}
		})
	}
}

// What was queued for a device between two of its polls (none waiting) is not lost when
// the next poll comes: it moves to it, in order.
func TestCommandsQueuedBetweenPollsReachTheNextOne(t *testing.T) {
	h := New()
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	h.Wait(ctx, "tv", "u1", "p1", "TV", "android", nil) // polled once; its answer is on its way
	for _, c := range []string{"pause", "seekBy", "resume"} {
		if !h.Send("tv", "u1", Command{Type: c}) {
			t.Fatalf("%s not queued", c)
		}
	}
	h.Nudge("u1", "p1", "phone")
	var got []string
	for i := 0; i < 4; i++ {
		wctx, wcancel := context.WithTimeout(context.Background(), time.Second)
		c, ok, _ := h.Wait(wctx, "tv", "u1", "p1", "TV", "android", nil)
		wcancel()
		if !ok {
			t.Fatalf("poll %d got nothing; so far %v", i, got)
		}
		got = append(got, c.Type)
	}
	// (The nudge waits apart from the commands: it may come between them.)
	var commands []string
	nudges := 0
	for _, c := range got {
		if c == WatchState {
			nudges++
		} else {
			commands = append(commands, c)
		}
	}
	if strings.Join(commands, ",") != "pause,seekBy,resume" || nudges != 1 {
		t.Errorf("the next polls got %v: the commands in order, and the nudge once", got)
	}
}

// Players that stopped polling are forgotten on a timer: they were forgotten only when
// somebody opened "Play on" (List), and four thousand players that had polled once were
// still kept after a long run (7.7 MB of a 26 MB heap). One that keeps polling stays.
func TestPlayersThatStoppedPollingAreForgotten(t *testing.T) {
	clock := time.Now()
	var mu sync.Mutex
	nowFn = func() time.Time { mu.Lock(); defer mu.Unlock(); return clock }
	t.Cleanup(func() { nowFn = time.Now })
	h := New()
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	for i := 0; i < 1000; i++ {
		h.Wait(ctx, "dev"+strconv.Itoa(i), "u1", "p1", "Player", "x", nil)
	}
	mu.Lock()
	clock = clock.Add(Stale + time.Second)
	mu.Unlock()
	h.Wait(ctx, "tv", "u1", "p1", "TV", "x", nil) // still polling
	tidy, stop := context.WithCancel(context.Background())
	tidied := make(chan struct{})
	go func() { h.Tidy(tidy, 5*time.Millisecond); close(tidied) }()
	// Stopped and waited for before the test ends: the cleanup above puts nowFn back,
	// and a Prune still running read it at the same moment (a data race CI caught).
	defer func() { stop(); <-tidied }()
	for i := 0; ; i++ {
		h.mu.Lock()
		n := len(h.players)
		h.mu.Unlock()
		if n == 1 {
			break
		}
		if i > 400 {
			t.Fatalf("%d players kept a while after 1000 of them stopped polling", n)
		}
		time.Sleep(5 * time.Millisecond)
	}
	if _, ok := h.Connected("u1")["tv"]; !ok {
		t.Error("the player that kept polling was forgotten")
	}
}

// What a player says of itself is shown to the login's other devices, and is kept to a
// length (never cut inside a character): a poll's name of 120 KB came back whole in
// another device's list.
func TestWhatAPlayerSaysOfItselfIsKeptShort(t *testing.T) {
	h := New()
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	long := strings.Repeat("é", 100<<10)
	h.Wait(ctx, "tv", "u1", "p1", long, long, nil)
	h.SetNowPlaying("tv", &NowPlaying{ItemID: "x", Title: long, Handoff: long, HandoffError: long}, 1)
	p := h.List("u1", "phone")[0]
	for what, got := range map[string]struct {
		s   string
		max int
	}{"name": {p.Name, MaxName}, "client": {p.Client, MaxClient}, "title": {p.NowPlaying.Title, MaxTitle},
		"handoff": {p.NowPlaying.Handoff, MaxHandoff}, "handoff error": {p.NowPlaying.HandoffError, MaxTitle}} {
		if n := utf8.RuneCountInString(got.s); n != got.max || !utf8.ValidString(got.s) {
			t.Errorf("the %s is kept as %d characters (valid: %v), want %d", what, n, utf8.ValidString(got.s), got.max)
		}
	}
	h.Wait(ctx, "tv", "u1", "p1", "TV", "x", nil)
	if !h.Send("tv", "u1", Command{Type: "pause", From: long}) {
		t.Fatal("not sent")
	}
	wctx, wcancel := context.WithTimeout(context.Background(), time.Second)
	defer wcancel()
	if c, ok, _ := h.Wait(wctx, "tv", "u1", "p1", "TV", "x", nil); !ok || utf8.RuneCountInString(c.From) != MaxName {
		t.Errorf("a command's sender reached the player as %d characters", utf8.RuneCountInString(c.From))
	}
}
