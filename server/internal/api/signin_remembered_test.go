package api

import (
	"context"
	"net/http"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/model"
)

// The sign-in remembers who a token is for a few seconds (auth/who.go). Nothing that
// ends a sign-in or changes what an account may do can wait for that: each of these is
// done right after a request that was answered (so the answer is remembered), and the
// very next request must already go by the change.

// asked is the status of a GET by a token (and, when given, a profile).
func (w *musicWorld) asked(path, tok string, set ...func(*http.Request)) int {
	w.t.Helper()
	return w.do("GET", path, tok, nil, set...).Code
}

// tokenLookups is how many times the store was asked whose a token is: the read that a
// request makes when its sign-in is NOT remembered, and that nothing else makes (the
// passes in the background run their own statements at any moment, so a count of every
// statement says nothing here).
func (w *musicWorld) tokenLookups() int64 {
	return w.ran("FROM devices WHERE token_hash = ?")
}

// ran is how many times the store ran a statement with these words in it.
func (w *musicWorld) ran(words string) int64 {
	w.t.Helper()
	info, err := w.st.DatabaseInfo(context.Background())
	if err != nil {
		w.t.Fatal(err)
	}
	var n int64
	for _, s := range info.Watch.Stats {
		if strings.Contains(s.Text, words) {
			n += s.Count
		}
	}
	return n
}

// remembered asks a page a few times, each answered, and makes sure that by the last the
// sign-in holds an answer for the token: one request is not enough (the first request of
// a new login also makes its default profile, a write that the remembering rightly
// forgets everything for).
func (w *musicWorld) remembered(path, tok string, set ...func(*http.Request)) {
	w.t.Helper()
	for i := 0; i < 3; i++ {
		if got := w.asked(path, tok, set...); got != 200 {
			w.t.Fatalf("GET %s while signed in: %d", path, got)
		}
	}
	before := w.tokenLookups()
	if got := w.asked(path, tok, set...); got != 200 {
		w.t.Fatalf("GET %s while signed in: %d", path, got)
	}
	if n := w.tokenLookups() - before; n != 0 {
		w.t.Fatalf("GET %s asked the store whose the token is %d times after three requests: the sign-in is not remembered, and what follows would prove nothing", path, n)
	}
}

// alice is the test's ordinary user and her one device.
func (w *musicWorld) alice() (*model.User, model.Device) {
	w.t.Helper()
	ctx := context.Background()
	u, err := w.st.GetUserByName(ctx, "alice")
	if err != nil || u == nil {
		w.t.Fatalf("alice: %v %v", u, err)
	}
	devs, err := w.st.ListDevices(ctx, u.ID)
	if err != nil || len(devs) != 1 {
		w.t.Fatalf("alice's devices: %d, %v", len(devs), err)
	}
	return u, devs[0]
}

// secondDevice signs alice in on another device and returns its token.
func (w *musicWorld) secondDevice(u *model.User) (string, string) {
	w.t.Helper()
	const tok = "the-token-of-a-second-device"
	d := &model.Device{ID: "second-device", UserID: u.ID, Name: "tablet", Client: "roxy-web", DeviceID: "tablet-1", TokenHash: auth.HashToken(tok)}
	if err := w.st.CreateDevice(context.Background(), d); err != nil {
		w.t.Fatal(err)
	}
	return tok, d.ID
}

func TestASignOutHoldsFromTheNextRequest(t *testing.T) {
	w := browseWorld(t)
	const page = "/v1/music/version"
	w.remembered(page, w.aliceTok)
	w.remembered(page, w.adminTok)
	if rec := w.do("POST", "/v1/auth/logout", w.aliceTok, nil); rec.Code >= 300 {
		t.Fatalf("signing out: %d %s", rec.Code, rec.Body.String())
	}
	if got := w.asked(page, w.aliceTok); got != 401 {
		t.Fatalf("the request after signing out is answered %d, want 401", got)
	}
	// And nobody else was signed out with her.
	if got := w.asked(page, w.adminTok); got != 200 {
		t.Fatalf("the admin after alice signed out: %d", got)
	}
}

