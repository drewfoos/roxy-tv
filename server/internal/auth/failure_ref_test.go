package auth

import (
	"bytes"
	"encoding/json"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/fault"
)

// When the sign-in cannot look the caller up (the database fails), the answer is the
// server's own failure in the form every other one has: a reference in the body and its
// header, and the cause in the log under it. It was a fixed sentence with no reference,
// and the log line had none either: what every request of a device got while the disk
// was full, with nothing its owner could find.
func TestASignInThatFailsCarriesAReference(t *testing.T) {
	s, st, _, _, tok := credFixture(t)
	var log bytes.Buffer
	was := slog.Default()
	slog.SetDefault(slog.New(slog.NewTextHandler(&log, nil)))
	t.Cleanup(func() { slog.SetDefault(was) })
	st.Close() // every look-up fails from here

	h := s.Middleware(true)(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { t.Error("served") }))
	for _, method := range []string{http.MethodGet, http.MethodHead} {
		r := httptest.NewRequest(method, "/v1/stream/abc", nil)
		r.Header.Set("Authorization", "Bearer "+tok)
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, r)
		ref := rec.Header().Get(fault.RefHeader)
		if rec.Code != 500 || ref == "" || rec.Header().Get(fault.CodeHeader) != fault.CodeServer {
			t.Fatalf("%s: %d %v %s", method, rec.Code, rec.Header(), rec.Body.String())
		}
		var body struct{ Error, Code, Ref string }
		if err := json.Unmarshal(rec.Body.Bytes(), &body); err != nil || body.Ref != ref || !strings.Contains(body.Error, ref) {
			t.Errorf("%s: %s", method, rec.Body.String())
		}
		if !strings.Contains(log.String(), "ref="+ref) || !strings.Contains(log.String(), "auth: the caller could not be looked up") {
			t.Errorf("%s: the log has no line under %s:\n%s", method, ref, log.String())
		}
	}
}
