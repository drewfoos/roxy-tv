//go:build race

package store

// underRace: the tests run under the race detector, where SQLite's own work (Go code
// here) takes thirty to fifty times as long. A test whose point is a large amount of it
// does less of it there.
const underRace = true
