package packaging

import (
	"io/fs"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"testing"
)

// The forms a test looks for the real ffmpeg in (scripts/ffmpeg-test-packages.sh knows
// the same ones).
var realFFmpeg = regexp.MustCompile(`(ffmpeg\.|[=(] *)New\(("", ""|os\.Getenv\()|exec\.LookPath\("ff(mpeg|probe)"\)`)

// ffmpegPackages are the server's packages (./internal/x) with a test that looks for the
// real ffmpeg, found by reading the tests.
func ffmpegPackages(t *testing.T) []string {
	t.Helper()
	server := filepath.Join(repo, "server")
	seen := map[string]bool{}
	for _, top := range []string{"internal", "cmd"} {
		err := filepath.WalkDir(filepath.Join(server, top), func(path string, d fs.DirEntry, err error) error {
			if err != nil || d.IsDir() || !strings.HasSuffix(path, "_test.go") {
				return err
			}
			b, err := os.ReadFile(path)
			if err != nil {
				return err
			}
			if realFFmpeg.Match(b) {
				rel, err := filepath.Rel(server, filepath.Dir(path))
				if err != nil {
					return err
				}
				seen["./"+filepath.ToSlash(rel)] = true
			}
			return nil
		})
		if err != nil {
			t.Fatal(err)
		}
	}
	var out []string
	for p := range seen {
		out = append(out, p)
	}
	sort.Strings(out)
	return out
}

// jobs cuts a workflow into its jobs (id -> its lines), as the file is written: two
// spaces before a job's id under "jobs:".
func jobs(workflow string) map[string]string {
	out := map[string]string{}
	id, in := "", false
	jobID := regexp.MustCompile(`^  ([A-Za-z0-9_-]+):\s*$`)
	for _, l := range strings.Split(workflow, "\n") {
		if strings.HasPrefix(l, "jobs:") {
			in = true
			continue
		}
		if !in {
			continue
		}
		if m := jobID.FindStringSubmatch(l); m != nil {
			id = m[1]
			continue
		}
		if id != "" {
			out[id] += l + "\n"
		}
	}
	return out
}

// Every test that needs the real ffmpeg is run by CI, against the ffmpeg of the runner's
// Ubuntu and against the jellyfin-ffmpeg the image ships: the integration jobs run every
// package that has such a test WHOLE, as scripts/ffmpeg-test-packages.sh lists them. The
// job used to name the tests it ran, and four tests (three of them from the day's fixes)
// were in none of its lists, so nothing ran them anywhere (phase-2 audit, operations 10).
func TestEveryRealFFmpegTestRunsInCI(t *testing.T) {
	want := ffmpegPackages(t)
	if len(want) < 5 {
		t.Fatalf("only %v look for the real ffmpeg: the rule went blind", want)
	}

	// The script finds the same packages as this test's reading of the tests.
	cmd := exec.Command("sh", filepath.Join(repo, "server", "scripts", "ffmpeg-test-packages.sh"))
	out, err := cmd.Output()
	if err != nil {
		t.Fatalf("scripts/ffmpeg-test-packages.sh: %v", err)
	}
	if got := strings.Fields(string(out)); strings.Join(got, " ") != strings.Join(want, " ") {
		t.Errorf("scripts/ffmpeg-test-packages.sh lists %v; the tests that look for ffmpeg are in %v", got, want)
	}

	// Both integration jobs run what the script lists, whole (no -run), with ffmpeg
	// required (a test that cannot run fails), and the one job installs what the image does.
	all := jobs(read(t, ".github/workflows/ci.yml"))
	for _, id := range []string{"integration", "integration-shipped"} {
		job, ok := all[id]
		if !ok {
			t.Errorf("ci.yml has no job %q", id)
			continue
		}
		runs := false
		for _, l := range strings.Split(job, "\n") {
			if strings.Contains(l, "go test") && strings.Contains(l, "$(scripts/ffmpeg-test-packages.sh)") {
				runs = true
				if regexp.MustCompile(`\s-run[\s=]`).MatchString(l) {
					t.Errorf("ci.yml job %s runs the ffmpeg packages with -run: they must run whole (%s)", id, strings.TrimSpace(l))
				}
			}
		}
		if !runs {
			t.Errorf("ci.yml job %s does not run `go test … $(scripts/ffmpeg-test-packages.sh)`", id)
		}
		if !strings.Contains(job, "ROXY_REQUIRE_INTEGRATION") {
			t.Errorf("ci.yml job %s does not set ROXY_REQUIRE_INTEGRATION: a test without ffmpeg would skip and the job pass", id)
		}
	}
	if job := all["integration-shipped"]; job != "" {
		for _, must := range []string{"ARG JELLYFIN_FFMPEG_VERSION=", "ARG JELLYFIN_FFMPEG_SHA256_amd64=", "sha256sum -c", "/usr/lib/jellyfin-ffmpeg"} {
			if !strings.Contains(job, must) {
				t.Errorf("ci.yml job integration-shipped does not have %q: it must install the .deb the Dockerfile pins, checked, and test with it", must)
			}
		}
	}
}
