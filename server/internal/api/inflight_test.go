package api

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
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
	shortWaits(t)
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
	shortWaits(t)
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

// The limit is on the account as well as on each of its devices. By device alone it was
// no limit for somebody with a password: every sign-in is a new device, and each had a
// full allowance of its own. An account's devices together have a few devices' worth
// (a household's TV, phones and browsers at once), and no more however many they are.
func TestOneAccountCannotHoldRequestsOnManyDevices(t *testing.T) {
	oldDevice, oldAccount := maxUnderWay, maxUnderWayAccount
	maxUnderWay, maxUnderWayAccount = 3, 5
	t.Cleanup(func() { maxUnderWay, maxUnderWayAccount = oldDevice, oldAccount })
	shortWaits(t)
	u := newUnderWay()
	release := make(chan struct{})
	entered := make(chan struct{}, 32)
	h := u.middleware(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		entered <- struct{}{}
		<-release
		w.WriteHeader(http.StatusNoContent)
	}))
	as := func(p *model.Principal) *http.Request {
		r := httptest.NewRequest(http.MethodGet, "/v1/stream/x", nil)
		return r.WithContext(auth.WithPrincipal(r.Context(), p))
	}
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
			t.Fatal("a request within the limits was not let in")
		}
	}
	device := func(n int) *model.Principal {
		return &model.Principal{UserID: "alice", DeviceID: "alice-device-" + string(rune('a'+n))}
	}
	// Five sign-ins of one account, one request each: the account's allowance.
	for i := 0; i < 5; i++ {
		hold(device(i))
	}
	if n := u.held("user|alice"); n != 5 {
		t.Fatalf("the account holds %d, want 5", n)
	}
	// A sixth sign-in has nothing under way of its own, and is refused all the same; so
	// is a device that already has one, and the account's cookie and media token.
	for name, p := range map[string]*model.Principal{
		"a new sign-in":         device(7),
		"a device that has one": device(0),
		"its media token":       {UserID: "alice", MediaSource: "src1", MediaDevice: "alice-device-z"},
		"its cookie":            {UserID: "alice", MediaDevice: "alice-device-y", MediaCookie: true},
	} {
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, as(p))
		if rec.Code != http.StatusTooManyRequests {
			t.Errorf("%s of an account with everything under way: %d, want 429", name, rec.Code)
		}
	}
	// Another account is not touched by it, up to its own device's limit.
	bob := &model.Principal{UserID: "bob", DeviceID: "bob-tv"}
	for i := 0; i < 3; i++ {
		hold(bob)
	}
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, as(bob))
	if rec.Code != http.StatusTooManyRequests {
		t.Errorf("a device's own limit under the account's: %d", rec.Code)
	}
	close(release)
	wg.Wait()
	if len(u.n) != 0 {
		t.Fatalf("still counted after everything ended: %v", u.n)
	}
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, as(device(7)))
	if rec.Code != http.StatusNoContent {
		t.Fatalf("after they ended: %d", rec.Code)
	}
}

