package extract

import (
	"fmt"
	"go/ast"
	"go/token"
	"go/types"
	"strings"
)

func validType(t types.Type) bool {
	if t == nil {
		return false
	}
	return !strings.Contains(types.TypeString(t, nil), "invalid type")
}

func standaloneSignature(s *source, ft *ast.FuncType) bool {
	switch p := s.parents[ft].(type) {
	case *ast.FuncDecl:
		return p.Type != ft
	case *ast.FuncLit:
		return p.Type != ft
	case *ast.Field:
		if list, ok := s.parents[p].(*ast.FieldList); ok {
			if _, ok := s.parents[list].(*ast.InterfaceType); ok && len(p.Names) > 0 {
				return false
			}
		}
	}
	return true
}
func (x *extractor) declare(s *source, n ast.Node, id *ast.Ident, kind string, owner Key, written ast.Expr) *Record {
	return x.declareObject(s, n, id, kind, owner, written, nil)
}

func (x *extractor) declareObject(s *source, n ast.Node, id *ast.Ident, kind string, owner Key, written ast.Expr, supplied types.Object) *Record {
	k := x.sourceKey(s, n, "declaration", kind)
	display := fmt.Sprintf("<%s@%s:%d>", strings.ToLower(kind), s.path, k.Ingredients["start"])
	d := M{"kind": kind, "display_name": display, "owner": ref(owner), "file": ref(s.key), "span": x.span(s, n), "origin": s.record.Data["origin"], "diagnostic_refs": refs(), "type_status": "NOT_APPLICABLE"}
	var obj types.Object
	if id != nil {
		d["name"] = id.Name
		d["display_name"] = id.Name
		d["name_span"] = x.span(s, id)
		obj = s.pkg.TypesInfo.Defs[id]
	}
	if supplied != nil {
		obj = supplied
	}
	switch kind {
	case "FUNCTION", "METHOD", "INTERFACE_METHOD", "INIT_FUNCTION", "CLOSURE", "INITIALIZER":
	default:
		d["type_status"] = "KNOWN"
		d["type_origin"] = "INFERRED"
		d["type_use_refs"] = refs()
		if written != nil {
			d["type_origin"] = "WRITTEN"
			d["type_text"] = x.text(s, written)
		}
		var t types.Type
		if obj != nil {
			t = obj.Type()
		} else if written != nil {
			t = s.pkg.TypesInfo.TypeOf(written)
		}
		if validType(t) {
			if written == nil {
				d["inferred_type_text"] = types.TypeString(t, nil)
			}
		} else {
			d["type_status"] = "UNAVAILABLE"
			a, b := x.offsets(n)
			d["diagnostic_refs"] = []any{x.diag(s.key, "BINDING_UNAVAILABLE", "TYPE", a, b)}
		}
		if kind == "DEFINED_TYPE" || kind == "ALIAS" || kind == "ANONYMOUS_TYPE" {
			d["type_parameters"] = refs()
		}
	}
	r := x.add("declaration", k, d)
	if _, ok := d["type_use_refs"]; ok {
		var typ types.Type
		if obj != nil {
			typ = obj.Type()
		} else if written != nil {
			typ = s.pkg.TypesInfo.TypeOf(written)
		}
		s.declarationTypes = append(s.declarationTypes, declarationType{r, n, written, typ})
	}
	if obj != nil {
		x.objects[obj] = r
	}
	x.nodes[n] = r
	s.counts["DECLARATION"]++
	return r
}

