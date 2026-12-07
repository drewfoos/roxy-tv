package api

import (
	"net/http"
	"net/http/httptest"
	"sync"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/model"
)

// One caller holds at most maxUnderWay requests at a time: the next is refused until
// one of them ends. Media is outside the rate limit, so without this a signed-in client
// could open requests without end and leave each one waiting. A media token's requests
// and the media cookie's count with the device they belong to; another caller is not
// touched by it.
func TestOneCallerCannotHoldRequestsWithoutEnd(t *testing.T) {
	old := maxUnderWay
	maxUnderWay = 3
	t.Cleanup(func() { maxUnderWay = old })
	u := newUnderWay()
	release := make(chan struct{})
	entered := make(chan struct{}, 16)
	h := u.middleware(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		entered <- struct{}{}
		<-release
		w.WriteHeader(http.StatusNoContent)
	}))
	as := func(p *model.Principal) *http.Request {
		r := httptest.NewRequest(http.MethodGet, "/v1/stream/x", nil)
		return r.WithContext(auth.WithPrincipal(r.Context(), p))
	}
	phone := &model.Principal{UserID: "alice", DeviceID: "alice-phone"}
	var wg sync.WaitGroup
	hold := func(p *model.Principal) {
		wg.Add(1)
		go func() {
			defer wg.Done()
			h.ServeHTTP(httptest.NewRecorder(), as(p))
		}()
		select {
		case <-entered:
		case <-time.After(5 * time.Second):
			t.Fatal("a request within the limit was not let in")
		}
	}
	for i := 0; i < 3; i++ {
		hold(phone)
	}
	if n := u.held("device|alice-phone"); n != 3 {
		t.Fatalf("held: %d, want 3", n)
	}
	// The fourth, in each of the ways that device's requests come.
	for name, p := range map[string]*model.Principal{
		"its token":       phone,
		"its media token": {UserID: "alice", MediaSource: "src1", MediaDevice: "alice-phone"},
		"its cookie":      {UserID: "alice", MediaDevice: "alice-phone", MediaCookie: true},
	} {
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, as(p))
		if rec.Code != http.StatusTooManyRequests || rec.Header().Get("Retry-After") == "" {
			t.Errorf("a fourth request by %s: %d (Retry-After %q), want 429", name, rec.Code, rec.Header().Get("Retry-After"))
		}
	}
	// Somebody else is let in, as is alice's other device.
	hold(&model.Principal{UserID: "bob", DeviceID: "bob-tv"})
	hold(&model.Principal{UserID: "alice", DeviceID: "alice-tv"})
	close(release)
	wg.Wait()
	if n := u.held("device|alice-phone"); n != 0 {
		t.Fatalf("after they ended: %d still counted", n)
	}
	if len(u.n) != 0 {
		t.Fatalf("callers with nothing under way are still remembered: %v", u.n)
	}
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, as(phone))
	if rec.Code != http.StatusNoContent {
		t.Fatalf("after they ended the next request: %d", rec.Code)
	}
}

// It counts every signed-in request of the router, and none that needs no sign-in.
func TestTheRouterCountsSignedInRequests(t *testing.T) {
	w := newAuthWorld(t)
	old := maxUnderWay
	maxUnderWay = 0
	t.Cleanup(func() { maxUnderWay = old })
	for _, p := range []string{"/v1/auth/me", "/v1/items", "/v1/stream/src1", "/v1/items/item1/images/poster"} {
		if rec := w.do(http.MethodGet, p, bearer(w.aliceTok)); rec.Code != http.StatusTooManyRequests {
			t.Errorf("GET %s with nothing allowed under way: %d, want 429", p, rec.Code)
		}
	}
	for _, p := range []string{"/healthz", "/v1/system/info"} {
		if rec := w.do(http.MethodGet, p, nil); rec.Code != 200 {
			t.Errorf("GET %s (no sign-in): %d", p, rec.Code)
		}
	}
	// Somebody not signed in is told so, and is not counted.
	if rec := w.do(http.MethodGet, "/v1/items", nil); rec.Code != 401 {
		t.Errorf("not signed in: %d, want 401", rec.Code)
	}
}
