package packaging

import (
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"testing"
)

// repo is the repository's root, seen from this package's folder (server/internal/packaging).
var repo = filepath.Join("..", "..", "..")

func read(t *testing.T, name string) string {
	t.Helper()
	b, err := os.ReadFile(filepath.Join(repo, filepath.FromSlash(name)))
	if err != nil {
		t.Fatal(err)
	}
	return string(b)
}

// instruction is one Dockerfile instruction, its continued lines joined.
type instruction struct {
	line int    // where it begins
	cmd  string // RUN, ADD, HEALTHCHECK, ...
	args string
}

func instructions(text string) []instruction {
	var out []instruction
	var cur *instruction
	for i, l := range strings.Split(strings.ReplaceAll(text, "\r\n", "\n"), "\n") {
		trimmed := strings.TrimSpace(l)
		if cur == nil {
			if trimmed == "" || strings.HasPrefix(trimmed, "#") {
				continue
			}
			cmd, args, _ := strings.Cut(trimmed, " ")
			out = append(out, instruction{line: i + 1, cmd: strings.ToUpper(cmd)})
			cur = &out[len(out)-1]
			trimmed = args
		} else if strings.HasPrefix(trimmed, "#") {
			continue // a comment between continued lines
		}
		more := strings.HasSuffix(trimmed, "\\")
		cur.args += " " + strings.TrimSuffix(trimmed, "\\")
		if !more {
			cur = nil
		}
	}
	return out
}

// steps cuts a shell command at && and ; (enough for the image's RUN lines).
func steps(cmd string) []string {
	return regexp.MustCompile(`&&|;`).Split(cmd, -1)
}

var (
	// A file fetched to a path: curl -o / --output, wget -O / --output-document.
	downloadTo = regexp.MustCompile(`\b(?:curl\b.*?(?:\s-[a-zA-Z]*o|\s--output)|wget\b.*?(?:\s-[a-zA-Z]*O|\s--output-document))[\s=]+("?)(\S+?)("?)(\s|$)`)
	remoteAdd  = regexp.MustCompile(`(?i)\bhttps?://`)
	sha256Pin  = regexp.MustCompile(`(?m)^ARG\s+(\w*SHA256\w*)=(\S*)`)
	hex64      = regexp.MustCompile(`^[0-9a-f]{64}$`)
)

// What the image downloads is checked against a sha256 written in the Dockerfile before
// anything uses it: jellyfin-ffmpeg's .deb, the program that reads every media file, came
// from a release asset by its name alone, and apt checks no signature on a .deb it is
// handed (phase-2 audit, operations 12).
func TestTheImageChecksWhatItDownloads(t *testing.T) {
	text := read(t, "deploy/Dockerfile")
	downloads := 0
	for _, in := range instructions(text) {
		switch in.cmd {
		case "ADD":
			if remoteAdd.MatchString(in.args) && !strings.Contains(in.args, "--checksum=sha256:") {
				t.Errorf("Dockerfile line %d: ADD of an address without --checksum=sha256:", in.line)
			}
		case "RUN":
			parts := steps(in.args)
			for i, s := range parts {
				m := downloadTo.FindStringSubmatch(s)
				if m == nil {
					continue
				}
				downloads++
				path, checked := m[2], false
				for _, later := range parts[i+1:] {
					if strings.Contains(later, path) {
						checked = strings.Contains(later, "sha256sum -c")
						break
					}
				}
				if !checked {
					t.Errorf("Dockerfile line %d: %s is downloaded and used without its sha256 checked first (sha256sum -c naming it, right after the download)", in.line, path)
				}
			}
		}
	}
	if downloads == 0 {
		t.Error("the Dockerfile downloads nothing this test can see: the rule went blind (or the download moved)")
	}
	pins := sha256Pin.FindAllStringSubmatch(text, -1)
	if len(pins) == 0 {
		t.Error("no sha256 is pinned in the Dockerfile (ARG …SHA256…=<64 hex digits>)")
	}
	for _, p := range pins {
		if !hex64.MatchString(p[2]) {
			t.Errorf("ARG %s is %q, not a sha256 (64 lowercase hex digits)", p[1], p[2])
		}
	}
}

var (
	wget = regexp.MustCompile(`\bwget\b`)
	curl = regexp.MustCompile(`\bcurl\b`)
)

// aroundProxies says why a health check's command would go through a proxy ("" when it
// would not). GNU wget and curl both follow http_proxy, and wget has no exemption for
// 127.0.0.1: a proxy set for the server's own calls out would answer the check instead.
func aroundProxies(cmd string) string {
	if wget.MatchString(cmd) && !strings.Contains(cmd, "--no-proxy") {
		return "wget without --no-proxy"
	}
	if curl.MatchString(cmd) && !strings.Contains(cmd, "--noproxy") {
		return "curl without --noproxy"
	}
	return ""
}

// The health checks ask the server itself, never a proxy from the environment (phase-2
// audit, operations 15; Jellyfin's image learned the same).
func TestHealthChecksGoAroundProxies(t *testing.T) {
	checks := 0
	for _, in := range instructions(read(t, "deploy/Dockerfile")) {
		if in.cmd != "HEALTHCHECK" {
			continue
		}
		checks++
		if why := aroundProxies(in.args); why != "" {
			t.Errorf("Dockerfile line %d: the health check runs %s", in.line, why)
		}
	}
	composes, err := filepath.Glob(filepath.Join(repo, "deploy", "docker-compose*.yml"))
	if err != nil || len(composes) == 0 {
		t.Fatalf("no compose files under deploy/ (%v)", err)
	}
	test := regexp.MustCompile(`^\s*test:\s*(.*)$`)
	for _, f := range composes {
		b, err := os.ReadFile(f)
		if err != nil {
			t.Fatal(err)
		}
		for i, l := range strings.Split(string(b), "\n") {
			m := test.FindStringSubmatch(l)
			if m == nil || strings.HasPrefix(strings.TrimSpace(l), "#") {
				continue
			}
			checks++
			if why := aroundProxies(m[1]); why != "" {
				t.Errorf("%s line %d: the health check runs %s", filepath.Base(f), i+1, why)
			}
		}
	}
	if checks == 0 {
		t.Error("no health check found: the rule went blind")
	}
}
