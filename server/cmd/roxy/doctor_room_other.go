//go:build !unix

package main

// roomIn: not told on this system (see doctor_room_unix.go).
func roomIn(dir string) (free int64, known bool) { return 0, false }
