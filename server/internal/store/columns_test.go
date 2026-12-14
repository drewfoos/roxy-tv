package store

import (
	"context"
	"reflect"
	"testing"
	"time"
)

// What each kind of column reads, from every kind of thing SQLite hands over.
func TestColumnsReadWhatTheDatabaseHolds(t *testing.T) {
	st, _, ctx := openTest(t)
	type got struct {
		Text     string
		TextNone *string
		Flag     bool
		Number   int
		NumNone  *int
		BigNone  *int64
		RealNone *float64
		Time     time.Time
		TimeNone *time.Time
		List     []string
	}
	read := func(q SQL) got {
		t.Helper()
		var g got
		if err := queryRowSQL(ctx, st.db, q).Scan(text(&g.Text), textOrNone(&g.TextNone), flag(&g.Flag), number(&g.Number),
			numberOrNone(&g.NumNone), bigOrNone(&g.BigNone), realOrNone(&g.RealNone), timeOf(&g.Time), timeOrNone(&g.TimeNone), list(&g.List)); err != nil {
			t.Fatalf("%s: %v", q, err)
		}
		return g
	}
	s, n, big, f := "", 7, int64(1)<<40, 4.5
	at := time.Date(2026, 12, 14, 1, 2, 3, 456000000, time.UTC)
	// Every column NULL.
	if g := read(`SELECT NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL`); !reflect.DeepEqual(g, got{}) {
		t.Errorf("all NULL read as %+v", g)
	}
	// Every column with something in it.
	want := got{"x", &s, true, 7, &n, &big, &f, at, &at, []string{"Rock", "Pop"}}
	if g := read(`SELECT 'x', '', 1, 7, 7, 1099511627776, 4.5, '2026-12-14T01:02:03.456Z', '2026-12-14T01:02:03.456Z', '["Rock","Pop"]'`); !reflect.DeepEqual(g, want) {
		t.Errorf("read as %+v\nwant    %+v", g, want)
	}
	// What is there and still nothing: an empty text, a 0, a time and a list that are none.
	zero, zbig, zf := 0, int64(0), 3.0
	want = got{"", &s, false, 0, &zero, &zbig, &zf, time.Time{}, nil, nil}
	if g := read(`SELECT '', '', 0, 0, 0, 0, 3, '', 'not a time', 'not a list'`); !reflect.DeepEqual(g, want) {
		t.Errorf("read as %+v\nwant    %+v", g, want)
	}
	if g := read(`SELECT '', '', 2, 0, 0, 0, 3, 'not a time', '', ''`); g.Flag || !g.Time.IsZero() || g.TimeNone != nil || g.List != nil {
		t.Errorf("a 2 read as a yes, or a time or list out of nothing: %+v", g)
	}
	// A column of another kind is an error, not a wrong value quietly.
	var g got
	for q, dest := range map[SQL]any{
		`SELECT 12`:      text(&g.Text),
		`SELECT 'yes'`:   flag(&g.Flag),
		`SELECT 'seven'`: number(&g.Number),
		`SELECT 1.5`:     numberOrNone(&g.NumNone),
		`SELECT 'x'`:     realOrNone(&g.RealNone),
		`SELECT 5`:       timeOf(&g.Time),
		`SELECT 2.5`:     list(&g.List),
	} {
		if err := queryRowSQL(context.Background(), st.db, q).Scan(dest); err == nil {
			t.Errorf("%s read into %T without an error", q, dest)
		}
	}
}
