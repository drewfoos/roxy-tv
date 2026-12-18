// Package packaging has no code of its own. Its tests read the files the server is built,
// shipped and tested with (deploy/Dockerfile, the compose files, the CI workflow and the
// scripts beside them) and hold them to rules a reading of the Go code cannot: what the
// image downloads is checked, its health check asks the server itself, and every test
// that needs the real ffmpeg is run by CI.
package packaging
