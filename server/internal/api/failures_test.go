package api

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"strconv"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/fault"
	"github.com/roxy-media/roxy/server/internal/model"
)

// errorAnswer is an error answer's body, as every client reads it.
type errorAnswer struct {
	Error  string `json:"error"`
	Code   string `json:"code"`
	Ref    string `json:"ref"`
	Reason string `json:"reason"`
}

func answerOf(t *testing.T, body []byte) errorAnswer {
	t.Helper()
	var a errorAnswer
	if err := json.Unmarshal(body, &a); err != nil {
		t.Fatalf("not an error answer: %q", body)
	}
	return a
}

// fillTheDisk holds the store's database to the pages it has: from here, a write that
// needs one more page fails as on a full disk (SQLite's "database or disk is full").
func fillTheDisk(t *testing.T, w *authWorld) {
	t.Helper()
	ctx := context.Background()
	var pages int
	if err := w.st.DB().QueryRowContext(ctx, `PRAGMA page_count`).Scan(&pages); err != nil {
		t.Fatal(err)
	}
	if _, err := w.st.DB().ExecContext(ctx, `PRAGMA max_page_count = `+strconv.Itoa(pages)); err != nil {
		t.Fatal(err)
	}
}

// A full disk is said as one: every save answers the server's failure with the code
// disk_full and a reference, and the log has the cause under it. And a device whose
// first request comes while the disk is full (its login has no profile yet, which that
// request makes) gets the same, with a reference: it got "The server could not read the
// profile. Its log says why." on every call, reads too, and the log line had no
// reference (EC-8).
func TestAFullDiskIsSaidAndReferenced(t *testing.T) {
	log := captureLog(t)
	w := newAuthWorld(t)
	ctx := context.Background()
	// A login made before the disk filled, whose first request comes after: its default
	// profile is made by that request (a long name: more than a page, so it needs pages of its own).
	late := &model.User{ID: "late", Name: "late-" + strings.Repeat("x", 9000), Role: model.RoleBasic}
	if err := w.st.CreateUser(ctx, late); err != nil {
		t.Fatal(err)
	}
	_, lateTok, err := w.authSvc.IssueToken(ctx, late, auth.ClientInfo{Client: "test", DeviceID: "late-tv"})
	if err != nil {
		t.Fatal(err)
	}
	fillTheDisk(t, w)

	// Saves: playlists, with long names, until one no longer fits.
	saved := 0
	var full errorAnswer
	for i := 0; i < 400 && full.Code == ""; i++ {
		rec := w.do(http.MethodPost, "/v1/music/playlists", func(r *http.Request) {
			bearer(w.aliceTok)(r)
			r.Body = io.NopCloser(strings.NewReader(`{"name":"` + strconv.Itoa(i) + strings.Repeat(" y", 90) + `"}`))
		})
		switch {
		case rec.Code < 300:
			saved++
		case rec.Code == 500:
			full = answerOf(t, rec.Body.Bytes())
			if rec.Header().Get(fault.RefHeader) != full.Ref || rec.Header().Get(fault.CodeHeader) != fault.CodeDiskFull {
				t.Errorf("headers: %v", rec.Header())
			}
		default:
			t.Fatalf("playlist %d: %d %s", i, rec.Code, rec.Body)
		}
	}
	if full.Code != fault.CodeDiskFull || full.Ref == "" || !strings.Contains(full.Error, "disk is full") || !strings.Contains(full.Error, full.Ref) {
		t.Fatalf("after %d saves: %+v", saved, full)
	}
	if !strings.Contains(log.String(), "ref="+full.Ref) || !strings.Contains(log.String(), "full") {
		t.Errorf("the log has no line under %s:\n%s", full.Ref, log.String())
	}

	// The device whose first request comes now: a read, answered with the code and a
	// reference that is in the log.
	rec := w.do(http.MethodGet, "/v1/home", bearer(lateTok))
	first := answerOf(t, rec.Body.Bytes())
	if rec.Code != 500 || first.Code != fault.CodeDiskFull || first.Ref == "" || rec.Header().Get(fault.RefHeader) != first.Ref {
		t.Fatalf("a new device's first request: %d %v %s", rec.Code, rec.Header(), rec.Body)
	}
	if !strings.Contains(log.String(), "ref="+first.Ref) || !strings.Contains(log.String(), "auth: the profile could not be read") {
		t.Errorf("the log has no line under %s:\n%s", first.Ref, log.String())
	}
}

// First-time setup whose database fails says so, with a reference: it said "this server
// is already set up; sign in instead" (409), and its owner went to a sign-in that had no
// account to sign in with (EC-11).
func TestSetupWhoseDatabaseFailsSaysSo(t *testing.T) {
	h, st, _ := newBareServer(t)
	st.Close()
	rec := setupTry(t, h, "192.168.1.50:4000", "any code")
	a := answerOf(t, rec.Body.Bytes())
	if rec.Code != 500 || a.Code != fault.CodeServer || a.Ref == "" || strings.Contains(a.Error, "already set up") {
		t.Errorf("setup on a failing database: %d %s", rec.Code, rec.Body)
	}
}
