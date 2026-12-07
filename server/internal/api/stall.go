package api

import (
	"net/http"
	"time"
)

// sendStall is how long one write of an answer may wait for its reader. A conversion's
// stream already had this limit (pipeStall); a file sent as it is had none, and nothing
// else had: a signed-in client that asked for a film, a song or a picture and then read
// nothing kept its connection, its handler and its open file for as long as it liked,
// and could ask as often as it liked. Every answer is now written under the limit: when
// a write has waited this long the connection is closed. A player that was only paused
// asks again from where it was (every player does after a dropped connection; they
// already had to for conversions). A variable so tests can shorten it.
var sendStall = pipeStall

// stallGuard writes every answer under sendStall. It wraps the connection's own writer,
// so it sees the writes of everything above it (the logger's, the compressor's).
func stallGuard(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		next.ServeHTTP(&stallWriter{ResponseWriter: w, rc: http.NewResponseController(w)}, r)
	})
}

type stallWriter struct {
	http.ResponseWriter
	rc *http.ResponseController
}

// The limit is set for this write and taken off after it: it must not be left standing
// for whatever is written later by something that does not come through here (the
// server's own last flush of an answer whose handler waited a long time first).
func (w *stallWriter) Write(p []byte) (int, error) {
	_ = w.rc.SetWriteDeadline(time.Now().Add(sendStall)) // not supported by every writer: then no limit
	n, err := w.ResponseWriter.Write(p)
	_ = w.rc.SetWriteDeadline(time.Time{})
	return n, err
}

func (w *stallWriter) Flush() {
	f, ok := w.ResponseWriter.(http.Flusher)
	if !ok {
		return
	}
	_ = w.rc.SetWriteDeadline(time.Now().Add(sendStall))
	f.Flush()
	_ = w.rc.SetWriteDeadline(time.Time{})
}

// Unwrap lets http.ResponseController reach the connection through this writer.
func (w *stallWriter) Unwrap() http.ResponseWriter { return w.ResponseWriter }
