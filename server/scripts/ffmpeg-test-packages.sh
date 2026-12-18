#!/bin/sh
# The server's packages whose tests need the real ffmpeg, one a line (./internal/...), for
# CI's integration jobs and the deploy script (through ~/ops/roxy-itest/itest.sh) to run
# WHOLE, so a new test there runs without anyone listing its name.
#
# A package is one when one of its tests looks for the real ffmpeg in one of these ways:
#   ffmpeg.New("", "")  ffmpeg.New(os.Getenv(...  New("", "") (in package ffmpeg)
#   exec.LookPath("ffmpeg")  exec.LookPath("ffprobe")
# Such a test skips where there is no ffmpeg and FAILS where ROXY_REQUIRE_INTEGRATION is
# set, so a green run means it ran. internal/packaging's TestEveryRealFFmpegTestRunsInCI
# holds this list, CI and the same rule in Go together.
set -eu
cd "$(dirname "$0")/.."
grep -rlE --include='*_test.go' \
  '(ffmpeg\.|[=(] *)New\(("", ""|os\.Getenv\()|exec\.LookPath\("ff(mpeg|probe)"\)' internal cmd |
  while IFS= read -r f; do dirname "$f"; done | sort -u | sed 's|^|./|'
