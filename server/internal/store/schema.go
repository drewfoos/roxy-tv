package store

import (
	"context"
	_ "embed"
	"strings"
)

// The whole schema in one file (schema.sql): what every migration together leaves, as
// SQLite holds it. Sixty migrations say how the schema came to be; the file says what it
// is, and a change to it shows as a change to that file in the same commit as its
// migration. A test writes it and holds it to the migrations (schema_file_test.go);
// nothing makes a database from it. The program carries it to say, when asked, whether
// a database's schema is the one it expects (doctor.go).
//
//go:embed schema.sql
var schemaSQL string

// ExpectedSchema is the schema a database of this build has.
func ExpectedSchema() string { return schemaSQL }

// schemaHeader is the lines the file begins with.
const schemaHeader = "-- The whole schema, as every migration in migrations/ together leaves it.\n" +
	"-- Written by a test, never by hand (schema_file_test.go says how). Nothing reads\n" +
	"-- this file to make a database: the migrations do that.\n"

// SchemaText is the schema of this database in the form of schema.sql: its tables with
// their indexes and triggers, in the order of the tables' names. SQLite's own tables
// and the search index's inner tables (made by the index itself) are left out.
func (s *Store) SchemaText(ctx context.Context) (string, error) {
	return schemaTextOf(ctx, s.db)
}

func schemaTextOf(ctx context.Context, on runner) (string, error) {
	type object struct{ kind, name, table, sql string }
	objects, err := all(ctx, on, func(r row) (object, error) {
		var o object
		return o, r.Scan(&o.kind, &o.name, &o.table, &o.sql)
	}, `SELECT type, name, tbl_name, sql FROM sqlite_schema
		WHERE sql IS NOT NULL AND name NOT LIKE 'sqlite\_%' ESCAPE '\'
		ORDER BY tbl_name, CASE type WHEN 'table' THEN 0 WHEN 'index' THEN 1 WHEN 'trigger' THEN 2 ELSE 3 END, name`)
	if err != nil {
		return "", err
	}
	inner := map[string]bool{}
	for _, o := range objects {
		if strings.HasPrefix(strings.ToUpper(o.sql), "CREATE VIRTUAL TABLE") {
			for _, part := range []string{"_data", "_idx", "_content", "_docsize", "_config"} {
				inner[o.name+part] = true
			}
		}
	}
	var out strings.Builder
	out.WriteString(schemaHeader)
	table := ""
	for _, o := range objects {
		if inner[o.name] || inner[o.table] {
			continue
		}
		if o.table != table {
			table = o.table
			out.WriteString("\n-- " + table + "\n")
		}
		lines := strings.Split(strings.TrimRight(strings.ReplaceAll(o.sql, "\r\n", "\n"), " \t\n"), "\n")
		for i, line := range lines {
			line = strings.TrimRight(line, " \t")
			if i == len(lines)-1 {
				line += ";"
			}
			out.WriteString(line + "\n")
		}
	}
	return out.String(), nil
}
