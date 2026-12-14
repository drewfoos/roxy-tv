package store

import (
	"go/ast"
	"go/parser"
	"go/token"
	"path/filepath"
	"regexp"
	"strings"
	"testing"
)

// Rules of the store's own source, checked by reading it (docs/DATABASE.md, "Rules").
// They stand in for what a helper will make impossible to write once the reads go
// through one (stage 4 of the roadmap); until then, and after, they catch a slip.

// storeFuncs calls f for every function of the store's own files (tests left out).
func storeFuncs(t *testing.T, f func(fset *token.FileSet, file string, fn *ast.FuncDecl)) {
	t.Helper()
	files, err := filepath.Glob("*.go")
	if err != nil || len(files) < 20 {
		t.Fatalf("the store's files: %d found, %v", len(files), err)
	}
	fset := token.NewFileSet()
	for _, file := range files {
		if strings.HasSuffix(file, "_test.go") {
			continue
		}
		parsed, err := parser.ParseFile(fset, file, nil, 0)
		if err != nil {
			t.Fatal(err)
		}
		for _, d := range parsed.Decls {
			if fn, ok := d.(*ast.FuncDecl); ok && fn.Body != nil {
				f(fset, file, fn)
			}
		}
	}
}

// A read of several rows says how it ended. rows.Close alone answers nil for a read that
// a cancelled context or a failing disk cut short, and the rows read so far were taken
// for the whole answer: eleven functions of the video side did, among them the ones that
// decide which files left and which arrived.
func TestEveryReadOfRowsChecksHowItEnded(t *testing.T) {
	loops := 0
	storeFuncs(t, func(fset *token.FileSet, file string, fn *ast.FuncDecl) {
		read := map[string]token.Pos{} // the rows looped over, by their variable's name
		ended := map[string]bool{}     // and those whose end is looked at
		ast.Inspect(fn.Body, func(n ast.Node) bool {
			switch x := n.(type) {
			case *ast.ForStmt:
				if c, ok := x.Cond.(*ast.CallExpr); ok {
					if s, ok := c.Fun.(*ast.SelectorExpr); ok && s.Sel.Name == "Next" && len(c.Args) == 0 {
						if id, ok := s.X.(*ast.Ident); ok {
							if _, seen := read[id.Name]; !seen {
								read[id.Name] = x.Pos()
							}
							loops++
						}
					}
				}
			case *ast.CallExpr:
				switch fun := x.Fun.(type) {
				case *ast.SelectorExpr: // rows.Err()
					if id, ok := fun.X.(*ast.Ident); ok && fun.Sel.Name == "Err" {
						ended[id.Name] = true
					}
				case *ast.Ident: // endRows(rows)
					if fun.Name == "endRows" && len(x.Args) == 1 {
						if id, ok := x.Args[0].(*ast.Ident); ok {
							ended[id.Name] = true
						}
					}
				}
			}
			return true
		})
		for name, at := range read {
			if !ended[name] {
				t.Errorf("%s: %s reads %s row by row and never asks how the reading ended (endRows(%s), or %s.Err())",
					fset.Position(at), fn.Name.Name, name, name, name)
			}
		}
	})
	if loops < 80 {
		t.Fatalf("only %d row loops found in the store: the check is not reading what it should", loops)
	}
}

// databaseCall names what a call asks of the database, "" when it asks nothing:
// a statement run, or a single row scanned.
func databaseCall(e ast.Expr) string {
	c, ok := e.(*ast.CallExpr)
	if !ok {
		return ""
	}
	s, ok := c.Fun.(*ast.SelectorExpr)
	if !ok {
		return ""
	}
	switch s.Sel.Name {
	case "ExecContext", "Exec", "QueryContext", "Query", "QueryRowContext", "QueryRow":
		return s.Sel.Name
	case "Scan":
		if in, ok := s.X.(*ast.CallExpr); ok {
			if is, ok := in.Fun.(*ast.SelectorExpr); ok && (is.Sel.Name == "QueryRowContext" || is.Sel.Name == "QueryRow") {
				return "the Scan of a " + is.Sel.Name
			}
		}
	}
	return ""
}

