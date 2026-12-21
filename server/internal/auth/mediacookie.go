package auth

import (
	"context"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"errors"
	"strings"
)

// The media cookie's value: base64url("c1." userID "." deviceID) "." hex(HMAC-SHA256),
// signed with the server's media key over a text of its own ("roxy media cookie", a zero
// byte, the payload), so that it can never be read as a media token nor a media token as
// it. It names the sign-in (device) it was made for: signing that device out, or changing
// the password, ends it with the token it came from. It has no end date of its own: it
// lives exactly as long as its sign-in.
//
// What it is worth to somebody who gets hold of it (another service at the same
// address sees it in its request headers; cookies do not know ports): reading the few
// routes the router names for it, until that device is signed out. It is not a token:
// sent as a Bearer it is refused, it opens no route that changes anything, and no route
// of the account, the settings or the library's lists.

const mediaCookieDomain = "roxy media cookie\x00"

var errBadMediaCookie = errors.New("invalid media cookie")

// NewMediaCookie makes the cookie's value for a device signed in for userID.
func (s *Service) NewMediaCookie(ctx context.Context, userID, deviceID string) (string, error) {
	if userID == "" || deviceID == "" || strings.Contains(userID, ".") || strings.Contains(deviceID, ".") {
		return "", errors.New("a media cookie needs a user and a signed-in device")
	}
	if ok, err := s.store.DeviceSignedIn(ctx, userID, deviceID); err != nil {
		return "", err
	} else if !ok {
		return "", errors.New("a media cookie needs a device signed in for its user")
	}
	key, err := s.mediaSecret(ctx)
	if err != nil {
		return "", err
	}
	payload := "c1." + userID + "." + deviceID
	return base64.RawURLEncoding.EncodeToString([]byte(payload)) + "." + hex.EncodeToString(mediaCookieMAC(key, payload)), nil
}

func mediaCookieMAC(key []byte, payload string) []byte {
	mac := hmac.New(sha256.New, key)
	mac.Write([]byte(mediaCookieDomain))
	mac.Write([]byte(payload))
	return mac.Sum(nil)
}

// verifyMediaCookie returns the user and the device a cookie was made for, while that
// device is still signed in for that user.
func (s *Service) verifyMediaCookie(ctx context.Context, value string) (userID, deviceID string, err error) {
	if len(value) > 512 {
		return "", "", errBadMediaCookie
	}
	key, err := s.mediaSecret(ctx)
	if err != nil {
		return "", "", err
	}
	dot := strings.LastIndex(value, ".")
	if dot <= 0 {
		return "", "", errBadMediaCookie
	}
	raw, err := base64.RawURLEncoding.DecodeString(value[:dot])
	if err != nil {
		return "", "", errBadMediaCookie
	}
	sig, err := hex.DecodeString(value[dot+1:])
	if err != nil || !hmac.Equal(sig, mediaCookieMAC(key, string(raw))) {
		return "", "", errBadMediaCookie
	}
	parts := strings.Split(string(raw), ".")
	if len(parts) != 3 || parts[0] != "c1" || parts[1] == "" || parts[2] == "" {
		return "", "", errBadMediaCookie
	}
	if u, err := s.deviceUser(ctx, parts[1], parts[2]); err != nil {
		return "", "", errBadMediaCookie
	} else if u == nil {
		return "", "", &deviceSignedOut{device: parts[2], err: errBadMediaCookie}
	}
	return parts[1], parts[2], nil
}
