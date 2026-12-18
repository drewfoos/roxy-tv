package main

import (
	"io"
	"log/slog"
	"os"
	"strings"
	"testing"
)

// The log goes to standard output: under Docker's journald driver standard error is filed
// at priority 3 (err), and every line of the server's, INFO included, read as an error.
func TestTheLogGoesToStandardOutput(t *testing.T) {
	r, w, err := os.Pipe()
	if err != nil {
		t.Fatal(err)
	}
	stdout, stderr := os.Stdout, os.Stderr
	os.Stdout, os.Stderr = w, nil
	defer func() { os.Stdout, os.Stderr = stdout, stderr }()
	newLogger(slog.LevelInfo).Info("a line of the server's")
	w.Close()
	got, _ := io.ReadAll(r)
	if !strings.Contains(string(got), "a line of the server's") || !strings.Contains(string(got), "level=INFO") {
		t.Fatalf("standard output held %q", got)
	}
}
