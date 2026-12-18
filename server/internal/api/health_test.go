package api

import (
	"context"
	"encoding/json"
	"net/http"
	"os"
	"path/filepath"
	"reflect"
	"strconv"
	"strings"
	"testing"
	"time"
)

// /healthz said "ok" with the disk full, every write failing, the database malformed and
// the media drive gone: the monitor watching it saw nothing. ?deep=1 says what is wrong,
// in a word each and never a path; /healthz itself is as it always was.
func TestHealthSaysWhatIsWrong(t *testing.T) {
	w := newAuthWorld(t)
	oldWait := healthWait
	healthWait = 300 * time.Millisecond
	t.Cleanup(func() { healthWait = oldWait })
	media := filepath.Join(filepath.Dir(w.cfg.DataDir), "media") // (the world's media is beside its data)
	deep := func() (int, []string, string) {
		t.Helper()
		rec := w.do(http.MethodGet, "/healthz?deep=1", nil)
		var got struct {
			Status   string   `json:"status"`
			Problems []string `json:"problems"`
		}
		if err := json.Unmarshal(rec.Body.Bytes(), &got); err != nil {
			t.Fatalf("%d %s: %v", rec.Code, rec.Body, err)
		}
		for _, secret := range []string{w.cfg.DataDir, media, "/"} {
			if strings.Contains(rec.Body.String(), secret) {
				t.Errorf("the answer names a path: %s", rec.Body)
			}
		}
		if rec.Header().Get("Access-Control-Allow-Origin") != "*" {
			t.Errorf("no CORS on the deep answer: a monitor page could not read it")
		}
		if (rec.Code == 200) != (got.Status == "ok") || (rec.Code != 200 && (rec.Code != 503 || got.Status != "failing")) {
			t.Errorf("answered %d with status %q", rec.Code, got.Status)
		}
		return rec.Code, got.Problems, got.Status
	}
	want := func(what string, problems ...string) {
		t.Helper()
		code, got, _ := deep()
		if len(problems) == 0 {
			if code != 200 || len(got) != 0 {
				t.Errorf("%s: %d %v, want 200 and nothing wrong", what, code, got)
			}
			return
		}
		if code != 503 || !reflect.DeepEqual(got, problems) {
			t.Errorf("%s: %d %v, want 503 %v", what, code, got, problems)
		}
	}

	// The plain answer keeps its shape, whatever the deep one says.
	plain := w.do(http.MethodGet, "/healthz", nil)
	var shape map[string]any
	if err := json.Unmarshal(plain.Body.Bytes(), &shape); err != nil || plain.Code != 200 || shape["status"] != "ok" || shape["uptime"] == nil || len(shape) != 2 {
		t.Fatalf("plain /healthz: %d %s", plain.Code, plain.Body)
	}

	start := time.Now()
	want("a server with nothing wrong")
	t.Logf("a deep look took %v", time.Since(start))

	// The media drive away: the library's folder is not there.
	if err := os.Rename(media, media+".away"); err != nil {
		t.Fatal(err)
	}
	want("the library's folder gone", problemLibrary)
	if err := os.Rename(media+".away", media); err != nil {
		t.Fatal(err)
	}
	want("the folder back")

	// The drive away and a stand-in folder in its place: the scan finds no media where
	// files are recorded and leaves the library alone.
	if err := os.Rename(media, media+".away"); err != nil {
		t.Fatal(err)
	}
	if err := os.Mkdir(media, 0o755); err != nil {
		t.Fatal(err)
	}
	if rec := w.do(http.MethodPost, "/v1/library/scan", bearer(w.adminTok)); rec.Code != http.StatusAccepted {
		t.Fatalf("scan: %d %s", rec.Code, rec.Body)
	}
	for deadline := time.Now().Add(5 * time.Second); ; {
		if rec := w.do(http.MethodGet, "/v1/library/manage", bearer(w.adminTok)); strings.Contains(rec.Body.String(), `"emptyLibraries":[{`) {
			break
		} else if time.Now().After(deadline) {
			t.Fatalf("the scan did not leave the library alone: %s", rec.Body)
		}
		time.Sleep(20 * time.Millisecond)
	}
	want("a library left alone as empty", problemLibrary)
	os.Remove(media)
	if err := os.Rename(media+".away", media); err != nil {
		t.Fatal(err)
	}
	if rec := w.do(http.MethodPost, "/v1/library/scan", bearer(w.adminTok)); rec.Code != http.StatusAccepted {
		t.Fatalf("scan: %d %s", rec.Code, rec.Body)
	}
	for deadline := time.Now().Add(5 * time.Second); ; {
		if rec := w.do(http.MethodGet, "/v1/library/manage", bearer(w.adminTok)); strings.Contains(rec.Body.String(), `"emptyLibraries":[]`) && !strings.Contains(rec.Body.String(), `"scanning":true`) {
			break
		} else if time.Now().After(deadline) {
			t.Fatalf("the library is still left alone: %s", rec.Body)
		}
		time.Sleep(20 * time.Millisecond)
	}
	want("the drive back and scanned")

	// The disk nearly full.
	old := diskFloor
	diskFloor = 1 << 62
	want("less room than the floor", problemDisk)
	diskFloor = old

	// Every write that needs a new page fails: the database's statements said "full".
	ctx := context.Background()
	db := w.st.DB()
	var pages int
	if err := db.QueryRowContext(ctx, `PRAGMA page_count`).Scan(&pages); err != nil {
		t.Fatal(err)
	}
	if _, err := db.ExecContext(ctx, `PRAGMA max_page_count = `+strconv.Itoa(pages)); err != nil {
		t.Fatal(err)
	}
	grow := `INSERT OR REPLACE INTO settings (key, value, updated_at) VALUES ('health.test', hex(randomblob(200000)), 'now')`
	if _, err := db.ExecContext(ctx, grow); err == nil {
		t.Fatal("the database grew past max_page_count: the test cannot make a write fail")
	}
	want("writes failing for a full database", problemDatabase)
	// The same write goes through once there is room: the trouble is over.
	if _, err := db.ExecContext(ctx, `PRAGMA max_page_count = 1000000000`); err != nil {
		t.Fatal(err)
	}
	if _, err := db.ExecContext(ctx, grow); err != nil {
		t.Fatal(err)
	}
	want("the write going through again")

	// The write lock cannot be had: something holds the one connection that writes.
	tx, err := db.BeginTx(ctx, nil)
	if err != nil {
		t.Fatal(err)
	}
	want("the writing connection held", problemDatabase)
	tx.Rollback()
	want("the connection let go")

	// An upgrade of the database begun and not done.
	note := w.cfg.DBPath() + ".upgrading"
	if err := os.WriteFile(note, []byte(`{"copy":"x","from":"y","started":"z"}`), 0o600); err != nil {
		t.Fatal(err)
	}
	want("an upgrade's note beside the database", problemMigration)
	os.Remove(note)
	want("the note gone")
}
