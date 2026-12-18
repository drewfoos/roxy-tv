package safe

import (
	"fmt"
	"go/ast"
	"go/parser"
	"go/token"
	"io/fs"
	"path"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"testing"
)

const module = "github.com/roxy-media/roxy/server/"

// source is the server's code as the rule reads it: every file outside tests, and every
// function by package and name.
type source struct {
	fset    *token.FileSet
	files   map[string]*ast.File // by path from the server's root
	funcs   map[string][]decl    // "pkg dir" + "." + name (functions)
	methods map[string][]decl    // name -> methods of that name, any package
}

type decl struct {
	pkg  string // dir from the server's root
	file string
	fn   *ast.FuncDecl
}

func readSource(t *testing.T) *source {
	t.Helper()
	root, err := filepath.Abs("../..")
	if err != nil {
		t.Fatal(err)
	}
	src := &source{fset: token.NewFileSet(), files: map[string]*ast.File{}, funcs: map[string][]decl{}, methods: map[string][]decl{}}
	err = filepath.WalkDir(root, func(p string, d fs.DirEntry, err error) error {
		if err != nil {
			return err
		}
		if d.IsDir() && (d.Name() == "node_modules" || d.Name() == "testdata" || strings.HasPrefix(d.Name(), ".")) {
			return filepath.SkipDir
		}
		if d.IsDir() || !strings.HasSuffix(p, ".go") || strings.HasSuffix(p, "_test.go") {
			return nil
		}
		rel, _ := filepath.Rel(root, p)
		rel = filepath.ToSlash(rel)
		f, err := parser.ParseFile(src.fset, p, nil, parser.ParseComments)
		if err != nil {
			return err
		}
		src.files[rel] = f
		pkg := path.Dir(rel)
		for _, d := range f.Decls {
			fn, ok := d.(*ast.FuncDecl)
			if !ok || fn.Body == nil {
				continue
			}
			if fn.Recv == nil {
				src.funcs[pkg+"."+fn.Name.Name] = append(src.funcs[pkg+"."+fn.Name.Name], decl{pkg, rel, fn})
			} else {
				src.methods[fn.Name.Name] = append(src.methods[fn.Name.Name], decl{pkg, rel, fn})
			}
		}
		return nil
	})
	if err != nil {
		t.Fatal(err)
	}
	if len(src.files) < 100 {
		t.Fatalf("read %d files of the server: is the look at the source still looking?", len(src.files))
	}
	return src
}

// safeCall says whether call is safe.<one of names> (in package safe itself, a bare name).
func safeCall(file string, call *ast.CallExpr, names ...string) bool {
	switch f := call.Fun.(type) {
	case *ast.SelectorExpr:
		if id, ok := f.X.(*ast.Ident); ok && id.Name == "safe" {
			for _, n := range names {
				if f.Sel.Name == n {
					return true
				}
			}
		}
	case *ast.Ident:
		if strings.HasPrefix(file, "internal/safe/") {
			for _, n := range names {
				if f.Name == n {
					return true
				}
			}
		}
	}
	return false
}

// imports maps a file's import names to their paths.
func imports(f *ast.File) map[string]string {
	out := map[string]string{}
	for _, im := range f.Imports {
		p, _ := strconv.Unquote(im.Path.Value)
		name := path.Base(p)
		if im.Name != nil {
			name = im.Name.Name
		}
		out[name] = p
	}
	return out
}

// targets are the server's functions a call may run, where the call can be told from its
// text: a function of the same package, a function of another of the server's packages,
// or a method of that name (of the package a field or variable is named after, when it
// is named after one; else of the same package; else the only one of that name).
func (src *source) targets(file string, call *ast.CallExpr) []decl {
	pkg := path.Dir(file)
	switch f := call.Fun.(type) {
	case *ast.Ident:
		return src.funcs[pkg+"."+f.Name]
	case *ast.SelectorExpr:
		if id, ok := f.X.(*ast.Ident); ok {
			if p, ok := imports(src.files[file])[id.Name]; ok {
				if strings.HasPrefix(p, module) {
					return src.funcs[strings.TrimPrefix(p, module)+"."+f.Sel.Name]
				}
				return nil // the standard library, or another module
			}
		}
		cands := src.methods[f.Sel.Name]
		named := ""
		switch x := f.X.(type) {
		case *ast.Ident:
			named = x.Name
		case *ast.SelectorExpr:
			named = x.Sel.Name
		}
		var same, byName []decl
		for _, c := range cands {
			if c.pkg == pkg {
				same = append(same, c)
			}
			if path.Base(c.pkg) == named {
				byName = append(byName, c)
			}
		}
		switch {
		case len(byName) > 0:
			return byName
		case len(same) > 0:
			return same
		case len(cands) == 1:
			return cands // (one of several of that name is too likely another's: wg.Wait is not the hub's)
		}
	}
	return nil
}

