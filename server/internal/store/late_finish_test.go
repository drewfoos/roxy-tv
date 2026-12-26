package store

import (
	"context"
	"path/filepath"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

// An episode seen to its end on a phone with no connection, begun on the TV before the phone
// was back: the TV's few minutes are newer than the end, but nobody knew of the end then, and
// the episode is watched, as it is when the end comes first (offline audit OA-1). It is left
// in progress where the newer viewing went past half of it, where somebody marked it
// unwatched since, and where it had been watched before (whoever began it may have known).
func TestAnEndThatComesLateStandsAfterABeginning(t *testing.T) {
	s, err := Open(filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { s.Close() })
	ctx := context.Background()
	if err := s.CreateUser(ctx, &model.User{ID: "u1", Name: "viewer"}); err != nil {
		t.Fatal(err)
	}
	profile, err := s.DefaultProfileID(ctx, "u1")
	if err != nil {
		t.Fatal(err)
	}
	lib := &model.Library{Name: "TV", Kind: model.KindSeries, Root: t.TempDir()}
	if err := s.CreateLibrary(ctx, lib); err != nil {
		t.Fatal(err)
	}
	const minute, minMs = int64(60_000), int64(72_000)
	runtime := 24 * minute
	now := time.Now()
	ends := map[string]func(guid string, at time.Time) (bool, error){
		"a report at its end": func(guid string, at time.Time) (bool, error) { return s.FinishPlayAsOf(ctx, profile, guid, at) },
		"a watched mark":      func(guid string, at time.Time) (bool, error) { return s.MarkPlayedAsOf(ctx, profile, guid, at) },
	}
	for name, end := range ends {
		for _, c := range []struct {
			what     string
			noLength bool
			before   func(guid string) error // two days ago
			then     func(guid string) error // on the TV, an hour ago
			posMs    int64                   // where the TV is, an hour ago (0: it was not begun)
			watched  bool
			count    int
		}{
			{what: "begun on the TV", posMs: 4 * minute, watched: true, count: 1},
			{what: "begun, and nobody knows how long it is", noLength: true, posMs: 4 * minute, watched: true, count: 1},
			{what: "past half on the TV", posMs: 13 * minute},
			{what: "marked unwatched since", posMs: 4 * minute, then: func(guid string) error { return s.MarkPlayed(ctx, profile, guid, false) }},
			{what: "watched before, and begun again", posMs: 4 * minute, count: 1, before: func(guid string) error {
				_, err := s.FinishPlayAsOf(ctx, profile, guid, now.Add(-48*time.Hour))
				return err
			}},
		} {
			t.Run(name+", "+c.what, func(t *testing.T) {
				guid := name + "/" + c.what
				it := &model.Item{ID: guid, GUID: guid, LibraryID: lib.ID, Type: model.TypeMovie, Title: "An episode", RuntimeMs: &runtime}
				if c.noLength {
					it.RuntimeMs = nil
				}
				if err := s.UpsertItem(ctx, it); err != nil {
					t.Fatal(err)
				}
				if c.before != nil {
					if err := c.before(guid); err != nil {
						t.Fatal(err)
					}
				}
				tv := now.Add(-time.Hour)
				if _, err := s.SetProgressMin(ctx, profile, guid, &tv, c.posMs, minMs, nil, nil); err != nil {
					t.Fatal(err)
				}
				if c.then != nil {
					if err := c.then(guid); err != nil {
						t.Fatal(err)
					}
				}
				was, err := s.GetUserItemData(ctx, profile, guid)
				if err != nil {
					t.Fatal(err)
				}
				for range 2 { // the phone is back, and sends it twice
					if _, err := end(guid, now.Add(-2*time.Hour)); err != nil {
						t.Fatal(err)
					}
				}
				d, err := s.GetUserItemData(ctx, profile, guid)
				if err != nil || d == nil {
					t.Fatalf("no data: %v", err)
				}
				if d.Played != c.watched || d.PlayCount != c.count {
					t.Fatalf("watched %v, %d plays; want %v, %d", d.Played, d.PlayCount, c.watched, c.count)
				}
				if c.watched && d.PositionMs != 0 || !c.watched && d.PositionMs != was.PositionMs {
					t.Errorf("at %d ms, it was at %d", d.PositionMs, was.PositionMs)
				}
				// The TV's minutes stay the newest thing that happened to it.
				if !d.LastPlayedAt.Equal(was.LastPlayedAt) {
					t.Errorf("last played at %v, want %v", d.LastPlayedAt, was.LastPlayedAt)
				}
			})
		}
	}
}
