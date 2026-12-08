package api

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"net/http"
	"strings"
)

// writeTagged answers a GET with JSON that a client may keep. The answer carries a
// validator made of its own bytes (ETag); a client that sends it back (If-None-Match) is
// told 304, with no body, when what it holds is still what would be sent.
//
// The answer is worked out every time all the same: what is spared is the sending, which
// is what costs on a phone (a thousand songs are half a megabyte before compression), and
// the client's reading of it. A client that wants to spare the asking too compares the
// library's counters (GET /v1/music/version).
//
// "private, no-cache": kept by the one client and asked about before every use, never
// served stale and never by a cache between the two. The same address answers each
// profile differently, so the answer varies by who asks.
func writeTagged(w http.ResponseWriter, r *http.Request, v any) {
	var buf bytes.Buffer
	enc := json.NewEncoder(&buf)
	enc.SetEscapeHTML(false)
	if err := enc.Encode(v); err != nil {
		serverError(w, r, err)
		return
	}
	sum := sha256.Sum256(buf.Bytes())
	// Weak: the bytes on the wire differ with the compression the client asked for.
	tag := `W/"` + hex.EncodeToString(sum[:12]) + `"`
	h := w.Header()
	h.Set("ETag", tag)
	h.Set("Cache-Control", "private, no-cache")
	h.Add("Vary", "Authorization")
	h.Add("Vary", profileHeader)
	if (r.Method == http.MethodGet || r.Method == http.MethodHead) && tagMatches(r.Header.Get("If-None-Match"), tag) {
		w.WriteHeader(http.StatusNotModified)
		return
	}
	h.Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(http.StatusOK)
	_, _ = w.Write(buf.Bytes())
}

// profileHeader names the profile a request is for (auth.go reads it).
const profileHeader = "X-Roxy-Profile"

// tagMatches reports whether an If-None-Match header names tag: one of its validators is
// tag (a weak comparison: "W/" does not count), or it is "*".
func tagMatches(header, tag string) bool {
	bare := func(s string) string { return strings.TrimPrefix(strings.TrimSpace(s), "W/") }
	want := bare(tag)
	for _, one := range strings.Split(header, ",") {
		if one = strings.TrimSpace(one); one == "*" || (one != "" && bare(one) == want) {
			return true
		}
	}
	return false
}
