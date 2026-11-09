package extract

import (
	"bytes"
	"fmt"
	"go/ast"
	"go/types"
	"golang.org/x/tools/go/packages"
	"path/filepath"
)

type parseResult struct {
	syntax *ast.File
	bytes  []byte
	err    error
}

// Admission comes from loader build metadata; AST presence only controls available syntax.
func (x *extractor) associate(p *packages.Package, contents map[string][]byte, parsed map[string]parseResult) error {
	byFile := map[string]*ast.File{}
	for _, a := range p.Syntax {
		tf := x.fset.File(a.Pos())
		if tf == nil {
			return fmt.Errorf("unmapped syntax")
		}
		byFile[filepath.Clean(tf.Name())] = a
	}
	if p.TypesInfo == nil {
		p.TypesInfo = &types.Info{}
	}
	files := map[string]bool{}
	for _, name := range append(append([]string{}, p.GoFiles...), p.CompiledGoFiles...) {
		files[filepath.Clean(name)] = true
	}
	for name := range files {
		rel, err := pathInside(x.root, name)
		if err != nil {
			return err
		}
		original, ok := contents[rel]
		if !ok {
			return fmt.Errorf("selected source not inventoried: %s", rel)
		}
		result, attempted := parsed[name]
		if attempted && !bytes.Equal(original, result.bytes) {
			return fmt.Errorf("loader bytes changed from inventory: %s", rel)
		}
		a := byFile[name]
		if a == nil && attempted {
			a = result.syntax
		} // The same callback AST, never a second parse/type universe.
		status := "NOT_ATTEMPTED"
		if attempted {
			status = "OK"
			if result.err != nil {
				status = "ERROR"
			}
		}
		x.sources[rel] = &source{path: rel, content: original, ast: a, pkg: p, counts: map[string]int{}, parseError: status != "OK", parseStatus: status}
	}
	return nil
}

func (x *extractor) usable(s *source, n ast.Node) bool {
	if n == nil {
		return false
	}
	a, b := x.offsets(n)
	return n.Pos().IsValid() && a >= 0 && b > a && b <= len(s.content)
}
