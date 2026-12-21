package api

import (
	"context"
	"net/http"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

// A device whose sign-in the server ended is told why when it comes back: signed out
// from another device, its password changed elsewhere, six months unused, signed out of
// itself (another tab), the account turned off or deleted. It was told only "Not signed
// in.", and every app went back to its sign-in page with no word of why (EC-10, WG-8,
// PV-11, TV-2). The status and the code are what they were; `reason` is new, and a token
// the server never made gets no reason. A media token of such a device (a player's) is
// told the same.
func TestASignedOutDeviceIsToldWhy(t *testing.T) {
	w := newAuthWorld(t)
	ctx := context.Background()
	another := func(u *model.User, name string) (*model.Device, string) {
		t.Helper()
		d, tok, err := w.authSvc.IssueToken(ctx, u, auth.ClientInfo{Client: "test", DeviceID: name})
		if err != nil {
			t.Fatal(err)
		}
		return d, tok
	}
	refused := func(what, tok, reason string) {
		t.Helper()
		rec := w.do(http.MethodGet, "/v1/home", bearer(tok))
		a := coded(t, what, rec, 401, "unauthorized")
		if a.Reason != reason || (reason != "" && a.Error == "Not signed in.") || (reason == "" && a.Error != "Not signed in.") {
			t.Errorf("%s: %+v, want reason %q", what, a, reason)
		}
	}

	refused("a token the server never made", strings.Repeat("ab", 32), "")

	// Signed out from Devices on another device; and a player's media token of it.
	tv, tvTok := another(w.alice, "alice-tv")
	tokenRec := w.do(http.MethodGet, "/v1/sources/src1/token", bearer(tvTok))
	if tokenRec.Code != 200 {
		t.Fatalf("a media token: %d %s", tokenRec.Code, tokenRec.Body)
	}
	var mt struct{ Token string }
	decode(t, tokenRec.Body.Bytes(), &mt)
	if rec := w.do(http.MethodDelete, "/v1/devices/"+tv.ID, bearer(w.aliceTok)); rec.Code >= 300 {
		t.Fatalf("signing the TV out: %d %s", rec.Code, rec.Body)
	}
	refused("signed out from another device", tvTok, store.EndedRemoved)
	rec := w.do(http.MethodGet, "/v1/stream/src1?mt="+mt.Token, nil)
	if a := coded(t, "the TV's player", rec, 401, "unauthorized"); a.Reason != store.EndedRemoved {
		t.Errorf("the TV's player: %+v", a)
	}

	// Signed out of itself (another tab of the same browser holds the same token).
	_, tabTok := another(w.alice, "alice-browser")
	if rec := w.do(http.MethodPost, "/v1/auth/logout", bearer(tabTok)); rec.Code != 204 {
		t.Fatalf("logout: %d", rec.Code)
	}
	refused("signed out of itself", tabTok, store.EndedSignedOut)

	// Six months unused.
	old, oldTok := another(w.alice, "alice-old-phone")
	if _, err := w.st.DB().ExecContext(ctx, `UPDATE devices SET last_seen = ? WHERE id = ?`,
		time.Now().Add(-200*24*time.Hour).UTC().Format(store.TimeFormat), old.ID); err != nil {
		t.Fatal(err)
	}
	refused("unused for six months", oldTok, store.EndedIdle)
	refused("unused for six months, asked again", oldTok, store.EndedIdle)

	// The password changed on another device.
	hash, err := auth.HashPassword("first-password")
	if err != nil {
		t.Fatal(err)
	}
	if err := w.st.SetPasswordHash(ctx, w.alice.ID, hash); err != nil {
		t.Fatal(err)
	}
	_, laptopTok := another(w.alice, "alice-laptop")
	if rec := w.do(http.MethodPost, "/v1/me/password", withBody(bearer(w.aliceTok), `{"current":"first-password","new":"second-password-long"}`)); rec.Code != 204 {
		t.Fatalf("changing the password: %d %s", rec.Code, rec.Body)
	}
	refused("the password changed elsewhere", laptopTok, store.EndedPassword)

	// The account turned off, and an account deleted, by the admin.
	if rec := w.do(http.MethodPatch, "/v1/users/"+w.alice.ID, withBody(bearer(w.adminTok), `{"disabled":true}`)); rec.Code != 200 {
		t.Fatalf("turning alice off: %d %s", rec.Code, rec.Body)
	}
	refused("the account turned off", w.aliceTok, store.EndedDisabled)
	bob := &model.User{ID: "bob", Name: "bob", Role: model.RoleBasic}
	if err := w.st.CreateUser(ctx, bob); err != nil {
		t.Fatal(err)
	}
	_, bobTok := another(bob, "bob-phone")
	if rec := w.do(http.MethodDelete, "/v1/users/bob", bearer(w.adminTok)); rec.Code >= 300 {
		t.Fatalf("deleting bob: %d %s", rec.Code, rec.Body)
	}
	refused("the account deleted", bobTok, store.EndedDeleted)

	// Kept 30 days, then a device is only told it is not signed in.
	if _, err := w.st.ForgetEndedSignIns(ctx, time.Now().Add(31*24*time.Hour)); err != nil {
		t.Fatal(err)
	}
	refused("signed out from another device, 31 days on", tvTok, "")
}
