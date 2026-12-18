package store

import "context"

// Writable says whether the database takes a write now: a small one, committed (the time,
// in a setting of its own), so that a full disk, a database that cannot be written or
// damaged pages answer with their error, a full disk named as one (ErrDiskFull). The
// server's other writes fail the same way at the same time; this one is made on request,
// for the deep health check (GET /healthz?deep=1), so that what happened to the last
// writes is known before an owner's write meets it.
func (s *Store) Writable(ctx context.Context) error {
	return diskTrouble(s.path, s.SetSetting(ctx, "health.written", Now()))
}
