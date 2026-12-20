package api

import (
	"bytes"
	"context"
	"encoding/json"
	"io"
	"net/http"
	"strconv"
	"strings"

	"github.com/go-chi/chi/v5"
	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

// Sonarr / Radarr webhooks (docs/api/arr-webhooks.md). The arr app is configured with a
// Webhook connection pointing at /v1/webhooks/sonarr or /radarr and an API key, either as
// the X-Api-Key header or ?api_key= in the URL. An API key or an admin token is required;
// an ordinary user's token is not enough to change the library.

func (s *Server) webhookGuard(w http.ResponseWriter, r *http.Request) bool {
	p := auth.PrincipalFrom(r.Context()) // userFrom() insists on a user; API keys are the point here
	if p == nil {
		writeError(w, 401, "unauthorized")
		return false
	}
	if !p.IsAPIKey && !p.IsAdmin {
		writeError(w, 403, "webhooks need an API key or an admin token")
		return false
	}
	if s.hooks == nil {
		writeError(w, 503, "webhooks not available")
		return false
	}
	return true
}

// POST /v1/webhooks/{source}  (source: sonarr | radarr) -> the recorded event
func (s *Server) webhook(w http.ResponseWriter, r *http.Request) {
	if !s.webhookGuard(w, r) {
		return
	}
	source := strings.ToLower(chi.URLParam(r, "source"))
	if source != "sonarr" && source != "radarr" {
		writeError(w, 404, "unknown source")
		return
	}
	body, big, err := readWebhookBody(w, r)
	if err != nil {
		writeError(w, 400, "body too large")
		return
	}
	ctx := r.Context()
	if big {
		defer func() { <-bigWebhooks }()
		// A notice this long is a rename of a long show: one ffprobe per file, minutes of
		// work, past what the arr waits for its answer. It is seen through even when the
		// arr has stopped waiting (cut off, half the show kept its old paths until a
		// scan), and ends only with the server.
		var cancel context.CancelFunc
		ctx, cancel = context.WithCancel(context.WithoutCancel(ctx))
		defer cancel()
		defer context.AfterFunc(s.base, cancel)()
	}
	// Grab, Download, ManualInteractionRequired...: request download status changes now.
	if s.discover != nil {
		s.discover.KickDownloads()
	}
	ev, err := s.hooks.Handle(ctx, source, body)
	if err != nil {
		refuse(w, r, 400, err)
		return
	}
	writeJSON(w, 200, ev)
}

// A notice is read up to webhookBodyMax. Sonarr's and Radarr's Rename carries every file
// renamed, with its media facts: about 1.1 kB a file (measured), so the 1 MiB this was
// refused a rename of about 970 files (a long-running show renamed in one go: a naming
// scheme changed on the day of a move), whose paths then stayed stale until a scan.
// 16 MiB is some 15,000 files. A notice under webhookBodySmall is read and handled as it
// always was. The larger cap is safe because: only an integration key
// or an admin reaches this route, under the rate limit; it is half the 32 MB every body
// is held to; a body past webhookBodySmall is read and handled one at a time
// (bigWebhooks), so at most one such body (and the double of it a growing read can hold
// for a moment) is in memory, whoever sends how many; and what is kept of it after the
// decoding is a few paths a file.
const (
	webhookBodySmall = 1 << 20
	webhookBodyMax   = 16 << 20
)

// bigWebhooks is the one place for a notice over webhookBodySmall.
var bigWebhooks = make(chan struct{}, 1)

// readWebhookBody reads a notice's body. big: it was over webhookBodySmall, and holds the
// place in bigWebhooks, which the caller gives back when it is done with the body.
func readWebhookBody(w http.ResponseWriter, r *http.Request) (body []byte, big bool, err error) {
	in := http.MaxBytesReader(w, r.Body, webhookBodyMax)
	head, err := io.ReadAll(io.LimitReader(in, webhookBodySmall+1))
	if err != nil || len(head) <= webhookBodySmall {
		return head, false, err
	}
	select {
	case bigWebhooks <- struct{}{}:
	case <-r.Context().Done():
		return nil, false, r.Context().Err()
	}
	buf := bytes.NewBuffer(head)
	if _, err := buf.ReadFrom(in); err != nil {
		<-bigWebhooks
		return nil, false, err
	}
	return buf.Bytes(), true, nil
}

// GET /v1/webhooks/events?limit= (admin) -> {events}
func (s *Server) webhookEvents(w http.ResponseWriter, r *http.Request) {
	if !s.requireAdmin(w, r) {
		return
	}
	limit, _ := strconv.Atoi(r.URL.Query().Get("limit"))
	events, err := s.store.ListWebhookEvents(r.Context(), limit)
	if err != nil {
		serverError(w, r, err)
		return
	}
	if events == nil {
		events = []store.WebhookEvent{} // [] not null: clients read .length
	}
	writeJSON(w, 200, map[string]any{"events": events})
}

// ---- API keys (admin): what the arr apps authenticate with ----

// GET /v1/auth/keys -> {keys: [{id, name, createdAt}]}
func (s *Server) listKeys(w http.ResponseWriter, r *http.Request) {
	if !s.requireAdmin(w, r) {
		return
	}
	keys, err := s.store.ListAPIKeys(r.Context())
	if err != nil {
		serverError(w, r, err)
		return
	}
	if keys == nil {
		keys = []model.APIKey{}
	}
	writeJSON(w, 200, map[string]any{"keys": keys})
}

// POST /v1/auth/keys {name} -> {id, name, token}: the token is shown once.
func (s *Server) createKey(w http.ResponseWriter, r *http.Request) {
	if !s.requireAdmin(w, r) {
		return
	}
	var body struct {
		Name string `json:"name"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&body); err != nil || strings.TrimSpace(body.Name) == "" {
		writeError(w, 400, "name required")
		return
	}
	k, err := s.authSvc.CreateAPIKey(r.Context(), strings.TrimSpace(body.Name))
	if err != nil {
		serverError(w, r, err)
		return
	}
	writeJSON(w, 200, map[string]any{"id": k.ID, "name": k.Name, "token": k.Token, "createdAt": k.CreatedAt})
}

// DELETE /v1/auth/keys/{id} -> 204
func (s *Server) deleteKey(w http.ResponseWriter, r *http.Request) {
	if !s.requireAdmin(w, r) {
		return
	}
	if err := s.store.DeleteAPIKeyByID(r.Context(), chi.URLParam(r, "id")); err != nil {
		serverError(w, r, err)
		return
	}
	w.WriteHeader(204)
}
