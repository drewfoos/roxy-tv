package api

import (
	"context"
	"fmt"
	"io"
	"math/rand"
	"net/http"
	"os"
	"strconv"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

// randomTest is a seed and a number of steps for a test that plays at random: another seed
// each run, printed with the steps when it fails, and the same again with ROXY_RANDOM_SEED.
// ROXY_RANDOM_STEPS makes it longer.
func randomTest(t *testing.T, steps int) (*rand.Rand, int) {
	t.Helper()
	seed := time.Now().UnixNano() % 1_000_000
	if v := os.Getenv("ROXY_RANDOM_SEED"); v != "" {
		n, err := strconv.ParseInt(v, 10, 64)
		if err != nil {
			t.Fatal(err)
		}
		seed = n
	}
	if v := os.Getenv("ROXY_RANDOM_STEPS"); v != "" {
		n, err := strconv.Atoi(v)
		if err != nil {
			t.Fatal(err)
		}
		steps = n
	}
	t.Logf("ROXY_RANDOM_SEED=%d ROXY_RANDOM_STEPS=%d", seed, steps)
	return rand.New(rand.NewSource(seed)), steps
}

// randomPlayer is one device's player: at most one stream it wants.
type randomPlayer struct {
	device string
	now    *randomStream // nil: nothing plays
}

// randomStream is one stream a player asked for, read a little at a time, as a player whose
// buffer is full reads.
type randomStream struct {
	source string
	leave  context.CancelFunc
	status atomic.Int64 // the answer, 0 while there is none
	read   atomic.Int64 // bytes of it
	ended  atomic.Bool  // it ended, and nobody had left it
	paused atomic.Bool
}

// ask begins a stream and leaves the one before it: closed first (below 0), or a moment
// after the server has heard of the new one. (Two requests under way at once may come in
// the other order: the server cannot tell which the player wants, and no player asks for
// a third before the server has the second.)
func (p *randomPlayer) ask(w *pipeWorld, source, path string, leaveAfter time.Duration) {
	old := p.now
	before := w.newest(p.device)
	ctx, cancel := context.WithCancel(context.Background())
	p.now = &randomStream{source: source, leave: cancel}
	if old != nil && leaveAfter < 0 {
		old.leave()
	}
	req, _ := http.NewRequestWithContext(ctx, "GET", w.srv.URL+path, nil)
	req.Header.Set("X-Test-Device", p.device)
	go p.now.play(req)
	for deadline := time.Now().Add(5 * time.Second); w.newest(p.device) == before && p.now.status.Load() == 0 && time.Now().Before(deadline); {
		time.Sleep(200 * time.Microsecond)
	}
	if old != nil && leaveAfter >= 0 {
		time.AfterFunc(leaveAfter, old.leave)
	}
}

// newest is the device's conversion the server heard of last.
func (w *pipeWorld) newest(device string) *runningConversion {
	w.s.conv.mu.Lock()
	defer w.s.conv.mu.Unlock()
	if list := w.s.conv.running["transcode|device|"+device]; len(list) > 0 {
		return list[len(list)-1]
	}
	return nil
}

func (p *randomPlayer) stop() {
	if p.now != nil {
		p.now.leave()
		p.now = nil
	}
}

// playersClient never sends a request again by itself, as Go's does when a kept connection
// ends unanswered (which a stream another took the place of does).
var playersClient = &http.Client{Transport: &http.Transport{DisableKeepAlives: true}}

func (s *randomStream) play(req *http.Request) {
	resp, err := playersClient.Do(req)
	if err != nil {
		return // left before it was answered
	}
	defer resp.Body.Close()
	s.status.Store(int64(resp.StatusCode))
	for {
		if s.paused.Load() {
			time.Sleep(time.Millisecond)
			continue
		}
		n, err := io.CopyN(io.Discard, resp.Body, 256<<10)
		s.read.Add(n)
		if err != nil {
			s.ended.Store(req.Context().Err() == nil)
			return
		}
		time.Sleep(2 * time.Millisecond)
	}
}

// Players on several devices that start, seek, change quality once or three times in a
// moment, go on to another film, pause and leave, in an order nobody thought of. After every
// step, once it has settled: nobody who holds a place is refused a change of his own
// stream; a stream nobody left goes on; and the server runs one ffmpeg for each stream that
// is wanted, holds a place for each, and none for any other.
func TestConversionsUnderPlayersThatDoAsTheyLike(t *testing.T) {
	rnd, steps := randomTest(t, 60)
	w := newPipeWorld(t)
	w.s.conv.starts = newRateLimiter(1e6, 1e6) // the rule for loops is tested by itself
	var players []*randomPlayer
	for i := range 6 {
		players = append(players, &randomPlayer{device: "device" + strconv.Itoa(i)})
	}
	t.Cleanup(func() {
		for _, p := range players {
			p.stop()
		}
	})
	sources := []string{"src", "wide", "dv5"}
	ask := func(p *randomPlayer, source string, leave time.Duration) {
		p.ask(w, source, fmt.Sprintf("/v1/sources/%s/transcode?height=%d&bitrate=1500&start=%d", source, []int{120, 480, 720, 1080}[rnd.Intn(4)], rnd.Intn(600)), leave)
	}
	var log []string
	fail := func(format string, args ...any) {
		t.Helper()
		t.Fatalf(format+"\nthe steps:\n  %s", append(args, strings.Join(log, "\n  "))...)
	}
	for range steps {
		p := players[rnd.Intn(len(players))]
		held := 0
		for _, o := range players {
			if o.now != nil {
				held++
			}
		}
		had := p.now != nil
		leave := time.Duration(rnd.Intn(30)-5) * time.Millisecond // before the next, or up to 25 ms after it was asked for
		switch what := rnd.Intn(10); {
		case !had:
			log = append(log, p.device+" starts")
			ask(p, sources[rnd.Intn(3)], 0)
		case what < 3:
			log = append(log, fmt.Sprintf("%s seeks or changes quality, leaves the old one after %s", p.device, leave))
			ask(p, p.now.source, leave)
		case what < 6:
			gaps := []int{rnd.Intn(40), rnd.Intn(40)}
			log = append(log, fmt.Sprintf("%s changes quality three times, %v ms apart, leaves each after %s", p.device, gaps, leave))
			for _, gap := range gaps {
				ask(p, p.now.source, leave)
				time.Sleep(time.Duration(gap) * time.Millisecond)
			}
			ask(p, p.now.source, leave)
		case what < 7:
			log = append(log, fmt.Sprintf("%s goes on to another film, leaves the old one after %s", p.device, leave))
			ask(p, sources[rnd.Intn(3)], leave)
		case what < 8:
			log = append(log, p.device+" pauses or plays on")
			p.now.paused.Store(!p.now.paused.Load())
		default:
			log = append(log, p.device+" leaves")
			p.stop()
		}
		if p.now != nil {
			deadline := time.Now().Add(6 * time.Second)
			for p.now.status.Load() == 0 && time.Now().Before(deadline) {
				time.Sleep(time.Millisecond)
			}
			switch st := p.now.status.Load(); {
			case st == 200:
			case st == 503 && !had && held >= cap(transcodeSlots):
				p.stop() // the server is full, and was told so
				log[len(log)-1] += ": refused, the server is full"
			default:
				fail("%s was answered %d (it held a place: %v, taken: %d of %d)", p.device, st, had, held, cap(transcodeSlots))
			}
		}
		wanted := 0
		for _, o := range players {
			if o.now != nil {
				wanted++
			}
		}
		settled := func() bool {
			registered := 0
			for _, o := range players {
				registered += w.s.conv.count("transcode", "device|"+o.device)
			}
			return len(w.running()) == wanted && len(transcodeSlots) == wanted && registered == wanted
		}
		for deadline := time.Now().Add(5 * time.Second); !settled(); time.Sleep(2 * time.Millisecond) {
			if time.Now().After(deadline) {
				fail("%d streams are wanted; %d ffmpegs run and %d places are taken", wanted, len(w.running()), len(transcodeSlots))
			}
		}
		// What is wanted goes on.
		for _, o := range players {
			if o.now == nil || o.now.paused.Load() {
				continue
			}
			before := o.now.read.Load()
			for deadline := time.Now().Add(5 * time.Second); o.now.read.Load() == before; time.Sleep(time.Millisecond) {
				if o.now.ended.Load() || time.Now().After(deadline) {
					fail("%s's stream stands still (ended: %v)", o.device, o.now.ended.Load())
				}
			}
		}
	}
}
