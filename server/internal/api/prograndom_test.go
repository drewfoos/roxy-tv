package api

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

// randomReport is one thing a player says of the episode, at the moment it happened.
type randomReport struct {
	device string
	at     time.Time
	posMs  int64
	knew   bool // the player's copy of the episode said it was watched when the viewing began
}

// One episode, watched by one person on three devices at random: begun, left, peeked at,
// finished, watched again, one device or another without a connection for a while, whose
// reports come later (the last place and the finishes, as the app's journal keeps them),
// some of them twice. Whatever order they come in, the profile ends where it would be had
// every report come the moment it was made: watched or not, and at the same place. (Left out: the
// rounds where most of the episode was seen a second time after an end that came late, or
// away from the server, and ones where it was begun again there by somebody who knew. With a
// third viewing on another device in between, nothing that is sent says which one is under
// way, and the newest place that came is kept.)
func TestReportsThatComeLateLeaveTheProfileWhereTheViewerIs(t *testing.T) {
	rnd, steps := randomTest(t, 400)
	st, err := store.Open(filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
	ctx := context.Background()
	u := &model.User{ID: "u1", Name: "viewer"}
	if err := st.CreateUser(ctx, u); err != nil {
		t.Fatal(err)
	}
	came, _ := st.DefaultProfileID(ctx, u.ID)
	if err := st.CreateUser(ctx, &model.User{ID: "u2", Name: "as it was"}); err != nil {
		t.Fatal(err)
	}
	made, _ := st.DefaultProfileID(ctx, "u2") // told of everything the moment it was made
	lib := &model.Library{Name: "TV", Kind: model.KindSeries, Root: t.TempDir()}
	if err := st.CreateLibrary(ctx, lib); err != nil {
		t.Fatal(err)
	}
	s := &Server{store: st}
	runtime := int64(1_440_000) // 24 minutes: a resume point from 1:12, watched from 21:36
	for round := range steps {
		id := fmt.Sprintf("e%d", round)
		if err := st.UpsertItem(ctx, &model.Item{ID: id, GUID: id, LibraryID: lib.ID, Type: model.TypeMovie, Title: id, RuntimeMs: &runtime}); err != nil {
			t.Fatal(err)
		}
		var log []string
		tell := func(scope string, r randomReport) {
			t.Helper()
			body := fmt.Sprintf(`{"itemId":%q,"positionMs":%d,"ageMs":%d,"knewPlayed":%v}`, id, r.posMs, time.Since(r.at).Milliseconds(), r.knew)
			req := httptest.NewRequest(http.MethodPost, "/v1/me/progress", strings.NewReader(body))
			req = req.WithContext(auth.WithPrincipal(req.Context(), &model.Principal{UserID: u.ID, User: u, ScopeID: scope}))
			rec := httptest.NewRecorder()
			s.progress(rec, req)
			if rec.Code != http.StatusNoContent {
				t.Fatalf("%s: %d %s", body, rec.Code, rec.Body.String())
			}
		}
		state := func(scope string) (bool, int64) {
			d, err := st.GetUserItemData(ctx, scope, id)
			if err != nil {
				t.Fatal(err)
			}
			if d == nil {
				return false, 0
			}
			return d.Played, d.PositionMs
		}
		clock := time.Now().Add(-48 * time.Hour)
		seen, late := false, false          // to its end; and that away from the server
		again := false                      // and most of it once more where nothing can say so
		away := map[string][]randomReport{} // a device with no connection: what it keeps to send
		knows := map[string]bool{}          // what it last read before it went
		var newest time.Time                // of what has come
		deliver := func(r randomReport) {
			// (An end that comes after something newer is dropped on purpose:
			// TestReplayedWatchedMarkDoesNotOverrideNewerActivity.)
			again = again || r.posMs >= runtime*9/10 && r.at.Before(newest)
			if r.at.After(newest) {
				newest = r.at
			}
			tell(came, r)
			if rnd.Intn(5) == 0 {
				tell(came, r)
			}
		}
		back := func(device string) {
			kept := away[device]
			delete(away, device)
			log = append(log, fmt.Sprintf("the %s is back and sends %d", device, len(kept)))
			for _, r := range kept {
				deliver(r)
			}
		}
		for range 1 + rnd.Intn(5) { // viewings
			device := []string{"tv", "phone", "browser"}[rnd.Intn(3)]
			if _, gone := away[device]; !gone && rnd.Intn(3) == 0 {
				away[device] = []randomReport{}
				knows[device], _ = state(came)
				log = append(log, "the "+device+" loses its connection")
			}
			_, gone := away[device]
			knew := knows[device]
			if !gone {
				knew, _ = state(came)
			}
			clock = clock.Add(time.Duration(1+rnd.Intn(120)) * time.Minute)
			// (From where a place is kept: a look at the first minute has tests of its own.)
			pos := []int64{75_000, 75_000, 300_000, 600_000, 1_000_000}[rnd.Intn(5)] + int64(rnd.Intn(60_000))
			ended := false
			for range 1 + rnd.Intn(4) { // reports of it
				step := int64(1000 * (1 + rnd.Intn(600)))
				pos = min(pos+step, runtime)
				clock = clock.Add(time.Duration(step) * time.Millisecond)
				r := randomReport{device, clock, pos, knew}
				log = append(log, fmt.Sprintf("%s the %s is at %s (knew it watched: %v, connected: %v)", r.at.Format("15:04:05"), device, time.Duration(pos)*time.Millisecond, knew, !gone))
				ended = ended || r.posMs >= runtime*9/10
				again = again || late && r.posMs >= runtime/2 || seen && gone && (knew || r.posMs >= runtime/2)
				tell(made, r)
				if !gone {
					deliver(r)
					continue
				}
				// The journal: the newest place, and before it each finish.
				kept := away[device]
				if n := len(kept); n > 0 && kept[n-1].posMs < runtime*9/10 {
					kept = kept[:n-1]
				}
				away[device] = append(kept, r)
			}
			seen, late = seen || ended, late || ended && gone
			if gone && ended {
				knows[device] = true
			}
			for d := range away {
				if rnd.Intn(3) == 0 {
					back(d)
				}
			}
		}
		for _, d := range []string{"tv", "phone", "browser"} {
			if _, gone := away[d]; gone {
				back(d)
			}
		}
		if again {
			continue
		}
		wantPlayed, wantPos := state(made)
		if played, pos := state(came); played != wantPlayed || pos != wantPos {
			t.Fatalf("round %d: watched %v at %s, and had it all come at once: watched %v at %s\n  %s", round,
				played, time.Duration(pos)*time.Millisecond, wantPlayed, time.Duration(wantPos)*time.Millisecond, strings.Join(log, "\n  "))
		}
	}
}
