package store

import (
	"io/fs"
	"regexp"
	"sort"
	"strings"
	"testing"
	"testing/fstest"
)

// Older builds run on a newer database: a rollback after a bad deploy is the build from
// before, started on the database as it is, with no restore (and no day of history lost
// to the nightly backup). That holds only while no migration takes from an older build
// what it reads or writes. Read by hand, 0040 to 0066 kept to it; nothing held a new one
// to it. A migration from rollbackRuleFrom on must not:
//
//   - add a column NOT NULL without a DEFAULT (an older build's inserts leave it out),
//     or with a CHECK or UNIQUE of its own (its writes do not know the rule);
//   - rename a table or a column, or drop a column (its statements name them);
//   - drop a table an earlier migration made (it reads and writes it);
//   - add a UNIQUE index to a table an earlier migration made (its writes may break it).
//
// One that must, says why on a line of its own, and that no rollback goes past it:
//
//	-- roxy:breaks-rollback: <why, and what an older build then cannot do>
//
// What it checks is the text; scripts/rollback-to-release.sh runs the previous build's
// own code on this build's database (CI: "Roll back to the previous release").

const (
	rollbackRuleFrom  = "0067"
	breaksRollbackTag = "roxy:breaks-rollback:"
)

var (
	addColumn     = regexp.MustCompile(`\bALTER\s+TABLE\s+([\w"]+)\s+ADD\s+(?:COLUMN\s+)?(.*)$`)
	notNull       = regexp.MustCompile(`\bNOT\s+NULL\b`)
	defaultWord   = regexp.MustCompile(`\bDEFAULT\b`)
	checkOrUnique = regexp.MustCompile(`\b(CHECK|UNIQUE)\b`)
	renameWord    = regexp.MustCompile(`\bRENAME\b`)
	createTable   = regexp.MustCompile(`\bCREATE\s+(?:TEMP\s+|TEMPORARY\s+)?TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?([\w"]+)`)
	uniqueIndexOn = regexp.MustCompile(`\bCREATE\s+UNIQUE\s+INDEX\s+(?:IF\s+NOT\s+EXISTS\s+)?[\w"]+\s+ON\s+([\w"]+)`)
	saysItBreaks  = regexp.MustCompile(`(?m)^\s*--\s*` + breaksRollbackTag + `\s*\S.{7,}$`)
)

// rollbackBreakers names what the migrations from rollbackRuleFrom on do that an older
// build could not run on, migration by migration ("name: what").
func rollbackBreakers(migrations fs.FS) ([]string, error) {
	names, err := fs.Glob(migrations, "migrations/*.sql")
	if err != nil {
		return nil, err
	}
	sort.Strings(names)
	made := map[string]bool{} // tables made by the migrations before the one looked at
	var found []string
	for _, name := range names {
		body, err := fs.ReadFile(migrations, name)
		if err != nil {
			return nil, err
		}
		base := strings.TrimPrefix(name, "migrations/")
		text := sqlBlockComment.ReplaceAllString(string(body), " ")
		text = sqlLineComment.ReplaceAllString(text, " ")
		text = sqlString.ReplaceAllString(text, "''")
		var here []string
		madeHere := map[string]bool{}
		for _, piece := range strings.Split(text, ";") {
			piece = strings.ToUpper(strings.TrimSpace(sqlSpace.ReplaceAllString(piece, " ")))
			for _, m := range createTable.FindAllStringSubmatch(piece, -1) {
				madeHere[unquote(m[1])] = true
			}
			if m := addColumn.FindStringSubmatch(piece); m != nil {
				column := m[2]
				if notNull.MatchString(column) && !defaultWord.MatchString(column) {
					here = append(here, "a column NOT NULL with no DEFAULT added to "+unquote(m[1]))
				}
				if c := checkOrUnique.FindString(column); c != "" {
					here = append(here, "a column with a "+c+" of its own added to "+unquote(m[1]))
				}
			}
			if renameWord.MatchString(piece) {
				here = append(here, "a RENAME")
			}
			for _, m := range dropColumn.FindAllStringSubmatch(piece, -1) {
				here = append(here, "DROP COLUMN "+unquote(m[1]))
			}
			for _, m := range dropTable.FindAllStringSubmatch(piece, -1) {
				if t := unquote(m[1]); made[t] && !madeHere[t] {
					here = append(here, "DROP TABLE "+t)
				}
			}
			for _, m := range uniqueIndexOn.FindAllStringSubmatch(piece, -1) {
				if t := unquote(m[1]); made[t] && !madeHere[t] {
					here = append(here, "a UNIQUE index on "+t)
				}
			}
		}
		for t := range madeHere {
			made[t] = true
		}
		if base < rollbackRuleFrom || len(here) == 0 || saysItBreaks.MatchString(string(body)) {
			continue
		}
		for _, h := range here {
			found = append(found, base+": "+h)
		}
	}
	return found, nil
}

