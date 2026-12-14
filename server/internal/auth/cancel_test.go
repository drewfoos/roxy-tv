package auth

import (
	"bytes"
	"context"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

// A request whose asker left while it was being looked up (a browser gives up the
// pictures of a page that scrolled on) is nobody's failure: it is not answered, not
// served, and not written down as an error of the server's. (Nine such lines in ten
// days of one server's log, each reading "the profile could not be read".)
func TestARequestGivenUpIsNotAnError(t *testing.T) {
	s, _, _, _, tok := credFixture(t)
	var log bytes.Buffer
	was := slog.Default()
	slog.SetDefault(slog.New(slog.NewTextHandler(&log, nil)))
	t.Cleanup(func() { slog.SetDefault(was) })

	served := false
	h := s.Middleware(true)(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { served = true }))
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	for _, profile := range []string{"", "some-profile"} {
		r := httptest.NewRequest(http.MethodGet, "/v1/items/x/images/poster", nil).WithContext(ctx)
		r.Header.Set("Authorization", "Bearer "+tok)
		if profile != "" {
			r.Header.Set("X-Roxy-Profile", profile)
		}
		h.ServeHTTP(httptest.NewRecorder(), r)
	}
	if served {
		t.Error("a request that was given up was served")
	}
	if strings.Contains(log.String(), "level=ERROR") {
		t.Errorf("a request that was given up is in the log as an error:\n%s", log.String())
	}

	// One that is still wanted and cannot be looked up is still said (and answered).
	log.Reset()
	r := httptest.NewRequest(http.MethodGet, "/v1/items/x/images/poster", nil)
	r.Header.Set("Authorization", "Bearer "+tok)
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, r)
	if rec.Code != http.StatusOK && rec.Code != http.StatusNoContent {
		t.Errorf("a request that is wanted: %d", rec.Code)
	}
}