// The fence around ffmpeg is reported to the admin, not only written in a log.
func TestTheFenceIsReportedToTheAdmin(t *testing.T) {
	w := newAuthWorld(t)
	rec := w.do(http.MethodGet, "/v1/settings/transcoding", bearer(w.adminTok))
	var got struct {
		Fence *struct {
			Policy         string   `json:"policy"`
			Up             bool     `json:"up"`
			Syscalls       bool     `json:"syscalls"`
			BlocksHardware []string `json:"blocksHardware"`
		} `json:"fence"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &got); err != nil || rec.Code != 200 || got.Fence == nil {
		t.Fatalf("%d %s", rec.Code, rec.Body.String())
	}
	// No fence was put up in this test: it must say so, never "up".
	if got.Fence.Up || got.Fence.Policy == "" || got.Fence.BlocksHardware == nil {
		t.Errorf("the fence as reported: %+v", *got.Fence)
	}
	if rec := w.do(http.MethodGet, "/v1/settings/transcoding", bearer(w.aliceTok)); rec.Code != 403 {
		t.Errorf("somebody who is no admin: %d", rec.Code)
	}
}

// shortWaits: a request at the limit is refused after a moment, not after seconds.
func shortWaits(t *testing.T) {
	old := underWayWait
	underWayWait = 20 * time.Millisecond
	t.Cleanup(func() { underWayWait = old })
}

// A request that finds its caller at the limit waits a moment for one of the caller's
// others to end, and is refused only when none does. Refused at once, a page that asked
// for more pictures than the limit at the same time (over HTTP/2) lost all of them past
// the limit, though each before it was a few milliseconds' work.
func TestARequestAtTheLimitWaitsForOneToEnd(t *testing.T) {
	oldMax, oldWait, oldWaiting := maxUnderWay, underWayWait, maxWaitingUnderWay
	maxUnderWay, underWayWait, maxWaitingUnderWay = 2, 5*time.Second, 2
	t.Cleanup(func() { maxUnderWay, underWayWait, maxWaitingUnderWay = oldMax, oldWait, oldWaiting })
	u := newUnderWay()
	release := make(chan struct{}, 16)
	entered := make(chan struct{}, 16)
	h := u.middleware(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		entered <- struct{}{}
		<-release
		w.WriteHeader(http.StatusNoContent)
	}))
	phone := &model.Principal{UserID: "alice", DeviceID: "alice-phone"}
	ask := func(ctx context.Context) chan int {
		done := make(chan int, 1)
		go func() {
			r := httptest.NewRequest(http.MethodGet, "/v1/music/art/x", nil)
			rec := httptest.NewRecorder()
			h.ServeHTTP(rec, r.WithContext(auth.WithPrincipal(ctx, phone)))
			done <- rec.Code
		}()
		return done
	}
	waiters := func(n int) {
		t.Helper()
		for i := 0; i < 500; i++ {
			u.mu.Lock()
			got := u.waiting["device|alice-phone"]
			u.mu.Unlock()
			if got == n {
				return
			}
			time.Sleep(2 * time.Millisecond)
		}
		t.Fatalf("not %d waiting", n)
	}
	first, second := ask(context.Background()), ask(context.Background())
	<-entered
	<-entered
	// Two more wait; a third past them is refused at once (only so many wait).
	third, fourth := ask(context.Background()), ask(context.Background())
	waiters(2)
	began := time.Now()
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/v1/music/art/x", nil).WithContext(auth.WithPrincipal(context.Background(), phone)))
	if rec.Code != http.StatusTooManyRequests || time.Since(began) > time.Second {
		t.Fatalf("a request past those that may wait: %d after %v, want 429 at once", rec.Code, time.Since(began))
	}
	// (By name: this is one of four answers that are 429.)
	if !strings.Contains(rec.Body.String(), `"code":"too_many_at_once"`) || rec.Header().Get("Retry-After") == "" {
		t.Errorf("the refusal: %s (Retry-After %q)", rec.Body.String(), rec.Header().Get("Retry-After"))
	}
	// One of the first two ends: one of the waiting is let in (at once, not when its
	// wait is over), the other waits on.
	release <- struct{}{}
	select {
	case <-entered:
	case <-time.After(time.Second):
		t.Fatal("room was made and nobody waiting was let in")
	}
	waiters(1)
	// The rest end; everybody was answered, and nobody is counted any more.
	for i := 0; i < 3; i++ {
		release <- struct{}{}
	}
	for i, done := range []chan int{first, second, third, fourth} {
		select {
		case code := <-done:
			if code != http.StatusNoContent {
				t.Errorf("request %d: %d, want 204", i+1, code)
			}
		case <-time.After(5 * time.Second):
			t.Fatalf("request %d was never answered", i+1)
		}
	}
	if len(u.n) != 0 || len(u.waiting) != 0 {
		t.Errorf("after they ended: under way %v, waiting %v", u.n, u.waiting)
	}

	// One that waits and whose asker leaves is let go at once.
	for len(entered) > 0 {
		<-entered // (the last of the four above said it was in, and nobody was listening)
	}
	a, b := ask(context.Background()), ask(context.Background())
	<-entered
	<-entered
	ctx, leave := context.WithCancel(context.Background())
	gone := ask(ctx)
	waiters(1)
	leave()
	select {
	case <-gone:
	case <-time.After(2 * time.Second):
		t.Fatal("a waiting request whose asker left went on waiting")
	}
	// And one nobody makes room for is refused when its wait is over.
	underWayWait = 30 * time.Millisecond
	began = time.Now()
	if code := <-ask(context.Background()); code != http.StatusTooManyRequests || time.Since(began) < 25*time.Millisecond {
		t.Errorf("a request nobody made room for: %d after %v, want 429 after its wait", code, time.Since(began))
	}
	release <- struct{}{}
	release <- struct{}{}
	<-a
	<-b
}
