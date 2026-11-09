"""Attempt-local native scopes. No target evaluation or public scope graph."""

import ast
from dataclasses import dataclass, field

from . import common as c

FUNCTIONS = (ast.FunctionDef, ast.AsyncFunctionDef, ast.Lambda)
DEFINITIONS = FUNCTIONS + (ast.ClassDef,)
COMPREHENSIONS = (ast.ListComp, ast.SetComp, ast.DictComp, ast.GeneratorExp)


def effective_name(scope, name):
    """Lexical private identifier key; never change AST or emitted spellings.

    Python 3.14 Expressions / Private name mangling: strip leading class
    underscores; exclude dunders, dotted imported module names and empty class
    prefixes. Functions inherit this context even when lookup skips the class.
    """
    prefix = scope.private_name.lstrip('_')
    if prefix and name.startswith('__') and not name.endswith('__') and '.' not in name:
        return '_' + prefix + name
    return name


def parameters(node):
    args = node.args
    pairs = [(p, "POSITIONAL_ONLY") for p in args.posonlyargs]
    pairs += [(p, "POSITIONAL_OR_KEYWORD") for p in args.args]
    pairs += [(p, "KEYWORD_ONLY") for p in args.kwonlyargs]
    if args.vararg:
        pairs.append((args.vararg, "VAR_POSITIONAL"))
    if args.kwarg:
        pairs.append((args.kwarg, "VAR_KEYWORD"))
    return sorted(pairs, key=lambda pair: (pair[0].lineno, pair[0].col_offset))


def declaration_id(source, node):
    if isinstance(node, ast.Module):
        return c.entity_identity(source.record["id"], "MODULE", [0, len(source.raw)])
    return c.entity_identity(source.record["id"], "TYPE" if isinstance(node, ast.ClassDef)
                             else "EXECUTABLE", source.span(node))


@dataclass(eq=False)
class Scope:
    node: ast.AST
    parent: object
    owner: str
    kind: str
    private_name: str = ''
    locals: set = field(default_factory=set)
    globals: set = field(default_factory=set)
    nonlocals: set = field(default_factory=set)
    slots: dict = field(default_factory=dict)
    unknown: set = field(default_factory=set)
    policy_names: set = field(default_factory=set)


