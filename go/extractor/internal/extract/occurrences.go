package extract

import (
	"go/ast"
	"go/token"
	"go/types"
	"golang.org/x/tools/go/types/objectpath"
	"strconv"
)

func origin(o types.Object) types.Object {
	switch t := o.(type) {
	case *types.Func:
		return t.Origin()
	case *types.Var:
		return t.Origin()
	}
	return o
}
func objectKind(o types.Object) string {
	switch t := o.(type) {
	case *types.Func:
		s := t.Type().(*types.Signature)
		if s.Recv() != nil {
			if _, ok := s.Recv().Type().Underlying().(*types.Interface); ok {
				return "INTERFACE_METHOD"
			}
			return "METHOD"
		}
		return "FUNCTION"
	case *types.TypeName:
		if t.IsAlias() {
			return "ALIAS"
		}
		return "TYPE"
	case *types.Var:
		if t.IsField() {
			return "FIELD"
		}
		return "VARIABLE"
	case *types.Const:
		return "CONSTANT"
	case *types.Builtin:
		return "BUILTIN"
	case *types.Nil:
		return "NIL"
	case *types.PkgName:
		return "PACKAGE"
	}
	return "UNKNOWN"
}

// boundaryLocator uses only actual object origin and export metadata, never selector spelling.
func boundaryLocator(o types.Object, owners map[types.Object]string) (M, error) {
	o = origin(o)
	kind := objectKind(o)
	if owner, ok := owners[o]; ok && (kind == "METHOD" || kind == "INTERFACE_METHOD" || kind == "FIELD") {
		return M{"status": "EXACT", "form": "NAMED_MEMBER", "owner": owner, "member_kind": kind, "member": o.Name()}, nil
	}
	if o.Pkg() != nil && o.Parent() == o.Pkg().Scope() {
		return M{"status": "EXACT", "form": "PACKAGE_OBJECT", "name": o.Name()}, nil
	}
	p, e := objectpath.For(o)
	if e != nil {
		return nil, e
	}
	decoded, e := objectpath.Object(o.Pkg(), p)
	if e != nil {
		return nil, e
	}
	if origin(decoded) != o {
		return nil, types.Error{Msg: "objectpath did not round trip"}
	}
	return M{"status": "EXACT", "form": "OBJECT_PATH", "codec": "x-tools-objectpath-v0.50.0", "path": string(p)}, nil
}
func (x *extractor) objectRef(s *source, n ast.Node, obj types.Object) M {
	if p, ok := obj.(*types.PkgName); ok {
		return x.packageRef(s, n, p.Imported().Path(), p.Imported().Name())
	}
	if obj != nil {
		obj = origin(obj)
		if r := x.objects[obj]; r != nil {
			return ref(r.Key)
		}
	}
	a, b := x.offsets(n)
	unresolved := func() M {
		d := x.diag(s.key, "BINDING_UNAVAILABLE", "EXTRACT", a, b)
		return M{"scope": "UNRESOLVED", "reason": "STATIC_BINDING_MISSING", "diagnostic_refs": []any{d}}
	}
	if obj == nil {
		return unresolved()
	}
	// Missing declarations from a selected package are extraction loss, never an
	// invented UNSELECTED_PACKAGE boundary (e.g. unsupported embedded members).
	if obj.Pkg() != nil {
		if _, selected := x.packageKeys[obj.Pkg().Path()]; selected {
			return unresolved()
		}
	}
	kind := objectKind(obj)
	if obj.Pkg() == nil {
		if types.Universe.Lookup(obj.Name()) == obj {
			return M{"scope": "PREDECLARED", "object_kind": kind, "name": obj.Name(), "locator": M{"status": "EXACT", "form": "UNIVERSE_OBJECT", "name": obj.Name()}}
		}
		errType := types.Universe.Lookup("error").Type().Underlying().(*types.Interface)
		if fn, ok := obj.(*types.Func); ok && fn.Origin() == errType.Method(0).Origin() {
			return M{"scope": "PREDECLARED", "object_kind": "INTERFACE_METHOD", "name": "Error", "locator": M{"status": "EXACT", "form": "NAMED_MEMBER", "owner": "error", "member_kind": "INTERFACE_METHOD", "member": "Error"}}
		}
		return unresolved()
	}
	boundary := x.boundaryOrigin(obj.Pkg().Path())
	if boundary == nil {
		return unresolved()
	}
	loc, e := boundaryLocator(obj, x.memberOwners)
	if e != nil {
		d := x.diag(s.key, "BINDING_UNAVAILABLE", "EXTRACT", a, b)
		loc = M{"status": "LIMITED", "reason": "OBJECT_PATH_UNAVAILABLE", "diagnostic_refs": []any{d}}
	}
	boundary["object_kind"] = kind
	boundary["name"] = obj.Name()
	boundary["locator"] = loc
	return boundary
}
func (x *extractor) occ(s *source, n ast.Node, kind string, owner Key) *Record {
	r := x.add("occurrence", x.sourceKey(s, n, "occurrence", kind), M{"kind": kind, "file": ref(s.key), "span": x.span(s, n), "owner": ref(owner), "diagnostic_refs": refs()})
	cat := kind
	if kind == "CALL" || kind == "CONVERSION" || kind == "UNCLASSIFIED_APPLICATION" {
		cat = "CALL_EXPR"
	}
	s.counts[cat]++
	return r
}
func unparen(e ast.Expr) ast.Expr {
	for {
		p, ok := e.(*ast.ParenExpr)
		if !ok {
			return e
		}
		e = p.X
	}
}
func calleeObject(info *types.Info, e ast.Expr) types.Object {
	e = unparen(e)
	switch t := e.(type) {
	case *ast.Ident:
		return info.Uses[t]
	case *ast.SelectorExpr:
		return info.Uses[t.Sel]
	case *ast.IndexExpr:
		return calleeObject(info, t.X)
	case *ast.IndexListExpr:
		return calleeObject(info, t.X)
	}
	return nil
}
func (x *extractor) application(s *source, v *ast.CallExpr, parent ast.Node, owner Key) {
	info := s.pkg.TypesInfo
	tv := info.Types[v.Fun]
	obj := calleeObject(info, v.Fun)
	if tv.IsType() {
		r := x.occ(s, v, "CONVERSION", owner)
		r.Data["classification_basis"] = "TYPE_EXPRESSION"
		r.Data["type_text"] = x.text(s, v.Fun)
		r.Data["argument_count"] = len(v.Args)
		if target := x.nodes[unparen(v.Fun)]; target != nil && target.Data["kind"] == "ANONYMOUS_TYPE" {
			r.Data["target"] = ref(target.Key)
		} else {
			r.Data["target"] = x.objectRef(s, v.Fun, obj)
		}
		return
	}
	_, function := obj.(*types.Func)
	_, builtin := obj.(*types.Builtin)
	var callable bool
	if t := info.TypeOf(v.Fun); t != nil {
		_, callable = t.Underlying().(*types.Signature)
	}
	if !function && !builtin && !callable {
		r := x.occ(s, v, "UNCLASSIFIED_APPLICATION", owner)
		r.Data["classification_basis"] = "UNAVAILABLE_TYPE_INFORMATION"
		r.Data["argument_count"] = len(v.Args)
		a, b := x.offsets(v)
		r.Data["diagnostic_refs"] = []any{x.diag(s.key, "BINDING_UNAVAILABLE", "TYPE", a, b)}
		return
	}
	r := x.occ(s, v, "CALL", owner)
	r.Data["argument_count"] = len(v.Args)
	r.Data["call_mode"] = "ORDINARY"
	switch parent.(type) {
	case *ast.GoStmt:
		r.Data["call_mode"] = "GO"
	case *ast.DeferStmt:
		r.Data["call_mode"] = "DEFER"
	}
	target := M{"scope": "UNRESOLVED", "reason": "DYNAMIC_FUNCTION_VALUE", "diagnostic_refs": refs()}
	binding := M{"status": "DYNAMIC", "target": target}
	dispatch := M{"kind": "FUNCTION_VALUE", "status": "UNKNOWN"}
	r.Data["classification_basis"] = "CALLABLE_TYPE"
	if function || builtin {
		target = x.objectRef(s, v.Fun, obj)
		binding = M{"status": "BOUND", "target": target}
		dispatch = M{"kind": "DIRECT", "status": "STATIC_DECLARATION"}
		r.Data["classification_basis"] = "CALLABLE_OBJECT"
		if target["scope"] == "UNRESOLVED" {
			binding["status"] = "UNRESOLVED"
			dispatch = M{"kind": "UNDETERMINED", "status": "UNKNOWN"}
			r.Data["diagnostic_refs"] = target["diagnostic_refs"]
		}
		if builtin {
			binding["status"] = "BUILTIN"
			dispatch = M{"kind": "BUILTIN", "status": "NOT_APPLICABLE"}
			r.Data["classification_basis"] = "BUILTIN_OBJECT"
		}
	} else if obj != nil {
		binding["callee_binding"] = x.objectRef(s, v.Fun, obj)
	}
	if sel, ok := unparen(v.Fun).(*ast.SelectorExpr); ok {
		if selection := info.Selections[sel]; selection != nil && selection.Kind() != types.FieldVal {
			form := "VALUE"
			if f, ok := selection.Obj().(*types.Func); ok {
				sig := f.Type().(*types.Signature)
				if sig.Recv() != nil {
					if _, ok := sig.Recv().Type().(*types.Pointer); ok {
						form = "POINTER"
					}
					if _, ok := sig.Recv().Type().Underlying().(*types.Interface); ok {
						form = "INTERFACE"
						dispatch = M{"kind": "INTERFACE", "status": "UNKNOWN"}
					}
				}
			}
			r.Data["selection"] = M{"declared_method": target, "receiver_type_text": types.TypeString(selection.Recv(), nil), "promotion_path": selection.Index(), "indirect": selection.Indirect(), "declared_receiver_form": form}
		}
	}
	r.Data["binding"] = binding
	r.Data["dispatch"] = dispatch
	x.callArguments(s, v.Fun, r)
}
func (x *extractor) occurrences(s *source) {
	owners := []Key{x.packageKeys[s.pkg.PkgPath]}
	parents := []ast.Node{}
	ast.Inspect(s.ast, func(n ast.Node) bool {
		if n == nil {
			owners = owners[:len(owners)-1]
			parents = parents[:len(parents)-1]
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
		var parent ast.Node
		if len(parents) > 0 {
			parent = parents[len(parents)-1]
		}
		if r := x.nodes[n]; r != nil {
			switch r.Data["kind"] {
			case "FUNCTION", "METHOD", "INIT_FUNCTION", "CLOSURE", "INITIALIZER", "DEFINED_TYPE", "ALIAS", "ANONYMOUS_TYPE", "INTERFACE_METHOD":
				owner = r.Key
			}
		}
		if f, ok := n.(*ast.FuncDecl); ok && f.Recv != nil && !knownReceiver(s, f) {
			return false
		}
		switch v := n.(type) {
		case *ast.CallExpr:
			x.application(s, v, parent, owner)
			if !s.pkg.TypesInfo.Types[v.Fun].IsType() {
				x.inferredUses(s, v, s.pkg.TypesInfo.TypeOf(v), owner, nil)
			}
		case *ast.Ident:
			if v.Name != "_" {
				r := x.occ(s, v, "IDENTIFIER", owner)
				r.Data["source_text"] = v.Name
				r.Data["role"] = "USE"
				obj := s.pkg.TypesInfo.Uses[v]
				if def := s.pkg.TypesInfo.Defs[v]; def != nil {
					obj = def
					r.Data["role"] = "DECLARATION"
				}
				if assignment, ok := s.parents[v].(*ast.AssignStmt); ok {
					if statement, ok := s.parents[assignment].(*ast.TypeSwitchStmt); ok && typeSwitchName(statement) == v {
						// The guard declares one implicit variable per case; no single
						// go/types object is fabricated for its shared written name.
						r.Data["role"] = "DECLARATION"
					}
				}
				if v == s.ast.Name {
					r.Data["role"] = "PACKAGE"
				}
				if _, ok := obj.(*types.Label); ok {
					r.Data["role"] = "LABEL"
				} else if obj != nil {
					r.Data["binding"] = x.objectRef(s, v, obj)
				}
				if tn, ok := s.pkg.TypesInfo.Uses[v].(*types.TypeName); ok {
					var typeNode ast.Node = v
					if _, ok := s.pkg.TypesInfo.Instances[v]; ok {
						typeNode = instanceExpression(s, v)
					}
					t := x.occ(s, typeNode, "TYPE_USE", owner)
					t.Data["role"] = typeUseRole(s, typeNode)
					t.Data["target"] = x.objectRef(s, v, tn)
					t.Data["type_status"] = "KNOWN"
					t.Data["type_origin"] = "WRITTEN"
					t.Data["type_text"] = v.Name
					x.typeInstance(s, v, t)
					x.associateTypeUse(s, typeNode, t)
				}
				if obj != nil && s.pkg.TypesInfo.Defs[v] == nil {
					if value, ok := obj.(*types.Var); ok && !value.IsField() && value.Pkg() != nil && value.Parent() == value.Pkg().Scope() {
						var anchor ast.Node = v
						contextParent := parent
						if selector, ok := parent.(*ast.SelectorExpr); ok && selector.Sel == v {
							anchor = selector
							if len(parents) > 1 {
								contextParent = parents[len(parents)-2]
							}
						}
						x.access(s, anchor, obj, nil, contextParent, owner)
					}
				}
			}
		case *ast.SelectorExpr:
			if sel := s.pkg.TypesInfo.Selections[v]; sel != nil && sel.Kind() == types.FieldVal {
				x.access(s, v, sel.Obj(), sel, parent, owner)
			}
		case *ast.ImportSpec:
			r := x.occ(s, v, "IMPORT", owner)
			path, e := strconv.Unquote(v.Path.Value)
			if e != nil {
				x.unsupported(s, v)
				break
			}
			r.Data["import_path"] = path
			r.Data["import_kind"] = "DEFAULT"
			if v.Name != nil {
				r.Data["name"] = v.Name.Name
				r.Data["import_kind"] = "NAMED"
				if v.Name.Name == "_" {
					r.Data["import_kind"] = "BLANK"
				}
				if v.Name.Name == "." {
					r.Data["import_kind"] = "DOT"
				}
			}
			var imported *types.PkgName
			if v.Name != nil {
				imported, _ = s.pkg.TypesInfo.Defs[v.Name].(*types.PkgName)
			} else {
				imported, _ = s.pkg.TypesInfo.Implicits[v].(*types.PkgName)
			}
			if imported != nil {
				r.Data["target"] = x.packageRef(s, v, imported.Imported().Path(), imported.Imported().Name())
			} else {
				r.Data["target"] = x.packageRef(s, v, path, x.origins[path].metadata.Name)
			}
		}
		owners = append(owners, owner)
		parents = append(parents, n)
		return true
	})
	for _, d := range s.declarationTypes {
		if d.written == nil && d.record.Data["type_status"] == "KNOWN" {
			x.inferredUses(s, d.node, d.typ, d.record.Data["owner"].(M)["key"].(Key), d.record)
		}
	}
	x.comments(s)
	ast.Inspect(s.ast, func(n ast.Node) bool {
		if f, ok := n.(*ast.Field); ok && f.Tag != nil {
			if d := x.nodes[f]; d != nil && d.Data["kind"] == "FIELD" {
				r := x.occ(s, f.Tag, "TAG", d.Key)
				r.Data["source_text"] = x.text(s, f.Tag)
				r.Data["target"] = ref(d.Key)
			} else {
				x.unsupported(s, f)
			}
		}
		return true
	})
}
func (x *extractor) access(s *source, n ast.Node, obj types.Object, sel *types.Selection, parent ast.Node, owner Key) {
	anchor := n
	for {
		p, ok := s.parents[anchor].(*ast.ParenExpr)
		if !ok || p.X != anchor {
			break
		}
		anchor = p
	}
	parent = s.parents[anchor]
	mode := "READ"
	if u, ok := parent.(*ast.UnaryExpr); ok && u.Op == token.AND {
		mode = "ADDRESS"
	}
	if _, ok := parent.(*ast.IncDecStmt); ok {
		mode = "READ_WRITE"
	}
	if a, ok := parent.(*ast.AssignStmt); ok {
		for _, lhs := range a.Lhs {
			if lhs == anchor {
				mode = "WRITE"
				if a.Tok != token.ASSIGN && a.Tok != token.DEFINE {
					mode = "READ_WRITE"
				}
			}
		}
	}
	if a, ok := parent.(*ast.RangeStmt); ok && a.Tok == token.ASSIGN && (a.Key == anchor || a.Value == anchor) {
		mode = "WRITE"
	}
	r := x.occ(s, n, "ACCESS", owner)
	r.Data["access"] = mode
	r.Data["target"] = x.objectRef(s, n, obj)
	r.Data["access_path"] = []int{}
	if sel != nil {
		r.Data["access_path"] = sel.Index()
		r.Data["receiver_type_text"] = types.TypeString(sel.Recv(), nil)
		r.Data["indirect"] = sel.Indirect()
	}
}
