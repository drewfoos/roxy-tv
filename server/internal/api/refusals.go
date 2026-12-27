package api

import (
	"errors"
	"log/slog"
	"net/http"
	"os"
	"strconv"
	"sync"
	"time"

	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/fault"
	"github.com/roxy-media/roxy/server/internal/safefs"
)

// The codes of refusals a player must tell apart (docs/api/errors.md).
const (
	codeFileGone        = "file_gone"        // the file (or the library's entry for it) is not there any more
	codeFileReplaced    = "file_replaced"    // another file is under that name than the one the media token was made for
	codeFileUnreadable  = "file_unreadable"  // the file is there and cannot be read, or is outside the media folders
	codeNotMedia        = "not_media"        // what is in the file's place is not media (a program, an archive)
	codeConversionsFull = "conversions_full" // every conversion place is taken
)

// conversionsFullWait is the Retry-After of conversions_full, in seconds: a place frees
// when a viewer stops or gives way (convlimit.go), as a rule within that.
const conversionsFullWait = 10

// refuseStart answers a play the server will not start or go on with (a stream, a
// conversion, a song, a file sent beside them): the refusal's code and words, and a
// reference in the answer and its X-Roxy-Ref header that is in the log with the reason,
// the route and the device. None of these was logged (the request log is DEBUG), so a
// person who saw "could not open this video (error 503)" left nothing the owner could
// find. A player that asks again and again (six reconnects in a minute) leaves one line:
// the same refusal of the same device for the same address within refusalNoteGap keeps
// the reference it was logged under.
func refuseStart(w http.ResponseWriter, r *http.Request, status int, code, words string, retryAfter int, attrs ...any) {
	device := ""
	if p := auth.PrincipalFrom(r.Context()); p != nil {
		device = p.DeviceID
		if device == "" {
			device = p.MediaDevice
		}
	}
	ref, fresh := refusals.note(device+"|"+r.Method+"|"+r.URL.Path+"|"+code, time.Now())
	if fresh {
		slog.Info("play refused", append([]any{"ref", ref, "reason", code, "status", status, "route", routeOf(r), "path", r.URL.Path, "device", device}, attrs...)...)
	}
	if retryAfter > 0 {
		w.Header().Set("Retry-After", strconv.Itoa(retryAfter))
	}
	fault.Write(w, status, map[string]any{"error": words, "code": code, "ref": ref})
}

// refusalNoteGap: how long a refusal logged stays the one later answers name.
const refusalNoteGap = time.Minute

// refusalNotesMax bounds what is remembered: past it, the oldest go.
const refusalNotesMax = 2048

type refusalNotes struct {
	mu   sync.Mutex
	seen map[string]refusalNote
}

type refusalNote struct {
	ref string
	at  time.Time
}

var refusals = &refusalNotes{seen: map[string]refusalNote{}}

// note is the reference of a refusal by its key, and whether it is new (to be logged).
func (n *refusalNotes) note(key string, now time.Time) (string, bool) {
	n.mu.Lock()
	defer n.mu.Unlock()
	if was, ok := n.seen[key]; ok && now.Sub(was.at) < refusalNoteGap {
		return was.ref, false
	}
	if len(n.seen) >= refusalNotesMax {
		for k, v := range n.seen {
			if now.Sub(v.at) >= refusalNoteGap {
				delete(n.seen, k)
			}
		}
		for k := range n.seen { // all fresh: any one goes (map order)
			if len(n.seen) < refusalNotesMax {
				break
			}
			delete(n.seen, k)
		}
	}
	ref := fault.Ref()
	n.seen[key] = refusalNote{ref: ref, at: now}
	return ref, true
}

// refuseFile answers a media file that could not be opened: gone (404), outside the
// media folders (403, as before), or there and unreadable (403; the system's reason is in
// the log, not the answer).
func refuseFile(w http.ResponseWriter, r *http.Request, path string, err error) {
	switch {
	case os.IsNotExist(err):
		refuseStart(w, r, http.StatusNotFound, codeFileGone, "This file is no longer on the server.", 0, "file", path)
	case errors.Is(err, safefs.ErrEscapes):
		refuseStart(w, r, http.StatusForbidden, codeFileUnreadable, "The server will not send this file: it lies outside the media folders.", 0, "file", path, "err", err)
	default:
		refuseStart(w, r, http.StatusForbidden, codeFileUnreadable, "The server cannot read this file.", 0, "file", path, "err", err)
	}
}

// sourceGone answers a play of a source the library no longer has (a file replaced or
// removed since the player read the item).
func sourceGone(w http.ResponseWriter, r *http.Request) {
	refuseStart(w, r, http.StatusNotFound, codeFileGone, "This video is no longer in the library.", 0)
}

// conversionsFull answers a conversion or a remux when every place for one is taken.
func conversionsFull(w http.ResponseWriter, r *http.Request, kind string) {
	refuseStart(w, r, http.StatusServiceUnavailable, codeConversionsFull,
		"The server is converting as many videos as it can. Try again when one of them ends.", conversionsFullWait, "kind", kind)
}
