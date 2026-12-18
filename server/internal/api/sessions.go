package api

import (
	"context"
	"encoding/json"
	"net"
	"net/http"
	"strconv"
	"strings"
	"time"

	"github.com/go-chi/chi/v5"
	"github.com/roxy-media/roxy/server/internal/activity"
	"github.com/roxy-media/roxy/server/internal/sessions"
)

// "Play on" (docs/api/native.md "Sessions"): players long-poll /sessions/commands,
// senders list /sessions/players and post to /sessions/players/{device}/command.
// Everything is per login (the device token's user); profiles are not involved.

// GET /v1/sessions/commands?name=<display name>&client=<client>&wait=<s> -> {command}
// or 204 after `wait` seconds (25 max, 25 default) with nothing to do. Polling is also
// how a player stays on the list.
func (s *Server) sessionCommands(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	if p.DeviceID == "" {
		writeError(w, 400, "a device login is required")
		return
	}
	wait := 25
	if n, err := strconv.Atoi(r.URL.Query().Get("wait")); err == nil && n >= 0 && n <= 25 {
		wait = n
	}
	ctx, cancel := context.WithTimeout(r.Context(), time.Duration(wait)*time.Second)
	defer cancel()
	// (The hub keeps the name and the client to a length: they are shown to the login's
	// other devices.)
	cmd, ok, replaced := s.hub.Wait(ctx, p.DeviceID, p.UserID, p.ScopeID, r.URL.Query().Get("name"), r.URL.Query().Get("client"), pollCaps(r.URL.Query().Get("caps")))
	if replaced {
		// A newer poll of this device began (it changed network, or polls twice): that one
		// gets the commands. Not 204, which a player answers by polling again at once: two
		// polls of one device would then end each other without a pause. An app takes any
		// other answer as a failure and waits before it asks again.
		writeErrorCode(w, http.StatusConflict, "poll_replaced", "a newer poll of this device took its place")
		return
	}
	if !ok {
		w.WriteHeader(http.StatusNoContent)
		return
	}
	writeJSON(w, 200, map[string]any{"command": cmd})
}

// pollCaps reads the poll's caps=a,b list: at most 8 short words, so a client cannot make
// the player list large.
func pollCaps(raw string) []string {
	var caps []string
	for _, c := range strings.Split(raw, ",") {
		c = strings.TrimSpace(c)
		if c == "" || len(c) > 32 {
			continue
		}
		if caps = append(caps, c); len(caps) == 8 {
			break
		}
	}
	return caps
}