func TestADisabledOrDeletedAccountHoldsFromTheNextRequest(t *testing.T) {
	w := browseWorld(t)
	ctx := context.Background()
	const page = "/v1/music/version"
	u, _ := w.alice()
	w.remembered(page, w.aliceTok)
	u.IsDisabled = true
	if err := w.st.UpdateUser(ctx, u); err != nil {
		t.Fatal(err)
	}
	if got := w.asked(page, w.aliceTok); got != 401 {
		t.Fatalf("the request after the account was disabled is answered %d, want 401", got)
	}
	u.IsDisabled = false
	if err := w.st.UpdateUser(ctx, u); err != nil {
		t.Fatal(err)
	}
	if got := w.asked(page, w.aliceTok); got != 200 {
		t.Fatalf("the request after the account was enabled again: %d, want 200", got)
	}
	w.remembered(page, w.aliceTok)
	admin, err := w.st.GetUserByName(ctx, "admin")
	if err != nil || admin == nil {
		t.Fatal(err)
	}
	if err := w.st.DeleteUser(ctx, u.ID, admin.ID); err != nil {
		t.Fatal(err)
	}
	if got := w.asked(page, w.aliceTok); got != 401 {
		t.Fatalf("the request after the account was deleted is answered %d, want 401", got)
	}
}

func TestAChangedRoleHoldsFromTheNextRequest(t *testing.T) {
	w := browseWorld(t)
	ctx := context.Background()
	const adminsOnly = "/v1/system/database"
	u, _ := w.alice()
	w.remembered("/v1/music/version", w.aliceTok)
	if got := w.asked(adminsOnly, w.aliceTok); got != 403 {
		t.Fatalf("an ordinary user at an admin's page: %d, want 403", got)
	}
	u.Role, u.IsAdmin = model.RoleAdmin, true
	if err := w.st.UpdateUser(ctx, u); err != nil {
		t.Fatal(err)
	}
	if got := w.asked(adminsOnly, w.aliceTok); got != 200 {
		t.Fatalf("the request after she was made an admin: %d, want 200", got)
	}
	w.remembered("/v1/music/version", w.aliceTok)
	u.Role, u.IsAdmin = model.RoleBasic, false
	if err := w.st.SaveUserChanges(ctx, u, "", false); err != nil {
		t.Fatal(err)
	}
	if got := w.asked(adminsOnly, w.aliceTok); got != 403 {
		t.Fatalf("the request after she was made an ordinary user again: %d, want 403", got)
	}
}

func TestADeviceSignedOutByOthersHoldsFromTheNextRequest(t *testing.T) {
	w := browseWorld(t)
	ctx := context.Background()
	const page = "/v1/music/version"
	u, first := w.alice()
	second, secondID := w.secondDevice(u)
	w.remembered(page, w.aliceTok)
	w.remembered(page, second)
	// Device Management: the second device signed out from the first.
	if ok, err := w.st.DeleteUserDevice(ctx, u.ID, secondID); err != nil || !ok {
		t.Fatalf("signing the second device out: %v %v", ok, err)
	}
	if got := w.asked(page, second); got != 401 {
		t.Fatalf("the signed-out device's next request is answered %d, want 401", got)
	}
	if got := w.asked(page, w.aliceTok); got != 200 {
		t.Fatalf("the device that did it: %d", got)
	}
	// A password change signs every other device out and keeps the one it was made on.
	third, _ := "the-token-of-a-third-device", ""
	if err := w.st.CreateDevice(ctx, &model.Device{ID: "third-device", UserID: u.ID, Name: "tv", DeviceID: "tv-1", TokenHash: auth.HashToken(third)}); err != nil {
		t.Fatal(err)
	}
	w.remembered(page, third)
	w.remembered(page, w.aliceTok)
	if err := w.st.ChangePassword(ctx, u.ID, "a-new-hash", first.ID); err != nil {
		t.Fatal(err)
	}
	if got := w.asked(page, third); got != 401 {
		t.Fatalf("another device's next request after a password change is answered %d, want 401", got)
	}
	if got := w.asked(page, w.aliceTok); got != 200 {
		t.Fatalf("the device the password was changed on: %d", got)
	}
}

