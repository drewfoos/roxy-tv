package api

import (
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"net/http"
	"strconv"

	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

// codeWrongPasswords: the sign-in (or a password change) is held back after too many wrong
// passwords, for Retry-After seconds. Not rate_limited: that one is any call too often,
// and a client words them apart (docs/api/errors.md).
const codeWrongPasswords = "too_many_wrong_passwords"

// Native auth for Roxy clients. Tokens are the same opaque device tokens the compat
// surface issues, so one store serves both; clients send `Authorization: Bearer <token>`
// or, for media URLs the player fetches itself, `?api_key=<token>`.

// POST /v1/auth/login {username, password, client, device, deviceId, version}
func (s *Server) login(w http.ResponseWriter, r *http.Request) {
	var body struct {
		Username string `json:"username"`
		Password string `json:"password"`
		Client   string `json:"client"`
		Device   string `json:"device"`
		DeviceID string `json:"deviceId"`
		Version  string `json:"version"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 8<<10)).Decode(&body); err != nil {
		writeError(w, 400, "invalid request body")
		return
	}
	if len(body.Username) > 64 || len(body.Device) > 128 || len(body.Client) > 64 || len(body.DeviceID) > 128 || len(body.Version) > 64 {
		writeError(w, 400, "invalid request body")
		return
	}
	ci := auth.ClientInfo{Client: body.Client, Device: body.Device, DeviceID: body.DeviceID, Version: body.Version, Address: auth.RemoteIP(r)}
	if ci.Client == "" {
		ci.Client = "Roxy"
	}
	if inClearFromOutside(r) {
		// Not refused: the server cannot tell the internet from a home network that uses
		// public addresses (IPv6 does), and the password has been sent by now anyway. The
		// apps and the web page say it to the person before they send; this is the admin's copy.
		slog.Warn("sign-in: a password arrived unencrypted from outside the private networks; put Roxy behind HTTPS or reach it over a VPN", "from", peerIP(r), "client", ci.Client)
	}
	u, d, token, err := s.authSvc.Login(r.Context(), body.Username, body.Password, ci)
	if errors.Is(err, auth.ErrInvalidCredentials) {
		slog.Warn("login failed", "user", body.Username, "from", ci.Address)
		writeError(w, 401, "invalid username or password")
		return
	}
	var retry *auth.RetryError
	if errors.As(err, &retry) {
		secs := int(retry.After.Seconds()) + 1
		slog.Warn("login throttled", "user", body.Username, "from", ci.Address, "wait_s", secs)
		w.Header().Set("Retry-After", strconv.Itoa(secs))
		writeErrorCode(w, http.StatusTooManyRequests, codeWrongPasswords, fmt.Sprintf("Too many wrong passwords. Try again in %s.", humanWait(secs)))
		return
	}
	if err != nil {
		serverError(w, r, err)
		return
	}
	slog.Info("login", "user", u.Name, "client", ci.Client, "device", ci.Device)
	writeJSON(w, 200, map[string]any{
		"token":    token,
		"user":     userJSON(u),
		"deviceId": d.ID,
	})
}

// GET /v1/auth/me
func (s *Server) me(w http.ResponseWriter, r *http.Request) {
	p := auth.PrincipalFrom(r.Context())
	if p == nil {
		writeError(w, 401, "unauthorized")
		return
	}
	if p.IsAPIKey {
		writeJSON(w, 200, map[string]any{"apiKey": true, "isAdmin": true})
		return
	}
	out := userJSON(p.User)
	out["profileId"] = p.ScopeID // the profile this request's watch state is keyed by
	// Episode comments are on (the server has a Trakt key): the apps show the section only then.
	out["comments"] = s.commentsOn(r.Context())
	// Music Discover is on (a music source is set and has answered): the apps show it
	// only then. Read from memory: this route is asked at every start of an app.
	out["musicDiscover"] = s.musicDiscover.On()
	// Where else this server answers (its Tailscale address, say), and its id so the app
	// can tell it is this server answering there before it sends its token.
	if addrs := s.addresses(r.Context()); len(addrs) > 0 {
		out["addresses"] = addrs
		out["serverId"], _ = s.store.ServerID(r.Context())
	}
	writeJSON(w, 200, out)
}

// POST /v1/auth/logout revokes the calling device token.
// POST /v1/me/password {current, new} -> 204. Other devices are signed out.
func (s *Server) changePassword(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	var body struct {
		Current string `json:"current"`
		New     string `json:"new"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&body); err != nil {
		writeError(w, 400, "invalid request body")
		return
	}
	err := s.authSvc.ChangePassword(r.Context(), p.UserID, p.DeviceID, auth.RemoteIP(r), body.Current, body.New)
	var retry *auth.RetryError
	switch {
	case err == nil:
		s.hub.RemoveUser(p.UserID, p.DeviceID) // the other devices were signed out
		slog.Info("password changed", "user", p.User.Name)
		w.WriteHeader(http.StatusNoContent)
	case errors.As(err, &retry):
		secs := int(retry.After.Seconds()) + 1
		w.Header().Set("Retry-After", strconv.Itoa(secs))
		writeErrorCode(w, http.StatusTooManyRequests, codeWrongPasswords, fmt.Sprintf("Too many wrong passwords. Try again in %s.", humanWait(secs)))
	case errors.Is(err, auth.ErrWrongPassword):
		slog.Warn("password change: wrong current password", "user", p.User.Name)
		refuse(w, r, 403, err)
	case errors.Is(err, auth.ErrWeakPassword), errors.Is(err, auth.ErrLongPassword), errors.Is(err, auth.ErrSamePassword):
		refuse(w, r, 400, err)
	default:
		serverError(w, r, err)
	}
}

func (s *Server) logout(w http.ResponseWriter, r *http.Request) {
	p := auth.PrincipalFrom(r.Context())
	if p != nil && p.DeviceID != "" {
		_ = s.store.EndDevice(r.Context(), p.DeviceID, store.EndedSignedOut) // another tab or copy of the app is told why
		s.hub.Remove(p.DeviceID)
		s.board.Forget(p.DeviceID)
	}
	auth.ClearCookies(w)
	w.WriteHeader(http.StatusNoContent)
}

// POST /v1/auth/cookie: gives the browser its media cookie, so that it can load posters
// and songs by itself, where no header can be added (Roxy Web asks for it when it
// opens). The cookie is not the caller's token: it opens the few routes named in
// cookieRoutes, for reading, for as long as this device stays signed in (see
// auth/mediacookie.go). Only a device login gets one: not an API key, a media token or
// the cookie itself.
func (s *Server) sessionCookie(w http.ResponseWriter, r *http.Request) {
	p := auth.PrincipalFrom(r.Context())
	if p == nil || p.IsAPIKey || p.MediaSource != "" || p.MediaCookie || p.DeviceID == "" {
		writeError(w, 403, "a device login is needed for a session cookie")
		return
	}
	value, err := s.authSvc.NewMediaCookie(r.Context(), p.UserID, p.DeviceID)
	if err != nil {
		serverError(w, r, err)
		return
	}
	auth.SetMediaCookie(w, value, encrypted(r))
	w.WriteHeader(http.StatusNoContent)
}

// fromTokenCookie moves a browser from before the media cookie over without a reload:
// it still sends the cookie that carried its token (now ignored, and told to go), so
// the pictures of a tab left open through the update would all fail until the page was
// loaded again. A call that proves who it is by its header gets the new cookie with
// its answer. Nothing asks for this once such tabs are gone.
func (s *Server) fromTokenCookie(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if auth.HasLegacyCookie(r) {
			if p := auth.PrincipalFrom(r.Context()); p != nil && p.DeviceID != "" && !p.IsAPIKey {
				if value, err := s.authSvc.NewMediaCookie(r.Context(), p.UserID, p.DeviceID); err == nil {
					auth.SetMediaCookie(w, value, encrypted(r))
				}
			}
		}
		next.ServeHTTP(w, r)
	})
}

func userJSON(u *model.User) map[string]any {
	return map[string]any{
		"id":      u.ID,
		"name":    u.Name,
		"isAdmin": u.IsAdmin,
		"role":    u.Role,
	}
}
