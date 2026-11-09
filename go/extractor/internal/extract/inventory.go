package extract

import (
	"fmt"
	"go/ast"
	"go/token"
	"go/types"
)

// Observe the source/type universe before allocating any declaration or occurrence.
// This pass never reads emission counters or native records.
func (x *extractor) observe(s *source) {
	s.observed = map[string]int{}
	s.parents = map[ast.Node]ast.Node{}
	s.definingTypes = map[ast.Expr]*ast.TypeSpec{}
	stack := []ast.Node{}
	ast.Inspect(s.ast, func(n ast.Node) bool {
		if n == nil {
			stack = stack[:len(stack)-1]
			return true
		}
		if len(stack) > 0 {
			s.parents[n] = stack[len(stack)-1]
		}
		if spec, ok := n.(*ast.TypeSpec); ok {
			s.definingTypes[unparen(spec.Type)] = spec
		}
		stack = append(stack, n)
		return true
	})
	ast.Inspect(s.ast, func(n ast.Node) bool {
		switch v := n.(type) {
		case *ast.TypeSwitchStmt:
			if typeSwitchName(v) != nil {
				for _, clause := range v.Body.List {
					if s.pkg.TypesInfo.Implicits[clause] != nil {
						s.observed["DECLARATION"]++
					}
				}
			}
		case *ast.FuncType:
			if standaloneSignature(s, v) {
				if spec := s.definingTypes[v]; spec == nil || spec.Assign.IsValid() {
					s.observed["DECLARATION"]++
				}
			}
		case *ast.FuncDecl, *ast.FuncLit, *ast.TypeSpec:
			s.observed["DECLARATION"]++
			if f, ok := n.(*ast.FuncDecl); ok {
				s.observed["DECLARATION"] += len(receiverParameters(s, f.Recv))
			}
		case *ast.StructType, *ast.InterfaceType:
			spec := s.definingTypes[n.(ast.Expr)]
			if spec == nil || spec.Assign.IsValid() {
				s.observed["DECLARATION"]++
			}
		case *ast.Field:
			count := len(v.Names)
			list, _ := s.parents[v].(*ast.FieldList)
			_, iface := s.parents[list].(*ast.InterfaceType)
			if count == 0 && !iface {
				count = 1
			}
			s.observed["DECLARATION"] += count
			if v.Tag != nil {
				s.observed["TAG"]++
			}
		case *ast.ValueSpec:
			s.observed["DECLARATION"] += len(v.Names)
			if g, ok := s.parents[v].(*ast.GenDecl); ok && g.Tok == token.VAR {
				if _, top := s.parents[g].(*ast.File); top {
					s.observed["DECLARATION"] += len(v.Values)
				}
			}
		case *ast.AssignStmt:
			if v.Tok == token.DEFINE {
				for _, e := range v.Lhs {
					if id, ok := e.(*ast.Ident); ok && s.pkg.TypesInfo.Defs[id] != nil {
						s.observed["DECLARATION"]++
					}
				}
			}
		case *ast.RangeStmt:
			if v.Tok == token.DEFINE {
				for _, e := range []ast.Expr{v.Key, v.Value} {
					if id, ok := e.(*ast.Ident); ok && s.pkg.TypesInfo.Defs[id] != nil {
						s.observed["DECLARATION"]++
					}
				}
			}
		case *ast.CallExpr:
			s.observed["CALL_EXPR"]++
			if unnamedConversion(s, v) != nil {
				s.observed["DECLARATION"]++
			}
		case *ast.ImportSpec:
			s.observed["IMPORT"]++
		case *ast.Ident:
			if v.Name != "_" {
				s.observed["IDENTIFIER"]++
			}
			if _, ok := s.pkg.TypesInfo.Uses[v].(*types.TypeName); ok {
				s.observed["TYPE_USE"]++
			}
			if obj, ok := s.pkg.TypesInfo.Uses[v].(*types.Var); ok && !obj.IsField() && obj.Pkg() != nil && obj.Parent() == obj.Pkg().Scope() {
				s.observed["ACCESS"]++
			}
		case *ast.SelectorExpr:
			if sel := s.pkg.TypesInfo.Selections[v]; sel != nil && sel.Kind() == types.FieldVal {
				s.observed["ACCESS"]++
			}
		}
		return true
	})
	x.observeInferred(s)
	for _, g := range s.ast.Comments {
		s.observed["COMMENT"] += len(g.List)
	}
}

func (x *extractor) finishInventory(s *source) {
	x.verifyInferredInstances(s)
	rows := refs()
	for _, cat := range categories {
		observed, emitted := s.observed[cat], s.counts[cat]
		missing := observed - emitted
		if missing < 0 {
			panic(fmt.Sprintf("%s: %s emitted %d exceeds source observation %d", s.path, cat, emitted, observed))
		}
		reasons := refs()
		if missing > 0 {
			reasons = append(reasons, M{"code": "UNSUPPORTED_NATIVE_FACT", "count": missing})
			x.unsupported(s, s.ast)
		}
		rows = append(rows, M{"category": cat, "observed": observed, "emitted": emitted, "excluded": 0, "unavailable": missing, "reasons": reasons})
	}
	status := "OBSERVED"
	if s.parseError || s.coverageLost {
		status = "PARTIAL"
	}
	s.record.Data["inventory"] = M{"status": status, "categories": rows}
}
