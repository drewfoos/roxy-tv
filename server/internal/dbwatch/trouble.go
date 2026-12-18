package dbwatch

import (
	"errors"
	"time"
)

// Trouble is what the statements say of the database itself, as against a statement that
// was wrong or a caller that left: its pages do not read (corrupt), its disk is full, the
// disk answers with errors, or it cannot be written. Every write failing with "database
// or disk is full" went on with nothing in the server saying so (the health check said
// "ok" throughout): the last such error is kept, with the statement it came from, until
// that statement goes through again or a while has passed (Trouble's within).
type trouble struct {
	kind string // "corrupt", "full", "io", "readonly"
	text string // the statement it came from, as noted (Shape), or "COMMIT"
	at   time.Time
}

// troubleKind names an error SQLite gave about the database itself, "" for any other.
// (By its result code: the driver's error says it as Code(), the primary code in its
// lowest byte.)
func troubleKind(err error) string {
	var coded interface{ Code() int }
	if err == nil || !errors.As(err, &coded) {
		return ""
	}
	switch coded.Code() & 0xff {
	case 11, 26: // SQLITE_CORRUPT, SQLITE_NOTADB
		return "corrupt"
	case 13: // SQLITE_FULL
		return "full"
	case 10: // SQLITE_IOERR
		return "io"
	case 8, 14: // SQLITE_READONLY, SQLITE_CANTOPEN
		return "readonly"
	}
	return ""
}

// seen notes what a statement's run says of the database: trouble is kept, and the same
// statement going through clears it. Call with w.mu held.
func (w *Watch) seen(text string, err error) {
	if kind := troubleKind(err); kind != "" {
		w.trouble = trouble{kind: kind, text: text, at: w.now()}
		return
	}
	if err == nil && w.trouble.kind != "" && w.trouble.text == text {
		w.trouble = trouble{}
	}
}

// Trouble is the kind of the last trouble the statements met ("corrupt", "full", "io",
// "readonly"), and when, if it was within the last within and the statement it came
// from has not gone through since; "" when there was none.
func (w *Watch) Trouble(within time.Duration) (kind string, at time.Time) {
	w.mu.Lock()
	defer w.mu.Unlock()
	if w.trouble.kind == "" || w.now().Sub(w.trouble.at) > within {
		return "", time.Time{}
	}
	return w.trouble.kind, w.trouble.at
}
