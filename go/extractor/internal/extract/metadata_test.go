package extract

import (
	"go/ast"
	"go/parser"
	"go/token"
	"go/types"
	"golang.org/x/tools/go/packages"
	"os"
	"testing"
)

func TestBoundaryMembers(t *testing.T) {
	b, e := os.ReadFile("../../../tests/fixtures/member-metadata/store.go")
	if e != nil {
		t.Fatal(e)
	}
	fs := token.NewFileSet()
	a, e := parser.ParseFile(fs, "store.go", b, parser.ParseComments)
	if e != nil {
		t.Fatal(e)
	}
	pkg, e := new(types.Config).Check("example.invalid/dep/store", fs, []*ast.File{a}, nil)
	if e != nil {
		t.Fatal(e)
	}
	x := &extractor{packages: []*packages.Package{{Types: pkg}}, memberOwners: map[types.Object]string{}, objects: map[types.Object]*Record{}}
	x.indexMembers()
	for _, name := range []string{"A", "B"} {
		n := pkg.Scope().Lookup(name).Type().(*types.Named)
		for _, o := range []types.Object{n.Method(0), n.Underlying().(*types.Struct).Field(0)} {
			loc, e := boundaryLocator(o, x.memberOwners)
			if e != nil {
				t.Fatal(e)
			}
			if loc["owner"] != name || loc["form"] != "NAMED_MEMBER" {
				t.Fatalf("wrong declaring owner: %v", loc)
			}
		}
	}
	wrapped := pkg.Scope().Lookup("Wrapped").Type()
	selection := types.NewMethodSet(wrapped).Lookup(pkg, "Save")
	if selection == nil {
		t.Fatal("missing promoted method")
	}
	loc, e := boundaryLocator(selection.Obj(), x.memberOwners)
	if e != nil || loc["owner"] != "A" {
		t.Fatalf("promotion changes declaration: %v %v", loc, e)
	}
	nested := pkg.Scope().Lookup("Nested").Type().Underlying().(*types.Struct).Field(0).Type().Underlying().(*types.Struct).Field(0)
	loc, e = boundaryLocator(nested, x.memberOwners)
	if e != nil || loc["form"] != "OBJECT_PATH" {
		t.Fatalf("nested objectpath: %v %v", loc, e)
	}
	detached := types.NewField(token.NoPos, pkg, "Save", types.Typ[types.Int], false)
	if _, e = boundaryLocator(detached, x.memberOwners); e == nil {
		t.Fatal("invented exact owner for detached field")
	}
}
