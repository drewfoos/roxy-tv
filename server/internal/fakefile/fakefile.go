// Package fakefile tells a file named as media that is something else: a program, a script
// or an archive given a video's or a song's name. Torrents and Soulseek shares carry such
// fakes (one named as an episode was a 1.2 GB Windows program); the library and the music
// scan refuse them, so a fake never becomes an episode or a song in Roxy. Nothing is ever
// run by Roxy, but a fake that played as nothing and sat among the episodes misled.
package fakefile

import (
	"bytes"
	"errors"
	"fmt"
	"io"

	"github.com/roxy-media/roxy/server/internal/safefs"
)

// ErrNotMedia is the refusal of a file named as media whose content is not.
var ErrNotMedia = errors.New("not media")

// starts are the beginnings of what is never a video or a song, and what each is.
var starts = []struct {
	head []byte
	what string
}{
	{[]byte("MZ"), "a Windows program"},
	{[]byte("\x7fELF"), "a Linux program"},
	{[]byte("#!"), "a script"},
	{[]byte("PK\x03\x04"), "a zip archive"},
	{[]byte("Rar!"), "a rar archive"},
	{[]byte("7z\xbc\xaf\x27\x1c"), "a 7z archive"},
	{[]byte("\xca\xfe\xba\xbe"), "a Java or macOS program"},
	{[]byte("\xcf\xfa\xed\xfe"), "a macOS program"},
	{[]byte("\xfe\xed\xfa\xcf"), "a macOS program"},
	{[]byte("dex\n"), "an Android program"},
}

// What says what a file beginning with head is when it is a program, a script or an
// archive, and "" when it is not one of them (it may still be a damaged or an odd file:
// only what is certainly not media is told).
func What(head []byte) string {
	for _, s := range starts {
		if bytes.HasPrefix(head, s.head) {
			return s.what
		}
	}
	return ""
}

// Check reads the start of the file at path and refuses it (ErrNotMedia, saying what it
// is) when it is a program, a script or an archive. A file that cannot be read is not
// judged here: whoever reads it next says why.
func Check(path string) error {
	f, _, err := safefs.OpenRegular(path)
	if err != nil {
		return nil
	}
	defer f.Close()
	head := make([]byte, 16)
	n, _ := io.ReadFull(f, head)
	if what := What(head[:n]); what != "" {
		return fmt.Errorf("%w: it is %s", ErrNotMedia, what)
	}
	return nil
}
