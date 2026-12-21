package api

import (
	"context"
	"encoding/json"
	"fmt"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// The app sends up to 60 000 characters of crash report and keeps it until the server
// accepts it. Only 16 KB of the request was read, so a longer report was cut mid-JSON,
// refused as invalid, and sent again at every start, never logged.
func TestCrashReportOfFullSizeIsAccepted(t *testing.T) {
	s := &Server{}
	// (Each from an address of its own: a device sends a few at most, crashReports.)
	post := func(body []byte, from int) int {
		rec := httptest.NewRecorder()
		req := httptest.NewRequest(http.MethodPost, "/v1/diagnostics/crash", strings.NewReader(string(body)))
		req.RemoteAddr = fmt.Sprintf("192.0.2.%d:1234", from)
		s.clientCrash(rec, req)
		return rec.Code
	}
	for i, chars := range []int{8_000, 17_000, 60_000} {
		line := "\tat tv.roxy.tv.ui.Foo.bar(Foo.kt:12)\n"
		body, _ := json.Marshal(map[string]string{"report": strings.Repeat(line, chars/len(line))})
		if code := post(body, 10+i); code != http.StatusNoContent {
			t.Errorf("report of %d characters (%d bytes of JSON): %d, want 204", chars, len(body), code)
		}
	}
	// Still bounded: a body past the limit is refused, not read whole.
	huge, _ := json.Marshal(map[string]string{"report": strings.Repeat("x", maxCrashBody+1)})
	if code := post(huge, 20); code != http.StatusBadRequest {
		t.Errorf("report past the limit: %d, want 400", code)
	}
}

// A video's start as an app timed it: one line in the server's log, with the title, how the
// file was opened, over which address, and each step's time from the press. What it may
// not be (another word, a step out of range, a control character) is not written as sent.
func TestAStartReportIsOneLineInTheLog(t *testing.T) {
	s, _, _ := streamFixture(t)
	// An episode of a show, to be named by both.
	ctx := context.Background()
	lib, _ := s.store.ListLibraries(ctx)
	series, season := "series1", "season1"
	for _, it := range []*model.Item{
		{ID: "series1", GUID: "gs1", LibraryID: lib[0].ID, Type: model.TypeSeries, Title: "The Quintuplets"},
		{ID: "season1", GUID: "gn1", LibraryID: lib[0].ID, Type: model.TypeSeason, Title: "Season 1", ParentID: &series},
		{ID: "ep1", GUID: "ge1", LibraryID: lib[0].ID, Type: model.TypeEpisode, Title: "What's Been Built Up", ParentID: &season},
	} {
		if err := s.store.UpsertItem(ctx, it); err != nil {
			t.Fatal(err)
		}
	}
	var logged strings.Builder
	old := slog.Default()
	slog.SetDefault(slog.New(slog.NewTextHandler(&logged, nil)))
	t.Cleanup(func() { slog.SetDefault(old) })
	post := func(body string) int {
		rec := httptest.NewRecorder()
		s.clientStart(rec, httptest.NewRequest(http.MethodPost, "/v1/diagnostics/start", strings.NewReader(body)))
		return rec.Code
	}
	if c := post(`{"itemId":"ep1","way":"apart","via":"home","device":"phone Pixel 7","resumeSec":114,"factsMs":3,"fontsMs":120,"loadMs":125,"loadedMs":840,"playingMs":1290}`); c != 204 {
		t.Fatalf("a start report: %d", c)
	}
	line := logged.String()
	for _, want := range []string{`msg="player start"`, `item="The Quintuplets / What's Been Built Up"`, `way=apart`, `via=home`, `device="phone Pixel 7"`, `resume=114`, `facts=3`, `fonts=120`, `load=125`, `loaded=840`, `playing=1290`} {
		if !strings.Contains(line, want) {
			t.Errorf("the line lacks %s: %s", want, line)
		}
	}
	logged.Reset()
	post(`{"itemId":"item1","way":"rm -rf","via":"\u001b[31mred","device":"a\u0007b","loadMs":-5,"loadedMs":99999999}`)
	line = logged.String()
	if !strings.Contains(line, "way=other") || !strings.Contains(line, "via=other") || !strings.Contains(line, "device=ab") {
		t.Errorf("words not from the list, or not printable, were written as sent: %s", line)
	}
	if strings.Contains(line, "load=") || strings.Contains(line, "loaded=") {
		t.Errorf("a step out of range was written: %s", line)
	}
	if c := post(`{"way":"apart"}`); c != 400 {
		t.Errorf("no item: %d, want 400", c)
	}
}

// A device that sends start reports in a loop (a fault, or on purpose) writes a few lines
// to the log, not twenty a second: more than real plays need, then 429.
func TestStartReportsFromOneDeviceAreLimited(t *testing.T) {
	s, _, _ := streamFixture(t)
	var logged strings.Builder
	old := slog.Default()
	slog.SetDefault(slog.New(slog.NewTextHandler(&logged, nil)))
	t.Cleanup(func() { slog.SetDefault(old) })
	ok, refused := 0, 0
	for i := 0; i < 100; i++ {
		rec := httptest.NewRecorder()
		req := httptest.NewRequest(http.MethodPost, "/v1/diagnostics/start", strings.NewReader(`{"itemId":"item1","way":"file","playingMs":900}`))
		req.RemoteAddr = "192.168.1.50:4444"
		s.clientStart(rec, req)
		switch rec.Code {
		case 204:
			ok++
		case 429:
			refused++
		}
	}
	if lines := strings.Count(logged.String(), "player start"); ok > 20 || lines > 20 || refused == 0 {
		t.Errorf("100 reports at once: %d taken (%d lines), %d refused", ok, lines, refused)
	}
}

// A device that sends crash reports in a loop (a fault, or on purpose) writes a few to the
// log, not twenty a second of up to 256 KB each (5 MB a second): an app sends the one
// report of its last run at a start, and keeps a refused one for the next start.
func TestCrashReportsFromOneDeviceAreLimited(t *testing.T) {
	s := &Server{}
	var logged strings.Builder
	old := slog.Default()
	slog.SetDefault(slog.New(slog.NewTextHandler(&logged, nil)))
	t.Cleanup(func() { slog.SetDefault(old) })
	ok, refused := 0, 0
	for i := 0; i < 100; i++ {
		rec := httptest.NewRecorder()
		req := httptest.NewRequest(http.MethodPost, "/v1/diagnostics/crash", strings.NewReader(`{"report":"java.lang.IllegalStateException"}`))
		req.RemoteAddr = "192.168.1.51:4444"
		s.clientCrash(rec, req)
		switch rec.Code {
		case 204:
			ok++
		case 429:
			refused++
		}
	}
	if lines := strings.Count(logged.String(), "client crash"); ok > 5 || lines > 5 || refused != 100-ok {
		t.Errorf("100 reports at once: %d taken (%d lines), %d refused", ok, lines, refused)
	}
	// Another device is not held back by it.
	rec := httptest.NewRecorder()
	req := httptest.NewRequest(http.MethodPost, "/v1/diagnostics/crash", strings.NewReader(`{"report":"another"}`))
	req.RemoteAddr = "192.168.1.52:4444"
	s.clientCrash(rec, req)
	if rec.Code != 204 {
		t.Errorf("another device's report: %d, want 204", rec.Code)
	}
}

// A start that did not happen is reported with the app's word for why and the
// reference the server's refusal carried, and both are in the line, so the owner finds
// the refusal ("play refused ref=…") and the device's report of it together (EC-9: the
// apps reported only starts that succeeded). A reference not of the server's shape is
// not written.
func TestAFailedStartIsLoggedWithItsReference(t *testing.T) {
	s, _, _ := streamFixture(t)
	var logged strings.Builder
	old := slog.Default()
	slog.SetDefault(slog.New(slog.NewTextHandler(&logged, nil)))
	t.Cleanup(func() { slog.SetDefault(old) })
	post := func(body string) {
		t.Helper()
		rec := httptest.NewRecorder()
		s.clientStart(rec, httptest.NewRequest(http.MethodPost, "/v1/diagnostics/start", strings.NewReader(body)))
		if rec.Code != 204 {
			t.Fatalf("%s: %d", body, rec.Code)
		}
	}
	post(`{"itemId":"item1","way":"file","loadMs":120,"failed":"conversions_full","ref":"0a1b2c3d"}`)
	if line := logged.String(); !strings.Contains(line, "failed=conversions_full") || !strings.Contains(line, "ref=0a1b2c3d") {
		t.Errorf("a failed start: %s", line)
	}
	logged.Reset()
	post(`{"itemId":"item1","way":"file","failed":"http 503","ref":"not a ref \u001b[31m"}`)
	if line := logged.String(); !strings.Contains(line, `failed="http 503"`) || strings.Contains(line, "ref=") {
		t.Errorf("a reference of another shape was written: %s", line)
	}
}
