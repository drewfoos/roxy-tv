package auth

import (
	"context"
	"testing"
	"time"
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
