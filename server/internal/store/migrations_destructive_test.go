package store

import (
	"fmt"
	"io/fs"
	"regexp"
	"sort"
	"strings"
	"testing"
)

// What a migration can do that cannot be taken back: a table or a column dropped, and
// rows deleted or written over with no condition. A migration that holds one says why,
// on a line of its own:
//
//	-- roxy:destructive: <why it is right to lose this>
//
// Nothing destructive is generated or applied by a tool: a person wrote the statement,
// and the line is where they say they meant it. (The server copies the database before
// it migrates and puts it back if a migration fails: premigrate.go. That covers a
// migration that breaks, not one that goes through and threw away the wrong thing.)

const destructiveMark = "roxy:destructive:"

var (
	sqlLineComment  = regexp.MustCompile(`--[^\n]*`)
	sqlBlockComment = regexp.MustCompile(`(?s)/\*.*?\*/`)
	sqlString       = regexp.MustCompile(`'(?:[^']|'')*'`)
	sqlSpace        = regexp.MustCompile(`\s+`)
	dropTable       = regexp.MustCompile(`\bDROP\s+TABLE\s+(?:IF\s+EXISTS\s+)?([\w"]+)`)
	dropColumn      = regexp.MustCompile(`\bDROP\s+COLUMN\s+([\w"]+)`)
	deleteFrom      = regexp.MustCompile(`\bDELETE\s+FROM\s+([\w"]+)`)
	updateSet       = regexp.MustCompile(`\bUPDATE\s+(?:OR\s+\w+\s+)?([\w"]+)\s+SET\b`)
	whereWord       = regexp.MustCompile(`\bWHERE\b`)
	saysWhy         = regexp.MustCompile(`(?m)^\s*--\s*` + destructiveMark + `\s*\S.{7,}$`)
)

// destructiveIn names what a migration's text does that cannot be taken back.
func destructiveIn(body string) []string {
	text := sqlBlockComment.ReplaceAllString(body, " ")
	text = sqlLineComment.ReplaceAllString(text, " ")
	text = sqlString.ReplaceAllString(text, "''")
	var found []string
	// Statement by statement (a trigger's own statements end in ";" as well, and are
	// looked at one by one: what a trigger will do counts).
	for _, piece := range strings.Split(text, ";") {
		piece = strings.ToUpper(sqlSpace.ReplaceAllString(piece, " "))
		for _, m := range dropTable.FindAllStringSubmatch(piece, -1) {
			found = append(found, "DROP TABLE "+m[1])
		}
		for _, m := range dropColumn.FindAllStringSubmatch(piece, -1) {
			found = append(found, "DROP COLUMN "+m[1])
		}
		// A WHERE of the statement's own: one inside brackets belongs to a question asked
		// there ("SET a = (SELECT … WHERE …)" still writes every row).
		piece = outsideBrackets(piece)
		for _, re := range []*regexp.Regexp{deleteFrom, updateSet} {
			for _, at := range re.FindAllStringSubmatchIndex(piece, -1) {
				if !whereWord.MatchString(piece[at[1]:]) {
					what := "DELETE FROM "
					if re == updateSet {
						what = "UPDATE "
					}
					found = append(found, what+piece[at[2]:at[3]]+" with no WHERE")
				}
			}
		}
	}
	return found
}

// outsideBrackets is s without what stands between round brackets.
func outsideBrackets(s string) string {
	var out strings.Builder
	depth := 0
	for _, c := range s {
		switch {
		case c == '(':
			if depth == 0 {
				out.WriteString("( ")
			}
			depth++
		case c == ')':
			if depth > 0 {
				depth--
			}
			if depth == 0 {
				out.WriteString(")")
			}
		case depth == 0:
			out.WriteRune(c)
		}
	}
	return out.String()
}

