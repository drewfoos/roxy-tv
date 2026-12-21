package api

import (
	"crypto/rand"
	"crypto/subtle"
	"encoding/json"
	"log/slog"
	"net/http"
	"strings"
	"sync"
	"time"

	"github.com/go-chi/chi/v5"
	qrcode "github.com/skip2/go-qrcode"

	"github.com/roxy-media/roxy/server/internal/fault"
	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/safe"
)

// Signing a TV in from a phone. The TV asks for a link code and shows it as a QR code
// (a link into the web app) and as text; whoever is signed in on the phone opens the
// link, sees which device is asking and approves it; the TV, long-polling with the
// code's secret, receives a device token of its own and is signed in. Codes live ten
// minutes, in memory: a restart just makes the TV ask for a new one. An approved code
// then waits two more minutes for the TV to collect its token (see linkCollect).
//
//	POST /v1/link/start {client, device, deviceId, version}   (public)
//	  -> {code, secret, url, expiresIn}
//	GET  /v1/link/{code}/qr.png?secret=                       (public) the QR, 320 px
//	GET  /v1/link/{code}/wait?secret=                         (public) long-poll, up to 25 s
//	  -> {status: "pending"} | {status: "done", token, user, deviceId}
//	GET  /v1/link/{code}                                      (signed in) which device asks
//	POST /v1/link/{code}/approve                              (signed in) sign that device in

// codeLinkExpired: the sign-in code is not known (any more): it lived its ten minutes, was
// used, or the server restarted (codes are kept in memory). The device that showed it
// asks for a new one. Both of the code's sides answer it: the TV's wait and QR, and the
// phone's look and approval (which said it in two different sentences).
const codeLinkExpired = "link_expired"

const (
	linkTTL = 10 * time.Minute
	// linkCollect is how long an approved code waits for the device to collect its token.
	// The device polls, so an approval can land between two polls; when that was also the
	// code's last moment, the next poll found the code expired: the phone said "approved",
	// the TV said "expired", and a signed-in device nobody held the token of stayed in
	// the account's device list.
	linkCollect = 2 * time.Minute
	linkWaitMax = 25 * time.Second
	linkCodeLen = 6
	// Starting a code needs no sign-in, so the codes waiting are capped: per address
	// (a TV asks for one every ten minutes; a few people may share a router) and in all.
	// Without it anyone could fill the server's memory with codes at the rate limit.
	linkMaxPerAddress = 20
	linkMaxWaiting    = 2000
	linkAlphabet      = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789" // no 0/O, 1/I
)

type linkEntry struct {
	code      string
	secret    string
	client    auth.ClientInfo
	createdAt time.Time
	// Set by approve: what the TV receives once.
	token      string
	user       *model.User
	deviceID   string
	approvedAt time.Time
	done       chan struct{}
	// claimed: an approval is under way (or done). Checked and set under the store's lock,
	// so two approvals racing can't both issue a token and both close done (which panicked
	// while holding the lock and left every later /link request hanging).
	claimed bool
	// delivered: a waiter has taken the token. Checked and set under the store's lock, so
	// only one /wait ever receives it (several could be parked on done at once: a TV that
	// retried, or polled twice).
	delivered bool
}

// expired: an unapproved code after linkTTL; an approved one once linkCollect has passed
// since the approval (never while the approval is under way). Call with the store's lock.
func (e *linkEntry) expired(now time.Time) bool {
	if !e.claimed {
		return now.Sub(e.createdAt) > linkTTL
	}
	return !e.approvedAt.IsZero() && now.Sub(e.approvedAt) > linkCollect
}

type linkStore struct {
	mu      sync.Mutex
	entries map[string]*linkEntry
	now     func() time.Time
	// abandoned is told of a device whose token was issued by an approval and never
	// collected: nobody holds that token, so the device is signed out again.
	abandoned func(deviceID string)
}

func newLinkStore() *linkStore {
	ls := &linkStore{entries: map[string]*linkEntry{}, now: time.Now}
	safe.Go("link codes sweep", func() {
		for range time.Tick(time.Minute) {
			_ = safe.Do("link codes sweep", nil, ls.sweep)
		}
	})
	return ls
}

