package api

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"testing"

	"github.com/go-chi/chi/v5"
	"github.com/roxy-media/roxy/server/internal/fault"
)

// A handler that panics is answered as any failure of the server's own: the reference
// sentence (chi's Recoverer sent a bare 500 with no body: "500 POST /v1/…" on the web),
// and the panic, its route and its stack in the log under the same reference.
func TestAPanicIsAnsweredWithAReference(t *testing.T) {
	log := captureLog(t)
	r := chi.NewRouter()
	r.Use(requestLogger) // as in the router: its writer says whether the answer had begun
	r.Use(recoverer)
	r.Post("/v1/music/playlists", func(http.ResponseWriter, *http.Request) {
		var m map[string]int
		m["boom"]++ // a nil map: a real panic
	})
	r.Get("/v1/stream/{id}", func(w http.ResponseWriter, _ *http.Request) {
		_, _ = w.Write([]byte("the first bytes of a film"))
		panic("cut short")
	})

	rec := httptest.NewRecorder()
	r.ServeHTTP(rec, httptest.NewRequest(http.MethodPost, "/v1/music/playlists", nil))
	var body struct{ Error, Code, Ref string }
	if err := json.Unmarshal(rec.Body.Bytes(), &body); err != nil || rec.Code != 500 || body.Ref == "" || body.Code != fault.CodeServer {
		t.Fatalf("%d %q", rec.Code, rec.Body.String())
	}
	if !strings.Contains(body.Error, body.Ref) || rec.Header().Get(fault.RefHeader) != body.Ref {
		t.Errorf("answer %+v, header %q", body, rec.Header().Get(fault.RefHeader))
	}
	for _, want := range []string{"ref=" + body.Ref, `route="POST /v1/music/playlists"`, "assignment to entry in nil map", "stack="} {
		if !strings.Contains(log.String(), want) {
			t.Errorf("the log has no %q:\n%s", want, log.String())
		}
	}

	// An answer that had begun is not written over: the film's bytes are not followed by JSON.
	rec = httptest.NewRecorder()
	r.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/v1/stream/x", nil))
	if rec.Body.String() != "the first bytes of a film" || !strings.Contains(log.String(), "cut short") {
		t.Errorf("a stream cut short by a panic: %d %q", rec.Code, rec.Body.String())
	}
}

// The router answers with that recoverer, not chi's.
func TestTheRouterRecoversWithAReference(t *testing.T) {
	src, err := os.ReadFile("router.go")
	if err != nil {
		t.Fatal(err)
	}
	if strings.Contains(string(src), "middleware.Recoverer") || !strings.Contains(string(src), "r.Use(recoverer)") {
		t.Error("router.go must use recoverer (recover.go), not chi's middleware.Recoverer")
	}
}
