package metadata

import (
	"context"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"
)

// A server that keeps answering 429 gets maxRateRetries more tries, each after its
// Retry-After, then the 429 comes back as an error (never as an empty answer).
func TestGetJSONRateLimitedGivesUp(t *testing.T) {
	var n int
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		n++
		w.Header().Set("Retry-After", "1")
		w.WriteHeader(http.StatusTooManyRequests)
	}))
	defer srv.Close()
	lim := newLimiter(10, time.Second)
	start := time.Now()
	err := getJSON(context.Background(), srv.Client(), lim, http.MethodGet, srv.URL, nil, nil, nil)
	if !isRateLimited(err) {
		t.Fatalf("err = %v, want a 429 error", err)
	}
	if n != 1+maxRateRetries {
		t.Errorf("calls = %d, want %d", n, 1+maxRateRetries)
	}
	if el := time.Since(start); el < time.Duration(maxRateRetries)*900*time.Millisecond {
		t.Errorf("retried after %s, Retry-After not honoured", el)
	}
}

// A pause (after a 429) holds back every caller sharing the limiter.
func TestLimiterPauseHoldsEveryone(t *testing.T) {
	lim := newLimiter(5, time.Second)
	lim.Pause(300 * time.Millisecond)
	start := time.Now()
	if err := lim.Wait(context.Background()); err != nil {
		t.Fatal(err)
	}
	if el := time.Since(start); el < 250*time.Millisecond {
		t.Errorf("Wait returned after %s during a pause", el)
	}
}

func TestRetryAfter(t *testing.T) {
	for in, want := range map[string]time.Duration{"": 5 * time.Second, "0": time.Second, "30": 30 * time.Second, "600": maxRetryAfter, "junk": 5 * time.Second} {
		if got := retryAfter(in); got != want {
			t.Errorf("retryAfter(%q) = %s, want %s", in, got, want)
		}
	}
}

// AniList's limiter is shared by every client and stays under the degraded 30/min.
func TestAniListLimiterShared(t *testing.T) {
	a, b := NewAniList(), NewAniList()
	if a.lim != b.lim || a.lim != anilistLimiter {
		t.Fatal("AniList clients must share one limiter")
	}
	if perMin := anilistLimiter.rate * 60; perMin > 30 {
		t.Errorf("AniList rate %.0f/min, want <= 30", perMin)
	}
}

// A call a page waits for is never queued behind Background work: Discover's title pages
// once waited 10-35 s while a few hundred cast lookups took every TMDB token.
func TestPagesGoBeforeBackgroundWork(t *testing.T) {
	lim := NewTMDB("k").lim
	ctx, cancel := context.WithCancel(Background(context.Background()))
	defer cancel()
	for i := 0; i < 200; i++ {
		go func() { _ = lim.Wait(ctx) }()
	}
	time.Sleep(300 * time.Millisecond) // the background calls have taken what they may
	for i := 0; i < 5; i++ {
		start := time.Now()
		if err := lim.Wait(context.Background()); err != nil {
			t.Fatal(err)
		}
		if el := time.Since(start); el > 60*time.Millisecond {
			t.Fatalf("a page's call %d waited %s behind background work", i, el)
		}
	}
}

// Background work still goes, at its own pace, when nobody else is asking.
func TestBackgroundWorkStillGoes(t *testing.T) {
	lim := newLimiter(10, time.Second).withBehind(20, time.Second, 4)
	ctx := Background(context.Background())
	start := time.Now()
	for i := 0; i < 12; i++ {
		if err := lim.Wait(ctx); err != nil {
			t.Fatal(err)
		}
	}
	// 6 above the reserve at once, then 6 more as the bucket refills at 10 a second.
	if el := time.Since(start); el > 1500*time.Millisecond {
		t.Errorf("12 background calls took %s", el)
	}
}

// TMDB's own limit is about 40 a second: a title page's dozen calls (and a front page's
// rows) go through at once, and a burst of 60 within about 2 s (it was 35, then 3.5 a second).
func TestTMDBKeepsUpWithAPage(t *testing.T) {
	lim := NewTMDB("k").lim
	start := time.Now()
	for i := 0; i < 60; i++ {
		if err := lim.Wait(context.Background()); err != nil {
			t.Fatal(err)
		}
	}
	if el := time.Since(start); el > 3*time.Second {
		t.Errorf("60 TMDB calls waited %s", el)
	}
	if perSecond := lim.rate; perSecond > 25 {
		t.Errorf("TMDB rate %.0f/s: keep well under its ~40/s", perSecond)
	}
}

// AniList's rate follows the limit it states on every answer: 90 a minute when it is
// well, 30 while it is degraded; never more than that in a minute, burst included.
func TestAniListFollowsTheLimitItStates(t *testing.T) {
	limit := "90"
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("X-RateLimit-Limit", limit)
		w.Write([]byte(`{}`))
	}))
	defer srv.Close()
	lim := newLimiter(3, 6*time.Second).withBehind(1, 6*time.Second, 1)
	lim.followsLimit = true
	ask := func() {
		t.Helper()
		if err := getJSON(context.Background(), srv.Client(), lim, http.MethodGet, srv.URL, nil, nil, nil); err != nil {
			t.Fatal(err)
		}
	}
	ask()
	if perMin := lim.rate*60 + lim.burst; perMin < 85 || perMin > 90 {
		t.Errorf("at a stated 90: %.1f a minute with the burst", perMin)
	}
	if bg := lim.behind.rate * 60; bg > 30 {
		t.Errorf("background work may take %.0f of the 90", bg)
	}
	limit = "30"
	ask()
	if perMin := lim.rate*60 + lim.burst; perMin > 30 {
		t.Errorf("at a stated 30: %.1f a minute with the burst", perMin)
	}
	// A server that states nothing leaves the rate alone; so does a limiter not told to follow.
	limit = ""
	before := lim.rate
	ask()
	if lim.rate != before {
		t.Errorf("rate moved with no stated limit")
	}
	tmdb := NewTMDB("k").lim
	r := tmdb.rate
	tmdb.follow(http.Header{"X-Ratelimit-Limit": {"10"}})
	if tmdb.rate != r {
		t.Error("TMDB's limiter followed a header it was not told to")
	}
}
