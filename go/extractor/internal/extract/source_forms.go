package extract

import "go/ast"

func typeSwitchName(stmt *ast.TypeSwitchStmt) *ast.Ident {
	if a, ok := stmt.Assign.(*ast.AssignStmt); ok && len(a.Lhs) == 1 {
		if id, ok := a.Lhs[0].(*ast.Ident); ok && id.Name != "_" {
			return id
		}
	}
	return nil
}

func unnamedConversion(s *source, call *ast.CallExpr) ast.Expr {
	if !s.pkg.TypesInfo.Types[call.Fun].IsType() || calleeObject(s.pkg.TypesInfo, call.Fun) != nil {
		return nil
	}
	expr := unparen(call.Fun)
	switch expr.(type) {
	// These structures already allocate their own source type declarations.
	case *ast.StructType, *ast.InterfaceType, *ast.FuncType:
		return nil
	}
	return expr
}