class ScopeIndex:
    """Classify all blocks before any binding or dependency lookup.

    Comprehensions have private binding scopes but retain the enclosing authored
    declaration as public owner, with an explicit evaluation role. They do not
    invent source executables. Lambda declarations do have their own identity.
    """

    def __init__(self, source):
        self.source = source
        self.root = Scope(source.tree, None, declaration_id(source, source.tree), "MODULE")
        self.scopes = [self.root]
        self.at = {}
        self.roles = {}
        self.block = {source.tree: self.root}
        self.limits = {}
        self.guards = {}
        self._visit(source.tree, self.root, "BODY", "")
        # Whole-block declarations and routing precede writes and lookups.
        for node, scope in self.at.items():
            if isinstance(node, ast.Global):
                scope.globals.update(effective_name(scope, name) for name in node.names)
            elif isinstance(node, ast.Nonlocal):
                scope.nonlocals.update(effective_name(scope, name) for name in node.names)
            elif isinstance(node, DEFINITIONS) and not isinstance(node, ast.Lambda):
                scope.locals.add(effective_name(scope, node.name))
            elif isinstance(node, ast.Name) and isinstance(node.ctx, (ast.Store, ast.Del)):
                scope.locals.add(effective_name(scope, node.id))
            elif isinstance(node, (ast.Import, ast.ImportFrom)):
                for alias in node.names:
                    if alias.name != "*":
                        scope.locals.add(effective_name(scope, alias.asname or (alias.name.split(".")[0]
                            if isinstance(node, ast.Import) else alias.name)))
            elif isinstance(node, ast.ExceptHandler) and node.name:
                scope.locals.add(effective_name(scope, node.name))
            elif isinstance(node, (ast.MatchAs, ast.MatchStar)) and node.name:
                scope.locals.add(effective_name(scope, node.name))
            elif isinstance(node, ast.MatchMapping) and node.rest:
                scope.locals.add(effective_name(scope, node.rest))
        for scope in self.scopes:
            if isinstance(scope.node, FUNCTIONS):
                scope.locals.update(effective_name(scope, p.arg) for p, _ in parameters(scope.node))
        # Excluded RHS/call semantics never enter this index. Preserve only
        # lexical binding/routing syntax so a hole cannot reveal a false global.
        for owner, anchor, effect in source.boundary_effects:
            scope = self.block[owner]
            scope.locals.update(effective_name(scope, name) for name in effect.names)
            scope.globals.update(effective_name(scope, name) for name in effect.globals)
            scope.nonlocals.update(effective_name(scope, name) for name in effect.nonlocals)
        for scope in self.scopes:
            scope.locals.difference_update(scope.globals | scope.nonlocals)

    def _visit(self, node, scope, role, limit):
        self.at[node], self.roles[node] = scope, role
        if limit:
            self.limits[node] = limit
        if isinstance(node, DEFINITIONS):
            kind = "CLASS" if isinstance(node, ast.ClassDef) else "FUNCTION"
            child = Scope(node, scope, declaration_id(self.source, node), kind,
                          node.name if kind == 'CLASS' else scope.private_name)
            self.scopes.append(child)
            self.block[node] = child
            body_limit = limit or ("TYPE_PARAMETER_INTERPRETATION" if getattr(node, "type_params", []) else "")
            if body_limit:
                child.unknown.add(body_limit)
                self.limits[node] = body_limit
            for decorator in getattr(node, "decorator_list", []):
                self._visit(decorator, scope, "DECORATOR", limit)
            if isinstance(node, ast.ClassDef):
                for base in node.bases:
                    self._visit(base, scope, "BASE", limit)
                for keyword in node.keywords:
                    self._visit(keyword, scope, "CLASS_KEYWORD", limit)
            else:
                for arg, _ in parameters(node):
                    self.at[arg], self.roles[arg] = child, "PARAMETER"
                    if arg.annotation:
                        self._visit(arg.annotation, scope, "DEFERRED_ANNOTATION", "ANNOTATION_INTERPRETATION")
                for value in node.args.defaults + [v for v in node.args.kw_defaults if v is not None]:
                    self._visit(value, scope, "DEFAULT", limit)
                if getattr(node, "returns", None):
                    self._visit(node.returns, scope, "DEFERRED_ANNOTATION", "ANNOTATION_INTERPRETATION")
            for parameter in getattr(node, "type_params", []):
                self._visit(parameter, scope, "DEFERRED_TYPE_PARAMETER", "TYPE_PARAMETER_INTERPRETATION")
            for statement in node.body if isinstance(node.body, list) else [node.body]:
                self._visit(statement, child, "BODY", body_limit)
            return
        if isinstance(node, COMPREHENSIONS):
            # The first iterable is evaluated outside the isolated bindings.
            self._visit(node.generators[0].iter, scope, "FIRST_ITERABLE", limit)
            child = Scope(node, scope, scope.owner, "COMPREHENSION", scope.private_name)
            self.scopes.append(child)
            self.block[node] = child
            for ordinal, generator in enumerate(node.generators):
                if ordinal:
                    self._visit(generator.iter, child, "COMPREHENSION", limit)
                self._visit(generator.target, child, "COMPREHENSION", limit)
                for predicate in generator.ifs:
                    self._visit(predicate, child, "COMPREHENSION", limit)
            for value in ([node.key, node.value] if isinstance(node, ast.DictComp) else [node.elt]):
                self._visit(value, child, "COMPREHENSION", limit)
            return
        if isinstance(node, ast.NamedExpr) and scope.kind == "COMPREHENSION":
            outer = scope
            while outer.kind == "COMPREHENSION":
                outer = outer.parent
            self._visit(node.target, outer, role, limit)
            self._visit(node.value, scope, role, limit)
            return
        if isinstance(node, ast.AnnAssign):
            self._visit(node.target, scope, role, limit)
            self._visit(node.annotation, scope, "DEFERRED_ANNOTATION", "ANNOTATION_INTERPRETATION")
            if node.value:
                self._visit(node.value, scope, role, limit)
            return
        if isinstance(node, ast.TypeAlias):
            limit = "TYPE_ALIAS_INTERPRETATION"
            self.limits[node] = limit
            role = "DEFERRED_TYPE_ALIAS"
        for child in ast.iter_child_nodes(node):
            self._visit(child, scope, role, limit)

    def route(self, scope, name):
        # Public entry points accept written names. Already-effective keys are
        # idempotent, so callers may also pass keys from the binding inventory.
        name = effective_name(scope, name)
        if name in scope.globals:
            return self.root
        if name in scope.nonlocals:
            parent = scope.parent
            while parent:
                if parent.kind == "FUNCTION" and name in parent.locals:
                    return parent
                parent = parent.parent
            scope.unknown.add("NONLOCAL_BINDING_UNAVAILABLE")
        return scope

    def binding_scope(self, scope, name):
        name = effective_name(scope, name)
        scope = self.route(scope, name)
        start = scope
        while scope:
            if name in scope.locals or name in scope.slots:
                return scope
            parent = scope.parent
            # Classes do not enclose methods, nested classes or comprehensions.
            if scope.kind in {"FUNCTION", "CLASS", "COMPREHENSION"}:
                while parent and parent.kind == "CLASS":
                    parent = parent.parent
            scope = parent
        return self.root if start.kind == "MODULE" else None


