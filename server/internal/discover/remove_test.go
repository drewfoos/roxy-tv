package discover

import (
	"context"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/store"
)

const noIDTV = `{"id":100,"name":"Listed Apart","first_air_date":"2025-07-05","original_language":"ja","genres":[{"id":16}],
	"seasons":[{"season_number":1,"air_date":"2025-07-05","episode_count":13}],"external_ids":{}}`

// A series TMDB has no TVDB id for can never be sent to Sonarr. It was saved as a failed
// request and sent again every ten minutes for as long as it stood: now it is refused in
// words when it is asked for, and nothing is saved.
func TestASeriesSonarrCannotKnowIsRefused(t *testing.T) {
	ctx := context.Background()
	w := newFilmWorld(t)
	w.tv = noIDTV
	for _, eps := range [][]string{nil, {"S0E1"}} {
		if _, err := w.s.Request(ctx, "tv", 100, w.admin, nil, eps); err == nil || !strings.Contains(err.Error(), "TVDB id") {
			t.Fatalf("asked for %v: %v, want it refused with the reason", eps, err)
		}
	}
	if all, _ := w.st.ListRequests(ctx); len(all) != 0 {
		t.Fatalf("saved: %+v", all)
	}
}

// One saved before that is left alone by the ten-minute pass, and tried by an admin's
// "Retry failed" (TMDB may have got the id since).
func TestAHopelessRequestIsNotSentAgainByItself(t *testing.T) {
	ctx := context.Background()
	w := newFilmWorld(t)
	if err := w.st.UpsertRequest(ctx, &store.Request{ID: "old", MediaType: "tv", TMDBID: 100, Title: "Listed Apart", UserID: w.admin.UserID, Status: "failed", Error: noTVDB}); err != nil {
		t.Fatal(err)
	}
	w.s.RetryPending(ctx) // (the world's TMDB has the id: a send would succeed)
	if r, _ := w.st.GetRequestByID(ctx, "old"); r == nil || r.Status != "failed" {
		t.Fatalf("after the ten-minute pass: %+v, want it left alone", r)
	}
	w.s.RetryAll(ctx)
	if r, _ := w.st.GetRequestByID(ctx, "old"); r == nil || r.Status != "sent" {
		t.Fatalf("after Retry failed: %+v, want sent", r)
	}
}

// Sending takes seconds. A request removed in that time came back with the save after it.
func TestARequestRemovedWhileItIsSentStaysRemoved(t *testing.T) {
	ctx := context.Background()
	w := newFilmWorld(t)
	if err := w.st.UpsertRequest(ctx, &store.Request{ID: "f", MediaType: "movie", TMDBID: dreamingGirl, Title: "Film", UserID: w.admin.UserID, Status: "pending"}); err != nil {
		t.Fatal(err)
	}
	w.onAdd = func() {
		if err := w.s.Delete(ctx, "f", w.admin); err != nil {
			t.Error(err)
		}
	}
	w.s.RetryPending(ctx)
	w.wantAdded("the send was under way", dreamingGirl)
	if r, _ := w.st.GetRequest(ctx, "movie", dreamingGirl); r != nil {
		t.Fatalf("the removed request is back: %+v", r)
	}
}
