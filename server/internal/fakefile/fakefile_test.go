package fakefile

import (
	"errors"
	"os"
	"path/filepath"
	"testing"
)

func TestWhatAFileIsByItsStart(t *testing.T) {
	for head, want := range map[string]string{
		"MZ\x90\x00\x03":         "a Windows program",
		"\x7fELF\x02\x01":        "a Linux program",
		"#!/bin/sh\n":            "a script",
		"PK\x03\x04\x14":         "a zip archive",
		"Rar!\x1a\x07":           "a rar archive",
		"7z\xbc\xaf\x27\x1c\x00": "a 7z archive",
		"\xca\xfe\xba\xbe":       "a Java or macOS program",
		"\xcf\xfa\xed\xfe":       "a macOS program",
		"dex\n035":               "an Android program",
		// Real media begins otherwise: told nothing.
		"\x1a\x45\xdf\xa3\x01":     "",
		"\x00\x00\x00\x20ftypisom": "",
		"ID3\x04\x00":              "",
		"fLaC\x00":                 "",
		"OggS\x00":                 "",
		"RIFF\x24\x00\x00\x00AVI ": "",
		"\x47\x40\x00\x10":         "",
		"":                         "",
		"M":                        "",
	} {
		if got := What([]byte(head)); got != want {
			t.Errorf("%q: %q, want %q", head, got, want)
		}
	}
}

func TestCheckRefusesAFakeAndLetsMediaBe(t *testing.T) {
	dir := t.TempDir()
	write := func(name, content string) string {
		p := filepath.Join(dir, name)
		if err := os.WriteFile(p, []byte(content), 0o644); err != nil {
			t.Fatal(err)
		}
		return p
	}
	err := Check(write("episode.mkv", "MZ\x90\x00 this program cannot be run in DOS mode"))
	if !errors.Is(err, ErrNotMedia) || err.Error() != "not media: it is a Windows program" {
		t.Errorf("a program named as an episode: %v", err)
	}
	if err := Check(write("real.mkv", "\x1a\x45\xdf\xa3 matroska")); err != nil {
		t.Errorf("a real one: %v", err)
	}
	if err := Check(write("tiny.mkv", "")); err != nil {
		t.Errorf("an empty file is not judged here: %v", err)
	}
	if err := Check(filepath.Join(dir, "gone.mkv")); err != nil {
		t.Errorf("a file not there is not judged here: %v", err)
	}
}
