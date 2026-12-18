//go:build !linux

package rootid

// Of is not known off Linux (the server runs on Linux): an emptied library's records are
// then only removed once an admin confirms it (library.Library.AcceptEmpty).
func Of(path string) (string, error) { return "", nil }

// Device is not known off Linux: no drive mounted inside a folder is told apart.
func Device(path string) (uint64, bool) { return 0, false }
