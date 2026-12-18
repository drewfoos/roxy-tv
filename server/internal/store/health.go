package store

import (
	"os"
	"time"
)

// What the server's health check asks of the database besides a write (Writable,
// writable.go) (api: GET /healthz?deep=1). Each is cheap: the check is asked every
// minute by a monitor.

// troubleKept is how long trouble the statements met counts when nothing says it is over.
const troubleKept = 5 * time.Minute

// Trouble is what the database's statements said of it lately: "corrupt" (pages that do
// not read), "full" (the disk, or the database's own limit), "io" (the disk answers with
// errors), "readonly", or "" for nothing. It is over when the statement that met it goes
// through again, or after troubleKept.
func (s *Store) Trouble() string {
	kind, _ := s.watch.Trouble(troubleKept)
	return kind
}

// UpgradeUnfinished: the note of an upgrade under way stands beside the database while a
// server runs on it: an upgrade a newer build began and did not finish, which this
// (older) build leaves for it (premigrate.go, upgradeDone).
func (s *Store) UpgradeUnfinished() bool {
	_, err := os.Stat(s.path + upgradingMark)
	return err == nil
}
