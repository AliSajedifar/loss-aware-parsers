package extract

import (
	"go/ast"
	"go/types"
)

// This observation uses source definitions/implicit case bindings, not the
// declarations chosen by the emitter. Basic types count too, as written uses do.
func (x *extractor) observeInferred(s *source) {
	for id, obj := range s.pkg.TypesInfo.Defs {
		if obj == nil || s.parents[id] == nil {
			continue
		}
		_, variable := obj.(*types.Var)
		_, constant := obj.(*types.Const)
		receiverParameter := false
		if tn, ok := obj.(*types.TypeName); ok {
			_, receiverParameter = tn.Type().(*types.TypeParam)
		}
		if !variable && !constant && !receiverParameter {
			continue
		}
		written := false
		for n := s.parents[id]; n != nil; n = s.parents[n] {
			if v, ok := n.(*ast.ValueSpec); ok {
				written = v.Type != nil
				break
			}
			if f, ok := n.(*ast.Field); ok {
				written = true
				if receiverParameter {
					for _, candidate := range f.Names {
						if candidate == id {
							receiverParameter = false
						}
					}
					written = !receiverParameter
				}
				break
			}
			if _, ok := n.(*ast.BlockStmt); ok {
				break
			}
		}
		if !written && validType(obj.Type()) {
			for _, t := range typeLeaves(obj.Type()) {
				if typeObject(t) != nil {
					s.observed["TYPE_USE"]++
				}
			}
		}
	}
	for n, obj := range s.pkg.TypesInfo.Implicits {
		if _, ok := n.(*ast.CaseClause); ok && s.parents[n] != nil && obj != nil && validType(obj.Type()) {
			for _, t := range typeLeaves(obj.Type()) {
				if typeObject(t) != nil {
					s.observed["TYPE_USE"]++
				}
			}
		}
	}
	for e, tv := range s.pkg.TypesInfo.Types {
		call, ok := e.(*ast.CallExpr)
		if !ok || s.parents[e] == nil || s.pkg.TypesInfo.Types[call.Fun].IsType() || !validType(tv.Type) {
			continue
		}
		for _, t := range typeLeaves(tv.Type) {
			if a := typeArgs(t); a != nil && a.Len() > 0 {
				s.observed["TYPE_USE"]++
			}
		}
	}
}

// Independently require result instances established by instantiated function
// signatures. Emission instead reads expression Types and declaration bindings.
// Record/counter deletion cannot erase this source obligation.
func (x *extractor) verifyInferredInstances(s *source) {
	present := map[*Record]bool{}
	for _, r := range x.records {
		present[r] = true
	}
	for id, inst := range s.pkg.TypesInfo.Instances {
		sig, ok := inst.Type.(*types.Signature)
		if !ok || s.parents[id] == nil {
			continue
		}
		expr := instanceExpression(s, id)
		var node ast.Node = expr
		for {
			p, ok := s.parents[node].(*ast.ParenExpr)
			if !ok {
				break
			}
			node = p
		}
		call, ok := s.parents[node].(*ast.CallExpr)
		if !ok || call.Fun != node {
			continue
		}
		for _, t := range typeLeaves(sig.Results()) {
			n := named(t)
			if n == nil || n.TypeArgs().Len() == 0 || walkType(t, func(types.Object) {}) || !validType(t) {
				continue
			}
			found := false
			a, b := x.offsets(call)
			for _, w := range x.instances {
				sp := w.record.Data["span"].(M)
				if present[w.record] && types.Identical(n, w.typ) && sp["start"] == a && sp["end"] == b && string(bytesOf(sp["file"])) == string(bytesOf(ref(s.key))) && w.record.Data["type_origin"] == "INFERRED" {
					found = true
					break
				}
			}
			if !found {
				x.unsupported(s, call)
			}
		}
	}
}
