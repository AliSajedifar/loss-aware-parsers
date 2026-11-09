"""Complete-subtree selection before semantics; original AST/bytes are retained.

The selected AST is a structural view, never compiled, unparsed or serialized as
source. Only ancestors whose child lists change are copied. Excluded values are
not resolved: their minimal syntactic binding footprint supplies uncertainty.
"""
import ast
import copy
from dataclasses import dataclass

from . import common as c

DEFINITIONS = (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)


def subtree_span(source, node):
    extent = source.span(node)
    if isinstance(node, DEFINITIONS) and node.decorator_list:
        first = source.span(node.decorator_list[0])[0]
        starts, tokens = source._token_index
        anchors = [start for token, start, end in tokens if token.string == '@' and start < first]
        c.check(bool(anchors), 'source view decorator anchor unavailable')
        extent[0] = anchors[-1]
    return extent


@dataclass(frozen=True)
class Footprint:
    names: tuple
    globals: tuple
    nonlocals: tuple
    mutated: tuple
    opaque: bool


@dataclass(frozen=True)
class Anchor:
    lineno: int
    col_offset: int
    end_lineno: int
    end_col_offset: int


def footprint(root):
    """Only binding syntax and possible effects, never excluded RHS targets.

    A function's deferred interior is not an effect on its enclosing block.
    Decorators/defaults and a class's immediate execution remain opaque.
    """
    names, global_names, nonlocal_names, mutated = set(), set(), set(), set()
    opaque = False

    def visit(node):
        nonlocal opaque
        if isinstance(node, DEFINITIONS):
            names.add(node.name)
            immediate = list(node.decorator_list)
            if isinstance(node, ast.ClassDef):
                immediate += list(node.bases) + [k.value for k in node.keywords]
                # Class-local names do not bind the outer scope. Its execution
                # can have opaque effects; never expose its body as evidence.
                for stmt in node.body:
                    inner = footprint(stmt)
                    opaque |= inner.opaque or bool(inner.mutated or inner.globals or inner.nonlocals)
            else:
                immediate += node.args.defaults + [v for v in node.args.kw_defaults if v is not None]
            for expr in immediate:
                visit(expr)
            return
        if isinstance(node, ast.Lambda):
            for expr in node.args.defaults + [v for v in node.args.kw_defaults if v is not None]:
                visit(expr)
            return
        if isinstance(node, ast.Global):
            global_names.update(node.names)
        elif isinstance(node, ast.Nonlocal):
            nonlocal_names.update(node.names)
        elif isinstance(node, ast.Name) and isinstance(node.ctx, (ast.Store, ast.Del)):
            names.add(node.id)
        elif isinstance(node, (ast.Import, ast.ImportFrom)):
            for alias in node.names:
                if alias.name == '*':
                    opaque = True
                else:
                    names.add(alias.asname or (alias.name.split('.')[0] if isinstance(node, ast.Import) else alias.name))
        elif isinstance(node, ast.ExceptHandler) and node.name:
            names.add(node.name)
        elif isinstance(node, (ast.MatchAs, ast.MatchStar)) and node.name:
            names.add(node.name)
        elif isinstance(node, ast.MatchMapping) and node.rest:
            names.add(node.rest)
        elif isinstance(node, (ast.Attribute, ast.Subscript)) and isinstance(node.ctx, (ast.Store, ast.Del)):
            base = node
            while isinstance(base, (ast.Attribute, ast.Subscript)):
                base = base.value
            if isinstance(base, ast.Name):
                mutated.add(base.id)
            else:
                opaque = True
        elif isinstance(node, ast.Call):
            opaque = True
            # These names are possible exposure/mutation footprints only. No
            # argument value, call target or result is interpreted or emitted.
            for expr in [node.func, *node.args, *(k.value for k in node.keywords)]:
                mutated.update(n.id for n in ast.walk(expr) if isinstance(n, ast.Name))
        for child in ast.iter_child_nodes(node):
            visit(child)
    visit(root)
    return Footprint(tuple(sorted(names)), tuple(sorted(global_names)), tuple(sorted(nonlocal_names)),
                     tuple(sorted(mutated)), opaque)


def select_tree(original, excluded):
    """Copy changed ancestors only; no inserted syntax and no original mutation."""
    translated, effects = {}, []

    def select(node, owner):
        if node in excluded:
            effects.append((owner, Anchor(node.lineno, node.col_offset, node.end_lineno, node.end_col_offset), footprint(node)))
            return None
        changes = {}
        inner = node if isinstance(node, (ast.Module, *DEFINITIONS)) else owner
        for field, value in ast.iter_fields(node):
            if isinstance(value, list):
                selected = []
                for item in value:
                    replacement = select(item, inner) if isinstance(item, ast.AST) else item
                    if isinstance(item, ast.AST) and replacement is None:
                        continue
                    selected.append(replacement)
                if len(value) != len(selected) or any(a is not b for a, b in zip(value, selected)):
                    changes[field] = selected
            elif isinstance(value, ast.AST):
                selected = select(value, inner)
                c.check(selected is not None, 'source view requires a statement-list subtree')
                if selected is not value:
                    changes[field] = selected
        result = copy.copy(node) if changes else node
        for field, value in changes.items():
            setattr(result, field, value)
        translated[node] = result
        return result

    selected = select(original, original)
    return selected, tuple((translated[owner], anchor, effect) for owner, anchor, effect in effects)


def apply(sources, view):
    """Validate all files before constructing any semantic scope or resolver."""
    frozen = c.canonical(c.source_view(view))
    policy = c.strict_json(frozen)
    c.source_view_ranges(policy, [s.record for s in sources], {s.record['id']: s.raw for s in sources})
    by_path = {s.record['path']: s for s in sources}
    for source in sources:
        source.original_tree = source.tree
    for row in policy['files']:
        source = by_path[row['path']]
        matches = {}
        for node in ast.walk(source.original_tree):
            if isinstance(node, ast.stmt):
                key = (*subtree_span(source, node), 'DEFINITION' if isinstance(node, DEFINITIONS) else 'STATEMENT')
                matches.setdefault(key, []).append(node)
        cuts = []
        for exclusion in row['exclusions']:
            found = matches.get((*exclusion['span'], exclusion['kind']), [])
            c.check(len(found) == 1, 'source view is not one complete supported subtree (including decorators)')
            cuts.append(found[0])
        source.excluded_nodes = frozenset(cuts)
    for source in sources:
        if source.tree is not None and source.excluded_nodes:
            source.tree, source.boundary_effects = select_tree(source.original_tree, source.excluded_nodes)
    return frozen