func unquote(name string) string { return strings.Trim(name, `"`) }

func TestMigrationsLeaveOlderBuildsWorking(t *testing.T) {
	found, err := rollbackBreakers(migrationFS)
	if err != nil {
		t.Fatal(err)
	}
	for _, f := range found {
		t.Errorf("%s: an older build could not run on the database this migration leaves. "+
			"Write it so that one can (a DEFAULT, a new column or table instead of a renamed one), "+
			"or say why not on a line of its own: -- %s <why, and what an older build then cannot do>", f, breaksRollbackTag)
	}

	// What it finds, and what it lets through.
	sample := func(body string) []string {
		t.Helper()
		fsys := fstest.MapFS{
			"migrations/0001_first.sql": {Data: []byte("CREATE TABLE items (id TEXT PRIMARY KEY);\nCREATE TABLE notes (x);")},
			"migrations/9001_new.sql":   {Data: []byte(body)},
		}
		got, err := rollbackBreakers(fsys)
		if err != nil {
			t.Fatal(err)
		}
		return got
	}
	for body, want := range map[string]string{
		"ALTER TABLE items ADD COLUMN size INTEGER NOT NULL;":                  "a column NOT NULL with no DEFAULT added to ITEMS",
		"ALTER TABLE items ADD size INTEGER NOT NULL;":                         "a column NOT NULL with no DEFAULT added to ITEMS",
		"ALTER TABLE items ADD COLUMN kind TEXT CHECK (kind IN ('a'));":        "a column with a CHECK of its own added to ITEMS",
		"ALTER TABLE items ADD COLUMN code TEXT UNIQUE;":                       "a column with a UNIQUE of its own added to ITEMS",
		"ALTER TABLE items RENAME COLUMN id TO key;":                           "a RENAME",
		"ALTER TABLE items RENAME TO things;":                                  "a RENAME",
		"ALTER TABLE items DROP COLUMN title;":                                 "DROP COLUMN TITLE",
		"DROP TABLE notes;":                                                    "DROP TABLE NOTES",
		"DROP TABLE IF EXISTS \"notes\";":                                      "DROP TABLE NOTES",
		"CREATE UNIQUE INDEX items_one ON items (id);":                         "a UNIQUE index on ITEMS",
		"CREATE UNIQUE INDEX IF NOT EXISTS items_one ON \"items\"(id);":        "a UNIQUE index on ITEMS",
		"-- the number\nALTER TABLE items ADD COLUMN n INTEGER NOT NULL; -- x": "a column NOT NULL with no DEFAULT added to ITEMS",
	} {
		got := sample(body)
		if len(got) != 1 || got[0] != "9001_new.sql: "+want {
			t.Errorf("%q: found %v, want %q", body, got, want)
		}
	}
	for _, body := range []string{
		"ALTER TABLE items ADD COLUMN size INTEGER NOT NULL DEFAULT 0;",
		"ALTER TABLE items ADD COLUMN note TEXT;",
		"ALTER TABLE items ADD COLUMN note TEXT; -- not NOT NULL, RENAME or DROP COLUMN in a comment",
		"UPDATE items SET id = 'RENAME' WHERE id = '';",
		"CREATE TABLE fresh (x);\nCREATE UNIQUE INDEX fresh_x ON fresh (x);\nDROP TABLE fresh;",
		"CREATE INDEX items_title ON items (id);",
		"-- " + breaksRollbackTag + " the old column is gone for good, and no build before this one can run here\nALTER TABLE items DROP COLUMN title;",
	} {
		if got := sample(body); len(got) != 0 {
			t.Errorf("%q: found %v", body, got)
		}
	}
	// Migrations before the rule are as they shipped (0007, 0019 and 0021 drop tables).
	old := fstest.MapFS{"migrations/0001_first.sql": {Data: []byte("CREATE TABLE notes (x);")}, "migrations/0002_second.sql": {Data: []byte("DROP TABLE notes;")}}
	if got, err := rollbackBreakers(old); err != nil || len(got) != 0 {
		t.Errorf("a migration before the rule: %v %v", got, err)
	}
}
