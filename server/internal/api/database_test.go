package api

import (
	"encoding/json"
	"os"
	"strconv"
	"strings"
	"testing"
	"time"
)

type databaseAnswer struct {
	Since string `json:"since"`
	File  struct {
		Bytes, FreeBytes, FileBytes, LogBytes int64
	} `json:"file"`
	Connections struct {
		Max, Open, Busy int
		Waits           int64
		WaitedMs        float64
	} `json:"connections"`
	Statements   int64 `json:"statements"`
	Errors       int64 `json:"errors"`
	Texts        int   `json:"texts"`
	Transactions struct {
		Count   int64
		TotalMs float64
		MaxMs   float64
	} `json:"transactions"`
	Statistics struct {
		GatheredAt string `json:"gatheredAt"`
	} `json:"statistics"`
	Prepared struct {
		On                        bool
		Kept                      int
		Prepared, Reused, Evicted uint64
	} `json:"prepared"`
	Readers struct {
		Count, Open, Busy  int
		Waits              int64
		LogEmptied, GaveUp int
		LogEmptiedAt       string
	} `json:"readers"`
	SlowFromMs float64             `json:"slowFromMs"`
	BucketsMs  []float64           `json:"bucketsMs"`
	Top        []databaseStatement `json:"top"`
	Slowest    []databaseStatement `json:"slowest"`
}

// testsBegan is when this run of the tests did.
var testsBegan = time.Now()

// The Database page's answer is the admin's alone, and it says what the database is
// doing: its sizes, the waits for it, and the statements by what they cost.
func TestDatabaseInfoIsTheAdminsAndSaysWhatTheDatabaseDoes(t *testing.T) {
	w := browseWorld(t)
	// (The scan's passes are over: the last of them gathers the planner's statistics.)
	startingUp.Wait()
	for name, tok := range map[string]string{"nobody": "", "a made-up token": "nope", "a user who is no admin": w.aliceTok, "an API key": w.apiKey} {
		rec := w.do("GET", "/v1/system/database", tok, nil)
		want := 401
		if tok == w.aliceTok {
			want = 403
		}
		if rec.Code != want {
			t.Errorf("%s: %d, want %d", name, rec.Code, want)
		}
		if strings.Contains(rec.Body.String(), "SELECT") {
			t.Errorf("%s was shown statements: %s", name, rec.Body.String())
		}
	}

	// Something to count: a search whose words must not come back in any statement.
	const words = "zzneedle-7731"
	w.get("/v1/music/search?q="+words, w.aliceTok, 200, nil)
	w.get("/v1/music/tracks?q="+words, w.aliceTok, 200, nil)

	var got databaseAnswer
	rec := w.do("GET", "/v1/system/database", w.adminTok, nil)
	if rec.Code != 200 {
		t.Fatalf("the admin: %d %s", rec.Code, rec.Body.String())
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &got); err != nil {
		t.Fatal(err)
	}
	if strings.Contains(rec.Body.String(), words) {
		t.Fatalf("what a request searched for is in the answer: %s", rec.Body.String())
	}
	if got.File.Bytes < 100_000 || got.File.Bytes%4096 != 0 || got.File.FreeBytes < 0 || got.File.FreeBytes >= got.File.Bytes {
		t.Errorf("the database's size: %+v", got.File)
	}
	if got.File.FileBytes <= 0 || got.File.LogBytes <= 0 {
		t.Errorf("the files on disk after the writes of a scan: %+v", got.File)
	}
	if got.Connections.Max != 1 || got.Connections.Open < 1 {
		t.Errorf("the connections: %+v", got.Connections)
	}
	// The read-only connections are those the server was started with: four, unless the
	// suite is run with ROXY_DB_READERS saying otherwise.
	wantReaders := 4
	if set := os.Getenv("ROXY_DB_READERS"); set != "" {
		wantReaders, _ = strconv.Atoi(set)
	}
	if got.Readers.Count != wantReaders || (wantReaders > 0 && got.Readers.Open < 1) || got.Readers.GaveUp != 0 {
		t.Errorf("the read-only connections, with ROXY_DB_READERS=%q: %+v", os.Getenv("ROXY_DB_READERS"), got.Readers)
	}
	if got.Statements < 50 || got.Texts < 10 || got.Transactions.Count < 1 || got.Since == "" {
		t.Errorf("little was counted of a scan and its pages: %d statements, %d texts, %d transactions, since %q",
			got.Statements, got.Texts, got.Transactions.Count, got.Since)
	}
	// (Its database is a copy of one made when the first test asked for one, which can be minutes
	// ago: the tests that convert films come before this one.)
	if at, err := time.Parse(time.RFC3339, got.Statistics.GatheredAt); err != nil || at.Before(testsBegan.Truncate(time.Second)) || time.Until(at) > time.Second {
		t.Errorf("the planner's statistics of a database made since %s were gathered at %q", testsBegan.UTC().Format(time.RFC3339), got.Statistics.GatheredAt)
	}
	if !got.Prepared.On || got.Prepared.Kept == 0 || got.Prepared.Reused == 0 || got.Prepared.Prepared < uint64(got.Prepared.Kept) {
		t.Errorf("the statements kept prepared after a scan and its pages: %+v", got.Prepared)
	}
	if len(got.BucketsMs) != 7 || got.SlowFromMs <= 0 {
		t.Errorf("the buckets %v, slow from %v ms", got.BucketsMs, got.SlowFromMs)
	}
	if len(got.Top) == 0 || len(got.Top) > databaseTopShown || len(got.Slowest) == 0 || len(got.Slowest) > databaseSlowestShown {
		t.Fatalf("%d statements by total, %d by slowest", len(got.Top), len(got.Slowest))
	}
	seenSongs := false
	for i, s := range got.Top {
		if i > 0 && s.TotalMs > got.Top[i-1].TotalMs {
			t.Errorf("the statements are not in the order of what they cost: %v after %v", s.TotalMs, got.Top[i-1].TotalMs)
		}
		var runs int64
		for _, h := range s.Hist {
			runs += h
		}
		if s.Count <= 0 || runs != s.Count || s.MaxMs < s.MeanMs || strings.ContainsAny(s.Text, "\n\t") || len(s.Text) > databaseTextShown+4 {
			t.Errorf("a statement's figures: %+v", s)
		}
		seenSongs = seenSongs || strings.Contains(s.Text, "music_tracks")
	}
	if !seenSongs {
		t.Error("no statement on the songs is among the costliest after a scan and two searches")
	}
	for i, s := range got.Slowest {
		if i > 0 && s.MaxMs > got.Slowest[i-1].MaxMs {
			t.Errorf("the slowest are not in order: %v after %v", s.MaxMs, got.Slowest[i-1].MaxMs)
		}
	}
}

