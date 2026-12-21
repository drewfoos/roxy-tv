// Package fault answers a failure of the server's own (its database, its disk, a program
// it runs, a handler that panicked) in one form, wherever it happens: a reference that is
// in the answer, in its X-Roxy-Ref header and in the log line that says what really went
// wrong, a code a client tells the failure by, and words for people (docs/api/errors.md).
// The API (api.serverError) and the sign-in (auth's middleware) both answer through it:
// the middleware's answers used to carry no reference, so a device whose every request
// failed while the disk was full left nothing its owner could find in the log.
package fault

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"log/slog"
	"net/http"
	"strconv"
	"syscall"
	"time"

	"github.com/roxy-media/roxy/server/internal/store"
	"modernc.org/sqlite"
)

// RefHeader carries an error answer's reference, so that a reader who sees no body (a
// HEAD, a player that only reads the status) still has it.
const RefHeader = "X-Roxy-Ref"

// CodeHeader carries an error answer's code, for the same readers.
const CodeHeader = "X-Roxy-Code"

// The codes of the server's own failures (docs/api/errors.md).
const (
	// CodeServer: something of the server's own failed; the log says what, under the reference.
	CodeServer = "server_error"
	// CodeDiskFull: the server's disk is full, so nothing can be saved.
	CodeDiskFull = "disk_full"
	// CodeBusy: the server's database was held by something else for longer than a
	// request waits; asking again after Retry-After as a rule works.
	CodeBusy = "busy"
)

// BusyRetryAfter is the Retry-After of a CodeBusy answer, in seconds.
const BusyRetryAfter = 5

// SQLite's primary result codes (the extended ones carry them in their low byte).
const (
	sqliteBusy   = 5
	sqliteLocked = 6
	sqliteFull   = 13
)

// Ref is a short name for one failure, to find it in the log by.
func Ref() string {
	b := make([]byte, 4)
	if _, err := rand.Read(b); err != nil {
		return strconv.FormatInt(time.Now().UnixNano()&0xffffffff, 16)
	}
	return hex.EncodeToString(b)
}

// DiskFull: err is, or wraps, the disk's being full: SQLite's "database or disk is full",
// a write the system refused for want of room (or of the owner's quota), or what the
// store names a full disk where SQLite says "disk I/O error" (store.ErrDiskFull).
func DiskFull(err error) bool {
	var db *sqlite.Error
	if errors.As(err, &db) && db.Code()&0xff == sqliteFull {
		return true
	}
	return errors.Is(err, syscall.ENOSPC) || errors.Is(err, syscall.EDQUOT) || errors.Is(err, store.ErrDiskFull)
}

// Busy: err is SQLite giving up on a database something else held (another program
// with it open, as a `sqlite3` shell or the doctor).
func Busy(err error) bool {
	var db *sqlite.Error
	if errors.As(err, &db) {
		c := db.Code() & 0xff
		return c == sqliteBusy || c == sqliteLocked
	}
	return false
}

// Kind is the code and words of a failure of the server's own, with the reference in the
// words, and how long to wait before asking again (0: no Retry-After).
func Kind(err error, ref string) (code, words string, retryAfter int) {
	switch {
	case DiskFull(err):
		return CodeDiskFull, "The server's disk is full, so this could not be saved. Its owner needs to make room (reference " + ref + ").", 0
	case Busy(err):
		return CodeBusy, "The server is busy. Try again in a moment (reference " + ref + ").", BusyRetryAfter
	}
	return CodeServer, "Something went wrong on the server (reference " + ref + "). The server's log says what.", 0
}

// Answer writes what went wrong to the log under a new reference (at ERROR; at DEBUG when
// the asker has left, which as a rule is why it failed) with what, the request and attrs,
// and answers 500 {error, code, ref}: the words for people and the reference, never the
// error's own text (a query the database refused, a path on the disk). It returns the
// reference.
func Answer(w http.ResponseWriter, r *http.Request, what string, err error, attrs ...any) string {
	ref := Ref()
	all := append([]any{"ref", ref, "method", r.Method, "path", r.URL.Path}, attrs...)
	all = append(all, "err", err)
	if r.Context().Err() != nil {
		slog.Debug(what+" (the caller had left)", all...)
	} else {
		slog.Error(what, all...)
	}
	code, words, wait := Kind(err, ref)
	if wait > 0 {
		w.Header().Set("Retry-After", strconv.Itoa(wait))
	}
	Write(w, http.StatusInternalServerError, map[string]any{"error": words, "code": code, "ref": ref})
	return ref
}

// Write sends an error answer: the body as JSON, and its code and reference (when it has
// them) in the headers too.
func Write(w http.ResponseWriter, status int, body map[string]any) {
	h := w.Header()
	if code, ok := body["code"].(string); ok && code != "" {
		h.Set(CodeHeader, code)
	}
	if ref, ok := body["ref"].(string); ok && ref != "" {
		h.Set(RefHeader, ref)
	}
	h.Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	enc := json.NewEncoder(w)
	enc.SetEscapeHTML(false)
	_ = enc.Encode(body)
}
