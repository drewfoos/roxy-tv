package auth

import (
	"context"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"errors"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Media tokens: what goes in a video URL instead of the account's sign-in token. A
// player (libmpv, an external app on the TV) can't send headers, so the credential has to
// ride in the URL, where it can end up in another app or a log. A media token unlocks one
// source's stream, transcode, subtitles, fonts and previews for a day, and nothing else:
// no account API, no admin actions, no other files.
//
// Format: base64url(sourceID "." userID "." deviceID "." expiryUnix ["." file]) "." hex(HMAC-SHA256).
// The key is random per server, kept in the settings table; replacing it voids every media token.
//
// file says which file the source was when the token was made (api.fileNow). A file replaced
// under its own name keeps its source, and a player in the middle of the old one read on in
// the new one at the same place in bytes: a broken picture, then a wait for ever (measured
// 2026-12-27). What sends the file compares the two and refuses the token (api.anotherFile).

const MediaTokenTTL = 24 * time.Hour

var errBadMediaToken = errors.New("invalid media token")

// deviceSignedOut: a media token or the media cookie, well made and in time, for a device
// that is no longer signed in. It is the bad token's error (or the cookie's) still; the
// device is named so that the refusal can say why it was signed out.
type deviceSignedOut struct {
	device string
	err    error
}

func (e *deviceSignedOut) Error() string { return e.err.Error() }
func (e *deviceSignedOut) Unwrap() error { return e.err }

type mediaKey struct {
	once sync.Once
	key  []byte
	err  error
}

func (s *Service) mediaSecret(ctx context.Context) ([]byte, error) {
	s.mk.once.Do(func() {
		var hexKey string
		ok, err := s.store.GetSetting(ctx, "media_token_key", &hexKey)
		if err == nil && ok && len(hexKey) == 64 {
			s.mk.key, s.mk.err = hex.DecodeString(hexKey)
			return
		}
		b := make([]byte, 32)
		if _, err := rand.Read(b); err != nil {
			s.mk.err = err
			return
		}
		s.mk.key = b
		s.mk.err = s.store.SetSetting(ctx, "media_token_key", hex.EncodeToString(b))
	})
	return s.mk.key, s.mk.err
}

// MediaClaims is what a media token was made for: one source, for a user, on a device; and
// which file that source was then (empty: not known, or a token from before it was said).
type MediaClaims struct{ Source, User, Device, File string }

// NewMediaToken signs a token for userID to play sourceID until now + MediaTokenTTL. It
// names the device that asked (deviceID), so signing that device out voids it at once, and
// the file the source is now (file; empty when that is not known).
func (s *Service) NewMediaToken(ctx context.Context, sourceID, userID, deviceID, file string) (string, time.Time, error) {
	if sourceID == "" || userID == "" || deviceID == "" {
		// One with no device could not be ended by signing out: never issued.
		return "", time.Time{}, errors.New("a media token needs a source, a user and a signed-in device")
	}
	// The device must be signed in for that user: a token naming someone else's device
	// would be ended by their sign-out, not the user's own.
	if ok, err := s.store.DeviceSignedIn(ctx, userID, deviceID); err != nil {
		return "", time.Time{}, err
	} else if !ok {
		return "", time.Time{}, errors.New("a media token needs a device signed in for its user")
	}
	key, err := s.mediaSecret(ctx)
	if err != nil {
		return "", time.Time{}, err
	}
	exp := time.Now().Add(MediaTokenTTL)
	payload := sourceID + "." + userID + "." + deviceID + "." + strconv.FormatInt(exp.Unix(), 10)
	if file != "" && !strings.Contains(file, ".") {
		payload += "." + file
	}
	mac := hmac.New(sha256.New, key)
	mac.Write([]byte(payload))
	return base64.RawURLEncoding.EncodeToString([]byte(payload)) + "." + hex.EncodeToString(mac.Sum(nil)), exp, nil
}

// verifyMediaToken returns what a token was issued for.
func (s *Service) verifyMediaToken(ctx context.Context, tok string) (MediaClaims, error) {
	var none MediaClaims
	key, err := s.mediaSecret(ctx)
	if err != nil {
		return none, err
	}
	dot := strings.LastIndex(tok, ".")
	if dot <= 0 {
		return none, errBadMediaToken
	}
	raw, err := base64.RawURLEncoding.DecodeString(tok[:dot])
	if err != nil {
		return none, errBadMediaToken
	}
	sig, err := hex.DecodeString(tok[dot+1:])
	if err != nil {
		return none, errBadMediaToken
	}
	mac := hmac.New(sha256.New, key)
	mac.Write(raw)
	if !hmac.Equal(sig, mac.Sum(nil)) {
		return none, errBadMediaToken
	}
	// source.user.device.expiry, and the file where it was known. Tokens from before they
	// named their device (three fields) are refused: they could not be ended by signing the
	// device out, and the last of them expired a day after 2026-11-03.
	parts := strings.Split(string(raw), ".")
	if len(parts) < 4 || len(parts) > 5 || parts[0] == "" || parts[1] == "" || parts[2] == "" {
		return none, errBadMediaToken
	}
	exp, err := strconv.ParseInt(parts[3], 10, 64)
	if err != nil || time.Now().Unix() > exp {
		return none, errBadMediaToken
	}
	// The device that asked must still be signed in, and for the token's user (logout,
	// Device Management's sign out and a password change all end its streams too).
	if u, err := s.deviceUser(ctx, parts[1], parts[2]); err != nil {
		return none, errBadMediaToken
	} else if u == nil {
		return none, &deviceSignedOut{device: parts[2], err: errBadMediaToken}
	}
	c := MediaClaims{Source: parts[0], User: parts[1], Device: parts[2]}
	if len(parts) == 5 {
		c.File = parts[4]
	}
	return c, nil
}

// mediaPathFor reports whether path is one of the routes a media token may open for
// sourceID: the stream itself and what a player loads alongside it.
func mediaPathFor(path, sourceID string) bool {
	if sourceID == "" || strings.ContainsAny(sourceID, "/.") {
		return false
	}
	if path == "/v1/stream/"+sourceID {
		return true
	}
	rest, ok := strings.CutPrefix(path, "/v1/sources/"+sourceID+"/")
	if !ok {
		return false
	}
	for _, p := range []string{"transcode", "remux", "subtitles/", "attachments/", "trickplay"} {
		if rest == p || strings.HasPrefix(rest, p) {
			return true
		}
	}
	return false
}
