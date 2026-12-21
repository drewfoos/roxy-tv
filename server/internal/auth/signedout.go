package auth

import (
	"context"
	"log/slog"
	"net/http"

	"github.com/roxy-media/roxy/server/internal/fault"
	"github.com/roxy-media/roxy/server/internal/store"
)

// CodeUnauthorized: the request is not signed in (docs/api/errors.md).
const CodeUnauthorized = "unauthorized"

// signedOutWords are the words of a 401 by its reason: what happened to this device's
// sign-in, said to whoever holds it, and what to do.
var signedOutWords = map[string]string{
	store.EndedSignedOut: "This device was signed out. Sign in again.",
	store.EndedRemoved:   "This device was signed out from another device. Sign in again.",
	store.EndedIdle:      "This device was signed out because nobody had used it for six months. Sign in again.",
	store.EndedPassword:  "This device was signed out because the account's password was changed. Sign in with the new password.",
	store.EndedDisabled:  "This account has been turned off. Ask the server's owner.",
	store.EndedDeleted:   "This account no longer exists on this server.",
}

// endedDevice says why a device (a media token's, the media cookie's) no longer signs in,
// when the server knows: it ended the sign-in (store.SignInEnded), or the device is there
// and its account turned off. Asked only for a media token or cookie the server signed
// itself, so a made-up one costs no read.
func (s *Service) endedDevice(ctx context.Context, device string) string {
	why, err := s.store.SignInEnded(ctx, "", device)
	if err != nil || why != "" {
		return why
	}
	if d, err := s.store.GetDevice(ctx, device); err == nil && d != nil {
		if u, err := s.store.GetUser(ctx, d.UserID); err == nil && u != nil && u.IsDisabled {
			return store.EndedDisabled
		}
	}
	return ""
}

// refuseSignedOut answers 401 unauthorized: "Not signed in.", or with the reason the
// sign-in ended and words for it (why: what the token's look-up found; device: a media
// token's or the media cookie's device that is no longer signed in). A device signed out
// elsewhere used to be told only "Not signed in.", and its apps went back to the sign-in
// with no word of why.
func (s *Service) refuseSignedOut(w http.ResponseWriter, r *http.Request, why, device string) {
	body := map[string]any{"error": "Not signed in.", "code": CodeUnauthorized}
	if why == "" && device != "" {
		why = s.endedDevice(r.Context(), device)
	}
	if why != "" {
		body["reason"] = why
		if words, ok := signedOutWords[why]; ok {
			body["error"] = words
		}
		slog.Debug("auth: a signed-out device was told why", "reason", why, "device", device, "path", r.URL.Path)
	}
	fault.Write(w, http.StatusUnauthorized, body)
}
