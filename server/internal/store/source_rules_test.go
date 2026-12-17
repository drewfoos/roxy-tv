package store

import (
	"fmt"
	"go/ast"
	"go/parser"
	"go/token"
	"path/filepath"
	"reflect"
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
	// (The store's reads go through each, all and one since stage 4, which look at the end
	// themselves; the loops left are theirs. A loop written out anywhere is still held to it.)
	if loops < 2 {
		t.Fatalf("only %d row loops found in the store: the check is not reading what it should", loops)
	}
}

// databaseCall names what a call asks of the database, "" when it asks nothing:
// a statement run (execSQL, querySQL, queryRowSQL: sqltext.go), or a single row scanned.
func databaseCall(e ast.Expr) string {
	c, ok := e.(*ast.CallExpr)
	if !ok {
		return ""
	}
	switch fun := c.Fun.(type) {
	case *ast.Ident:
		if runsSQL[fun.Name] || readsRows[fun.Name] {
			return fun.Name
		}
	case *ast.SelectorExpr:
		if fun.Sel.Name == "Scan" {
			if in, ok := fun.X.(*ast.CallExpr); ok {
				if id, ok := in.Fun.(*ast.Ident); ok && id.Name == "queryRowSQL" {
					return "the Scan of a queryRowSQL"
				}
			}
		}
	}
	return ""
}

// runsSQL are the three functions every statement of the store goes through.
var runsSQL = map[string]bool{"execSQL": true, "querySQL": true, "queryRowSQL": true}

// readsRows are the helpers that run a statement through them and read its rows.
var readsRows = map[string]bool{"each": true, "all": true, "one": true}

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

// waysRound is the ways round the two rules of typed statement text that are not a call
// inside a function, found in one file of the store:
//
//   - one of the database's own methods taken as a value (run := db.ExecContext), which
//     is then called with any string;
//   - SQL made out of something that is no constant outside a function (a variable of the
//     package, a function kept in one);
//   - another name for SQL (type query = SQL, type query SQL): a conversion to it is a
//     conversion to SQL that is not looked for by that name;
//   - a pointer to SQL made out of a pointer to a string ((*SQL)(&s)), the same;
//   - a function over "any kind of string", which can make a T out of a text for T = SQL;
//   - the packages that reach under the types (unsafe, reflect).
//
// sqltext.go may do the first four: it is where they are done, and its functions are
// held to a list by name.
func waysRound(fset *token.FileSet, file string, f *ast.File, raw, consts map[string]bool) []string {
	var found []string
	say := func(at token.Pos, format string, a ...any) {
		found = append(found, fmt.Sprintf("%s: ", fset.Position(at))+fmt.Sprintf(format, a...))
	}
	for _, imp := range f.Imports {
		if path := strings.Trim(imp.Path.Value, `"`); path == "unsafe" || path == "reflect" {
			say(imp.Pos(), "the store imports %q: with it a string is made SQL (or a statement run) past every check here", path)
		}
	}
	if file == "sqltext.go" {
		return found
	}
	called := map[ast.Expr]bool{} // the selectors that are called where they stand
	inFunc := map[ast.Node]bool{} // the nodes inside a function's body
	for _, d := range f.Decls {
		if fn, ok := d.(*ast.FuncDecl); ok && fn.Body != nil {
			ast.Inspect(fn.Body, func(n ast.Node) bool {
				if n != nil {
					inFunc[n] = true
				}
				return true
			})
		}
	}
	isSQL := func(e ast.Expr) bool {
		id, ok := e.(*ast.Ident)
		return ok && id.Name == "SQL"
	}
	holdsString := func(e ast.Expr) bool {
		yes := false
		ast.Inspect(e, func(n ast.Node) bool {
			if id, ok := n.(*ast.Ident); ok && id.Name == "string" {
				yes = true
			}
			return true
		})
		return yes
	}
	var constant func(e ast.Expr) bool
	constant = func(e ast.Expr) bool {
		switch x := e.(type) {
		case *ast.BasicLit:
			return x.Kind == token.STRING
		case *ast.Ident:
			return consts[x.Name]
		case *ast.ParenExpr:
			return constant(x.X)
		case *ast.BinaryExpr:
			return x.Op == token.ADD && constant(x.X) && constant(x.Y)
		}
		return false
	}
	typeParams := func(at token.Pos, name string, list *ast.FieldList) {
		if list == nil {
			return
		}
		for _, p := range list.List {
			if holdsString(p.Type) {
				say(at, "%s is written for any kind of string: it can make SQL out of a text. Take SQL itself", name)
			}
		}
	}
	ast.Inspect(f, func(n ast.Node) bool {
		switch x := n.(type) {
		case *ast.CallExpr:
			called[x.Fun] = true
			fun := x.Fun
			for {
				p, ok := fun.(*ast.ParenExpr)
				if !ok {
					break
				}
				fun = p.X
			}
			if star, ok := fun.(*ast.StarExpr); ok && isSQL(star.X) {
				say(x.Pos(), "a pointer to SQL is made out of something else: that is a string made SQL without a look at it")
			}
			if isSQL(fun) && len(x.Args) == 1 && !inFunc[x] && !constant(x.Args[0]) {
				say(x.Pos(), "something that is not a constant is converted to SQL outside any function")
			}
		case *ast.TypeSpec:
			if isSQL(x.Type) {
				say(x.Pos(), "%s is another name for SQL: a conversion to it is a conversion to SQL that is not looked for", x.Name.Name)
			}
			typeParams(x.Pos(), "the type "+x.Name.Name, x.TypeParams)
		case *ast.FuncDecl:
			typeParams(x.Pos(), x.Name.Name, x.Type.TypeParams)
		}
		return true
	})
	if file == "prepared.go" {
		return found // (it runs statements in their prepared form: see above)
	}
	ast.Inspect(f, func(n ast.Node) bool {
		if sel, ok := n.(*ast.SelectorExpr); ok && raw[sel.Sel.Name] && !called[sel] {
			say(sel.Pos(), "%s, which takes its statement as a string, is taken as a value: it is then called with any text. Use execSQL, querySQL or queryRowSQL", sel.Sel.Name)
		}
		return true
	})
	return found
}