func (x *extractor) fields(s *source, fl *ast.FieldList, owner *Record, kind string) []any {
	out := refs()
	if fl == nil {
		return out
	}
	for _, f := range fl.List {
		if len(f.Names) == 0 {
			r := x.declare(s, f, nil, kind, owner.Key, f.Type)
			out = append(out, ref(r.Key))
			continue
		}
		for _, id := range f.Names {
			r := x.declare(s, f, id, kind, owner.Key, f.Type)
			out = append(out, ref(r.Key))
			x.nodes[id] = r
		}
	}
	return out
}
func (x *extractor) callable(s *source, n ast.Node, id *ast.Ident, ft *ast.FuncType, body *ast.BlockStmt, kind string, owner Key) *Record {
	r := x.declare(s, n, id, kind, owner, nil)
	r.Data["written_signature_status"] = "KNOWN"
	start, end := x.offsets(n)
	if body != nil {
		end, _ = x.offsets(body)
	}
	r.Data["written_signature"] = strings.TrimSpace(string(s.content[start:end]))
	r.Data["body_state"] = "NO_BODY"
	if body != nil {
		r.Data["body_state"] = "SOURCE_BODY"
	}
	var t types.Type
	if id != nil {
		if o := s.pkg.TypesInfo.Defs[id]; o != nil {
			t = o.Type()
		}
	} else {
		t = s.pkg.TypesInfo.TypeOf(ft)
		if lit, ok := n.(*ast.FuncLit); ok {
			t = s.pkg.TypesInfo.TypeOf(lit)
		}
	}
	if validType(t) {
		r.Data["signature_status"] = "KNOWN"
		r.Data["signature"] = types.TypeString(t, nil)
	} else {
		r.Data["signature_status"] = "UNAVAILABLE"
		r.Data["diagnostic_refs"] = []any{x.diag(s.key, "BINDING_UNAVAILABLE", "TYPE", start, end)}
	}
	r.Data["parameters"] = x.fields(s, ft.Params, r, "PARAMETER")
	r.Data["results"] = x.fields(s, ft.Results, r, "RESULT")
	r.Data["type_parameters"] = x.fields(s, ft.TypeParams, r, "TYPE_PARAMETER")
	return r
}
func (x *extractor) declarations(s *source) {
	typeRegions := map[*ast.TypeSpec]ast.Node{}
	ast.Inspect(s.ast, func(n ast.Node) bool {
		if g, ok := n.(*ast.GenDecl); ok && g.Tok == token.TYPE && len(g.Specs) == 1 {
			if t, ok := g.Specs[0].(*ast.TypeSpec); ok {
				typeRegions[t] = g
			}
		}
		return true
	})
	owners := []Key{x.packageKeys[s.pkg.PkgPath]}
	ast.Inspect(s.ast, func(n ast.Node) bool {
		if n == nil {
			owners = owners[:len(owners)-1]
			return true
		}
		if !x.usable(s, n) {
			s.coverageLost = true
			return false
		}
		switch n.(type) {
		case *ast.BadDecl, *ast.BadExpr, *ast.BadStmt:
			s.coverageLost = true
			return false
		}
		owner := owners[len(owners)-1]
		switch v := n.(type) {
		case *ast.TypeSwitchStmt:
			if id := typeSwitchName(v); id != nil {
				for _, item := range v.Body.List {
					if obj := s.pkg.TypesInfo.Implicits[item]; obj != nil {
						x.declareObject(s, id, id, "LOCAL_BINDING", owner, nil, obj)
					}
				}
			}
		case *ast.FuncType:
			if standaloneSignature(s, v) {
				var r *Record
				if spec := s.definingTypes[v]; spec != nil && !spec.Assign.IsValid() {
					r = x.nodes[spec]
				}
				if r == nil {
					r = x.declare(s, v, nil, "ANONYMOUS_TYPE", owner, v)
				}
				x.fields(s, v.Params, r, "PARAMETER")
				x.fields(s, v.Results, r, "RESULT")
				x.nodes[v] = r
			}
		case *ast.CallExpr:
			// Retain an unnamed conversion's complete written type, not a named
			// element or pointee substituted as its target.
			if typ := unnamedConversion(s, v); typ != nil {
				if prior := x.nodes[v]; prior != nil && prior.Data["kind"] == "INITIALIZER" {
					owner = prior.Key
				}
				x.declare(s, typ, nil, "ANONYMOUS_TYPE", owner, typ)
			}
		case *ast.FuncDecl:
			if v.Recv != nil && !knownReceiver(s, v) {
				x.unsupported(s, v)
				return false
			}
			kind := "FUNCTION"
			if v.Name.Name == "init" {
				kind = "INIT_FUNCTION"
			}
			if v.Recv != nil {
				kind = "METHOD"
			}
			r := x.callable(s, v, v.Name, v.Type, v.Body, kind, owner)
			if v.Recv != nil {
				rs := x.fields(s, v.Recv, r, "PARAMETER")
				if len(rs) == 1 {
					r.Data["receiver"] = M{"type": M{"scope": "UNRESOLVED", "reason": "STATIC_BINDING_MISSING", "diagnostic_refs": refs()}, "form": "VALUE", "parameter": rs[0]}
				}
				for _, id := range receiverParameters(s, v.Recv) {
					parameter := x.declare(s, id, id, "TYPE_PARAMETER", r.Key, nil)
					r.Data["type_parameters"] = append(r.Data["type_parameters"].([]any), ref(parameter.Key))
				}
			}
		case *ast.FuncLit:
			if prior := x.nodes[v]; prior != nil && prior.Data["kind"] == "INITIALIZER" {
				owner = prior.Key
			}
			x.callable(s, v, nil, v.Type, v.Body, "CLOSURE", owner)
		case *ast.TypeSpec:
			kind := "DEFINED_TYPE"
			if v.Assign.IsValid() {
				kind = "ALIAS"
			}
			var region ast.Node = v
			if full, ok := typeRegions[v]; ok {
				region = full
			}
			r := x.declare(s, region, v.Name, kind, owner, v.Type)
			x.nodes[v] = r
			r.Data["type_parameters"] = x.fields(s, v.TypeParams, r, "TYPE_PARAMETER")
		case *ast.StructType:
			// Direct named structs retain the written type owner. Nested anonymous types get a real source owner.
			var r *Record
			if spec := s.definingTypes[v]; spec != nil && !spec.Assign.IsValid() {
				r = x.nodes[spec]
			}
			if r == nil {
				r = x.declare(s, v, nil, "ANONYMOUS_TYPE", owner, v)
			}
			for _, f := range v.Fields.List {
				if len(f.Names) == 0 {
					// go/types records an embedded field's Var in Defs at its
					// written type name, and its TypeName separately in Uses.
					var name *ast.Ident
					expr := unparen(f.Type)
					if pointer, ok := expr.(*ast.StarExpr); ok {
						expr = unparen(pointer.X)
					}
					switch instance := expr.(type) {
					case *ast.IndexExpr:
						expr = unparen(instance.X)
					case *ast.IndexListExpr:
						expr = unparen(instance.X)
					}
					switch embedded := expr.(type) {
					case *ast.Ident:
						name = embedded
					case *ast.SelectorExpr:
						name = embedded.Sel
					}
					if name == nil {
						x.unsupported(s, f)
						continue
					}
					fr := x.declare(s, f, name, "FIELD", r.Key, f.Type)
					x.nodes[name] = fr
					continue
				}
				for _, id := range f.Names {
					fr := x.declare(s, f, id, "FIELD", r.Key, f.Type)
					x.nodes[id] = fr
				}
			}
			x.nodes[v] = r
		case *ast.InterfaceType:
			var r *Record
			if spec := s.definingTypes[v]; spec != nil && !spec.Assign.IsValid() {
				r = x.nodes[spec]
			}
			if r == nil {
				r = x.declare(s, v, nil, "ANONYMOUS_TYPE", owner, v)
			}
			for _, f := range v.Methods.List {
				ft, ok := f.Type.(*ast.FuncType)
				if !ok {
					// Embedded interfaces and constraint terms are source type uses,
					// not new interface-method declarations.
					continue
				}
				for _, id := range f.Names {
					x.callable(s, f, id, ft, nil, "INTERFACE_METHOD", r.Key)
				}
			}
			x.nodes[v] = r
		case *ast.ValueSpec:
			kind := "LOCAL_BINDING"
			if owner.Kind == "go-package" {
				kind = "GLOBAL_VAR"
			}
			if len(v.Names) > 0 {
				if _, ok := s.pkg.TypesInfo.Defs[v.Names[0]].(*types.Const); ok && owner.Kind == "go-package" {
					kind = "GLOBAL_CONST"
				}
			}
			lhs := refs()
			for _, id := range v.Names {
				k := kind
				if id.Name == "_" {
					k = "BLANK_BINDING"
				}
				r := x.declare(s, id, id, k, owner, v.Type)
				lhs = append(lhs, ref(r.Key))
			}
			if kind == "GLOBAL_VAR" {
				for i, rhs := range v.Values {
					if !x.usable(s, rhs) {
						s.coverageLost = true
						continue
					}
					if _, bad := rhs.(*ast.BadExpr); bad {
						s.coverageLost = true
						continue
					}
					r := x.declare(s, rhs, nil, "INITIALIZER", owner, nil)
					r.Data["value_spec_span"] = x.span(s, v)
					r.Data["rhs_index"] = i
					r.Data["initializes_status"] = "KNOWN"
					r.Data["initializer_order_status"] = "UNAVAILABLE"
					if len(v.Values) == len(lhs) {
						r.Data["initializes"] = []any{lhs[i]}
					} else if len(v.Values) == 1 {
						if tup, ok := s.pkg.TypesInfo.TypeOf(rhs).(*types.Tuple); ok && tup.Len() == len(lhs) {
							r.Data["initializes"] = lhs
						} else {
							r.Data["initializes_status"] = "UNAVAILABLE"
							r.Data["lhs_candidates"] = lhs
						}
					} else {
						r.Data["initializes_status"] = "UNAVAILABLE"
						r.Data["lhs_candidates"] = lhs
					}
					if !s.pkg.IllTyped && r.Data["initializes_status"] == "KNOWN" {
						for j, op := range s.pkg.TypesInfo.InitOrder {
							actual := r.Data["initializes"].([]any)
							if op.Rhs == rhs && len(op.Lhs) == len(actual) {
								matches := true
								for k, lhsObj := range op.Lhs {
									decl := x.objects[lhsObj]
									if decl == nil || string(bytesOf(ref(decl.Key))) != string(bytesOf(actual[k])) {
										matches = false
									}
								}
								if matches {
									r.Data["initializer_order_status"] = "KNOWN"
									r.Data["initializer_order"] = j
								}
							}
						}
					}
					if r.Data["initializes_status"] == "UNAVAILABLE" || r.Data["initializer_order_status"] == "UNAVAILABLE" {
						a, b := x.offsets(rhs)
						r.Data["diagnostic_refs"] = []any{x.diag(s.key, "BINDING_UNAVAILABLE", "TYPE", a, b)}
					}
				}
			}
		case *ast.AssignStmt:
			if v.Tok == token.DEFINE {
				for _, lhs := range v.Lhs {
					if id, ok := lhs.(*ast.Ident); ok && s.pkg.TypesInfo.Defs[id] != nil {
						kind := "LOCAL_BINDING"
						if id.Name == "_" {
							kind = "BLANK_BINDING"
						}
						x.declare(s, id, id, kind, owner, nil)
					}
				}
			}
		case *ast.RangeStmt:
			if v.Tok == token.DEFINE {
				for _, lhs := range []ast.Expr{v.Key, v.Value} {
					if id, ok := lhs.(*ast.Ident); ok && s.pkg.TypesInfo.Defs[id] != nil {
						kind := "LOCAL_BINDING"
						if id.Name == "_" {
							kind = "BLANK_BINDING"
						}
						x.declare(s, id, id, kind, owner, nil)
					}
				}
			}
		}
		if r := x.nodes[n]; r != nil {
			k := r.Data["kind"]
			if k == "FUNCTION" || k == "METHOD" || k == "INIT_FUNCTION" || k == "CLOSURE" || k == "INITIALIZER" || k == "DEFINED_TYPE" || k == "ALIAS" || k == "ANONYMOUS_TYPE" || k == "INTERFACE_METHOD" || k == "FIELD" {
				owner = r.Key
			}
		}
		owners = append(owners, owner)
		return true
	})
}
func (x *extractor) recordForKey(k Key) *Record {
	return x.byKey[string(bytesOf(k))]
}

