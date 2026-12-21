package api

import (
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"testing"
)

// codeWritten finds the codes the server writes in its source: the third argument of
// writeErrorCode and refuseStart, a "code" key of an answer (a map, or JSON written out),
// and a constant named code… or Code….
var codeWritten = []*regexp.Regexp{
	regexp.MustCompile(`writeErrorCode\(\s*w,\s*[^,]+,\s*"([a-z_]+)"`),
	regexp.MustCompile(`refuseStart\(\s*w,\s*r,\s*[^,]+,\s*"([a-z_]+)"`),
	regexp.MustCompile(`"code":\s*"([a-z_]+)"`),
	regexp.MustCompile(`\b[cC]ode[A-Z][A-Za-z]*\s*=\s*"([a-z_]+)"`),
}

// Every code the server answers with is in docs/api/errors.md, with the words its
// clients show for it, and every code there is one the server answers with: the table
// the web, the phone and the TV word their errors by. The codes were documented in four
// files and one (setup_code) in none, and the clients read 3 of 35 (EC-7).
func TestEveryCodeIsInTheTableOfWords(t *testing.T) {
	doc, err := os.ReadFile(filepath.Join("..", "..", "..", "docs", "api", "errors.md"))
	if os.IsNotExist(err) {
		t.Skip("the repository's docs are not here, only server/ (as in the image's ffmpeg tests)")
	}
	if err != nil {
		t.Fatal(err)
	}

	written := map[string]string{} // code -> a file that writes it
	for _, dir := range []string{".", "../auth", "../fault", "../web"} {
		files, err := filepath.Glob(filepath.Join(dir, "*.go"))
		if err != nil {
			t.Fatal(err)
		}
		for _, f := range files {
			if strings.HasSuffix(f, "_test.go") {
				continue
			}
			src, err := os.ReadFile(f)
			if err != nil {
				t.Fatal(err)
			}
			for _, re := range codeWritten {
				for _, m := range re.FindAllStringSubmatch(string(src), -1) {
					written[m[1]] = f
				}
			}
		}
	}
	if len(written) < 50 {
		t.Fatalf("only %d codes found in the source: the patterns no longer see how codes are written", len(written))
	}

	documented := map[string]bool{}
	reasons := map[string]bool{}
	table := ""
	for _, line := range strings.Split(strings.ReplaceAll(string(doc), "\r\n", "\n"), "\n") {
		if !strings.HasPrefix(line, "|") {
			table = ""
			continue
		}
		cells := strings.Split(strings.Trim(line, "|"), "|")
		first := strings.TrimSpace(cells[0])
		switch {
		case table == "" && (first == "Code" || first == "`reason`" || first == "Field"):
			table = first
			continue
		case strings.HasPrefix(first, "---"):
			continue
		}
		name := strings.Trim(first, "`")
		if table == "Code" {
			documented[name] = true
			if len(cells) < 4 || strings.TrimSpace(cells[3]) == "" {
				t.Errorf("errors.md: %s has no words for clients: %s", name, line)
			}
		}
		if table == "`reason`" {
			reasons[name] = true
		}
	}

	var missing, stale []string
	for c, f := range written {
		if !documented[c] {
			missing = append(missing, c+" ("+filepath.Base(f)+")")
		}
	}
	for c := range documented {
		if _, ok := written[c]; !ok {
			stale = append(stale, c)
		}
	}
	sort.Strings(missing)
	sort.Strings(stale)
	if len(missing) > 0 {
		t.Errorf("codes the server answers with that docs/api/errors.md does not word: %v", missing)
	}
	if len(stale) > 0 {
		t.Errorf("codes in docs/api/errors.md that the server never answers with: %v", stale)
	}

	// The reasons a sign-in ended, as the store names them, each with its words.
	store, err := os.ReadFile(filepath.Join("..", "store", "signins_ended.go"))
	if err != nil {
		t.Fatal(err)
	}
	for _, m := range regexp.MustCompile(`\bEnded[A-Z][A-Za-z]*\s*=\s*"([a-z_]+)"`).FindAllStringSubmatch(string(store), -1) {
		if !reasons[m[1]] {
			t.Errorf("the reason %q a sign-in ends for is not in errors.md's table of reasons", m[1])
		}
		delete(reasons, m[1])
	}
	for r := range reasons {
		t.Errorf("errors.md words a reason the store never gives: %q", r)
	}
}
