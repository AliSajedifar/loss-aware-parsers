package extract

import (
	"go/ast"
	"go/types"
	"sort"
)

type instanceWitness struct {
	typ    *types.Named
	record *Record
}

func instanceIdent(expr ast.Expr) *ast.Ident {
	switch e := unparen(expr).(type) {
	case *ast.Ident:
		return e
	case *ast.SelectorExpr:
		return e.Sel
	case *ast.IndexExpr:
		return instanceIdent(e.X)
	case *ast.IndexListExpr:
		return instanceIdent(e.X)
	}
	return nil
}

func writtenArguments(expr ast.Expr) []ast.Expr {
	switch e := unparen(expr).(type) {
	case *ast.IndexExpr:
		return []ast.Expr{e.Index}
	case *ast.IndexListExpr:
		return e.Indices
	}
	return nil
}

// Walk type structure without expanding named types or recursively unfolding them.
// Ordered argument references retain aliases and declaration-origin object identity.
func walkType(t types.Type, visit func(types.Object)) bool {
	open := false
	var walk func(types.Type)
	walk = func(t types.Type) {
		if t == nil {
			return
		}
		switch v := t.(type) {
		case *types.TypeParam:
			open = true
			visit(v.Obj())
		case *types.Named:
			visit(v.Obj())
			for i := 0; i < v.TypeArgs().Len(); i++ {
				walk(v.TypeArgs().At(i))
			}
		case *types.Alias:
			visit(v.Obj())
			for i := 0; i < v.TypeArgs().Len(); i++ {
				walk(v.TypeArgs().At(i))
			}
		case *types.Basic:
			if obj := types.Universe.Lookup(v.Name()); obj != nil {
				visit(obj)
			}
		case *types.Pointer:
			walk(v.Elem())
		case *types.Slice:
			walk(v.Elem())
		case *types.Array:
			walk(v.Elem())
		case *types.Map:
			walk(v.Key())
			walk(v.Elem())
		case *types.Chan:
			walk(v.Elem())
		case *types.Tuple:
			for i := 0; i < v.Len(); i++ {
				walk(v.At(i).Type())
			}
		case *types.Signature:
			walk(v.Params())
			walk(v.Results())
		case *types.Struct:
			for i := 0; i < v.NumFields(); i++ {
				walk(v.Field(i).Type())
			}
		case *types.Interface:
			for i := 0; i < v.NumEmbeddeds(); i++ {
				walk(v.EmbeddedType(i))
			}
			for i := 0; i < v.NumExplicitMethods(); i++ {
				walk(v.ExplicitMethod(i).Type())
			}
		case *types.Union:
			for i := 0; i < v.Len(); i++ {
				walk(v.Term(i).Type())
			}
		}
	}
	walk(t)
	return open
}

func (x *extractor) arguments(s *source, n ast.Node, r *Record, args *types.TypeList, written []ast.Expr) bool {
	texts, references := refs(), refs()
	open := false
	for i := 0; i < args.Len(); i++ {
		t := args.At(i)
		if !validType(t) {
			a, b := x.offsets(n)
			r.Data["diagnostic_refs"] = append(r.Data["diagnostic_refs"].([]any), x.diag(s.key, "BINDING_UNAVAILABLE", "TYPE", a, b))
			return false
		}
		text := types.TypeString(t, nil)
		if i < len(written) {
			text = x.text(s, written[i])
		}
		texts = append(texts, text)
		row := refs()
		isOpen := walkType(t, func(obj types.Object) { row = append(row, x.objectRef(s, n, obj)) })
		open = open || isOpen
		references = append(references, row)
	}
	r.Data["type_argument_texts"], r.Data["type_argument_refs"] = texts, references
	return !open
}

func (x *extractor) callArguments(s *source, expr ast.Expr, r *Record) {
	if id := instanceIdent(expr); id != nil {
		if inst, ok := s.pkg.TypesInfo.Instances[id]; ok {
			x.arguments(s, expr, r, inst.TypeArgs, writtenArguments(expr))
		}
	}
}

func instanceExpression(s *source, id *ast.Ident) ast.Expr {
	var expr ast.Expr = id
	if selector, ok := s.parents[id].(*ast.SelectorExpr); ok && selector.Sel == id {
		expr = selector
	}
	switch p := s.parents[expr].(type) {
	case *ast.IndexExpr:
		if p.X == expr {
			expr = p
		}
	case *ast.IndexListExpr:
		if p.X == expr {
			expr = p
		}
	}
	return expr
}

