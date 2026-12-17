package ffmpeg

import (
	"go/ast"
	"go/parser"
	"go/token"
	"io/fs"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
	"time"
)

// LocalInputs may be applied to a command twice (by its maker and by what runs it): the
// second time changes nothing.
func TestLocalInputsTwiceIsOnce(t *testing.T) {
	for _, args := range [][]string{
		{"-y", "-i", "a.mkv", "-i", "b.srt", "out.mkv"},
		{"-format_whitelist", "flac,mp3", "-i", "song.flac", "-f", "null", "-"},
		{"-f", "lavfi", "-i", "testsrc", "-i", "a.mkv", "out.ts"},
	} {
		once := LocalInputs(args)
		if twice := LocalInputs(once); !reflect.DeepEqual(once, twice) {
			t.Errorf("%q:\n once  %q\n twice %q", args, once, twice)
		}
	}
}

// A list of protocols other than the local one, said by anybody, does not open an input:
// the local list is put right before it, and ffmpeg goes by the last one said.
func TestLocalInputsOutrankAnotherProtocolList(t *testing.T) {
	got := LocalInputs([]string{"-protocol_whitelist", "http,tcp,file", "-i", "a.mkv"})
	n := len(got)
	if n < 4 || got[n-2] != "-i" || got[n-6] != "-protocol_whitelist" || got[n-5] != localProtocols {
		t.Errorf("another list before the input: %q", got)
	}
}

// standIn writes an ffmpeg that runs script when asked for its version.
func standIn(t *testing.T, script string) string {
	t.Helper()
	dir := t.TempDir()
	for _, name := range []string{"ffmpeg", "ffprobe"} {
		if err := os.WriteFile(filepath.Join(dir, name), []byte("#!/bin/sh\n"+script), 0o755); err != nil {
			t.Fatal(err)
		}
	}
	return dir
}

// Asking ffmpeg its version at start is the one run outside the fence (the fence is not
// set up yet): it is still given ffmpeg's own environment, never the server's keys, and a
// time to answer in.
func TestTheVersionCheckIsGivenNoKeysAndATimeLimit(t *testing.T) {
	t.Setenv("ROXY_SONARR_API_KEY", "a-key")
	dir := standIn(t, `env > "$(dirname "$0")/env.txt"; echo "ffmpeg version 9.9-test"`+"\n")
	ff, err := New(filepath.Join(dir, "ffmpeg"), filepath.Join(dir, "ffprobe"))
	if err != nil || ff.Version != "9.9-test" {
		t.Fatalf("%+v %v", ff, err)
	}
	env, err := os.ReadFile(filepath.Join(dir, "env.txt"))
	if err != nil {
		t.Fatal(err)
	}
	if strings.Contains(string(env), "a-key") || strings.Contains(string(env), "ROXY_") {
		t.Errorf("the version check was handed the server's settings:\n%s", env)
	}

	old := versionLimit
	versionLimit = 200 * time.Millisecond
	t.Cleanup(func() { versionLimit = old })
	dir = standIn(t, "exec sleep 30\n")
	began := time.Now()
	if _, err := New(filepath.Join(dir, "ffmpeg"), filepath.Join(dir, "ffprobe")); err == nil {
		t.Error("an ffmpeg that never answered was taken")
	}
	if took := time.Since(began); took > 10*time.Second {
		t.Errorf("waited %s for an ffmpeg that does not answer", took)
	}
}

// Nothing in the server starts a program but this package, where every start is in the
// fence or is said not to be (Command, CommandUnfenced; the fence's helper execs the
// program it fences). A start anywhere else would be outside the fence, with the server's
// environment.
func TestNothingElseStartsAProgram(t *testing.T) {
	allowed := map[string]bool{"internal/ffmpeg/fence.go": true, "internal/ffmpeg/fence_linux.go": true}
	starts := map[string]map[string]bool{
		"exec":    {"Command": true, "CommandContext": true},
		"os":      {"StartProcess": true},
		"syscall": {"Exec": true, "ForkExec": true, "StartProcess": true},
	}
	root, err := filepath.Abs("../..")
	if err != nil {
		t.Fatal(err)
	}
	found := 0
	err = filepath.WalkDir(root, func(path string, d fs.DirEntry, err error) error {
		if err != nil {
			return err
		}
		if d.IsDir() && (d.Name() == "node_modules" || d.Name() == "testdata" || strings.HasPrefix(d.Name(), ".")) {
			return filepath.SkipDir
		}
		if d.IsDir() || !strings.HasSuffix(path, ".go") || strings.HasSuffix(path, "_test.go") {
			return nil
		}
		rel, _ := filepath.Rel(root, path)
		rel = filepath.ToSlash(rel)
		f, err := parser.ParseFile(token.NewFileSet(), path, nil, 0)
		if err != nil {
			return err
		}
		ast.Inspect(f, func(n ast.Node) bool {
			if lit, ok := n.(*ast.CompositeLit); ok {
				// exec.Cmd{Path: …} starts a program as surely as exec.Command does.
				if sel, ok := lit.Type.(*ast.SelectorExpr); ok {
					if pkg, ok := sel.X.(*ast.Ident); ok && pkg.Name == "exec" && sel.Sel.Name == "Cmd" {
						t.Errorf("%s makes an exec.Cmd of its own", rel)
					}
				}
				return true
			}
			sel, ok := n.(*ast.SelectorExpr)
			if !ok {
				return true
			}
			if pkg, ok := sel.X.(*ast.Ident); ok && starts[pkg.Name][sel.Sel.Name] {
				found++
				if !allowed[rel] {
					t.Errorf("%s starts a program (%s.%s) outside internal/ffmpeg's fence", rel, pkg.Name, sel.Sel.Name)
				}
			}
			return true
		})
		return nil
	})
	if err != nil {
		t.Fatal(err)
	}
	if found < 3 {
		t.Errorf("found %d starts in the fence itself: is the look at the source still looking?", found)
	}
}