// What waysRound is for, each written out as it would stand in the store: found. And
// what the store does write is not taken for one of them.
func TestTheWaysRoundTypedStatementTextAreFound(t *testing.T) {
	raw := map[string]bool{"ExecContext": true, "QueryContext": true, "QueryRowContext": true, "PrepareContext": true,
		"Exec": true, "Query": true, "QueryRow": true, "Prepare": true}
	consts := map[string]bool{"fixed": true}
	look := func(src string) []string {
		t.Helper()
		fset := token.NewFileSet()
		f, err := parser.ParseFile(fset, "made_up.go", "package store\n"+src, 0)
		if err != nil {
			t.Fatalf("%v\n%s", err, src)
		}
		return waysRound(fset, "made_up.go", f, raw, consts)
	}
	for name, src := range map[string]string{
		"a method taken as a value":             `func f(s *Store, q string) { run := s.db.ExecContext; run(nil, q) }`,
		"a method handed on":                    `func f(s *Store) { g(s.db.QueryContext) }`,
		"a method kept in a variable":           `var run = (*sql.DB).QueryRowContext`,
		"SQL made in a variable of the package": `var late = SQL(os.Getenv("ROXY_ORDER"))`,
		"SQL made in a function kept in one":    `var make = func(s string) SQL { return SQL(s) }` + "\nvar x = SQL(os.Args[0])",
		"another name for SQL":                  `type query = SQL`,
		"a type of SQL":                         `type query SQL`,
		"a pointer to SQL out of a string's":    `func f(s string) SQL { return *(*SQL)(&s) }`,
		"the same in brackets":                  `func f(s string) SQL { return *((*SQL))(&s) }`,
		"a function over any kind of string":    `func conv[T ~string](s string) T { return T(s) }`,
		"over a string or bytes":                `func conv[T string | []byte](s T) SQL { return "" }`,
		"a type over any kind of string":        `type box[T ~string] struct{ v T }`,
		"unsafe":                                `import "unsafe"` + "\nvar _ = unsafe.Sizeof(0)",
		"reflect":                               `import "reflect"` + "\nvar _ = reflect.TypeOf(0)",
	} {
		if got := look(src); len(got) == 0 {
			t.Errorf("%s is not found:\n%s", name, src)
		}
	}
	for name, src := range map[string]string{
		"a statement run the typed way":        `func f(ctx context.Context, s *Store) { execSQL(ctx, s.db, "DELETE FROM t WHERE id = ?", 1) }`,
		"a constant begun as SQL":              `var order = SQL("ORDER BY name")` + "\nvar both = SQL(fixed + \" DESC\")",
		"a table of fragments":                 `var orders = map[string]SQL{"name": "ORDER BY name"}`,
		"a function over anything":             `func all[T any](v T) []T { return []T{v} }`,
		"a list and a pointer that hold SQL":   `type list struct{ parts []SQL; q map[SQL]*int }`,
		"something else called by those names": `func f(c *exec.Cmd, m map[string]int) { _ = c.Run(); _ = m["Query"] }`,
	} {
		if got := look(src); len(got) != 0 {
			t.Errorf("%s is taken for a way round: %v\n%s", name, got, src)
		}
	}
}

