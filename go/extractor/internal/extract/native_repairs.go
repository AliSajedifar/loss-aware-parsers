package extract

import (
	"bytes"
	"go/ast"
	"go/token"
	"go/types"
)

type declarationType struct {
	record  *Record
	node    ast.Node
	written ast.Expr
	typ     types.Type
}

// A named type is a leaf: never unfold its underlying body or method set.
// Tuple/container results are traversed in semantic order, deduplicated at this anchor.
func typeLeaves(t types.Type) []types.Type {
	var out []types.Type
	var walk func(types.Type)
	walk = func(t types.Type) {
		if t == nil {
			return
		}
		switch v := t.(type) {
		case *types.Named, *types.Alias, *types.TypeParam, *types.Basic:
			for _, prior := range out {
				if types.Identical(prior, t) {
					return
				}
			}
			out = append(out, t)
		case *types.Pointer:
			walk(v.Elem())
		case *types.Array:
			walk(v.Elem())
		case *types.Slice:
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
		}
	}
	walk(t)
	return out
}

func typeObject(t types.Type) types.Object {
	switch v := t.(type) {
	case *types.Named:
		return v.Obj()
	case *types.Alias:
		return v.Obj()
	case *types.TypeParam:
		return v.Obj()
	case *types.Basic:
		return types.Universe.Lookup(v.Name())
	}
	return nil
}

func typeArgs(t types.Type) *types.TypeList {
	switch v := t.(type) {
	case *types.Named:
		return v.TypeArgs()
	case *types.Alias:
		if v.TypeArgs().Len() > 0 {
			return v.TypeArgs()
		}
		if n := named(t); n != nil {
			return n.TypeArgs()
		}
	}
	return nil
}

func (x *extractor) inferredUses(s *source, node ast.Node, typ types.Type, owner Key, declaration *Record) {
	if !validType(typ) {
		return
	}
	for _, t := range typeLeaves(typ) {
		obj := typeObject(t)
		if obj == nil {
			continue
		}
		args := typeArgs(t)
		// Expressions contribute only named instances; inferred declarations also
		// retain their established plain type leaves for type_use_refs.
		if declaration == nil && (args == nil || args.Len() == 0) {
			continue
		}
		r := x.occ(s, node, "TYPE_USE", owner)
		r.Data["role"] = "DECLARED"
		if declaration == nil {
			r.Data["role"] = "EXPRESSION"
		}
		r.Data["target"] = x.objectRef(s, node, obj)
		r.Data["type_status"] = "KNOWN"
		r.Data["type_origin"] = "INFERRED"
		r.Data["type_text"] = types.TypeString(t, nil)
		if args != nil && args.Len() > 0 {
			r.Data["instance_state"] = "OPEN"
			if x.arguments(s, node, r, args, nil) {
				r.Data["instance_state"] = "CONCRETE"
				if n := named(t); n != nil {
					x.instances = append(x.instances, instanceWitness{n, r})
				}
			}
		}
		if declaration != nil {
			declaration.Data["type_use_refs"] = append(declaration.Data["type_use_refs"].([]any), ref(r.Key))
		}
	}
}

func (x *extractor) associateTypeUse(s *source, node ast.Node, r *Record) {
	for _, d := range s.declarationTypes {
		if d.written != nil && d.written.Pos() <= node.Pos() && d.written.End() >= node.End() {
			d.record.Data["type_use_refs"] = append(d.record.Data["type_use_refs"].([]any), ref(r.Key))
		}
	}
}

// Instantiation (including nested arguments) takes precedence, then the nearest
// receiver/parameter/result/constraint/embedding/declaration syntax context.
func typeUseRole(s *source, node ast.Node) string {
	for n := node; n != nil; n = s.parents[n] {
		switch v := n.(type) {
		case *ast.IndexExpr:
			if id := instanceIdent(v); id != nil {
				if _, ok := s.pkg.TypesInfo.Instances[id]; ok {
					return "INSTANTIATION"
				}
			}
		case *ast.IndexListExpr:
			if id := instanceIdent(v); id != nil {
				if _, ok := s.pkg.TypesInfo.Instances[id]; ok {
					return "INSTANTIATION"
				}
			}
		}
		if _, ok := n.(*ast.Field); ok {
			break
		}
	}
	for n := node; n != nil; n = s.parents[n] {
		switch v := n.(type) {
		case *ast.Field:
			fl, _ := s.parents[v].(*ast.FieldList)
			switch owner := s.parents[fl].(type) {
			case *ast.FuncDecl:
				if owner.Recv == fl {
					return "RECEIVER"
				}
			case *ast.FuncType:
				if owner.TypeParams == fl {
					return "CONSTRAINT"
				}
				if owner.Results == fl {
					return "RESULT"
				}
				return "PARAMETER"
			case *ast.TypeSpec:
				return "CONSTRAINT"
			case *ast.InterfaceType:
				if typ := s.pkg.TypesInfo.TypeOf(owner); typ != nil {
					if t, ok := typ.Underlying().(*types.Interface); ok && !t.IsMethodSet() {
						return "CONSTRAINT"
					}
				}
				return "EMBED"
			case *ast.StructType:
				if len(v.Names) == 0 {
					return "EMBED"
				}
				return "DECLARED"
			}
		case *ast.TypeSpec, *ast.ValueSpec:
			return "DECLARED"
		case *ast.BlockStmt:
			return "EXPRESSION"
		}
	}
	return "EXPRESSION"
}