func TestWhatCountsAsDestructive(t *testing.T) {
	for body, want := range map[string]string{
		`CREATE TABLE t (id TEXT PRIMARY KEY); CREATE INDEX t_i ON t (id);`: ``,
		`ALTER TABLE t ADD COLUMN more TEXT NOT NULL DEFAULT '';`:           ``,
		`DROP TABLE old_things;`:                                                `DROP TABLE OLD_THINGS`,
		"drop   table\n if exists \"old\";":                                     `DROP TABLE "OLD"`,
		`ALTER TABLE t DROP COLUMN gone;`:                                       `DROP COLUMN GONE`,
		`DELETE FROM t;`:                                                        `DELETE FROM T with no WHERE`,
		`DELETE FROM t WHERE id = 'x';`:                                         ``,
		`UPDATE t SET a = 1;`:                                                   `UPDATE T with no WHERE`,
		`UPDATE OR IGNORE t SET a = 1;`:                                         `UPDATE T with no WHERE`,
		`UPDATE t SET a = 1 WHERE b = 2;`:                                       ``,
		`UPDATE t SET a = (SELECT x FROM u WHERE u.id = t.id);`:                 `UPDATE T with no WHERE`, // (the WHERE is the question's, not the statement's)
		`UPDATE t SET a = (SELECT x FROM u WHERE u.id = t.id) WHERE a IS NULL;`: ``,
		`DELETE FROM t WHERE id IN (SELECT id FROM gone);`:                      ``,
		`DELETE FROM t WHERE NOT EXISTS (SELECT 1 FROM u WHERE u.t = t.id);`:    ``,
		`CREATE TRIGGER x AFTER INSERT ON t WHEN NOT EXISTS (SELECT 1 FROM y WHERE y.id = NEW.id) BEGIN UPDATE u SET n = 1; END;`: `UPDATE U with no WHERE`,
		`DROP INDEX t_i; DROP TRIGGER t_ai; DROP VIEW v;`:                                                                         ``,
		`-- DROP TABLE t;` + "\n" + `/* DELETE FROM t; */ SELECT 1;`:                                                              ``,
		`INSERT INTO notes (text) VALUES ('DROP TABLE t; DELETE FROM t;');`:                                                       ``,
		`INSERT INTO t (id) VALUES (1) ON CONFLICT (id) DO UPDATE SET a = excluded.a;`:                                            ``,
		`CREATE TRIGGER t_ad AFTER DELETE ON t BEGIN DELETE FROM u WHERE u.t = OLD.id; END;`:                                      ``,
		`CREATE TRIGGER t_au AFTER UPDATE OF a ON t BEGIN UPDATE u SET n = n + 1; END;`:                                           `UPDATE U with no WHERE`,
		`CREATE TABLE t2 (id); INSERT INTO t2 SELECT id FROM t; DROP TABLE t; ALTER TABLE t2 RENAME TO t;`:                        `DROP TABLE T`,
		`DELETE FROM a; UPDATE b SET x = 1; DELETE FROM c WHERE 1;`:                                                               `DELETE FROM A with no WHERE, UPDATE B with no WHERE`,
	} {
		if got := strings.Join(destructiveIn(body), ", "); got != want {
			t.Errorf("%q:\n got %q\nwant %q", body, got, want)
		}
	}
	for line, want := range map[string]bool{
		"-- roxy:destructive: the table was a cache, rebuilt at the next scan": true,
		"  --roxy:destructive: every row is copied to items_new first":         true,
		"-- roxy:destructive:":                                    false,
		"-- roxy:destructive: yes":                                false, // (a reason, not a word)
		"SELECT 1; -- roxy:destructive: not on a line of its own": false,
	} {
		if got := saysWhy.MatchString(line); got != want {
			t.Errorf("%q says why: %v, want %v", line, got, want)
		}
	}
}

// ruleSince is the last migration shipped before the rule was: those up to it cannot
// say why (a shipped migration is never edited); what they hold is logged by the test.
const ruleSince = "0060_music_shape.sql"

// unexplained is what is wrong with the migrations in files (name to text) by this
// rule, a line each; before is what those shipped before the rule hold.
func unexplained(files map[string]string, since string) (wrong []string, before map[string]string) {
	before = map[string]string{}
	var names []string
	for name := range files {
		names = append(names, name)
	}
	sort.Strings(names)
	for _, name := range names {
		found := destructiveIn(files[name])
		if len(found) == 0 {
			continue
		}
		if name <= since {
			before[name] = strings.Join(found, ", ")
			continue
		}
		if !saysWhy.MatchString(files[name]) {
			wrong = append(wrong, fmt.Sprintf("%s holds what cannot be taken back (%s) and does not say why.\nIf it is meant, say so in the file, on a line of its own:\n\t-- %s <why it is right to lose this>",
				name, strings.Join(found, ", "), destructiveMark))
		}
	}
	return wrong, before
}

func TestTheRuleHoldsFromTheNextMigrationOn(t *testing.T) {
	wrong, before := unexplained(map[string]string{
		"0059_old.sql":         "DROP TABLE a;",
		"0060_music_shape.sql": "UPDATE b SET x = 1;",
		"0061_drops.sql":       "CREATE TABLE c (id);\nDROP TABLE d;\n",
		"0062_says_why.sql":    "-- roxy:destructive: the table was a cache, made again by the next scan\nDROP TABLE e;\n",
		"0063_harmless.sql":    "ALTER TABLE c ADD COLUMN more TEXT;",
		"0064_empties.sql":     "-- the rows are of no use\nDELETE FROM f;\n",
	}, "0060_music_shape.sql")
	if len(wrong) != 2 || !strings.HasPrefix(wrong[0], "0061_drops.sql holds what cannot be taken back (DROP TABLE D)") || !strings.HasPrefix(wrong[1], "0064_empties.sql holds what cannot be taken back (DELETE FROM F with no WHERE)") {
		t.Errorf("what is wrong: %q", wrong)
	}
	if len(before) != 2 || before["0059_old.sql"] != "DROP TABLE A" || before["0060_music_shape.sql"] != "UPDATE B with no WHERE" {
		t.Errorf("shipped before the rule: %v", before)
	}
}

func TestDestructiveMigrationsSayWhy(t *testing.T) {
	entries, err := fs.ReadDir(migrationFS, "migrations")
	if err != nil {
		t.Fatal(err)
	}
	files := map[string]string{}
	for _, e := range entries {
		body, err := fs.ReadFile(migrationFS, "migrations/"+e.Name())
		if err != nil {
			t.Fatal(err)
		}
		files[e.Name()] = string(body)
	}
	wrong, before := unexplained(files, ruleSince)
	for _, w := range wrong {
		t.Error(w)
	}
	var names []string
	for name := range before {
		names = append(names, name)
	}
	sort.Strings(names)
	for _, name := range names {
		t.Logf("shipped before the rule: %s: %s", name, before[name])
	}
	// (The look itself is held to what it is known to find: a look that found nothing
	// any more would pass every migration.)
	if !strings.Contains(before["0007_profiles.sql"], "DROP TABLE USER_ITEM_DATA") || !strings.Contains(before["0021_user_roles.sql"], "UPDATE USERS with no WHERE") {
		t.Fatalf("the look no longer finds what the shipped migrations are known to hold: %v", before)
	}
}