// sweep drops the expired codes.
func (ls *linkStore) sweep() {
	var uncollected []string
	ls.mu.Lock()
	now := ls.now()
	for k, e := range ls.entries {
		if !e.expired(now) {
			continue
		}
		delete(ls.entries, k)
		if e.token != "" && !e.delivered {
			e.delivered = true // a waiter still parked on it gets nothing either
			uncollected = append(uncollected, e.deviceID)
		}
	}
	abandoned := ls.abandoned
	ls.mu.Unlock()
	for _, id := range uncollected {
		if abandoned != nil {
			abandoned(id)
		}
	}
}

// roomFor: whether one more code may wait for this address. Call with the lock held.
func (ls *linkStore) roomFor(address string) bool {
	now, all, own := ls.now(), 0, 0
	for _, e := range ls.entries {
		if e.expired(now) {
			continue
		}
		all++
		if e.client.Address == address {
			own++
		}
	}
	return all < linkMaxWaiting && own < linkMaxPerAddress
}

func linkKey(code string) string { return strings.ToUpper(strings.ReplaceAll(code, "-", "")) }

func (ls *linkStore) get(code string) *linkEntry {
	ls.mu.Lock()
	defer ls.mu.Unlock()
	e := ls.entries[linkKey(code)]
	if e == nil || e.expired(ls.now()) {
		return nil
	}
	return e
}

// claim takes the code for one approval: nil and false when the code is unknown or
// expired, the entry and false when an approval has it already. Looked up and claimed
// under one lock, so a code cannot expire between the two.
func (ls *linkStore) claim(code string) (e *linkEntry, ok bool) {
	ls.mu.Lock()
	defer ls.mu.Unlock()
	e = ls.entries[linkKey(code)]
	if e == nil || e.expired(ls.now()) {
		return nil, false
	}
	if e.claimed {
		return e, false
	}
	e.claimed = true
	return e, true
}

// unclaim gives the code back after an approval that failed.
func (ls *linkStore) unclaim(e *linkEntry) {
	ls.mu.Lock()
	e.claimed = false
	ls.mu.Unlock()
}

// approve hands the claimed code its token and wakes the waiters. From here the device
// has linkCollect to collect it.
func (ls *linkStore) approve(e *linkEntry, token string, user *model.User, deviceID string) {
	ls.mu.Lock()
	e.token, e.user, e.deviceID, e.approvedAt = token, user, deviceID, ls.now()
	ls.mu.Unlock()
	close(e.done) // once: only the one claim gets here
}

func randomString(alphabet string, n int) string {
	b := make([]byte, n)
	if _, err := rand.Read(b); err != nil {
		panic(err)
	}
	for i := range b {
		b[i] = alphabet[int(b[i])%len(alphabet)]
	}
	return string(b)
}

// linkURL is where the phone goes: the advertised address when one is set (Docker,
// proxies), else the host this request came in on.
func (s *Server) linkURL(r *http.Request, code string) string {
	base := s.cfg.AdvertiseURL
	if base == "" {
		scheme := "http"
		if r.TLS != nil || strings.EqualFold(r.Header.Get("X-Forwarded-Proto"), "https") {
			scheme = "https"
		}
		base = scheme + "://" + r.Host
	}
	return strings.TrimRight(base, "/") + "/link/" + code
}

func (s *Server) linkStart(w http.ResponseWriter, r *http.Request) {
	var body struct {
		Client   string `json:"client"`
		Device   string `json:"device"`
		DeviceID string `json:"deviceId"`
		Version  string `json:"version"`
	}
	_ = json.NewDecoder(http.MaxBytesReader(w, r.Body, 8<<10)).Decode(&body)
	if len(body.Device) > 128 || len(body.Client) > 64 || len(body.DeviceID) > 128 || len(body.Version) > 64 {
		writeError(w, 400, "invalid request body")
		return
	}
	if body.Client == "" {
		body.Client = "Roxy TV"
	}
	if body.Device == "" {
		body.Device = "TV"
	}
	e := &linkEntry{
		secret:    randomString("abcdefghijklmnopqrstuvwxyz0123456789", 32),
		client:    auth.ClientInfo{Client: body.Client, Device: body.Device, DeviceID: body.DeviceID, Version: body.Version, Address: auth.RemoteIP(r)},
		createdAt: s.links.now(),
		done:      make(chan struct{}),
	}
	s.links.mu.Lock()
	if !s.links.roomFor(e.client.Address) {
		s.links.mu.Unlock()
		w.Header().Set("Retry-After", "60")
		writeErrorCode(w, http.StatusTooManyRequests, fault.CodeBusy, "Too many sign-in codes are waiting. Try again in a minute.")
		return
	}
	for {
		e.code = randomString(linkAlphabet, linkCodeLen)
		if _, taken := s.links.entries[e.code]; !taken {
			break
		}
	}
	s.links.entries[e.code] = e
	s.links.mu.Unlock()
	writeJSON(w, 200, map[string]any{
		"code":      e.code,
		"secret":    e.secret,
		"url":       s.linkURL(r, e.code),
		"expiresIn": int(linkTTL.Seconds()),
	})
}