// Statement text is typed (sqltext.go). Three things keep it so, and each is checked
// here by reading the source, in CI with every other test:
//
//  1. Every statement goes through execSQL, querySQL or queryRowSQL, which take SQL: no
//     file of the store calls the database's own methods, which take a string, and no
//     other package of the server runs a statement at all.
//  2. Outside sqltext.go nothing but a CONSTANT is converted to SQL. (A constant needs no
//     conversion where SQL is expected; `x := SQL("…")` is how a variable of it is begun.)
//  3. In sqltext.go the functions that make SQL out of something else are the few listed
//     below, each with its reason in its comment. A new one has to be added here, by
//     someone who read that reason.
func TestStatementTextIsTyped(t *testing.T) {
	// The database's own ways of running a statement: every one takes its text as a string.
	raw := map[string]bool{"ExecContext": true, "QueryContext": true, "QueryRowContext": true, "PrepareContext": true,
		"Exec": true, "Query": true, "QueryRow": true, "Prepare": true}
	makers := map[string]bool{"placeholders": true, "sqlInt": true, "sqlName": true, "joinSQL": true, "repeatSQL": true, "migrationSQL": true}

	// The package's constants, by name: an expression made of them and of literals is one.
	consts := map[string]bool{}
	fset := token.NewFileSet()
	files, err := filepath.Glob("*.go")
	if err != nil {
		t.Fatal(err)
	}
	parsed := map[string]*ast.File{}
	for _, file := range files {
		if strings.HasSuffix(file, "_test.go") {
			continue
		}
		f, err := parser.ParseFile(fset, file, nil, 0)
		if err != nil {
			t.Fatal(err)
		}
		parsed[file] = f
		for _, d := range f.Decls {
			if g, ok := d.(*ast.GenDecl); ok && g.Tok == token.CONST {
				for _, sp := range g.Specs {
					for _, n := range sp.(*ast.ValueSpec).Names {
						consts[n.Name] = true
					}
				}
			}
		}
	}
	// constant: e is made of string literals and constants only. local is the function's
	// own constants; shadowed the names it uses for variables.
	var constant func(e ast.Expr, local, shadowed map[string]bool) bool
	constant = func(e ast.Expr, local, shadowed map[string]bool) bool {
		switch x := e.(type) {
		case *ast.BasicLit:
			return x.Kind == token.STRING
		case *ast.Ident:
			return local[x.Name] || (consts[x.Name] && !shadowed[x.Name])
		case *ast.ParenExpr:
			return constant(x.X, local, shadowed)
		case *ast.BinaryExpr:
			return x.Op == token.ADD && constant(x.X, local, shadowed) && constant(x.Y, local, shadowed)
		}
		return false
	}

	statements, conversions := 0, 0
	for file, f := range parsed {
		for _, d := range f.Decls {
			fn, ok := d.(*ast.FuncDecl)
			if !ok || fn.Body == nil {
				continue
			}
			// Constants declared inside the function count as constants too; a name the
			// function declares as a variable (or takes as a parameter) never does, even
			// when a constant of the package has the same name.
			local := map[string]bool{}
			var variables []*ast.Ident
			if fn.Type.Params != nil {
				for _, p := range fn.Type.Params.List {
					variables = append(variables, p.Names...)
				}
			}
			ast.Inspect(fn.Body, func(n ast.Node) bool {
				switch x := n.(type) {
				case *ast.GenDecl:
					for _, sp := range x.Specs {
						if v, ok := sp.(*ast.ValueSpec); ok {
							if x.Tok == token.CONST {
								for _, name := range v.Names {
									local[name.Name] = true
								}
							} else {
								variables = append(variables, v.Names...)
							}
						}
					}
				case *ast.AssignStmt:
					if x.Tok == token.DEFINE {
						for _, l := range x.Lhs {
							if id, ok := l.(*ast.Ident); ok {
								variables = append(variables, id)
							}
						}
					}
				case *ast.RangeStmt:
					for _, e := range []ast.Expr{x.Key, x.Value} {
						if id, ok := e.(*ast.Ident); ok && x.Tok == token.DEFINE {
							variables = append(variables, id)
						}
					}
				}
				return true
			})
			shadowed := map[string]bool{}
			for _, v := range variables {
				shadowed[v.Name] = true
			}
			converts, runsRaw := false, false
			ast.Inspect(fn.Body, func(n ast.Node) bool {
				c, ok := n.(*ast.CallExpr)
				if !ok {
					return true
				}
				switch fun := c.Fun.(type) {
				case *ast.SelectorExpr:
					// A transaction is begun in tx.go only (write, view, begin), so that
					// one place owns them and marks what runs inside them.
					if fun.Sel.Name == "BeginTx" && file != "tx.go" {
						t.Errorf("%s: %s begins a transaction by the database's own BeginTx: use s.write, s.view (or s.begin, for the older form)",
							fset.Position(c.Pos()), fn.Name.Name)
					}
					if raw[fun.Sel.Name] {
						runsRaw = true
						// (prepared.go runs a statement in its prepared form: the text
						// it was prepared from came through the same three functions.)
						if file != "sqltext.go" && file != "prepared.go" {
							t.Errorf("%s: %s runs a statement by %s, which takes its text as a string: use execSQL, querySQL or queryRowSQL",
								fset.Position(c.Pos()), fn.Name.Name, fun.Sel.Name)
						}
					}
				case *ast.Ident:
					if runsSQL[fun.Name] || readsRows[fun.Name] {
						statements++
					}
					if fun.Name == "SQL" && len(c.Args) == 1 {
						conversions++
						converts = true
						if file != "sqltext.go" && !constant(c.Args[0], local, shadowed) {
							t.Errorf("%s: %s converts something that is not a constant to SQL: text made at run time comes from the functions of sqltext.go, and a value is bound with ?",
								fset.Position(c.Pos()), fn.Name.Name)
						}
					}
				}
				return true
			})
			if file == "sqltext.go" {
				if converts && !makers[fn.Name.Name] {
					t.Errorf("sqltext.go: %s makes SQL out of something else and is not among the functions this test knows: add it here once its comment says why its output cannot hold a caller's text", fn.Name.Name)
				}
				if runsRaw && !runsSQL[fn.Name.Name] {
					t.Errorf("sqltext.go: %s runs a statement by the database's own method", fn.Name.Name)
				}
			}
		}
	}
	if statements < 300 || conversions < 10 {
		t.Fatalf("%d statements and %d conversions found in the store: the check is not reading what it should", statements, conversions)
	}
	// The same two rules have ways round them that are not a call inside a function, and
	// each is closed here by name: a text made at run time has one way in (the functions
	// of sqltext.go) and a statement one way out (the three typed functions).
	for file, f := range parsed {
		for _, problem := range waysRound(fset, file, f, raw, consts) {
			t.Error(problem)
		}
	}
	// The three functions take SQL, not string.
	want := reflect.TypeOf(SQL(""))
	for name, f := range map[string]any{"execSQL": execSQL, "querySQL": querySQL, "queryRowSQL": queryRowSQL} {
		if got := reflect.TypeOf(f).In(2); got != want {
			t.Errorf("%s takes its statement as a %v, want %v", name, got, want)
		}
	}

	// No other package of the server runs a statement, or reaches for the store's handle.
	others := 0
	for _, pattern := range []string{"../*/*.go", "../../cmd/*/*.go"} {
		paths, err := filepath.Glob(pattern)
		if err != nil {
			t.Fatal(err)
		}
		for _, path := range paths {
			dir := filepath.Base(filepath.Dir(path))
			if strings.HasSuffix(path, "_test.go") || dir == "store" || dir == "dbwatch" {
				continue
			}
			f, err := parser.ParseFile(fset, path, nil, 0)
			if err != nil {
				t.Fatal(err)
			}
			others++
			ast.Inspect(f, func(n ast.Node) bool {
				c, ok := n.(*ast.CallExpr)
				if !ok {
					return true
				}
				s, ok := c.Fun.(*ast.SelectorExpr)
				if !ok {
					return true
				}
				// (http's and exec's own Query, Exec and the like are not the database's:
				// only the forms with a context, and the store's handle, are looked for.)
				if s.Sel.Name == "ExecContext" || s.Sel.Name == "QueryContext" || s.Sel.Name == "QueryRowContext" || s.Sel.Name == "PrepareContext" || s.Sel.Name == "BeginTx" {
					t.Errorf("%s: a statement is run outside the store (%s)", fset.Position(c.Pos()), s.Sel.Name)
				}
				if s.Sel.Name == "DB" && len(c.Args) == 0 {
					if id, ok := s.X.(*ast.SelectorExpr); ok && id.Sel.Name == "store" {
						t.Errorf("%s: the store's database handle is taken outside the store", fset.Position(c.Pos()))
					}
				}
				return true
			})
		}
	}
	if others < 100 {
		t.Fatalf("only %d files of the server's other packages were read", others)
	}
}

