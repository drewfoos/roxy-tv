//go:build linux && !(amd64 || arm64 || arm)

package ffmpeg

import "errors"

// On the other kinds of machine there is no system-call layer (its numbers are the
// machine's own): the fence is Landlock's rules, and the server says so at its start.
func syscallLayer() bool { return false }

func filterSyscalls() error { return errors.New("no system-call filter for this kind of machine") }
