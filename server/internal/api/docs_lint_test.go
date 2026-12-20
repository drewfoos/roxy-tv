package api

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// The integrator docs promised `?api_key=` on a conversion's, a picture's and the app
// update's address ("since libmpv cannot send headers"); every one answers 401 to it. A
// key in an address is read on the webhook routes only (auth.TokenFromRequest), and a
// player's address carries a media token. So the docs may name `api_key` only in a
// paragraph (or a table row) about the webhooks.
func TestDocsNameAPIKeyOnlyForWebhooks(t *testing.T) {
	if _, err := os.Stat(filepath.Join("..", "..", "..", "apps")); os.IsNotExist(err) {
		t.Skip("the repository's docs are not here, only server/ (as in the image's ffmpeg tests)")
	}
	files, err := filepath.Glob(filepath.Join("..", "..", "..", "docs", "api", "*.md"))
	if err != nil || len(files) == 0 {
		t.Fatalf("no API docs found (%v)", err)
	}
	files = append(files, filepath.Join("..", "..", "..", "README.md"), filepath.Join("..", "..", "..", "docs", "SECURITY.md"))
	for _, f := range files {
		b, err := os.ReadFile(f)
		if err != nil {
			t.Fatal(err)
		}
		for _, block := range docBlocks(string(b)) {
			if strings.Contains(block, "api_key") && !strings.Contains(block, "/v1/webhooks") && !strings.Contains(block, "/v1/ingest") {
				t.Errorf("%s names api_key where the webhooks are not the subject:\n%s", filepath.Base(f), block)
			}
		}
	}
}

// docBlocks splits Markdown into paragraphs, and a table into its rows.
func docBlocks(doc string) []string {
	var out []string
	for _, para := range strings.Split(strings.ReplaceAll(doc, "\r\n", "\n"), "\n\n") {
		var rest []string
		for _, line := range strings.Split(para, "\n") {
			if strings.HasPrefix(strings.TrimSpace(line), "|") {
				out = append(out, line)
			} else {
				rest = append(rest, line)
			}
		}
		out = append(out, strings.Join(rest, "\n"))
	}
	return out
}