// A write to media_sources or media_streams is counted (titlefacts.go): what a title's
// card says of its files is kept until they change, and a function that writes them and
// does not say so would leave a title showing the languages of a file that is gone.
func TestEveryWriteToAMediaTableIsCounted(t *testing.T) {
	writes := regexp.MustCompile(`(?i)\b(INSERT\s+(OR\s+\w+\s+)?INTO|UPDATE(\s+OR\s+\w+)?|DELETE\s+FROM)\s+(media_sources|media_streams)\b`)
	writer := map[string]token.Position{}
	counts := map[string]bool{}
	callers := map[string][]string{}
	storeFuncs(t, func(fset *token.FileSet, file string, fn *ast.FuncDecl) {
		name := fn.Name.Name
		ast.Inspect(fn.Body, func(n ast.Node) bool {
			switch x := n.(type) {
			case *ast.BasicLit:
				if x.Kind == token.STRING && writes.MatchString(x.Value) {
					if _, seen := writer[name]; !seen {
						writer[name] = fset.Position(x.Pos())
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
				if called == "mediaChanged" {
					counts[name] = true
				} else if called != "" {
					callers[called] = append(callers[called], name)
				}
			}
			return true
		})
	})
	if len(writer) < 4 {
		t.Fatalf("only %d functions found that write a media table: the check is not reading what it should", len(writer))
	}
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
		if !covered(name, map[string]bool{}) {
			t.Errorf("%s: %s writes a media table and does not call s.mediaChanged()", at, name)
		}
	}
}
