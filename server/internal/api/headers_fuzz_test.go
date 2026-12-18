package api

import (
	"strings"
	"testing"
)

// A file's or an attachment's own name goes into a Content-Disposition header: whatever it
// holds, no line break gets into the header (a second header, or a page of its own), and an
// attachment's name keeps no folder.
func FuzzContentDisposition(f *testing.F) {
	f.Add("Show - S01E01.mkv")
	f.Add("a\r\nSet-Cookie: x=y.ttf")
	f.Add("\"quoted\";name=\"x\".otf")
	f.Fuzz(func(t *testing.T, name string) {
		for _, kind := range []string{"inline", "attachment"} {
			h := contentDisposition(kind, name)
			if strings.ContainsAny(h, "\r\n\x00") {
				t.Fatalf("%q -> %q", name, h)
			}
		}
		// An attachment's name keeps no folder (control characters go in the header, above).
		if n := safeAttachmentName(name); strings.ContainsAny(n, "/\\") || n == "" {
			t.Fatalf("attachment %q named %q", name, n)
		}
	})
}