type physicalComment struct{ start, end token.Pos }

func (c physicalComment) Pos() token.Pos { return c.start }
func (c physicalComment) End() token.Pos { return c.end }

func (x *extractor) comments(s *source) {
	type attachment struct {
		kind   string
		target *Record
	}
	attached := map[*ast.CommentGroup]attachment{}
	put := func(g *ast.CommentGroup, kind string, node ast.Node) {
		if g == nil {
			return
		}
		if r := x.nodes[node]; r != nil {
			attached[g] = attachment{kind, r}
		}
	}
	ast.Inspect(s.ast, func(n ast.Node) bool {
		switch v := n.(type) {
		case *ast.FuncDecl:
			put(v.Doc, "DOC", v)
		case *ast.GenDecl:
			if len(v.Specs) == 1 {
				switch spec := v.Specs[0].(type) {
				case *ast.TypeSpec:
					put(v.Doc, "DOC", spec)
				case *ast.ValueSpec:
					if len(spec.Names) > 0 {
						put(v.Doc, "DOC", spec.Names[0])
					}
				}
			}
		case *ast.TypeSpec:
			put(v.Doc, "DOC", v)
			put(v.Comment, "TRAILING", v)
		case *ast.ValueSpec:
			if len(v.Names) > 0 {
				put(v.Doc, "DOC", v.Names[0])
				put(v.Comment, "TRAILING", v.Names[0])
			}
		case *ast.Field:
			put(v.Doc, "DOC", v)
			put(v.Comment, "TRAILING", v)
		}
		return true
	})
	// ast has no FuncDecl.Comment. Only same-line trailing groups are attached;
	// arbitrary nearby comments remain unattached.
	for _, g := range s.ast.Comments {
		if _, ok := attached[g]; ok || g == s.ast.Doc {
			continue
		}
		var best *Record
		end := -1
		for n, r := range x.nodes {
			if r.Family != "declaration" || r.Data["file"].(M)["key"].(Key).Ingredients["path"] != s.path {
				continue
			}
			_, b := x.offsets(n)
			a, _ := x.offsets(g)
			if b <= a && (b > end || b == end && best != nil && recordLess(*r, *best)) && !bytes.ContainsAny(s.content[b:a], "\r\n") && len(bytes.TrimSpace(s.content[b:a])) == 0 {
				best = r
				end = b
			}
		}
		if best != nil {
			attached[g] = attachment{"TRAILING", best}
		}
	}
	for _, g := range s.ast.Comments {
		for _, c := range g.List {
			a, _ := x.offsets(c)
			rest := s.content[a:]
			length := len(rest)
			if bytes.HasPrefix(rest, []byte("/*")) {
				if i := bytes.Index(rest, []byte("*/")); i >= 0 {
					length = i + 2
				}
			} else if i := bytes.IndexByte(rest, '\n'); i >= 0 {
				length = i
				if length > 0 && rest[length-1] == '\r' {
					length--
				}
			}
			r := x.occ(s, physicalComment{c.Pos(), c.Pos() + token.Pos(length)}, "COMMENT", x.packageKeys[s.pkg.PkgPath])
			r.Data["source_text"] = string(rest[:length])
			r.Data["attachment"] = "UNATTACHED"
			if g == s.ast.Doc {
				r.Data["attachment"] = "FILE"
				r.Data["target"] = ref(s.key)
			} else if at, ok := attached[g]; ok {
				r.Data["attachment"] = at.kind
				r.Data["target"] = ref(at.target.Key)
				// A documentation token lies outside the declaration span. Its owner is
				// the declaration's lexical owner; target expresses attachment.
				r.Data["owner"] = at.target.Data["owner"]
				if at.target.Data["kind"] == "METHOD" {
					r.Data["owner"] = ref(x.packageKeys[s.pkg.PkgPath])
				}
				if _, ok := at.target.Data["comment_refs"]; !ok {
					at.target.Data["comment_refs"] = refs()
				}
				at.target.Data["comment_refs"] = append(at.target.Data["comment_refs"].([]any), ref(r.Key))
			}
		}
	}
}

// Invalid receiver syntax remains in original source and inventory/diagnostics;
// it cannot own a METHOD until a real local named receiver is established.
func knownReceiver(s *source, f *ast.FuncDecl) bool {
	if len(f.Recv.List) != 1 {
		return false
	}
	t := s.pkg.TypesInfo.TypeOf(f.Recv.List[0].Type)
	if !validType(t) {
		return false
	}
	n := named(t)
	return n != nil && n.Obj().Pkg() == s.pkg.Types
}