func TestARemovedProfileHoldsFromTheNextRequest(t *testing.T) {
	w := browseWorld(t)
	ctx := context.Background()
	const page = "/v1/music/version"
	u, _ := w.alice()
	w.remembered(page, w.aliceTok)
	kid, err := w.st.CreateProfile(ctx, u.ID, "Kid", "", "")
	if err != nil {
		t.Fatal(err)
	}
	as := func(r *http.Request) { r.Header.Set("X-Roxy-Profile", kid.ID) }
	w.remembered(page, w.aliceTok, as)
	if err := w.st.DeleteProfile(ctx, kid.ID); err != nil {
		t.Fatal(err)
	}
	rec := w.do("GET", page, w.aliceTok, nil, as)
	if rec.Code != 409 || rec.Header().Get(auth.ProfileGoneHeader) == "" || !strings.Contains(rec.Body.String(), "profile_gone") {
		t.Fatalf("the request after the profile was removed: %d %s, want 409 profile_gone", rec.Code, rec.Body.String())
	}
	if got := w.asked(page, w.aliceTok); got != 200 {
		t.Fatalf("the same device with no profile named: %d", got)
	}
}

// What a browser loads by cookie (pictures, songs) ends with the device's sign-in too.
func TestTheMediaCookieEndsWithTheSignIn(t *testing.T) {
	w := browseWorld(t)
	id := w.songIDs()
	rec := w.do("POST", "/v1/auth/cookie", w.aliceTok, nil)
	var cookie *http.Cookie
	for _, c := range rec.Result().Cookies() {
		if c.Name == auth.MediaCookie {
			cookie = c
		}
	}
	if rec.Code >= 300 || cookie == nil {
		t.Fatalf("asking for the cookie: %d %s", rec.Code, rec.Body.String())
	}
	song := "/v1/music/tracks/" + id["Apple"] + "/stream"
	byCookie := func() int {
		return w.do("GET", song, "", nil, func(r *http.Request) { r.AddCookie(cookie) }).Code
	}
	for i := 0; i < 3; i++ {
		if got := byCookie(); got != 200 {
			t.Fatalf("a song by cookie: %d", got)
		}
	}
	if rec := w.do("POST", "/v1/auth/logout", w.aliceTok, nil); rec.Code >= 300 {
		t.Fatalf("signing out: %d", rec.Code)
	}
	if got := byCookie(); got != 401 {
		t.Fatalf("a song by the cookie of a device that signed out is answered %d, want 401", got)
	}
}

// What it is all for: a request that was just answered costs the database nothing to
// know who is asking, with a token and with the cookie. (Counted by the statements the
// sign-in itself runs: a count of every statement would also see what the passes in the
// background do meanwhile.)
func TestARememberedSignInAsksTheDatabaseNothing(t *testing.T) {
	w := browseWorld(t)
	id := w.songIDs()
	rec := w.do("POST", "/v1/auth/cookie", w.aliceTok, nil)
	var cookie *http.Cookie
	for _, c := range rec.Result().Cookies() {
		if c.Name == auth.MediaCookie {
			cookie = c
		}
	}
	if cookie == nil {
		t.Fatal("no cookie")
	}
	// What a sign-in asks when it is not remembered: the device by its token, the user,
	// the profile, a write of when the device was last seen; by cookie, whether the
	// device is still signed in, and the user.
	signIn := []string{
		"FROM devices WHERE token_hash = ?",
		"FROM users WHERE id = ?",
		"FROM profiles WHERE user_id = ? ORDER BY is_default DESC",
		"UPDATE devices SET last_seen = ?",
		"SELECT COUNT(*) FROM devices WHERE id = ? AND user_id = ?",
	}
	asks := func() (n int64) {
		for _, words := range signIn {
			n += w.ran(words)
		}
		return n
	}
	song := "/v1/music/tracks/" + id["Apple"] + "/stream"
	byCookie := func() int {
		return w.do("GET", song, "", nil, func(r *http.Request) { r.AddCookie(cookie) }).Code
	}
	w.remembered("/v1/music/version", w.aliceTok)
	if asks() == 0 {
		t.Fatal("the sign-in's own statements are not found among those the store ran: the test would prove nothing")
	}
	if got := byCookie(); got != 200 { // (the cookie's first use is a lookup of its own)
		t.Fatalf("a song by cookie: %d", got)
	}
	before := asks()
	for i := 0; i < 5; i++ {
		if got := w.asked("/v1/music/version", w.aliceTok); got != 200 {
			t.Fatalf("by token: %d", got)
		}
		if got := byCookie(); got != 200 {
			t.Fatalf("by cookie: %d", got)
		}
	}
	if n := asks() - before; n != 0 {
		t.Fatalf("ten requests whose sign-in was remembered ran %d of the sign-in's statements, want none", n)
	}
}
