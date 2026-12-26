package metadata

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// "There is no such season" is an answer, not a failure: taken for one, a show with a
// season TMDB does not have was never done with, and asked for again at every turn. The
// key is in no error, whatever the answer quotes.
func TestTMDBSaysThereIsNone(t *testing.T) {
	const key = "a-secret-key"
	status := http.StatusNotFound
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(status)
		fmt.Fprintf(w, `{"status_code":34,"asked":%q}`, r.URL.String())
	}))
	defer srv.Close()
	ctx := context.Background()
	tm := NewTMDBAt(key, srv.URL)
	series := &Result{Provider: "tmdb", ID: "7"}
	if se, err := tm.Episodes(ctx, series, 3); se != nil || err != nil {
		t.Errorf("a season TMDB does not have: %v, %v", se, err)
	}
	if r, err := tm.Match(ctx, &model.Item{Type: model.TypeMovie, Title: "x", ProviderIDs: map[string]string{"tmdb": "7"}}, Hints{}); r != nil || err != nil {
		t.Errorf("a film TMDB does not have: %v, %v", r, err)
	}
	if names, err := tm.OtherNames(ctx, "7", false); names != nil || err != nil {
		t.Errorf("the names of a title TMDB does not have: %v, %v", names, err)
	}
	status = http.StatusForbidden
	if _, err := tm.Episodes(ctx, series, 3); err == nil || strings.Contains(err.Error(), key) || !strings.Contains(err.Error(), "403") {
		t.Errorf("refused: %v", err)
	}
	srv.Close() // nobody there: the error quotes the address
	if _, err := tm.Episodes(ctx, series, 3); err == nil || strings.Contains(err.Error(), key) {
		t.Errorf("nobody there: %v", err)
	}
}
