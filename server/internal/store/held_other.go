//go:build !unix

package store

import "os"

// (No lock is taken on this system: see held.go. Roxy runs on Linux.)
func lockFile(*os.File) (held bool, err error) { return false, nil }
func unlockFile(*os.File)                      {}
func lockedByAnother(*os.File) bool            { return false }
