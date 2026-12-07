package auth

import (
	"context"
	"encoding/base64"
	"encoding/hex"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

// No cookie is a token. The browser's cookie used to be the sign-in token itself, read
// here for GET and HEAD; a cookie goes to every port of its host, so every other service
// at that address was handed a token for the whole account.
func TestNoCookieIsAToken(t *testing.T) {
	for _, method := range []string{http.MethodGet, http.MethodHead, http.MethodPost, http.MethodDelete} {
		for _, name := range []string{MediaCookie, legacyCookie} {
			r := httptest.NewRequest(method, "/v1/items/x/images/poster", nil)
			r.AddCookie(&http.Cookie{Name: name, Value: "tok123"})
			if got, _ := TokenFromRequest(r); got != "" {
				t.Errorf("%s with cookie %s: read as the token %q", method, name, got)
			}
		}
	}
	r := httptest.NewRequest(http.MethodGet, "/v1/items", nil)
	r.Header.Set("Authorization", "Bearer header-token")
	r.AddCookie(&http.Cookie{Name: MediaCookie, Value: "cookie-value"})
	if got, _ := TokenFromRequest(r); got != "header-token" {
		t.Errorf("the header's token: %q", got)
	}
}

// How the cookie is written: not readable by scripts, not sent from other sites, only to
// the API's own paths; and the cookie that carried the token is told to go with it.
func TestSetMediaCookie(t *testing.T) {
	find := func(rec *httptest.ResponseRecorder, name string) *http.Cookie {
		for _, c := range rec.Result().Cookies() {
			if c.Name == name {
				return c
			}
		}
		return nil
	}
	rec := httptest.NewRecorder()
	SetMediaCookie(rec, "abc", false)
	c := find(rec, MediaCookie)
	if c == nil || c.Value != "abc" || !c.HttpOnly || c.SameSite != http.SameSiteStrictMode || c.Secure || c.Path != "/v1" || c.MaxAge <= 0 {
		t.Fatalf("the media cookie: %+v", c)
	}
	if old := find(rec, legacyCookie); old == nil || old.MaxAge >= 0 || old.Value != "" || old.Path != "/" {
		t.Fatalf("the cookie that carried the token is not told to go: %+v", old)
	}
	rec = httptest.NewRecorder()
	SetMediaCookie(rec, "abc", true)
	if !find(rec, MediaCookie).Secure {
		t.Fatal("over TLS the cookie must be Secure")
	}
	rec = httptest.NewRecorder()
	ClearCookies(rec)
	if c, old := find(rec, MediaCookie), find(rec, legacyCookie); c == nil || c.MaxAge >= 0 || c.Path != "/v1" || old == nil || old.MaxAge >= 0 {
		t.Fatalf("signing out: %+v %+v", c, old)
	}
}

// The cookie's value names the sign-in it was made for and is worth nothing without it:
// it is not the token, it does not pass for a media token (nor one for it), a changed
// one is refused, and it ends when its device is signed out.
func TestMediaCookieNamesItsSignIn(t *testing.T) {
	ctx := context.Background()
	s, st, u, d, tok := credFixture(t)
	value, err := s.NewMediaCookie(ctx, u.ID, d.ID)
	if err != nil {
		t.Fatal(err)
	}
	if value == tok || strings.Contains(value, tok) {
		t.Fatal("the cookie carries the token")
	}
	if uid, dev, err := s.verifyMediaCookie(ctx, value); err != nil || uid != u.ID || dev != d.ID {
		t.Fatalf("its own cookie: %q %q %v", uid, dev, err)
	}
	// Not a token: the device lookup a Bearer goes through does not know it.
	if p, err := s.ResolveFrom(ctx, value, "192.168.1.9"); err != nil || p != nil {
		t.Fatalf("the cookie's value as a token: %+v %v", p, err)
	}
	// Not a media token, and a media token is not a cookie.
	if _, _, _, err := s.verifyMediaToken(ctx, value); err == nil {
		t.Fatal("the cookie's value was taken for a media token")
	}
	mt, _, err := s.NewMediaToken(ctx, "src1", u.ID, d.ID)
	if err != nil {
		t.Fatal(err)
	}
	if _, _, err := s.verifyMediaCookie(ctx, mt); err == nil {
		t.Fatal("a media token was taken for the cookie")
	}
	// A payload signed the media token's way (no text of its own in front) is refused: the
	// two cannot be made from each other even by somebody who can have media tokens made.
	if _, _, err := s.verifyMediaCookie(ctx, signMedia(t, s, "c1."+u.ID+"."+d.ID)); err == nil {
		t.Fatal("a cookie signed as a media token is signed was accepted")
	}
	// Changed: another user's name put in, the signature kept.
	dot := strings.LastIndex(value, ".")
	forged := base64.RawURLEncoding.EncodeToString([]byte("c1.u2."+d.ID)) + value[dot:]
	if _, _, err := s.verifyMediaCookie(ctx, forged); err == nil {
		t.Fatal("a cookie with another user's name in it was accepted")
	}
	// Signed with the cookie's own signature, and not of the cookie's shape: refused too
	// (a later kind of cookie must not be read as this one).
	key, _ := s.mediaSecret(ctx)
	for _, payload := range []string{"c2." + u.ID + "." + d.ID, "c1." + u.ID + "." + d.ID + ".extra", "c1.." + d.ID, "x." + u.ID + "." + d.ID} {
		odd := base64.RawURLEncoding.EncodeToString([]byte(payload)) + "." + hex.EncodeToString(mediaCookieMAC(key, payload))
		if _, _, err := s.verifyMediaCookie(ctx, odd); err == nil {
			t.Errorf("a signed value of another shape (%q) was accepted", payload)
		}
	}
	for _, bad := range []string{"", ".", "abc", value + "00", value[:dot], strings.Repeat("a", 600) + value[dot:]} {
		if _, _, err := s.verifyMediaCookie(ctx, bad); err == nil {
			t.Errorf("%q was accepted", bad[:min(len(bad), 40)])
		}
	}
	// Only for a device that is signed in, for its own user.
	if _, err := s.NewMediaCookie(ctx, u.ID, "no-such-device"); err == nil {
		t.Fatal("a cookie was made for a device that is not signed in")
	}
	if _, err := s.NewMediaCookie(ctx, "someone-else", d.ID); err == nil {
		t.Fatal("a cookie was made for another user's device")
	}
	// Signed out: over.
	if err := st.DeleteDevice(ctx, d.ID); err != nil {
		t.Fatal(err)
	}
	if _, _, err := s.verifyMediaCookie(ctx, value); err == nil {
		t.Fatal("the cookie outlived its sign-in")
	}
}