// Started with read-only connections, the server says so: how many, and that pages are
// read through them.
func TestDatabaseInfoSaysItsReaders(t *testing.T) {
	t.Setenv("ROXY_DB_READERS", "3")
	w := browseWorld(t)
	startingUp.Wait()
	var got databaseAnswer
	w.get("/v1/system/database", w.adminTok, 200, &got)
	if got.Readers.Count != 3 || got.Readers.Open < 1 || got.Readers.Open > 3 || got.Connections.Max != 1 {
		t.Fatalf("three read-only connections beside the one that writes: %+v, %+v", got.Readers, got.Connections)
	}
	if got.Readers.LogEmptied != 0 || got.Readers.LogEmptiedAt != "" {
		t.Errorf("a log that was never emptied on purpose: %+v", got.Readers)
	}
	// What a page reads is what was written a moment before, through them.
	if got := w.titles("?sort=title"); got == "" {
		t.Fatal("no songs are listed through the read-only connections")
	}
}

// The check of the database is the admin's alone, says what it looked at and what it
// found, and finds what is wrong.
func TestDatabaseCheckIsTheAdminsAndSaysWhatItFound(t *testing.T) {
	w := browseWorld(t)
	startingUp.Wait()
	for name, tok := range map[string]string{"nobody": "", "a user who is no admin": w.aliceTok, "an API key": w.apiKey} {
		rec := w.do("POST", "/v1/system/database/check", tok, nil)
		want := 401
		if tok == w.aliceTok {
			want = 403
		}
		if rec.Code != want || strings.Contains(rec.Body.String(), "checks") {
			t.Errorf("%s: %d %s, want %d and nothing of the check", name, rec.Code, rec.Body.String(), want)
		}
	}
	type answer struct {
		OK     bool    `json:"ok"`
		Deep   bool    `json:"deep"`
		TookMs float64 `json:"tookMs"`
		Checks []struct {
			Name   string  `json:"name"`
			OK     bool    `json:"ok"`
			Detail string  `json:"detail"`
			Ms     float64 `json:"ms"`
		} `json:"checks"`
	}
	for _, deep := range []bool{false, true} {
		path := "/v1/system/database/check"
		if deep {
			path += "?deep=1"
		}
		var got answer
		rec := w.do("POST", path, w.adminTok, nil)
		if rec.Code != 200 {
			t.Fatalf("the admin: %d %s", rec.Code, rec.Body.String())
		}
		if err := json.Unmarshal(rec.Body.Bytes(), &got); err != nil {
			t.Fatal(err)
		}
		if !got.OK || got.Deep != deep || len(got.Checks) != 6 || got.TookMs <= 0 {
			t.Fatalf("deep %v: %s", deep, rec.Body.String())
		}
		// (Whose build the database is, said also when it is this one's.)
		if !strings.Contains(rec.Body.String(), `"build":""`) {
			t.Errorf("deep %v: the answer does not say whose build the database is: %s", deep, rec.Body.String())
		}
		for _, c := range got.Checks {
			if !c.OK || c.Name == "" || c.Detail == "" {
				t.Errorf("deep %v: %+v", deep, c)
			}
		}
	}
	// Something wrong is found, and said without what a row holds.
	if _, err := w.st.DB().Exec(`CREATE INDEX made_by_hand ON music_tracks (title)`); err != nil {
		t.Fatal(err)
	}
	var got answer
	rec := w.do("POST", "/v1/system/database/check", w.adminTok, nil)
	if err := json.Unmarshal(rec.Body.Bytes(), &got); err != nil || rec.Code != 200 {
		t.Fatalf("%d %s %v", rec.Code, rec.Body.String(), err)
	}
	wrong := 0
	for _, c := range got.Checks {
		if !c.OK {
			wrong++
			if c.Name != "The schema" || !strings.Contains(c.Detail, "made_by_hand") {
				t.Errorf("found wrong: %+v", c)
			}
		}
	}
	if got.OK || wrong != 1 {
		t.Fatalf("an index made by hand: ok %v, %d checks wrong: %s", got.OK, wrong, rec.Body.String())
	}
	// One at a time: a second asked for while one runs is refused by name.
	databaseChecking.Lock()
	rec = w.do("POST", "/v1/system/database/check", w.adminTok, nil)
	databaseChecking.Unlock()
	if rec.Code != 409 || !strings.Contains(rec.Body.String(), `"code":"check_running"`) {
		t.Fatalf("a second check while one runs: %d %s", rec.Code, rec.Body.String())
	}
}
