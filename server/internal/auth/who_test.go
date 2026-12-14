package auth

import (
	"context"
	"errors"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

// An answer is used only at the store's count it was read at, and only for a few
// seconds; what is remembered is bounded.
func TestWhatIsRememberedAndForHowLong(t *testing.T) {
	w := newWho()
	clock := time.Now()
	w.now = func() time.Time { return clock }
	w.put("k", 7, known{scope: "p1"})
	if k, ok := w.get("k", 7); !ok || k.scope != "p1" {
		t.Fatalf("just remembered: %v %+v", ok, k)
	}
	if _, ok := w.get("k", 8); ok {
		t.Fatal("an answer read before something changed was used after it")
	}
	if _, ok := w.get("k", 7); ok {
		t.Fatal("an answer found out of date was kept")
	}
	w.put("k", 7, known{scope: "p1"})
	clock = clock.Add(whoKept - time.Millisecond)
	if _, ok := w.get("k", 7); !ok {
		t.Fatal("forgotten before its time")
	}
	clock = clock.Add(time.Millisecond)
	if _, ok := w.get("k", 7); ok {
		t.Fatalf("still used after %v", whoKept)
	}
	if _, ok := w.get("nobody", 7); ok {
		t.Fatal("an answer for a key never remembered")
	}
	for i := 0; i < whoMax+10; i++ {
		w.put(string(rune('a'+i%26))+time.Duration(i).String(), 7, known{})
	}
	if n := len(w.known); n > whoMax {
		t.Fatalf("%d answers remembered, the bound is %d", n, whoMax)
	}
}

// "Last seen" is written when a device is first seen, then once a minute at most, and at
// once when it comes from a new address; a write that failed is tried again.
func TestWhenLastSeenIsWritten(t *testing.T) {
	w := newWho()
	clock := time.Now()
	w.now = func() time.Time { return clock }
	if !w.seenDue("d1", "192.0.2.1") {
		t.Fatal("a device seen for the first time is not written")
	}
	if w.seenDue("d1", "192.0.2.1") {
		t.Fatal("written again at the next request")
	}
	if w.seenDue("d1", "") {
		t.Fatal("written again for a request with no address")
	}
	if !w.seenDue("d2", "192.0.2.1") {
		t.Fatal("another device is not written because the first was")
	}
	if !w.seenDue("d1", "192.0.2.99") {
		t.Fatal("a new address is not written at once")
	}
	if w.seenDue("d1", "192.0.2.99") {
		t.Fatal("the new address is written twice")
	}
	clock = clock.Add(seenEvery - time.Second)
	if w.seenDue("d1", "192.0.2.99") {
		t.Fatal("written before a minute passed")
	}
	clock = clock.Add(time.Second)
	if !w.seenDue("d1", "192.0.2.99") {
		t.Fatal("not written after a minute")
	}
	w.seenFailed("d1")
	if !w.seenDue("d1", "192.0.2.99") {
		t.Fatal("a write that failed is not tried again")
	}
}

// Through the service: a token asked about twice costs the database nothing the second
// time, the device's last-seen time is in the database from the first, and a request a
// minute later moves it.
func TestATokenIsRememberedAndTheDeviceStillSeen(t *testing.T) {
	s, st, u, d, tok := credFixture(t)
	ctx := context.Background()
	clock := time.Now()
	s.who.now = func() time.Time { return clock }

	p, err := s.ResolveFrom(ctx, tok, "192.0.2.1")
	if err != nil || p == nil || p.UserID != u.ID || p.DeviceID != d.ID {
		t.Fatalf("the first look: %+v %v", p, err)
	}
	seen := func() (time.Time, string) {
		t.Helper()
		got, err := st.GetDevice(ctx, d.ID)
		if err != nil || got == nil {
			t.Fatalf("the device: %v %v", got, err)
		}
		return got.LastSeen, got.LastIP
	}
	first, ip := seen()
	if first.IsZero() || ip != "192.0.2.1" {
		t.Fatalf("after the first request the device was last seen %v from %q", first, ip)
	}

	before := st.Statements()
	again, err := s.ResolveFrom(ctx, tok, "192.0.2.1")
	if err != nil || again == nil || again.UserID != u.ID || again.DeviceID != d.ID || again.IsAdmin != p.IsAdmin || again.Token != tok {
		t.Fatalf("the second look: %+v %v", again, err)
	}
	if n := st.Statements() - before; n != 0 {
		t.Fatalf("the second look cost %d statements, want none", n)
	}
	// Each request has a user of its own: what one handler does to it is not another's.
	again.User.Name = "changed by a handler"
	if third, _ := s.ResolveFrom(ctx, tok, "192.0.2.1"); third == nil || third.User.Name != u.Name {
		t.Fatalf("a request was handed the user another request changed: %+v", third)
	}

	// From a new address: written at once.
	time.Sleep(5 * time.Millisecond)
	if _, err := s.ResolveFrom(ctx, tok, "192.0.2.77"); err != nil {
		t.Fatal(err)
	}
	if at, ip := seen(); ip != "192.0.2.77" || !at.After(first) {
		t.Fatalf("after a request from a new address: last seen %v (was %v) from %q", at, first, ip)
	}
	// A minute on: written again, whatever is remembered.
	moved, _ := seen()
	clock = clock.Add(seenEvery + time.Second)
	time.Sleep(5 * time.Millisecond)
	if _, err := s.ResolveFrom(ctx, tok, "192.0.2.77"); err != nil {
		t.Fatal(err)
	}
	if at, _ := seen(); !at.After(moved) {
		t.Fatalf("a minute later the device's last-seen time did not move (%v)", at)
	}

	// After the time limit the database is asked again (and answers the same).
	clock = clock.Add(whoKept)
	before = st.Statements()
	if p, err := s.ResolveFrom(ctx, tok, "192.0.2.77"); err != nil || p == nil {
		t.Fatalf("after the time limit: %+v %v", p, err)
	}
	if n := st.Statements() - before; n < 2 {
		t.Fatalf("after the time limit the database was asked %d statements, want the device and its user at least", n)
	}
}

// A token nobody has, and a disabled account's, are not remembered: each look asks.
func TestOnlyAYesIsRemembered(t *testing.T) {
	s, st, u, _, tok := credFixture(t)
	ctx := context.Background()
	for i := 0; i < 2; i++ {
		before := st.Statements()
		if p, err := s.ResolveFrom(ctx, "a-token-nobody-has", "192.0.2.1"); p != nil || err != nil {
			t.Fatalf("a made-up token: %+v %v", p, err)
		}
		if n := st.Statements() - before; n == 0 {
			t.Fatal("a made-up token was answered from memory")
		}
	}
	if len(s.who.known) != 0 {
		t.Fatalf("%d answers remembered for a token nobody has", len(s.who.known))
	}
	u.IsDisabled = true
	if err := st.UpdateUser(ctx, u); err != nil {
		t.Fatal(err)
	}
	for i := 0; i < 2; i++ {
		if p, err := s.ResolveFrom(ctx, tok, "192.0.2.1"); p != nil || err != nil {
			t.Fatalf("a disabled account's token: %+v %v", p, err)
		}
	}
	if len(s.who.known) != 0 {
		t.Fatalf("%d answers remembered for a disabled account", len(s.who.known))
	}
}

// An account disabled WHILE a request's lookup is under way: that request may still be
// answered (it began before), but its answer is not remembered. The store's count is
// read before the lookup, so an answer read across a change belongs to no count that
// will ever be asked for again. (Read after, it would be remembered as good, and the
// disabled account would go on being let in for as long as answers are kept.)
func TestAnAnswerReadAcrossAChangeIsNotRemembered(t *testing.T) {
	s, st, u, _, tok := credFixture(t)
	ctx := context.Background()
	s.who.looked = func() {
		s.who.looked = nil
		u.IsDisabled = true
		if err := st.UpdateUser(ctx, u); err != nil {
			t.Error(err)
		}
	}
	if p, err := s.ResolveFrom(ctx, tok, "192.0.2.1"); err != nil || p == nil {
		t.Fatalf("the request that began before the account was disabled: %+v %v", p, err)
	}
	if p, err := s.ResolveFrom(ctx, tok, "192.0.2.1"); err != nil || p != nil {
		t.Fatalf("the request after the account was disabled was answered %+v (%v)", p, err)
	}
}

// Many requests at once while an account is disabled and enabled again and again: no
// look that STARTS after the disabling returned may be answered "yes", however the
// lookups in flight and what they remember fall. (Run with the race detector.)
func TestNoRememberedYesOutlivesADisablingUnderLoad(t *testing.T) {
	s, st, u, _, tok := credFixture(t)
	ctx := context.Background()
	stop := make(chan struct{})
	done := make(chan struct{})
	const askers = 6
	for g := 0; g < askers; g++ {
		go func() {
			defer func() { done <- struct{}{} }()
			for {
				select {
				case <-stop:
					return
				default:
				}
				if _, err := s.ResolveFrom(ctx, tok, "192.0.2.1"); err != nil {
					t.Error(err)
					return
				}
			}
		}()
	}
	for round := 0; round < 40; round++ {
		u.IsDisabled = true
		if err := st.UpdateUser(ctx, u); err != nil {
			t.Fatal(err)
		}
		for i := 0; i < 5; i++ {
			if p, err := s.ResolveFrom(ctx, tok, "192.0.2.1"); err != nil || p != nil {
				t.Fatalf("round %d: a look after the account was disabled was answered %+v (%v)", round, p, err)
			}
		}
		u.IsDisabled = false
		if err := st.UpdateUser(ctx, u); err != nil {
			t.Fatal(err)
		}
		if p, err := s.ResolveFrom(ctx, tok, "192.0.2.1"); err != nil || p == nil {
			t.Fatalf("round %d: a look after the account was enabled again: %+v (%v)", round, p, err)
		}
	}
	close(stop)
	for g := 0; g < askers; g++ {
		<-done
	}
}

// With connections that only read, who a token is gets looked up on one connection while
// the change that ends it is written on another. Whatever the lookups under way read and
// remember, no look that STARTS after a change returned is answered as before it: for an
// account disabled, a role taken away, a device signed out, a profile removed and a
// password changed, with looks coming all the while. (Run with the race detector.)
func TestWhatEndsASignInHoldsUnderLoadWithReaders(t *testing.T) {
	t.Setenv("ROXY_DB_READERS", "4")
	s, st, u, d, tok := credFixture(t)
	ctx := context.Background()
	if info, err := st.DatabaseInfo(ctx); err != nil || info.Readers.Readers != 4 {
		t.Fatalf("the store has %d read-only connections (%v): the test would prove nothing", info.Readers.Readers, err)
	}
	// (Her own profile first: the store does not remove a login's last one.)
	if _, err := st.DefaultProfileID(ctx, u.ID); err != nil {
		t.Fatal(err)
	}
	kid, err := st.CreateProfile(ctx, u.ID, "Kid", "", "")
	if err != nil {
		t.Fatal(err)
	}
	// (Another admin: the store does not take the role from the only one.)
	if err := st.CreateUser(ctx, &model.User{ID: "boss", Name: "boss", Role: model.RoleAdmin, IsAdmin: true}); err != nil {
		t.Fatal(err)
	}
	// The looks that never stop: the token, the profile it names, and the device a media
	// token or the cookie goes by. Their answers are whatever the moment holds; they are
	// there to be under way, and remembering, when each change is made.
	stop := make(chan struct{})
	var looks sync.WaitGroup
	current := atomic.Pointer[string]{}
	current.Store(&tok)
	// (The profile is removed and made again below: the looks go by its id of the moment.)
	profile := atomic.Pointer[string]{}
	profile.Store(&kid.ID)
	for g := 0; g < 8; g++ {
		looks.Add(1)
		go func(g int) {
			defer looks.Done()
			for {
				select {
				case <-stop:
					return
				default:
				}
				var err error
				switch g % 3 {
				case 0:
					_, err = s.ResolveFrom(ctx, *current.Load(), "192.0.2.1")
				case 1:
					if _, err = s.resolveScope(ctx, u.ID, *profile.Load(), false); errors.Is(err, ErrProfileGone) {
						err = nil
					}
				default:
					_, err = s.deviceUser(ctx, u.ID, d.ID)
				}
				if err != nil {
					t.Errorf("a look under load: %v", err)
					return
				}
			}
		}(g)
	}
	defer func() {
		close(stop)
		looks.Wait()
	}()
	who := func(tok string) *model.Principal {
		t.Helper()
		p, err := s.ResolveFrom(ctx, tok, "192.0.2.1")
		if err != nil {
			t.Fatal(err)
		}
		return p
	}
	for round := 0; round < 25; round++ {
		// An account disabled, and enabled again.
		u.IsDisabled = true
		if err := st.UpdateUser(ctx, u); err != nil {
			t.Fatal(err)
		}
		for i := 0; i < 3; i++ {
			if p := who(tok); p != nil {
				t.Fatalf("round %d: a look after the account was disabled was answered %+v", round, p)
			}
			if du, err := s.deviceUser(ctx, u.ID, d.ID); err != nil || (du != nil && !du.IsDisabled) {
				t.Fatalf("round %d: the device's user after the account was disabled: %+v, %v", round, du, err)
			}
		}
		u.IsDisabled = false
		if err := st.UpdateUser(ctx, u); err != nil {
			t.Fatal(err)
		}
		if p := who(tok); p == nil {
			t.Fatalf("round %d: a look after the account was enabled again was refused", round)
		}

		// A role given and taken away.
		u.Role, u.IsAdmin = model.RoleAdmin, true
		if err := st.UpdateUser(ctx, u); err != nil {
			t.Fatal(err)
		}
		if p := who(tok); p == nil || !p.IsAdmin {
			t.Fatalf("round %d: a look after she was made an admin: %+v", round, p)
		}
		u.Role, u.IsAdmin = model.RoleBasic, false
		if err := st.SaveUserChanges(ctx, u, "", false); err != nil {
			t.Fatal(err)
		}
		for i := 0; i < 3; i++ {
			if p := who(tok); p == nil || p.IsAdmin {
				t.Fatalf("round %d: a look after her role was taken away: %+v", round, p)
			}
		}

		// A profile removed, and made again.
		if _, err := s.resolveScope(ctx, u.ID, kid.ID, false); err != nil {
			t.Fatalf("round %d: her profile: %v", round, err)
		}
		if err := st.DeleteProfile(ctx, kid.ID); err != nil {
			t.Fatal(err)
		}
		for i := 0; i < 3; i++ {
			if scope, err := s.resolveScope(ctx, u.ID, kid.ID, false); !errors.Is(err, ErrProfileGone) {
				t.Fatalf("round %d: a look after the profile was removed: %q, %v", round, scope, err)
			}
		}
		if kid, err = st.CreateProfile(ctx, u.ID, "Kid", "", ""); err != nil {
			t.Fatal(err)
		}
		profile.Store(&kid.ID)
		if _, err := s.resolveScope(ctx, u.ID, kid.ID, false); err != nil {
			t.Fatalf("round %d: the profile made again: %v", round, err)
		}

		// A second device signed out by the first, and one by a password change.
		_, second, err := s.IssueToken(ctx, u, ClientInfo{Client: "test", DeviceID: "tablet"})
		if err != nil {
			t.Fatal(err)
		}
		current.Store(&second)
		p := who(second)
		if p == nil {
			t.Fatalf("round %d: a device just signed in was refused", round)
		}
		if ok, err := st.DeleteUserDevice(ctx, u.ID, p.DeviceID); err != nil || !ok {
			t.Fatalf("round %d: signing the second device out: %v, %v", round, ok, err)
		}
		for i := 0; i < 3; i++ {
			if p := who(second); p != nil {
				t.Fatalf("round %d: a look after the device was signed out was answered %+v", round, p)
			}
		}
		_, third, err := s.IssueToken(ctx, u, ClientInfo{Client: "test", DeviceID: "tv"})
		if err != nil {
			t.Fatal(err)
		}
		current.Store(&third)
		if who(third) == nil {
			t.Fatalf("round %d: a third device just signed in was refused", round)
		}
		if err := st.ChangePassword(ctx, u.ID, "a-new-hash", d.ID); err != nil {
			t.Fatal(err)
		}
		for i := 0; i < 3; i++ {
			if p := who(third); p != nil {
				t.Fatalf("round %d: another device's look after the password was changed was answered %+v", round, p)
			}
		}
		if who(tok) == nil {
			t.Fatalf("round %d: the device the password was changed on was signed out with the others", round)
		}
		current.Store(&tok)
	}
}