func (x *extractor) typeInstance(s *source, id *ast.Ident, r *Record) {
	inst, ok := s.pkg.TypesInfo.Instances[id]
	if !ok {
		return
	}
	expr := instanceExpression(s, id)
	r.Data["type_text"] = x.text(s, expr)
	concrete := x.arguments(s, expr, r, inst.TypeArgs, writtenArguments(expr))
	state := "OPEN"
	if !validType(inst.Type) {
		state = "INVALID"
	} else if concrete {
		state = "CONCRETE"
	}
	r.Data["instance_state"] = state
	if state == "CONCRETE" {
		if n := named(inst.Type); n != nil {
			x.instances = append(x.instances, instanceWitness{n, r})
		}
	}
}

// Receiver type parameters are distinct go/types declarations at receiver names.
func receiverParameters(s *source, recv *ast.FieldList) []*ast.Ident {
	var ids []*ast.Ident
	if recv == nil {
		return ids
	}
	ast.Inspect(recv, func(n ast.Node) bool {
		if id, ok := n.(*ast.Ident); ok {
			if obj, ok := s.pkg.TypesInfo.Defs[id].(*types.TypeName); ok {
				if _, ok := obj.Type().(*types.TypeParam); ok {
					ids = append(ids, id)
				}
			}
		}
		return true
	})
	return ids
}

// The existing relation universe includes only named declarations and concrete
// instances actually witnessed in this one coherent type universe.
func (x *extractor) implements() {
	type candidate struct {
		typ     *types.Named
		decl    *Record
		witness *Record
	}
	var candidates []candidate
	used := map[*Record]bool{}
	for _, r := range x.records {
		if r.Family == "occurrence" && r.Data["kind"] == "TYPE_USE" {
			if target, ok := r.Data["target"].(M); ok && target["scope"] == "LOCAL" {
				used[x.recordForKey(target["key"].(Key))] = true
			}
		}
	}
	for obj, r := range x.objects {
		tn, ok := obj.(*types.TypeName)
		if !ok || tn.IsAlias() {
			continue
		}
		n, ok := tn.Type().(*types.Named)
		if ok && n.TypeParams().Len() == 0 {
			candidates = append(candidates, candidate{n, r, nil})
		}
	}
	sort.Slice(x.instances, func(i, j int) bool { return recordLess(*x.instances[i].record, *x.instances[j].record) })
	for _, inst := range x.instances {
		decl := x.objects[inst.typ.Origin().Obj()]
		if decl == nil {
			continue
		}
		duplicate := false
		for _, c := range candidates {
			if types.Identical(c.typ, inst.typ) {
				duplicate = true
				break
			}
		}
		if !duplicate {
			candidates = append(candidates, candidate{inst.typ, decl, inst.record})
			used[decl] = true
		}
	}
	for _, source := range candidates {
		if _, ok := source.typ.Underlying().(*types.Interface); ok {
			continue
		}
		for _, target := range candidates {
			it, ok := target.typ.Underlying().(*types.Interface)
			if !ok || !used[target.decl] || !it.IsMethodSet() || it.NumMethods() == 0 {
				continue
			}
			for _, form := range []string{"VALUE", "POINTER"} {
				var t types.Type = source.typ
				if form == "POINTER" {
					t = types.NewPointer(t)
				}
				if !types.Implements(t, it) {
					continue
				}
				in := M{"relation_kind": "IMPLEMENTS", "source": ingredient(source.decl.Key), "target": ingredient(target.decl.Key), "form": form}
				d := M{"kind": "IMPLEMENTS", "source": ref(source.decl.Key), "target": ref(target.decl.Key), "form": form, "universe": "MODULE_NAMED_TYPES_AND_OBSERVED_INSTANCES", "analysis": "GO_TYPES_IMPLEMENTS", "diagnostic_refs": refs()}
				for _, side := range []struct {
					name  string
					value candidate
				}{{"source", source}, {"target", target}} {
					in[side.name+"_instance"] = "UNINSTANTIATED_NOT_GENERIC"
					d[side.name+"_instance_witness"] = M{"kind": "NONGENERIC"}
					if side.value.witness != nil {
						in[side.name+"_instance"] = ingredient(side.value.witness.Key)
						d[side.name+"_instance_witness"] = M{"kind": "OBSERVED_INSTANCE", "occurrence": ref(side.value.witness.Key)}
					}
				}
				x.add("relation", key(x.context, "go-relation", in), d)
			}
		}
	}
}