func named(t types.Type) *types.Named {
	t = types.Unalias(t)
	if p, ok := t.(*types.Pointer); ok {
		t = types.Unalias(p.Elem())
	}
	n, _ := t.(*types.Named)
	return n
}
func (x *extractor) indexMembers() {
	seen := map[*types.Package]bool{}
	var visit func(*types.Package)
	visit = func(p *types.Package) {
		if p == nil || seen[p] {
			return
		}
		seen[p] = true
		for _, name := range p.Scope().Names() {
			o := p.Scope().Lookup(name)
			tn, ok := o.(*types.TypeName)
			if !ok || tn.IsAlias() {
				continue
			}
			n, ok := tn.Type().(*types.Named)
			if !ok {
				continue
			}
			for i := 0; i < n.NumMethods(); i++ {
				x.memberOwners[n.Method(i).Origin()] = name
			}
			switch t := n.Underlying().(type) {
			case *types.Struct:
				for i := 0; i < t.NumFields(); i++ {
					x.memberOwners[t.Field(i).Origin()] = name
				}
			case *types.Interface:
				for i := 0; i < t.NumExplicitMethods(); i++ {
					x.memberOwners[t.ExplicitMethod(i).Origin()] = name
				}
			}
		}
		for _, dep := range p.Imports() {
			visit(dep)
		}
	}
	for _, p := range x.packages {
		visit(p.Types)
	}
	for _, s := range x.sources {
		if s.ast == nil {
			continue
		}
		ast.Inspect(s.ast, func(n ast.Node) bool {
			if spec, ok := n.(*ast.TypeSpec); ok && spec.Assign.IsValid() {
				if r := x.nodes[spec]; r != nil {
					if obj := calleeObject(s.pkg.TypesInfo, spec.Type); obj != nil {
						r.Data["alias_target"] = x.objectRef(s, spec.Type, obj)
					}
				}
			}
			return true
		})
	}
	for obj, r := range x.objects {
		fn, ok := obj.(*types.Func)
		if !ok || r.Data["kind"] != "METHOD" {
			continue
		}
		sig := fn.Type().(*types.Signature)
		recv := sig.Recv()
		if recv == nil {
			continue
		}
		n := named(recv.Type())
		if n == nil {
			continue
		}
		tr := x.objects[n.Obj()]
		if tr == nil {
			continue
		}
		r.Data["owner"] = ref(tr.Key)
		rec := r.Data["receiver"].(M)
		rec["type"] = ref(tr.Key)
		if _, ok := recv.Type().(*types.Pointer); ok {
			rec["form"] = "POINTER"
		}
	}
}