def census_owners(source):
    """Independent AST/component walk, without mapper scopes or emitted facts.

    Return public evaluation owner/role for every component. This is an owner
    census, not a second name resolver. CPython AST and byte spans remain shared.
    """
    result = {}
    module = declaration_id(source, source.tree)

    def walk(node, owner, role):
        result[node] = (owner, role)
        if isinstance(node, DEFINITIONS):
            own = declaration_id(source, node)
            for decorator in getattr(node, "decorator_list", []):
                walk(decorator, owner, "DECORATOR")
            if isinstance(node, ast.ClassDef):
                for base in node.bases:
                    walk(base, owner, "BASE")
                for keyword in node.keywords:
                    walk(keyword, owner, "CLASS_KEYWORD")
            else:
                for parameter, _ in parameters(node):
                    result[parameter] = (own, "PARAMETER")
                    if parameter.annotation:
                        walk(parameter.annotation, owner, "DEFERRED_ANNOTATION")
                for default in node.args.defaults + [v for v in node.args.kw_defaults if v is not None]:
                    walk(default, owner, "DEFAULT")
                if getattr(node, "returns", None):
                    walk(node.returns, owner, "DEFERRED_ANNOTATION")
            for parameter in getattr(node, "type_params", []):
                walk(parameter, owner, "DEFERRED_TYPE_PARAMETER")
            for item in node.body if isinstance(node.body, list) else [node.body]:
                walk(item, own, "BODY")
        elif isinstance(node, COMPREHENSIONS):
            for i, generator in enumerate(node.generators):
                walk(generator.iter, owner, "COMPREHENSION" if i else "FIRST_ITERABLE")
                walk(generator.target, owner, "COMPREHENSION")
                for predicate in generator.ifs:
                    walk(predicate, owner, "COMPREHENSION")
            for item in ([node.key, node.value] if isinstance(node, ast.DictComp) else [node.elt]):
                walk(item, owner, "COMPREHENSION")
        elif isinstance(node, ast.AnnAssign):
            walk(node.target, owner, role)
            walk(node.annotation, owner, "DEFERRED_ANNOTATION")
            if node.value:
                walk(node.value, owner, role)
        elif isinstance(node, ast.TypeAlias):
            for child in ast.iter_child_nodes(node):
                walk(child, owner, "DEFERRED_TYPE_ALIAS")
        else:
            for child in ast.iter_child_nodes(node):
                walk(child, owner, role)
    walk(source.tree, module, "BODY")
    return result
