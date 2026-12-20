package library

import (
	"errors"
	"io/fs"
	"log/slog"
	"path"
	"path/filepath"
	"regexp"
	"strings"

	"github.com/roxy-media/roxy/server/internal/safefs"
)

// .ignore / .roxyignore files with patterns, read the way Jellyfin reads them (gitignore
// rules): each folder's file applies to everything below it, including one at the library
// root. An empty file (or one with only comments) ignores its whole folder, as before.
// Plex's .plexignore is read with them, its own way (plexIgnore).
//
//	# comment          blank lines and comments are skipped
//	*.sample.mkv       no slash: a name, at any depth below
//	/Bonus             leading slash: only right in this folder
//	Extras/            trailing slash: folders only
//	Season 0*/**       ** spans any number of folders
//	!keep.mkv          ! brings back what an earlier line ignored (the last match wins)

type ignoreRule struct {
	re      *regexp.Regexp
	dirOnly bool
	negate  bool
}

// ignoreRules is one folder's .ignore: all=true for an empty one (everything below).
type ignoreRules struct {
	all   bool
	rules []ignoreRule
}

// maxIgnore is the most an .ignore may hold.
const maxIgnore = 1 << 20

// plexIgnore is Plex's ignore file: a pattern a line for its folder and everything below
// ("Specials/*", "*sample*", "Pet Week 2007.avi"), "#" comments. Unlike an .ignore, an empty
// one leaves out nothing, and a line is never a "!" negation.
const plexIgnore = ".plexignore"

// readIgnore reads dir's .ignore or .roxyignore, and its .plexignore; nil when it has none.
func readIgnore(dir string) *ignoreRules {
	var r *ignoreRules
	for _, m := range IgnoreMarkers {
		if b, ok := readIgnoreFile(dir, m); ok {
			r = parseIgnore(b, false)
			break
		}
	}
	if b, ok := readIgnoreFile(dir, plexIgnore); ok {
		if r == nil {
			r = &ignoreRules{}
		}
		if !r.all {
			r.rules = append(r.rules, parseIgnore(b, true).rules...)
		}
	}
	return r
}

// readIgnoreFile reads an ignore file of dir; false when there is none, or none that can
// be read.
func readIgnoreFile(dir, name string) ([]byte, bool) {
	// A regular file of a sane size only: a pipe named .ignore held the scan for good, and
	// the rules are a few lines.
	b, err := safefs.ReadRegular(filepath.Join(dir, name), maxIgnore)
	if err != nil {
		if !errors.Is(err, fs.ErrNotExist) {
			slog.Warn("library: an ignore file that cannot be read is left out", "folder", dir, "file", name, "err", err)
		}
		return nil, false
	}
	return b, true
}

// parseIgnore reads an ignore file's lines: an .ignore's (all, when it holds none), or a
// .plexignore's (plex: never all, never a negation).
func parseIgnore(b []byte, plex bool) *ignoreRules {
	r := &ignoreRules{}
	for _, line := range strings.Split(string(b), "\n") {
		line = strings.TrimRight(line, "\r")
		if t := strings.TrimSpace(line); t == "" || strings.HasPrefix(t, "#") {
			continue
		}
		if rule, ok := compileIgnore(strings.TrimSpace(line), !plex); ok {
			r.rules = append(r.rules, rule)
		}
	}
	r.all = !plex && len(r.rules) == 0
	return r
}

// compileIgnore compiles one pattern; negations says a leading "!" is one.
func compileIgnore(p string, negations bool) (ignoreRule, bool) {
	var r ignoreRule
	if negations && strings.HasPrefix(p, "!") {
		r.negate, p = true, p[1:]
	}
	if strings.HasSuffix(p, "/") {
		r.dirOnly, p = true, strings.TrimRight(p, "/")
	}
	anchored := strings.HasPrefix(p, "/") || strings.Contains(p, "/")
	p = strings.TrimPrefix(p, "/")
	if p == "" {
		return r, false
	}
	var b strings.Builder
	b.WriteString("(?i)^")
	if !anchored {
		b.WriteString("(?:.*/)?")
	}
	for i := 0; i < len(p); i++ {
		switch c := p[i]; c {
		case '*':
			if i+1 < len(p) && p[i+1] == '*' {
				b.WriteString(".*")
				i++
				if i+1 < len(p) && p[i+1] == '/' {
					i++
					b.WriteString("/?")
				}
			} else {
				b.WriteString("[^/]*")
			}
		case '?':
			b.WriteString("[^/]")
		default:
			b.WriteString(regexp.QuoteMeta(string(c)))
		}
	}
	b.WriteString("(?:/.*)?$") // a folder that matches takes everything in it along
	re, err := regexp.Compile(b.String())
	if err != nil {
		return r, false
	}
	r.re = re
	return r, true
}

// match says whether rel (relative to the rules' folder, slash separated) is ignored:
// decided by the last rule that matches it, or by an empty file (everything).
func (r *ignoreRules) match(rel string, isDir bool) (ignored, decided bool) {
	if r.all {
		return true, true
	}
	for _, rule := range r.rules {
		target := rel
		if rule.dirOnly && !isDir {
			// A folder-only rule ("Bonus/") reaches a file through its folders, never by
			// the file's own name: a file called "Bonus" in a subfolder used to be ignored.
			target = path.Dir(rel)
			if target == "." {
				continue
			}
		}
		if rule.re.MatchString(target) {
			ignored, decided = !rule.negate, true
		}
	}
	return ignored, decided
}

// ignoreCache holds each folder's .ignore for one scan.
type ignoreCache map[string]*ignoreRules

// ignored reports whether path (a file or folder below root) is ignored by an .ignore in
// root or any folder between them; the nearest folder's file has the last word.
func (c ignoreCache) ignored(root, path string, isDir bool) bool {
	rel, err := filepath.Rel(root, path)
	if err != nil || rel == "." || strings.HasPrefix(rel, "..") {
		return false
	}
	parts := strings.Split(filepath.ToSlash(rel), "/")
	result := false
	for i := 0; i < len(parts); i++ {
		dir := filepath.Join(root, filepath.FromSlash(strings.Join(parts[:i], "/")))
		rules, ok := c[dir]
		if !ok {
			rules = readIgnore(dir)
			c[dir] = rules
		}
		if rules == nil {
			continue
		}
		if ign, decided := rules.match(strings.Join(parts[i:], "/"), isDir); decided {
			result = ign
		}
	}
	return result
}
