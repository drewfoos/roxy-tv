package store

import "context"

// MigrationHistory is how many migrations the database at path says were applied to it,
// read without changing anything (OpenToExamine): 0 for a database with no record of
// them at all, which no database Roxy made is.
func MigrationHistory(path string) (int, error) {
	st, err := OpenToExamine(path)
	if err != nil {
		return 0, err
	}
	defer st.Close()
	ctx := context.Background()
	tables, _, err := one(ctx, st.db, value[int], `SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'schema_migrations'`)
	if err != nil || tables == 0 {
		return 0, err
	}
	n, _, err := one(ctx, st.db, value[int], `SELECT COUNT(*) FROM schema_migrations`)
	return n, err
}
