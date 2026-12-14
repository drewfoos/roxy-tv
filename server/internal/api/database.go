package api

import (
	"net/http"
	"sort"
	"sync"
	"time"

	"github.com/roxy-media/roxy/server/internal/dbwatch"
	"github.com/roxy-media/roxy/server/internal/store"
)

// The admin's Database page: what the server's own database is doing (docs/DATABASE.md).
// Every figure is the server's own count since it started. A statement is shown as its
// text in the program, with "?" where a value was bound: no value is kept anywhere.

const (
	databaseTopShown     = 25  // statements shown, by the time they took in all
	databaseSlowestShown = 10  // and by their slowest run
	databaseTextShown    = 600 // bytes of a statement's text
)

type databaseStatement struct {
	Text    string   `json:"text"`
	Count   int64    `json:"count"`
	Errors  int64    `json:"errors"`
	TotalMs float64  `json:"totalMs"`
	MeanMs  float64  `json:"meanMs"`
	MaxMs   float64  `json:"maxMs"`
	Hist    [8]int64 `json:"hist"` // runs by bucketsMs, the last for everything slower
}

func ms(d time.Duration) float64 { return float64(d.Microseconds()) / 1000 }

// isoOrEmpty is a time as the API writes one, "" for none.
func isoOrEmpty(t time.Time) string {
	if t.IsZero() {
		return ""
	}
	return t.UTC().Format(time.RFC3339)
}

func databaseStatementOf(s dbwatch.Stat) databaseStatement {
	out := databaseStatement{Text: store.OneLine(s.Text, databaseTextShown), Count: s.Count, Errors: s.Errors,
		TotalMs: ms(s.Total), MaxMs: ms(s.Max), Hist: s.Hist}
	if s.Count > 0 {
		out.MeanMs = ms(s.Total / time.Duration(s.Count))
	}
	return out
}

// GET /v1/system/database (admin) -> the database's sizes, how callers waited for it, and
// the statements that cost the most since the server started.
func (s *Server) databaseInfo(w http.ResponseWriter, r *http.Request) {
	if !s.requireAdmin(w, r) {
		return
	}
	info, err := s.store.DatabaseInfo(r.Context())
	if err != nil {
		serverError(w, r, err)
		return
	}
	snap := info.Watch
	top := make([]databaseStatement, 0, databaseTopShown)
	for i, st := range snap.Stats {
		if i == databaseTopShown {
			break
		}
		top = append(top, databaseStatementOf(st))
	}
	bySlowest := append([]dbwatch.Stat(nil), snap.Stats...)
	sort.SliceStable(bySlowest, func(i, j int) bool { return bySlowest[i].Max > bySlowest[j].Max })
	slowest := make([]databaseStatement, 0, databaseSlowestShown)
	for i, st := range bySlowest {
		if i == databaseSlowestShown {
			break
		}
		slowest = append(slowest, databaseStatementOf(st))
	}
	buckets := make([]float64, len(dbwatch.Buckets))
	for i, b := range dbwatch.Buckets {
		buckets[i] = ms(b)
	}
	writeJSON(w, 200, map[string]any{
		"since": snap.Since.UTC().Format(time.RFC3339),
		// bytes is the database's size (its pages); fileBytes and logBytes are the two
		// files on disk, the second holding what was written lately.
		"file": map[string]any{
			"bytes": info.Pages * info.PageBytes, "freeBytes": info.FreePages * info.PageBytes,
			"fileBytes": info.FileBytes, "logBytes": info.LogBytes,
		},
		"connections": map[string]any{
			"max": info.Connections, "open": info.ConnectionsOpen, "busy": info.ConnectionsBusy,
			"waits": info.Waits, "waitedMs": ms(info.Waited),
		},
		// The read-only connections beside the one above (ROXY_DB_READERS); count is 0
		// when there are none. logEmptied: times the write-ahead log was emptied on
		// purpose, which holds new reads back for lastPausedMs.
		"readers": map[string]any{
			"count": info.Readers.Readers, "open": info.Readers.Open, "busy": info.Readers.Busy,
			"waits": info.Readers.Waits, "waitedMs": ms(info.Readers.Waited),
			"logEmptied": info.Readers.Emptied, "logEmptiedAt": isoOrEmpty(info.Readers.EmptiedAt), "gaveUp": info.Readers.GaveUp,
			"lastLogBytes": info.Readers.LastBytes, "lastPausedMs": ms(info.Readers.LastPaused),
		},
		"statistics": map[string]any{"gatheredAt": isoOrEmpty(info.StatisticsAt)},
		// Statements run again are prepared once and kept: how many are, and how often
		// one was run without being parsed again.
		"prepared": map[string]any{"on": info.PreparedOn, "kept": info.Prepared.Kept, "prepared": info.Prepared.Prepared,
			"reused": info.Prepared.Reused, "evicted": info.Prepared.Evicted, "failed": info.Prepared.Failed},
		"statements":   snap.Statements,
		"errors":       snap.Errors,
		"texts":        snap.Texts,
		"transactions": map[string]any{"count": snap.Tx, "totalMs": ms(snap.TxTotal), "maxMs": ms(snap.TxMax)},
		"slowFromMs":   ms(store.SlowStatement()),
		"bucketsMs":    buckets,
		"top":          top,
		"slowest":      slowest,
	})
}

// databaseChecking holds one look at the database at a time: it reads every page.
var databaseChecking sync.Mutex

// POST /v1/system/database/check (admin; ?deep=1 for the look that reads every index
// against its table too) -> what a look at the database's health found: SQLite's own
// check of its pages, the rows that point at rows that are not there, the migrations
// applied, the schema held against what the migrations make, the search index's
// structure, and rows of the library that cannot be. It changes nothing. Asked for by a
// person, from the Database page; the server never runs it by itself.
func (s *Server) databaseCheck(w http.ResponseWriter, r *http.Request) {
	if !s.requireAdmin(w, r) {
		return
	}
	if !databaseChecking.TryLock() {
		writeErrorCode(w, http.StatusConflict, "check_running", "A check of the database is already running.")
		return
	}
	defer databaseChecking.Unlock()
	deep := r.URL.Query().Get("deep") == "1"
	found, err := s.store.Examine(r.Context(), deep)
	if err != nil {
		serverError(w, r, err)
		return
	}
	checks := make([]map[string]any, 0, len(found.Checks))
	for _, c := range found.Checks {
		checks = append(checks, map[string]any{"name": c.Name, "ok": c.OK, "skipped": c.Skipped, "detail": c.Detail, "ms": ms(c.Took)})
	}
	// build: whose database it is by its migrations ("": this build's; "newer": a later
	// build migrated it, and only what this one knows of was looked at).
	writeJSON(w, 200, map[string]any{"ok": found.OK(), "deep": deep, "tookMs": ms(found.Took), "build": found.Build, "checks": checks})
}
