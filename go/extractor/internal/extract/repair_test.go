package extract

import (
	"go/ast"
	"go/parser"
	"go/token"
	"go/types"
	"golang.org/x/tools/go/packages"
	"testing"
)

func testUniverse(t *testing.T, text string) (*extractor, *source) {
	t.Helper()
	fset := token.NewFileSet()
	a, e := parser.ParseFile(fset, "/repo/main.go", text, parser.ParseComments)
	if e != nil {
		t.Fatal(e)
	}
	info := &types.Info{Types: map[ast.Expr]types.TypeAndValue{}, Defs: map[*ast.Ident]types.Object{}, Uses: map[*ast.Ident]types.Object{}, Instances: map[*ast.Ident]types.Instance{}, Implicits: map[ast.Node]types.Object{}, Selections: map[*ast.SelectorExpr]*types.Selection{}}
	p, e := new(types.Config).Check("example.invalid/check", fset, []*ast.File{a}, info)
	if e != nil {
		t.Fatal(e)
	}
	x := &extractor{root: "/repo", context: "test", fset: fset, sources: map[string]*source{}, objects: map[types.Object]*Record{}, nodes: map[ast.Node]*Record{}, packageKeys: map[string]Key{}, slots: map[string]int{}, memberOwners: map[types.Object]string{}}
	pkg := &packages.Package{PkgPath: p.Path(), Name: p.Name(), Types: p, TypesInfo: info}
	pk := key(x.context, "go-package", M{"import_path": p.Path()})
	x.packageKeys[p.Path()] = pk
	x.add("package", pk, M{"status": "COMPLETE", "diagnostic_refs": refs()})
	s := &source{path: "main.go", content: []byte(text), ast: a, pkg: pkg, key: key(x.context, "go-file", M{"path": "main.go"}), counts: map[string]int{}}
	s.record = x.add("file", s.key, M{"origin": "AUTHORED", "diagnostic_refs": refs()})
	x.sources[s.path] = s
	x.packages = []*packages.Package{pkg}
	return x, s
}

func TestInferredObligationSurvivesJointCounterOmission(t *testing.T) {
	x, s := testUniverse(t, "package p; type Box[T any] struct{ V T }; func Make[T any](v T) Box[T] { return Box[T]{v} }; var V=Make(1)")
	x.observe(s)
	x.declarations(s)
	x.indexMembers()
	x.occurrences(s)
	x.finishInventory(s)
	if x.partial {
		t.Fatal("healthy source was PARTIAL")
	}
	var retained []*Record
	removed := 0
	for _, r := range x.records {
		if r.Family == "occurrence" && r.Data["kind"] == "TYPE_USE" && r.Data["type_origin"] == "INFERRED" && r.Data["instance_state"] == "CONCRETE" {
			removed++
			continue
		}
		retained = append(retained, r)
	}
	if removed == 0 {
		t.Fatal("no inferred witness")
	}
	x.records = retained
	s.observed["TYPE_USE"] -= removed
	s.counts["TYPE_USE"] -= removed
	x.finishInventory(s)
	if !x.partial || !s.coverageLost {
		t.Fatal("independent source obligation missed jointly lowered counters")
	}
}

func TestUnsupportedDiagnosticReferencesAreUnique(t *testing.T) {
	x, s := testUniverse(t, "package p; func A() {}; func B() {}")
	check := func(want int) {
		t.Helper()
		pkg := x.recordForKey(x.packageKeys[s.pkg.PkgPath])
		if !x.partial || !s.coverageLost || pkg.Data["status"] != "PARTIAL" {
			t.Fatal("required loss and PARTIAL state must survive")
		}
		for _, d := range []M{s.record.Data, pkg.Data} {
			links := d["diagnostic_refs"].([]any)
			seen := map[string]bool{}
			for _, r := range links {
				k := string(bytesOf(r))
				if seen[k] {
					t.Fatal("repeated diagnostic reference")
				}
				seen[k] = true
			}
			if len(links) != want {
				t.Fatalf("diagnostic links: got %d, want %d", len(links), want)
			}
		}
		count := 0
		for _, r := range x.records {
			if r.Family == "diagnostic" {
				count++
				if r.Data["affects_required_semantics"] != true || r.Data["stage"] != "EXTRACT" {
					t.Fatal("lost required diagnostic evidence")
				}
			}
		}
		if count != want {
			t.Fatalf("diagnostic records: got %d, want %d", count, want)
		}
	}
	n := s.ast.Decls[0]
	x.unsupported(s, n)
	check(1)
	for i := 0; i < 3; i++ {
		x.unsupported(s, n)
		check(1)
	}
	a, b := x.offsets(n)
	first := x.diagOrdinal(s.key, "UNSUPPORTED_NATIVE_FACT", "EXTRACT", a, b, 0)
	second := x.diagOrdinal(s.key, "UNSUPPORTED_NATIVE_FACT", "EXTRACT", a, b, 1)
	if string(bytesOf(first)) == string(bytesOf(second)) {
		t.Fatal("distinct ordinals collapsed")
	}
	x.diagOrdinal(s.key, "UNSUPPORTED_NATIVE_FACT", "EXTRACT", a, b, 1)
	x.unsupported(s, n)
	check(2)
	x.unsupported(s, s.ast.Decls[1])
	check(3)
}

func TestLoaderDiagnosticPositionsAndStableTies(t *testing.T) {
	makeKeys := func(reverse bool) []byte {
		x, s := testUniverse(t, "package p\nfunc A() {}\nfunc B() {}\n")
		s.pkg.Errors = []packages.Error{
			{Pos: "/repo/main.go:2:6", Msg: "second", Kind: packages.TypeError},
			{Pos: "/repo/main.go:3:6", Msg: "third", Kind: packages.TypeError},
			{Pos: "/repo/main.go:2:6", Msg: "first", Kind: packages.TypeError},
			{Pos: "/repo/main.go:2:6", Msg: "first", Kind: packages.TypeError},
		}
		if reverse {
			for i, j := 0, len(s.pkg.Errors)-1; i < j; i, j = i+1, j-1 {
				s.pkg.Errors[i], s.pkg.Errors[j] = s.pkg.Errors[j], s.pkg.Errors[i]
			}
		}
		x.loaderDiagnostics(s.pkg)
		var keys []any
		for _, r := range x.records {
			if r.Family == "diagnostic" {
				keys = append(keys, r.Key)
			}
		}
		if len(keys) != 3 {
			t.Fatalf("distinct/coalesced errors: %d", len(keys))
		}
		if keys[0].(Key).Ingredients["ordinal"] != 0 || keys[1].(Key).Ingredients["ordinal"] != 1 || keys[2].(Key).Ingredients["ordinal"] != 0 {
			t.Fatal("ordinals must be within source-anchor groups")
		}
		return bytesOf(keys)
	}
	if string(makeKeys(false)) != string(makeKeys(true)) {
		t.Fatal("loader arrival order changed diagnostics")
	}
}