// linkEntryFor finds the code and checks its secret; nil (and a 404) otherwise.
func (s *Server) linkEntryFor(w http.ResponseWriter, r *http.Request) *linkEntry {
	e := s.links.get(chi.URLParam(r, "code"))
	if e == nil || subtle.ConstantTimeCompare([]byte(e.secret), []byte(r.URL.Query().Get("secret"))) != 1 {
		writeErrorCode(w, 404, codeLinkExpired, "This code has expired. Ask for a new one.")
		return nil
	}
	return e
}

func (s *Server) linkQR(w http.ResponseWriter, r *http.Request) {
	e := s.linkEntryFor(w, r)
	if e == nil {
		return
	}
	png, err := qrcode.Encode(s.linkURL(r, e.code), qrcode.Medium, 320)
	if err != nil {
		serverError(w, r, err)
		return
	}
	w.Header().Set("Content-Type", "image/png")
	w.Header().Set("Cache-Control", "no-store")
	_, _ = w.Write(png)
}

func (s *Server) linkWait(w http.ResponseWriter, r *http.Request) {
	e := s.linkEntryFor(w, r)
	if e == nil {
		return
	}
	select {
	case <-e.done:
	case <-time.After(linkWaitMax):
		writeJSON(w, 200, map[string]any{"status": "pending"})
		return
	case <-r.Context().Done():
		return
	}
	// Handed over once. Every waiter parked on done wakes up; the first to get here takes the
	// token and the code is gone, the others are told it expired. Deleting the code alone
	// did not do it: they had all looked it up already.
	s.links.mu.Lock()
	if e.delivered {
		s.links.mu.Unlock()
		writeErrorCode(w, 404, codeLinkExpired, "This code has expired. Ask for a new one.")
		return
	}
	e.delivered = true
	token, user, deviceID := e.token, e.user, e.deviceID
	delete(s.links.entries, e.code)
	s.links.mu.Unlock()
	writeJSON(w, 200, map[string]any{"status": "done", "token": token, "user": userJSON(user), "deviceId": deviceID})
}

// GET /v1/link/{code}: the phone side asks which device wants in before approving.
func (s *Server) linkInfo(w http.ResponseWriter, r *http.Request) {
	e := s.links.get(chi.URLParam(r, "code"))
	if e == nil {
		writeErrorCode(w, 404, codeLinkExpired, "This code has expired. Ask the TV for a new one.")
		return
	}
	s.links.mu.Lock()
	approved := e.token != ""
	s.links.mu.Unlock()
	writeJSON(w, 200, map[string]any{
		"code":      e.code,
		"client":    e.client.Client,
		"device":    e.client.Device,
		"expiresIn": int((linkTTL - s.links.now().Sub(e.createdAt)).Seconds()),
		"approved":  approved,
		// Where the device asking is (home / tailscale / internet): a code started from the
		// internet and sent to someone as a link is the phishing case.
		"network": networkOf(e.client.Address),
	})
}

// POST /v1/link/{code}/approve: the signed-in user lends the device a token of its own.
func (s *Server) linkApprove(w http.ResponseWriter, r *http.Request) {
	p := auth.PrincipalFrom(r.Context())
	if p == nil || p.IsAPIKey || p.User == nil {
		writeError(w, 403, "sign in as a user to approve a device")
		return
	}
	e, ok := s.links.claim(chi.URLParam(r, "code"))
	if e == nil {
		writeErrorCode(w, 404, codeLinkExpired, "This code has expired. Ask the TV for a new one.")
		return
	}
	if !ok {
		writeError(w, 409, "already approved")
		return
	}
	d, token, err := s.authSvc.IssueToken(r.Context(), p.User, e.client)
	if err != nil {
		s.links.unclaim(e)
		serverError(w, r, err)
		return
	}
	s.links.approve(e, token, p.User, d.ID)
	slog.Info("device linked", "user", p.User.Name, "device", e.client.Device, "client", e.client.Client, "by", auth.RemoteIP(r))
	w.WriteHeader(204)
}
