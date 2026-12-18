package store

import (
	"sort"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

// Device Management lists every device a login signed in with, and one login cannot sign
// another login's device out.
func TestListAndDeleteUserDevices(t *testing.T) {
	s, _, ctx := openTest(t)
	for _, u := range []*model.User{{ID: "u1", Name: "drew"}, {ID: "u2", Name: "guest"}} {
		if err := s.CreateUser(ctx, u); err != nil {
			t.Fatal(err)
		}
	}
	for _, d := range []*model.Device{
		{ID: "d1", UserID: "u1", Name: "Phone", TokenHash: "h1"},
		{ID: "d2", UserID: "u1", Name: "TV", TokenHash: "h2"},
		{ID: "d3", UserID: "u2", Name: "Other", TokenHash: "h3"},
	} {
		if err := s.CreateDevice(ctx, d); err != nil {
			t.Fatal(err)
		}
	}
	got, err := s.ListDevices(ctx, "u1")
	if err != nil || len(got) != 2 {
		t.Fatalf("u1 devices %v err %v, want 2", got, err)
	}
	if ok, err := s.DeleteUserDevice(ctx, "u1", "d3"); ok || err != nil {
		t.Fatalf("deleted another login's device: ok %v err %v", ok, err)
	}
	if ok, err := s.DeleteUserDevice(ctx, "u1", "d2"); !ok || err != nil {
		t.Fatalf("own device: ok %v err %v", ok, err)
	}
	if got, _ := s.ListDevices(ctx, "u1"); len(got) != 1 || got[0].ID != "d1" {
		t.Fatalf("after delete: %v", got)
	}
	if d, _ := s.GetDeviceByTokenHash(ctx, "h2"); d != nil {
		t.Fatal("signed-out device's token still resolves")
	}
}

// A device nobody has used for half a year is signed out by a sweep: it was signed out
// only when its token was used again, so one never used again stayed for good. One used
// lately stays, and so does one with no "last seen" at all (as the sign-in leaves it).
func TestDevicesIdleForHalfAYearAreRemoved(t *testing.T) {
	s, _, ctx := openTest(t)
	if err := s.CreateUser(ctx, &model.User{ID: "u1", Name: "drew"}); err != nil {
		t.Fatal(err)
	}
	now := time.Now()
	for id, seen := range map[string]string{
		"now": now.UTC().Format(TimeFormat), "179 days": now.Add(-179 * 24 * time.Hour).UTC().Format(TimeFormat),
		"200 days": now.Add(-200 * 24 * time.Hour).UTC().Format(TimeFormat), "never": "",
	} {
		if err := s.CreateDevice(ctx, &model.Device{ID: id, UserID: "u1", Name: id, TokenHash: "h " + id}); err != nil {
			t.Fatal(err)
		}
		if _, err := s.DB().ExecContext(ctx, `UPDATE devices SET last_seen = NULLIF(?, '') WHERE id = ?`, seen, id); err != nil {
			t.Fatal(err)
		}
	}
	before := s.SignInGeneration()
	n, err := s.DeleteIdleDevices(ctx, now.Add(-DeviceIdleExpiry))
	if err != nil || n != 1 {
		t.Fatalf("signed out %d devices (%v), want the one unused for 200 days", n, err)
	}
	got, _ := s.ListDevices(ctx, "u1")
	var left []string
	for _, d := range got {
		left = append(left, d.ID)
	}
	sort.Strings(left)
	if strings.Join(left, ",") != "179 days,never,now" {
		t.Errorf("left %v", left)
	}
	if s.SignInGeneration() == before {
		t.Error("the sign-in was not told: it may go on answering for a device that is gone")
	}
}