// optedOut says whether a loop carries "// safe: <why>" on its own line or the one above:
// a loop whose body is no item's work (it waits, or only gathers).
func (src *source) optedOut(f *ast.File, n ast.Node) bool {
	line := src.fset.Position(n.Pos()).Line
	for _, g := range f.Comments {
		end := src.fset.Position(g.End()).Line
		if (end == line || end == line-1) && strings.HasPrefix(strings.TrimSpace(strings.TrimPrefix(g.List[len(g.List)-1].Text, "//")), "safe:") {
			return true
		}
	}
	return false
}

// guarded says whether a loop's body runs its items through safe (Do, DoErr, or a
// goroutine of their own each: Go, Work).
func guarded(file string, body ast.Node) bool {
	found := false
	ast.Inspect(body, func(n ast.Node) bool {
		if c, ok := n.(*ast.CallExpr); ok && safeCall(file, c, "Do", "DoErr", "Go", "Work") {
			found = true
		}
		return !found
	})
	return found
}

// Every goroutine of the server is started through safe.Go or safe.Work, and a loop in
// what one runs (any loop of the function given; an endless one of the server's functions
// it calls, which the text tells) runs each item through safe.Do (or starts it through
// safe.Go), or says why it need not ("// safe: ..."). A panic in any of 55 goroutines ended the server;
// the music scan and the preview and intro sweeps meet the same file again right after
// the next start, so one bad file made a loop of starts and crashes.
func TestEveryGoroutineIsGuarded(t *testing.T) {
	src := readSource(t)
	var errs []string
	fail := func(pos token.Pos, format string, args ...any) {
		p := src.fset.Position(pos)
		root, _ := filepath.Abs("../..")
		rel, _ := filepath.Rel(root, p.Filename)
		errs = append(errs, fmt.Sprintf("%s:%d: %s", filepath.ToSlash(rel), p.Line, fmt.Sprintf(format, args...)))
	}
	checked := map[*ast.FuncDecl]bool{}
	// loops checks the loops of body: every loop of the function a goroutine is started
	// with (depth 0), and the endless ones (`for {`, a loop with no condition: a worker's)
	// of the server's functions it calls, and of those they call (depth 1 and 2). A
	// worker started from another package (the library's watch, the music scan, the
	// discovery beacon) has its loop there.
	var loops func(file string, body ast.Node, depth int)
	loops = func(file string, body ast.Node, depth int) {
		ast.Inspect(body, func(n ast.Node) bool {
			switch x := n.(type) {
			case *ast.CallExpr:
				if safeCall(file, x, "Go", "Work", "Do", "DoErr") {
					return false // what is handed to safe is checked where it stands (Go, Work) or guarded (Do)
				}
				if depth < 2 {
					for _, d := range src.targets(file, x) {
						if !checked[d.fn] {
							checked[d.fn] = true
							loops(d.file, d.fn.Body, depth+1)
						}
					}
				}
			case *ast.ForStmt:
				if (depth == 0 || x.Cond == nil) && !guarded(file, x.Body) && !src.optedOut(src.files[file], x) {
					fail(x.Pos(), "a loop in a goroutine whose items are not run through safe.Do (or say why: // safe: ...)")
				}
			case *ast.RangeStmt:
				if depth == 0 && !guarded(file, x.Body) && !src.optedOut(src.files[file], x) {
					fail(x.Pos(), "a loop in a goroutine whose items are not run through safe.Do (or say why: // safe: ...)")
				}
			}
			return true
		})
	}
	starts := 0
	for file, f := range src.files {
		inSafe := strings.HasPrefix(file, "internal/safe/")
		ast.Inspect(f, func(n ast.Node) bool {
			switch x := n.(type) {
			case *ast.GoStmt:
				if !inSafe {
					fail(x.Pos(), "a go statement: start it with safe.Go or safe.Work, which recover a panic")
				}
			case *ast.CallExpr:
				if safeCall(file, x, "Go", "Work") && !inSafe {
					starts++
					if len(x.Args) == 2 {
						loops(file, x.Args[1], 0)
					}
				}
			}
			return true
		})
	}
	sort.Strings(errs)
	for _, e := range errs {
		t.Error(e)
	}
	if starts < 40 {
		t.Errorf("found %d goroutines started through safe: is the look at the source still looking?", starts)
	}
}
