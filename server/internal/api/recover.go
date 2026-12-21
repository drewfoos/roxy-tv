package api

import (
	"fmt"
	"log/slog"
	"net/http"
	"runtime/debug"

	"github.com/go-chi/chi/v5"
	"github.com/roxy-media/roxy/server/internal/fault"
)

// recoverer answers a handler's panic as a failure of the server's own: the reference
// sentence, with the panic and its stack in the log under that reference and the route.
// chi's Recoverer answered a bare 500 with no body, and printed the stack on its own
// without the route: a person saw "500 POST /v1/…" and the owner had nothing to look up.
//
// It comes after requestLogger, whose writer says whether the answer had begun: one that
// had (a stream cut short by the panic) is not written over, only logged.
func recoverer(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		defer func() {
			v := recover()
			if v == nil {
				return
			}
			if v == http.ErrAbortHandler {
				panic(v) // the server's own way to drop a connection, not a failure
			}
			route := ""
			if rc := chi.RouteContext(r.Context()); rc != nil && rc.RoutePattern() != "" {
				route = r.Method + " " + rc.RoutePattern()
			}
			err := fmt.Errorf("panic: %v", v)
			stack := string(debug.Stack())
			if begun, ok := w.(interface{ Status() int }); ok && begun.Status() != 0 {
				slog.Error("request failed after its answer had begun", "ref", fault.Ref(), "method", r.Method, "path", r.URL.Path, "route", route, "err", err, "stack", stack)
				return
			}
			fault.Answer(w, r, "request failed", err, "route", route, "stack", stack)
		}()
		next.ServeHTTP(w, r)
	})
}
