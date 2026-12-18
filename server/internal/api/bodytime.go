package api

import (
	"errors"
	"io"
	"net"
	"net/http"
	"os"
	"time"
)

// RequestReadTime is how long the server gives a request to arrive, its body included
// (http.Server.ReadTimeout: cmd/roxy sets it from here). A body that goes on arriving
// is given more (bodyArriving).
const RequestReadTime = 2 * time.Minute

// bodyMinRate is the least a body must average, in bytes a second, to be given more time
// than RequestReadTime: a slow line is far above it (a piece of an imported listening
// history over 40 KB/s was cut at two minutes, 4.9 of its 7.6 MB in), and a body that
// trickles to hold a connection open is far below it. (Variables for the tests' sake.)
var (
	bodyMinRate int64 = 1 << 10
	bodyGrace         = RequestReadTime
)

// bodyArriving moves the connection's read deadline on as a request's body arrives: the
// whole request had RequestReadTime, so a large body on a slow line was cut half-way and
// answered "invalid request body". Each read that brings bytes sets the deadline to the
// earlier of two: the grace plus a second for every bodyMinRate bytes read so far,
// counted from when the request came (a body that crawls is cut as soon as it falls
// behind), and the grace from now (a body that stops is cut the grace after its last
// bytes, however much came before). Neither is ever before the deadline the request had.
// The deadline for a request's line and headers (ReadHeaderTimeout) is not touched.
type bodyArriving struct {
	io.ReadCloser
	rc    *http.ResponseController
	start time.Time
	read  int64
}

func (b *bodyArriving) Read(p []byte) (int, error) {
	n, err := b.ReadCloser.Read(p)
	b.read += int64(n)
	// Not once the body has ended (err set): the server then reads on its own to see the
	// connection close, with no deadline, and one set after that would end the request.
	if n > 0 && err == nil {
		deadline := b.start.Add(bodyGrace + time.Duration(b.read)*time.Second/time.Duration(bodyMinRate))
		if quiet := time.Now().Add(bodyGrace); quiet.Before(deadline) {
			deadline = quiet
		}
		_ = b.rc.SetReadDeadline(deadline)
	}
	return n, err
}

// bodyTimedOut: a request's body stopped arriving before it ended (the read deadline
// passed).
func bodyTimedOut(err error) bool {
	var ne net.Error
	return errors.Is(err, os.ErrDeadlineExceeded) || (errors.As(err, &ne) && ne.Timeout())
}

// badBody answers a request whose body could not be read: 408 when it stopped arriving
// (a slow or broken line, not a broken file), else 400.
func badBody(w http.ResponseWriter, err error) {
	if bodyTimedOut(err) {
		writeErrorCode(w, http.StatusRequestTimeout, "body_timeout", "the request's body stopped arriving before its end (timed out); try again")
		return
	}
	writeError(w, http.StatusBadRequest, "invalid request body")
}
