//go:build !linux

package ffmpeg

import "errors"

// The fence is Linux's Landlock: elsewhere there is none, and ffmpeg runs as it did.
func landlockABI() (int, error) { return 0, errors.New("only on Linux") }

// RunFenced is for the helper, which is only ever started where there is a fence.
func RunFenced() {}

func syscallLayer() bool { return false }
