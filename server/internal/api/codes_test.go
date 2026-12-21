package api

import (
	"context"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/go-chi/chi/v5"
	"github.com/roxy-media/roxy/server/internal/arr"
	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/discover"
	"github.com/roxy-media/roxy/server/internal/fault"
	"github.com/roxy-media/roxy/server/internal/metadata"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

// withBody sets a request's JSON body.
func withBody(set func(*http.Request), body string) func(*http.Request) {
	return func(r *http.Request) {
		if set != nil {
			set(r)
		}
		r.Body = io.NopCloser(strings.NewReader(body))
		r.Header.Set("Content-Type", "application/json")
	}
}

// coded checks an error answer's status, code and headers, and returns its body.
func coded(t *testing.T, what string, rec *httptest.ResponseRecorder, status int, code string) errorAnswer {
	t.Helper()
	if rec.Code != status || rec.Header().Get(fault.CodeHeader) != code {
		t.Errorf("%s: %d %s %q, want %d %s", what, rec.Code, rec.Header().Get(fault.CodeHeader), rec.Body.String(), status, code)
		return errorAnswer{}
	}
	if rec.Body.Len() == 0 { // a HEAD: the headers alone
		return errorAnswer{Code: code, Ref: rec.Header().Get(fault.RefHeader)}
	}
	a := answerOf(t, rec.Body.Bytes())
	if a.Code != code || a.Error == "" {
		t.Errorf("%s: %q", what, rec.Body.String())
	}
	if a.Ref != rec.Header().Get(fault.RefHeader) {
		t.Errorf("%s: the body's reference %q is not the header's %q", what, a.Ref, rec.Header().Get(fault.RefHeader))
	}
	return a
}

// A play the server refuses says why by its code (the file gone, unreadable, every
// conversion place taken), carries a reference (a HEAD in its header), and the refusal is
// in the log under it once, however often the player asks again: none of these was
// logged, so "could not open this video (error 503)" on a TV left the owner nothing to
// find (EC-9, WP-16). The answers' statuses are what they were.
func TestRefusedPlaysAreNamedReferencedAndLogged(t *testing.T) {
	log := captureLog(t)
	w := newAuthWorld(t)

	// The file of src2 deleted from the disk.
	src2, err := w.st.GetSource(context.Background(), "src2")
	if err != nil || src2 == nil {
		t.Fatal(err)
	}
	if err := os.Remove(src2.Parts[0].Path); err != nil {
		t.Fatal(err)
	}
	first := coded(t, "a deleted file", w.do(http.MethodGet, "/v1/stream/src2", bearer(w.aliceTok)), 404, codeFileGone)
	if first.Ref == "" || strings.Contains(first.Error, src2.Parts[0].Path) || strings.Contains(first.Error, "/") {
		t.Errorf("a deleted file: %+v", first)
	}
	again := coded(t, "asked again", w.do(http.MethodGet, "/v1/stream/src2", bearer(w.aliceTok)), 404, codeFileGone)
	head := coded(t, "a HEAD", w.do(http.MethodHead, "/v1/stream/src2", bearer(w.aliceTok)), 404, codeFileGone)
	if again.Ref != first.Ref || head.Ref == "" {
		t.Errorf("references: %q, again %q, HEAD %q", first.Ref, again.Ref, head.Ref)
	}
	if n := strings.Count(log.String(), "ref="+first.Ref); n != 1 || !strings.Contains(log.String(), "reason=file_gone") || !strings.Contains(log.String(), "play refused") {
		t.Errorf("logged %d times under %s:\n%s", n, first.Ref, log.String())
	}

	// A source the library no longer has: its token and its stream.
	coded(t, "an unknown source's stream", w.do(http.MethodGet, "/v1/stream/no-such-source", bearer(w.aliceTok)), 404, codeFileGone)
	coded(t, "an unknown source's token", w.do(http.MethodGet, "/v1/sources/no-such-source/token", bearer(w.aliceTok)), 404, codeFileGone)
	coded(t, "an unknown source's conversion", w.do(http.MethodGet, "/v1/sources/no-such-source/transcode", bearer(w.aliceTok)), 404, codeFileGone)

	// A file the server cannot read (still a 403, as it was; it read "outside the media
	// folders", which it is not).
	src1, _ := w.st.GetSource(context.Background(), "src1")
	if err := os.Chmod(src1.Parts[0].Path, 0); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = os.Chmod(src1.Parts[0].Path, 0o644) })
	if f, err := os.Open(src1.Parts[0].Path); err == nil {
		f.Close()
		t.Log("this user reads a file of mode 000 (root): the unreadable case is not tried")
	} else {
		a := coded(t, "an unreadable file", w.do(http.MethodGet, "/v1/stream/src1", bearer(w.aliceTok)), 403, codeFileUnreadable)
		if strings.Contains(a.Error, "outside") || strings.Contains(a.Error, "permission") {
			t.Errorf("an unreadable file: %+v", a)
		}
	}
	if err := os.Chmod(src1.Parts[0].Path, 0o644); err != nil {
		t.Fatal(err)
	}

	// Every conversion place taken: 503 as before, now named, with Retry-After.
	for _, c := range []struct {
		path  string
		slots chan struct{}
	}{{"/v1/sources/src1/transcode", transcodeSlots}, {"/v1/sources/src1/remux", remuxSlots}} {
		for len(c.slots) < cap(c.slots) {
			c.slots <- struct{}{}
		}
		rec := w.do(http.MethodGet, c.path, bearer(w.aliceTok))
		for len(c.slots) > 0 {
			<-c.slots
		}
		a := coded(t, c.path+" with every place taken", rec, 503, codeConversionsFull)
		if rec.Header().Get("Retry-After") == "" || a.Ref == "" || !strings.Contains(log.String(), "ref="+a.Ref) {
			t.Errorf("%s: Retry-After %q, %+v:\n%s", c.path, rec.Header().Get("Retry-After"), a, log.String())
		}
	}
}