// POST /v1/sessions/state {itemId, title?, positionMs, paused, seq?} -> 204. An empty
// itemId means the player stopped. seq orders the reports (see Hub.SetNowPlaying).
func (s *Server) sessionState(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	if p.DeviceID == "" {
		writeError(w, 400, "a device login is required")
		return
	}
	var body struct {
		sessions.NowPlaying
		Seq int64 `json:"seq"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&body); err != nil {
		writeError(w, 400, "invalid request body")
		return
	}
	now := &body.NowPlaying
	if body.ItemID == "" {
		now = nil
	}
	// "Now playing" hears it too, unless the report was out of date: the apps say paused
	// and stopped here, which their progress reports do not.
	if s.hub.SetNowPlaying(p.DeviceID, now, body.Seq) {
		if now == nil {
			s.board.Stop(p.DeviceID, "")
		} else if it, err := s.store.GetItemOrMoved(r.Context(), now.ItemID); err == nil && it != nil {
			paused := now.Paused
			s.board.Report(p.DeviceID, activity.Report{UserID: p.UserID, ScopeID: p.ScopeID, ItemID: it.ID, PositionMs: now.PositionMs, Paused: &paused})
		}
	}
	w.WriteHeader(http.StatusNoContent)
}

// GET /v1/sessions/players -> {players: [Player]}: the login's other connected players.
func (s *Server) sessionPlayers(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	writeJSON(w, 200, map[string]any{"players": s.hub.List(p.UserID, p.DeviceID)})
}

// POST /v1/sessions/players/{device}/command {type, itemId?, positionMs?, seconds?} -> 202,
// 404 when that player is not connected to this login.
func (s *Server) sessionCommand(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	var cmd sessions.Command
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&cmd); err != nil {
		writeError(w, 400, "invalid request body")
		return
	}
	switch cmd.Type {
	case "play":
		if cmd.ItemID == "" {
			writeError(w, 400, "play needs itemId")
			return
		}
	case "pause", "resume", "toggle", "seek", "seekBy", "next", "stop":
	default:
		writeError(w, 400, "unknown command type")
		return
	}
	if cmd.From == "" {
		cmd.From = r.URL.Query().Get("from")
	}
	target := chi.URLParam(r, "device")
	// The target must still be signed in: the hub may not have heard of a sign-out yet
	// (an idle device expired, or a poll that started just before it was signed out).
	if ok, err := s.store.DeviceSignedIn(r.Context(), p.UserID, target); err != nil {
		serverError(w, r, err)
		return
	} else if !ok {
		writeError(w, 404, "that player is not connected")
		return
	}
	if !s.hub.Send(target, p.UserID, cmd) {
		writeError(w, 404, "that player is not connected")
		return
	}
	w.WriteHeader(http.StatusAccepted)
}

// DeviceInfo is one device signed in with the login (Device Management), with whether it
// is the caller, connected right now, and what it plays.
type DeviceInfo struct {
	ID         string               `json:"id"`
	Name       string               `json:"name"`
	Client     string               `json:"client,omitempty"`
	LastSeen   time.Time            `json:"lastSeen"`
	CreatedAt  time.Time            `json:"createdAt"`
	Current    bool                 `json:"current"`
	Online     bool                 `json:"online"`
	IP         string               `json:"ip,omitempty"`
	Network    string               `json:"network,omitempty"` // home | tailscale | server | internet
	NowPlaying *sessions.NowPlaying `json:"nowPlaying,omitempty"`
}

// GET /v1/devices -> {devices: [DeviceInfo]}: every device signed in with this login, not
// just the players connected right now (/sessions/players is those, for "Play on").
func (s *Server) listDevices(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	devs, err := s.store.ListDevices(r.Context(), p.UserID)
	if err != nil {
		serverError(w, r, err)
		return
	}
	live := s.hub.Connected(p.UserID)
	out := make([]DeviceInfo, 0, len(devs))
	for _, d := range devs {
		info := DeviceInfo{ID: d.ID, Name: d.Name, Client: d.Client, LastSeen: d.LastSeen, CreatedAt: d.CreatedAt, Current: d.ID == p.DeviceID, IP: d.LastIP, Network: networkOf(d.LastIP)}
		if pl, ok := live[d.ID]; ok {
			info.Online, info.NowPlaying = true, pl.NowPlaying
			if pl.Name != "" {
				info.Name = pl.Name
			}
		}
		out = append(out, info)
	}
	writeJSON(w, 200, map[string]any{"devices": out})
}

// DELETE /v1/devices/{id}: sign one of the login's other devices out (its token stops
// working at once). The caller signs itself out with /auth/logout instead.
func (s *Server) deleteDevice(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	id := chi.URLParam(r, "id")
	if id == p.DeviceID {
		writeError(w, 400, "use Sign out to sign this device out")
		return
	}
	ok, err := s.store.DeleteUserDevice(r.Context(), p.UserID, id)
	if err != nil {
		serverError(w, r, err)
		return
	}
	if !ok {
		writeError(w, 404, "no such device")
		return
	}
	s.hub.Remove(id) // gone from "Play on" at once, not after its poll goes stale
	s.board.Forget(id)
	w.WriteHeader(http.StatusNoContent)
}

// networkOf names where an address is: this server, the home network, Tailscale, or the
// internet. The page shows this always and the address itself only on request.
func networkOf(ip string) string {
	p := net.ParseIP(strings.Trim(ip, "[] "))
	switch {
	case p == nil:
		return ""
	case p.IsLoopback():
		return "server"
	case tailnet.Contains(p):
		return "tailscale"
	case isLocalIP(ip):
		return "home"
	}
	return "internet"
}

var _, tailnet, _ = net.ParseCIDR("100.64.0.0/10")
