package api

import (
	"go/ast"
	"go/parser"
	"go/token"
	"path/filepath"
	"strings"
	"testing"
)

// Work a request starts that outlives its answer (a scan, a refresh, a sweep) runs on the
// server's context (s.life), so a stopping server tells it, and waits for it, before it
// closes the database. It ran on context.Background() and went on writing into a
// database being closed.
func TestWorkARequestLeavesBehindStopsWithTheServer(t *testing.T) {
	files, err := filepath.Glob("*.go")
	if err != nil {
		t.Fatal(err)
	}
	fset := token.NewFileSet()
	works := 0
	for _, file := range files {
		if strings.HasSuffix(file, "_test.go") {
			continue
		}
		f, err := parser.ParseFile(fset, file, nil, 0)
		if err != nil {
			t.Fatal(err)
		}
		ast.Inspect(f, func(n ast.Node) bool {
			call, ok := n.(*ast.CallExpr)
			if !ok {
				return true
			}
			sel, ok := call.Fun.(*ast.SelectorExpr)
			if !ok || sel.Sel.Name != "Work" {
				return true
			}
			if id, ok := sel.X.(*ast.Ident); !ok || id.Name != "safe" {
				return true
			}
			works++
			ast.Inspect(call, func(m ast.Node) bool {
				if s, ok := m.(*ast.SelectorExpr); ok {
					if id, ok := s.X.(*ast.Ident); ok && id.Name == "context" && (s.Sel.Name == "Background" || s.Sel.Name == "WithoutCancel" || s.Sel.Name == "TODO") {
						t.Errorf("%s: work started by a request runs on context.%s, not the server's (s.life())", fset.Position(s.Pos()), s.Sel.Name)
					}
				}
				return true
			})
			return true
		})
	}
	if works < 8 {
		t.Errorf("found %d pieces of work started by requests: is the look at the source still looking?", works)
	}
}