// The refusals a client must word apart have a code of their own: the sign-in held back
// after wrong passwords (it shared 429 with rate_limited, and the apps said "Server
// error: HTTP 429"), an expired sign-in code (two sentences, no code), a seventh profile,
// Discover without a TMDB key (whose words named an environment variable to every user).
func TestRefusalsAreNamed(t *testing.T) {
	w := newAuthWorld(t)
	ctx := context.Background()
	hash, err := auth.HashPassword("right-password")
	if err != nil {
		t.Fatal(err)
	}
	if err := w.st.SetPasswordHash(ctx, w.alice.ID, hash); err != nil {
		t.Fatal(err)
	}
	var throttled *httptest.ResponseRecorder
	for i := 0; i < 8 && throttled == nil; i++ {
		r := httptest.NewRequest(http.MethodPost, "/v1/auth/login", strings.NewReader(`{"username":"alice","password":"wrong"}`))
		r.RemoteAddr = "192.168.7.7:5000"
		rec := httptest.NewRecorder()
		w.h.ServeHTTP(rec, r)
		if rec.Code == 429 {
			throttled = rec
		}
	}
	if throttled == nil {
		t.Fatal("eight wrong passwords were not held back")
	}
	coded(t, "the sign-in held back", throttled, 429, codeWrongPasswords)
	if throttled.Header().Get("Retry-After") == "" {
		t.Error("no Retry-After on the sign-in held back")
	}

	coded(t, "the TV's wait for a forgotten code", w.do(http.MethodGet, "/v1/link/ABCDEF/wait?secret=x", nil), 404, codeLinkExpired)
	coded(t, "the phone's look at it", w.do(http.MethodGet, "/v1/link/ABCDEF", bearer(w.aliceTok)), 404, codeLinkExpired)
	coded(t, "the phone's approval", w.do(http.MethodPost, "/v1/link/ABCDEF/approve", bearer(w.aliceTok)), 404, codeLinkExpired)

	for i := 0; i < model.MaxProfilesPerUser; i++ {
		rec := w.do(http.MethodPost, "/v1/me/profiles", withBody(bearer(w.aliceTok), `{"name":"P`+string(rune('a'+i))+`"}`))
		if rec.Code >= 300 {
			coded(t, "a profile past the limit", rec, 400, "too_many_profiles")
			break
		}
	}

	a := coded(t, "Discover with no TMDB key", w.do(http.MethodGet, "/v1/discover", bearer(w.aliceTok)), 503, codeDiscoverNotSetUp)
	if strings.Contains(a.Error, "ROXY_") {
		t.Errorf("Discover's words name a setting of the server's to every user: %q", a.Error)
	}
}

