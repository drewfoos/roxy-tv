package api

import (
	"context"
	"encoding/json"
	"net/http"
	"os"
	"strings"
	"testing"
	"time"
)

// A file replaced under its own name keeps its source's id, and a player in the middle of
// the old one asked for the rest of it and was sent the new one's bytes from there: a broken
// picture, then a wait for ever (measured 2026-12-27). A media token is for the file that was
// there when it was made; for another one it is refused, as a token that ran out is, and the
// next token opens the new file.
func TestAMediaTokenIsForTheFileThatWasThere(t *testing.T) {
	w := newAuthWorld(t)
	src, err := w.st.GetSource(context.Background(), "src1")
	if err != nil || src == nil {
		t.Fatal(err)
	}
	path := src.Parts[0].Path
	token := func() string {
		var a struct{ Token string }
		rec := w.do(http.MethodGet, "/v1/sources/src1/token", bearer(w.aliceTok))
		if err := json.Unmarshal(rec.Body.Bytes(), &a); err != nil || rec.Code != 200 {
			t.Fatalf("a media token: %d %s", rec.Code, rec.Body.String())
		}
		return a.Token
	}
	ask := func(method, at, mt string) int {
		return w.do(method, at, func(r *http.Request) {
			r.Header.Set("X-Roxy-Media-Token", mt)
			r.Header.Set("Range", "bytes=1-3")
		}).Code
	}
	const stream, conversion, remux = "/v1/stream/src1", "/v1/sources/src1/transcode?height=480&bitrate=600&start=0", "/v1/sources/src1/remux?start=0"
	old := token()
	if c := ask(http.MethodGet, stream, old); c != 206 {
		t.Fatalf("the file its token was made for: %d", c)
	}
	// Written again as it was (its time moved within the second, as a file system that
	// rounds times does): the same file.
	was, err := os.Stat(path)
	if err != nil {
		t.Fatal(err)
	}
	if err := os.Chtimes(path, time.Time{}, was.ModTime().Truncate(time.Second)); err != nil {
		t.Fatal(err)
	}
	if c := ask(http.MethodGet, stream, old); c != 206 {
		t.Errorf("the same file, its time rounded: %d", c)
	}

	body, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, append(body, strings.Repeat("more", 100)...), 0o644); err != nil {
		t.Fatal(err)
	}
	withToken := func(r *http.Request) { r.Header.Set("X-Roxy-Media-Token", old) }
	coded(t, "another file under its name", w.do(http.MethodGet, stream, withToken), 403, codeFileReplaced)
	coded(t, "asked about with HEAD", w.do(http.MethodHead, stream, withToken), 403, codeFileReplaced)
	coded(t, "a conversion of it", w.do(http.MethodGet, conversion, withToken), 403, codeFileReplaced)
	coded(t, "a remux of it", w.do(http.MethodGet, remux, withToken), 403, codeFileReplaced)
	if c := ask(http.MethodGet, stream, token()); c != 206 {
		t.Errorf("the new file with a new token: %d", c)
	}
	// A sign-in is for no one file (a download: it has the ETag for that), nor is a token
	// from a server that did not say.
	if c := w.do(http.MethodGet, stream, bearer(w.aliceTok)).Code; c != 200 {
		t.Errorf("the new file with a sign-in: %d", c)
	}
	before, _, err := w.authSvc.NewMediaToken(context.Background(), "src1", w.alice.ID, w.aliceDev.ID, "")
	if err != nil {
		t.Fatal(err)
	}
	if c := ask(http.MethodGet, stream, before); c != 206 {
		t.Errorf("a token that names no file: %d", c)
	}
	// Gone altogether, it is gone, whatever the token was for.
	if err := os.Remove(path); err != nil {
		t.Fatal(err)
	}
	coded(t, "gone", w.do(http.MethodGet, stream, withToken), 404, codeFileGone)
	if token() == "" {
		t.Error("no token for a source whose file cannot be looked at: the stream says what is wrong")
	}
}