// No error of the database's is thrown away. Four functions did (`_ = …Scan(…)`,
// `_, _ = …ExecContext(…)`): a count that could not be read was shown as 0, a write that
// failed was never heard of.
func TestNoErrorOfTheDatabaseIsThrownAway(t *testing.T) {
	calls := 0
	storeFuncs(t, func(fset *token.FileSet, file string, fn *ast.FuncDecl) {
		ast.Inspect(fn.Body, func(n ast.Node) bool {
			switch x := n.(type) {
			case *ast.AssignStmt:
				if len(x.Rhs) != 1 || databaseCall(x.Rhs[0]) == "" {
					return true
				}
				calls++
				for _, l := range x.Lhs {
					if id, ok := l.(*ast.Ident); !ok || id.Name != "_" {
						return true
					}
				}
				t.Errorf("%s: %s throws away what %s answered (every result is assigned to _)", fset.Position(x.Pos()), fn.Name.Name, databaseCall(x.Rhs[0]))
			case *ast.ExprStmt:
				if what := databaseCall(x.X); what != "" {
					calls++
					t.Errorf("%s: %s does not look at what %s answered", fset.Position(x.Pos()), fn.Name.Name, what)
				}
			}
			return true
		})
	})
	if calls < 150 {
		t.Fatalf("only %d database calls found in the store: the check is not reading what it should", calls)
	}
}

// A write to users, devices, profiles or api_keys is counted (signins.go): the sign-in
// forgets what it remembered at once, so a sign-out, a disabled account or a changed
// role holds from the very next request. A function that writes one of them and does not
// say so would leave the old answer in use for as long as it is remembered.
func TestEveryWriteToASignInTableIsCounted(t *testing.T) {
	writes := regexp.MustCompile(`(?i)\b(INSERT\s+(OR\s+\w+\s+)?INTO|UPDATE(\s+OR\s+\w+)?|DELETE\s+FROM)\s+(users|devices|profiles|api_keys)\b`)
	// TouchDevice writes when and from where a device was last seen, and nothing a
	// sign-in is decided by: counting it would forget everything at every request.
	exempt := map[string]string{"TouchDevice": "last_seen"}

	writer := map[string]token.Position{} // functions with such a statement in them
	counts := map[string]bool{}           // functions that call signInsChanged
	callers := map[string][]string{}      // function -> the store's functions that call it
	storeFuncs(t, func(fset *token.FileSet, file string, fn *ast.FuncDecl) {
		name := fn.Name.Name
		ast.Inspect(fn.Body, func(n ast.Node) bool {
			switch x := n.(type) {
			case *ast.BasicLit:
				if x.Kind == token.STRING && writes.MatchString(x.Value) {
					if _, seen := writer[name]; !seen {
						writer[name] = fset.Position(x.Pos())
					}
					if col, ok := exempt[name]; ok && !strings.Contains(x.Value, col) {
						t.Errorf("%s: %s is let off counting for a write of %s only, and writes something else", fset.Position(x.Pos()), name, col)
					}
				}
			case *ast.CallExpr:
				called := ""
				switch fun := x.Fun.(type) {
				case *ast.Ident:
					called = fun.Name
				case *ast.SelectorExpr:
					called = fun.Sel.Name
				}
				if called == "signInsChanged" {
					counts[name] = true
				} else if called != "" {
					callers[called] = append(callers[called], name)
				}
			}
			return true
		})
	})
	if len(writer) < 15 {
		t.Fatalf("only %d functions found that write a sign-in table: the check is not reading what it should", len(writer))
	}
	// A helper that is handed a transaction is covered when every function that calls it
	// counts.
	var covered func(name string, seen map[string]bool) bool
	covered = func(name string, seen map[string]bool) bool {
		if counts[name] {
			return true
		}
		if seen[name] || ast.IsExported(name) || len(callers[name]) == 0 {
			return false
		}
		seen[name] = true
		for _, c := range callers[name] {
			if !covered(c, seen) {
				return false
			}
		}
		return true
	}
	for name, at := range writer {
		if _, ok := exempt[name]; ok {
			continue
		}
		if !covered(name, map[string]bool{}) {
			t.Errorf("%s: %s writes a table the sign-in is read from and does not call s.signInsChanged()", at, name)
		}
	}
}