// Another service that does not answer is not the server's own failure. Sonarr's port
// closed read "Something went wrong on the server (reference …)" (500), because a
// refused connection wraps a system call's error, while an unknown host answered 502
// with the address and Docker's resolver in the words (EC-6). Both are 502
// upstream_away now, in words with no address, for the owner as for anyone; the owner
// has the network's own words in `detail`.
func TestAServiceThatDoesNotAnswerIsNotTheServers(t *testing.T) {
	log := captureLog(t)
	st, err := store.Open(filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
	closed := closedAddress(t)
	s := &Server{store: st, discover: discover.New(st, &config.Config{}, metadata.NewTMDB("test-key"))}
	admin := &model.Principal{User: &model.User{ID: "a", Name: "admin", IsAdmin: true}, UserID: "a", IsAdmin: true}
	for _, url := range []string{"http://" + closed, "http://no-such-host.invalid:8989"} {
		req := httptest.NewRequest(http.MethodPost, "/v1/settings/arr/test", strings.NewReader(`{"kind":"sonarr","url":"`+url+`","apiKey":"k"}`))
		req = req.WithContext(auth.WithPrincipal(req.Context(), admin))
		rec := httptest.NewRecorder()
		s.arrSettingsTest(rec, req)
		a := coded(t, "the arr test at "+url, rec, 502, codeUpstreamAway)
		if !strings.HasPrefix(a.Error, "Sonarr is not answering.") || strings.Contains(a.Error, "http") || strings.Contains(a.Error, "127.0.0.") {
			t.Errorf("%s: %q", url, a.Error)
		}
		if !strings.Contains(rec.Body.String(), `"detail":`) || !strings.Contains(rec.Body.String(), `"upstream":"sonarr"`) {
			t.Errorf("%s: the owner's answer has no detail or upstream: %s", url, rec.Body.String())
		}
		if !strings.Contains(log.String(), "ref="+a.Ref) {
			t.Errorf("%s: not logged under %s", url, a.Ref)
		}
	}

	// The same failure met by someone who is not the owner, through refuse: no address,
	// no detail.
	user := &model.Principal{User: &model.User{ID: "u", Name: "member"}, UserID: "u"}
	_, dialErr := net.Dial("tcp", closed)
	if dialErr == nil {
		t.Fatal("the closed address answered")
	}
	req := httptest.NewRequest(http.MethodPost, "/v1/discover/requests/x/search", nil)
	req = req.WithContext(auth.WithPrincipal(req.Context(), user))
	rec := httptest.NewRecorder()
	refuse(rec, req, 409, &arr.Error{App: "radarr", Kind: arr.KindRefused, Status: 400, Message: "Folder '/data/Movies' is not writable by user 'storageuser'"})
	a := coded(t, "a refusal of Radarr's to a member", rec, 502, codeUpstreamError)
	if strings.Contains(rec.Body.String(), "/data") || strings.Contains(rec.Body.String(), "storageuser") || strings.Contains(rec.Body.String(), "detail") || !strings.Contains(a.Error, "Radarr") {
		t.Errorf("a member reads: %s", rec.Body.String())
	}
	rec = httptest.NewRecorder()
	refuse(rec, req, 409, dialErr)
	a = coded(t, "a refused connection, through refuse", rec, 502, codeUpstreamAway)
	if strings.Contains(rec.Body.String(), closed) || strings.Contains(a.Error, "Something went wrong") {
		t.Errorf("a member reads: %s", rec.Body.String())
	}
}

// closedAddress is an address on this machine where nothing listens.
func closedAddress(t *testing.T) string {
	t.Helper()
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	addr := l.Addr().String()
	l.Close()
	return addr
}

// D2 (EC-5, WG-4): a request the request app refused keeps the app's own words for the
// log and the admins; everyone else reads a plain sentence with a reference, and the log
// has the words under that reference. Radarr's refusal named a folder of the media disk
// and an account on it, and every user was shown it on Discover.
func TestAFailedRequestsReasonIsTheOwners(t *testing.T) {
	log := captureLog(t)
	ctx := context.Background()
	st, err := store.Open(filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
	tmdb := httptest.NewServer(http.HandlerFunc(func(rw http.ResponseWriter, r *http.Request) {
		_, _ = rw.Write([]byte(`{"id":550,"title":"A Film","release_date":"2020-01-01"}`))
	}))
	t.Cleanup(tmdb.Close)
	radarr := httptest.NewServer(http.HandlerFunc(func(rw http.ResponseWriter, r *http.Request) {
		rw.Header().Set("Content-Type", "application/json")
		rw.WriteHeader(400)
		_, _ = rw.Write([]byte(`{"message":"Folder '/data/Movies' is not writable by user 'storageuser'"}`))
	}))
	t.Cleanup(radarr.Close)
	if err := st.SetSetting(ctx, "arr", discover.ArrSettings{Radarr: arr.Config{URL: radarr.URL, APIKey: "k", RootFolder: "/data/Movies", QualityProfileID: 4}}); err != nil {
		t.Fatal(err)
	}
	s := &Server{store: st, discover: discover.New(st, &config.Config{}, metadata.NewTMDBAt("k", tmdb.URL))}
	member := &model.Principal{User: &model.User{ID: "m", Name: "member", Role: model.RoleRequester}, UserID: "m"}
	admin := &model.Principal{User: &model.User{ID: "a", Name: "admin", Role: model.RoleAdmin, IsAdmin: true}, UserID: "a", IsAdmin: true}
	for _, p := range []*model.Principal{member, admin} {
		if err := st.CreateUser(ctx, p.User); err != nil {
			t.Fatal(err)
		}
	}
	as := func(p *model.Principal, method, path, body string) *httptest.ResponseRecorder {
		req := httptest.NewRequest(method, path, strings.NewReader(body))
		req = req.WithContext(auth.WithPrincipal(req.Context(), p))
		rec := httptest.NewRecorder()
		switch {
		case method == http.MethodPost:
			s.discoverRequest(rec, req)
		default:
			rc := chi.NewRouteContext()
			rc.URLParams.Add("type", "movie")
			rc.URLParams.Add("tmdbId", "550")
			s.discoverDetail(rec, req.WithContext(context.WithValue(req.Context(), chi.RouteCtxKey, rc)))
		}
		return rec
	}
	rec := as(member, http.MethodPost, "/v1/discover/request", `{"type":"movie","tmdbId":550}`)
	if rec.Code != 200 {
		t.Fatalf("request: %d %s\n%s", rec.Code, rec.Body, log.String())
	}
	var row store.Request
	decode(t, rec.Body.Bytes(), &row)
	if row.Status != "failed" || row.ErrorRef == "" {
		t.Fatalf("the request: %+v", row)
	}
	for _, said := range []string{rec.Body.String(), as(member, http.MethodGet, "/v1/discover/movie/550", "").Body.String()} {
		for _, inside := range []string{"/data", "storageuser", "HTTP 400", "127.0.0.1", "http://"} {
			if strings.Contains(said, inside) {
				t.Errorf("a member reads %q: %s", inside, said)
			}
		}
		if !strings.Contains(said, requestFailedWords+" (reference "+row.ErrorRef+").") {
			t.Errorf("a member is not told the request failed, with its reference: %s", said)
		}
	}
	// The owner reads Radarr's own words, and the log has them under the reference.
	if said := as(admin, http.MethodGet, "/v1/discover/movie/550", "").Body.String(); !strings.Contains(said, "/data/Movies") || !strings.Contains(said, row.ErrorRef) {
		t.Errorf("the owner reads: %s", said)
	}
	if !strings.Contains(log.String(), "ref="+row.ErrorRef) || !strings.Contains(log.String(), "is not writable") {
		t.Errorf("the log has no line under %s:\n%s", row.ErrorRef, log.String())
	}
}
