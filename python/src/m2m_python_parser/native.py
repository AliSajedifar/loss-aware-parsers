"""Captured-source native scope/import/base core; analyzed code is never run."""
from __future__ import annotations
import ast
import copy
from collections import defaultdict
from dataclasses import dataclass
from . import common as c
from .intake import capture
from .scopes import ScopeIndex, census_owners, parameters, declaration_id, DEFINITIONS, effective_name
from .catalog import API_SYMBOLS, RELATION_APIS, classify_guards
from .relationships import RelationshipIndex, candidates as relationship_candidates


def _answer(refs=(), unknown=False, cause=""):
    refs = sorted({c.canonical(r): r for r in refs}.values(), key=c.canonical)
    if len(refs) == 1 and not unknown:
        return {"status": "RESOLVED_" + refs[0]["locality"], "target": refs[0], "candidates": [],
                "unknown_remainder": False, "completeness": "COMPLETE_WITHIN_CONTEXT", "cause": ""}
    status = "AMBIGUOUS" if len(refs) >= 2 else "RECOVERED_PARTIAL" if refs else "UNRESOLVED"
    return {"status": status, "candidates": refs, "unknown_remainder": unknown,
            "completeness": ("PARTIAL" if refs else "UNKNOWN") if unknown else "COMPLETE_WITHIN_CONTEXT",
            "cause": cause or ("UNKNOWN_EFFECT" if unknown else "NO_TARGET_IN_SELECTED_UNIVERSE")}


@dataclass(frozen=True)
class Value:
    known: frozenset = frozenset()
    causes: frozenset = frozenset()
    apis: frozenset = frozenset()
    api_unknown: bool = False
    api_evidence: frozenset = frozenset()
    purposes: frozenset = frozenset()

    def __or__(self, other):
        return Value(self.known | other.known, self.causes | other.causes,
                     self.apis | other.apis, self.api_unknown or other.api_unknown,
                     self.api_evidence | other.api_evidence, self.purposes | other.purposes)


def unknown(cause):
    return Value(causes=frozenset([cause]), api_unknown=True)


def known(identifier):
    return Value(frozenset([identifier]))


def joined(values):
    result = Value()
    for value in values:
        result = result | value
    return result


def dependent_purposes(left, right):
    """Availability of two required bindings, distinct from alternative union."""
    return frozenset('UNKNOWN' if 'UNKNOWN' in (a, b) else
                     'TYPE_ONLY' if 'TYPE_ONLY' in (a, b) else 'RUNTIME'
                     for a in (left or {'RUNTIME'}) for b in (right or {'RUNTIME'}))


def import_role(node, ordinal):
    return ("IMPORT_ITEM" if isinstance(node, ast.Import) else
            "STAR_ITEM" if node.names[ordinal].name == "*" else "FROM_ITEM") + f":{ordinal}"


def independent_expectations(sources, star_inventory, context, interpretation, *, _owner_maps=None):
    """Input/component obligations before binding resolution or fact emission.

    Star names come from a pre-resolution source namespace inventory, not from
    successful mapper output. This AST walk does not resolve target candidates.
    """
    result = {"inputs": tuple(s.input_expectation for s in sources),
              "provider_context": c.canonical(context), "interpretation": c.canonical(interpretation),
              "sites": [], "site_owners": [], "site_roles": [], "requests": [],
              "declarations": [], "parameters": [], "stars": [], "framework_candidates": [], "callees": []}
    for source in sources:
        if source.tree is None:
            continue
        fid = source.record["id"]
        # Re-select from the original syntax for obligations, independently of
        # mapper records and its selected tree. Alignment/front-end are shared.
        census_source = copy.copy(source)
        if source.excluded_nodes:
            from .source_view import select_tree
            census_source.tree, _ = select_tree(source.original_tree, source.excluded_nodes)
        owners = census_owners(census_source)
        if _owner_maps is not None:
            _owner_maps[fid] = (source, source.tree, owners)
        for call, owner in relationship_candidates(census_source, owners):
            key = (fid, "CALL", *source.span(call), "CALL")
            result["framework_candidates"].append((*key, owner))
            roles = ["MAIN"] + (["THROUGH"] if any(k.arg == "through" for k in call.keywords) else [])
            for role in roles:
                result["requests"].append((*key, "MODEL_RELATION_TARGET", role, ""))
        result["declarations"].append((fid, "MODULE", 0, len(source.raw), ""))

        def site(node, kind, role, owner=None, evaluation=None, evaluation_role=None):
            actual, erole = owners[node]
            key = (fid, kind, *source.span(node), role)
            result["sites"].append(key)
            result["site_owners"].append((*key, owner or actual, evaluation or actual))
            result["site_roles"].append((*key, evaluation_role or erole))
            return key

        for node in ast.walk(census_source.tree):
            if isinstance(node, DEFINITIONS):
                kind = "TYPE" if isinstance(node, ast.ClassDef) else "EXECUTABLE"
                result["declarations"].append((fid, kind, *source.span(node), owners[node][0]))
                if not isinstance(node, ast.ClassDef):
                    for arg, parameter_kind in parameters(node):
                        eid = c.entity_identity(fid, "PARAMETER", source.span(arg))
                        result["declarations"].append((fid, "PARAMETER", *source.span(arg), declaration_id(source, node)))
                        result["parameters"].append((eid, parameter_kind))
                else:
                    for ordinal, base in enumerate(node.bases):
                        key = site(base, "BASE", f"BASE:{ordinal}", declaration_id(source, node), owners[node][0], "BASE")
                        result["requests"].append((*key, "BASE_DECLARATION", "", ""))
            elif isinstance(node, ast.Call):
                key = site(node, "CALL", "CALL")
                result["callees"].append((*key, *source.span(node.func)))
                result["requests"].append((*key, "CALLABLE_DECLARATION", "", ""))
            elif isinstance(node, (ast.Import, ast.ImportFrom)):
                for ordinal, alias in enumerate(node.names):
                    owners[alias] = owners[node]
                    key = site(alias, "IMPORT", import_role(node, ordinal))
                    result["requests"].append((*key, "IMPORT_TARGET", "MODULE_SELECTION", ""))
                    if isinstance(node, ast.ImportFrom):
                        if alias.name == "*":
                            names, complete = star_inventory[(fid, *source.span(alias))]
                            result["stars"].append((*key, tuple(names), complete))
                        else:
                            names = [alias.name]
                        for name in names:
                            result["requests"].append((*key, "IMPORT_TARGET", "EXPORT_LOOKUP", name))
    return result


class NativeIndex:
    """One finite binding/module/export index shared by imports, calls and bases."""

    def __init__(self, repository, sources, context, capacity=None):
        self.capacity = c.capacity_config(capacity)
        self.repository, self.sources, self.context = repository, sources, context
        self.indices = {s.record["id"]: ScopeIndex(s) for s in sources if s.tree is not None}
        self.by_file = {s.record["id"]: s for s in sources}
        self.entities, self.providers, self.refs = {}, {}, {}
        self.class_scopes, self.receiver_parameters = {}, {}
        self.member_revision = -1
        self.member_building = False
        self.member_orders, self.member_descendants, self.member_memo = {}, {}, {}
        self.imports, self.calls, self.bases = [], [], []
        self.namespace_writes = []
        self.namespace_provider_effects = set()
        self.catalog_namespace_writes = []
        self.values, self.scope_index = {}, {}
        self.slot_nodes = {}
        self.collect_node = None
        self.class_read_depth = 0
        self.class_loop_regions = defaultdict(list)
        self.active_loop_reads = set()
        self.read_memo = {}
        self.read_revision = 0
        self.read_work = 0
        self.read_cache_hits = 0
        self.read_budget = 4096  # Per outer class read, independent of depth.
        self.read_remaining = self.read_budget
        self.catalog_writes = set()
        self.modules = defaultdict(list)
        self.module_prefixes = set()
        self.module_scopes = {}
        self.package_path_effects = set()
        self.children = defaultdict(set)
        self.limits = set()
        self.build_id = c.identity("build", repository=repository, source_mode=sources[0].record["origin"])
        for source in sources:
            f = source.record
            root = c.file_root(f["path"], context)
            self.modules[(root, c.rooted_module_name(f["path"], context))].append(source)
            if source.tree is None:
                self.limits.add(f["path"] + ":" + f["cause"])
                continue
            index = self.indices[f["id"]]
            for scope in index.scopes:
                self.scope_index[scope] = index
                if scope.kind == 'CLASS':
                    self.class_scopes[scope.owner] = scope
            for node, scope in index.at.items():
                if scope.kind == 'CLASS' and isinstance(node, (ast.For, ast.AsyncFor, ast.While)):
                    # Only the suite and while condition are re-entered. A for
                    # iterable and the loop's else suite do not share its back edge.
                    regions = [source.span(statement) for statement in node.body]
                    if isinstance(node, ast.While):
                        regions.append(source.span(node.test))
                    self.class_loop_regions[scope].append(regions)
            module = self.entity(source, None, "MODULE", c.rooted_module_name(f["path"], context))
            self.module_scopes[module["id"]] = index.root
            for node in ast.walk(source.tree):
                if isinstance(node, DEFINITIONS):
                    kind = "TYPE" if isinstance(node, ast.ClassDef) else "EXECUTABLE"
                    native = "CLASS" if kind == "TYPE" else "LAMBDA" if isinstance(node, ast.Lambda) else "ASYNC_FUNCTION" if isinstance(node, ast.AsyncFunctionDef) else "FUNCTION"
                    self.entity(source, node, kind, getattr(node, "name", ""), index.at[node].owner, native)
                    if kind == "EXECUTABLE":
                        for arg, pkind in parameters(node):
                            self.entity(source, arg, "PARAMETER", arg.arg, declaration_id(source, node), "PARAMETER", pkind)
            for node, cause in index.limits.items():
                if hasattr(node, "lineno"):
                    self.limits.add(f'{f["path"]}:{source.span(node)[0]}:{cause}')
        for record in context["unavailable"]:
            c.check((record["root"], record["module"]) not in self.modules,
                    "provider cannot have captured bytes and unavailable-capture declaration")
        self.unavailable = {(r["root"], r["module"]): r["cause"] for r in context["unavailable"]}
        for root, name in set(self.modules) | set(self.unavailable):
            parts = name.split(".")
            self.module_prefixes.update((root, ".".join(parts[:i])) for i in range(1, len(parts)))
        self.catalog_provider_names = {module for _, module in set(self.modules) | set(self.unavailable)}
        # The selected namespace policy treats explicit external module imports
        # and catalog namespace prefixes as ordinary, separate structural paths.
        # It does not infer arbitrary attribute objects or their hidden aliases.
        self.catalog_namespaces = {".".join(api.split(".")[:i]) for api in API_SYMBOLS
                                   for i in range(1, len(api.split(".")))}
        for source in sources:
            if source.tree is None:
                continue
            for node in ast.walk(source.tree):
                modules = ([a.name for a in node.names] if isinstance(node, ast.Import) else
                           [node.module] if isinstance(node, ast.ImportFrom) and not node.level and node.module else [])
                for module in modules:
                    if module.split(".")[0] not in {"django", "typing"}:
                        continue
                    for i in range(1, len(module.split(".")) + 1):
                        path = ".".join(module.split(".")[:i])
                        if path in API_SYMBOLS:
                            break
                        self.catalog_namespaces.add(path)
        for source in sources:
            if source.tree is not None:
                self.collect(source)
        # Expand stars before proving any builtin decorator identity.
        for scope, name in self.namespace_writes:
            self.mark_imported_namespace(scope, name)
        self.export_names, self.export_unknown, self.star_inventory = self.export_inventory()
        for item in self.imports:
            if item['alias'].name == '*':
                names, complete = self.star_inventory[self.star_key(item)]
                for name in names:
                    self.add(item['scope'], name, ('import', item, name), item['node'])
                if not complete:
                    item['scope'].unknown.add('UNKNOWN_STAR_EXPORTS')
                    self.limits.add(item['source'].record['path'] + ':UNKNOWN_STAR_EXPORTS')
        # A lexical receiver is evidence from a method binding, never its name.
        # It remains open: inherited invocation, unbound calls and replacement
        # cannot be settled by the declaring class or the captured subclass set.
        for scope in self.scope_index:
            node = scope.node
            if not (scope.kind == 'FUNCTION' and scope.parent.kind == 'CLASS'
                    and isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef))):
                continue
            decorators = node.decorator_list
            mode = 'LEXICAL_INSTANCE'
            if decorators:
                if len(decorators) != 1 or not self.unshadowed_builtin(decorators[0], 'classmethod', scope.parent):
                    continue
                mode = 'LEXICAL_CLASS'
            positional = node.args.posonlyargs + node.args.args
            if positional:
                source = self.scope_index[scope].source
                parameter = c.entity_identity(source.record['id'], 'PARAMETER', source.span(positional[0]))
                self.receiver_parameters[parameter] = (scope.parent.owner, mode)
    def entity(self, source, node, kind, name, owner=None, native_kind=None, parameter_kind=None):
        span = [0, len(source.raw)] if node is None else source.span(node)
        eid = c.entity_identity(source.record["id"], kind, span)
        e = {"id": eid, "file_id": source.record["id"], "kind": kind,
             "native_kind": native_kind or kind, "name": name, "span": span, "availability": "AVAILABLE"}
        if owner:
            e["owner_id"] = owner
        if node is not None and not isinstance(node, ast.Lambda):
            e["name_span"] = source.parameter_name(node) if isinstance(node, ast.arg) else source.declaration_name(node)
        if parameter_kind:
            e["parameter_kind"] = parameter_kind
        if node is not None and getattr(node, "type_params", []):
            e["availability"] = "PRESENT_UNAVAILABLE"
        c.check(eid not in self.entities, "duplicate/conflicting native identity")
        self.entities[eid], self.refs[eid] = e, c.target(eid)
        return e

    def add(self, scope, name, slot, node=None):
        name = effective_name(scope, name)
        scope = self.scope_index[scope].route(scope, name)
        scope.slots.setdefault(name, []).append(slot)
        self.slot_nodes[id(slot)] = (self.scope_index[scope], node or self.collect_node)
        self.values.setdefault((scope, name), Value())

    def collect(self, source):
        index = self.indices[source.record["id"]]
        handled = set()
        for owner, anchor, effect in source.boundary_effects:
            scope = index.block[owner]
            for name in effect.names:
                routed = index.route(scope, name)
                routed.policy_names.add(effective_name(scope, name))
                self.add(scope, name, ('seed', unknown('CONTENT_BOUNDARY_BINDING')), anchor)
            for name in effect.mutated:
                routed = index.binding_scope(scope, name) or scope
                routed.policy_names.add(effective_name(scope, name))
                self.add(routed, effective_name(scope, name), ('seed', unknown('CONTENT_BOUNDARY_MUTATION')), anchor)
                self.namespace_writes.append((scope, name))
                # Only an admitted import can supply a catalog/module candidate.
                self.catalog_namespace_writes.append((scope, name, None, None))
            if effect.opaque:
                scope.unknown.add('CONTENT_BOUNDARY_OPAQUE_EFFECT')
            self.limits.add(source.record['path'] + ':CONTENT_BOUNDARY_EXCLUSION')

        def bind(target, expr, scope, anchor):
            if isinstance(target, ast.Name):
                handled.add(target)
                actual = index.at.get(target, scope)
                if isinstance(expr, ast.Constant) and actual is index.root:
                    span = source.span(anchor)
                    p = {"input_id": self.build_id, "file_id": source.record["id"],
                         "module_id": index.root.owner, "name": target.id, "kind": "DATA", "locality": "LOCAL",
                         "availability": "AVAILABLE", "span": span, "name_span": source.span(target)}
                    p["id"] = c.identity("provider", input_id=self.build_id, file_id=p["file_id"], name=p["name"], kind="DATA", span=span)
                    self.providers[p["id"]], self.refs[p["id"]] = p, c.target(p["id"], "PROVIDER_SYMBOL")
                    self.add(actual, target.id, ("seed", known(p["id"])))
                else:
                    self.add(actual, target.id, ("expr", expr, scope))
            elif isinstance(target, (ast.Tuple, ast.List)):
                matching = isinstance(expr, (ast.Tuple, ast.List)) and len(expr.elts) == len(target.elts)
                for i, item in enumerate(target.elts):
                    bind(item, expr.elts[i] if matching else None, scope, anchor)
            elif isinstance(target, ast.Starred):
                bind(target.value, None, scope, anchor)
            else:
                base = target
                while isinstance(base, (ast.Attribute, ast.Subscript)):
                    base = base.value
                if isinstance(base, ast.Name):
                    # Attribute stores do not make the receiver a Python local.
                    target_scope = index.binding_scope(scope, base.id) or scope
                    # Native mutation remains unknown. Catalog confidence is
                    # separately affected at the strongest evidenced path.
                    self.add(target_scope, effective_name(scope, base.id), ("seed", Value(causes=frozenset(["OPAQUE_NAMESPACE_WRITE"]))))
                    self.namespace_writes.append((scope, base.id))
                    self.catalog_namespace_writes.append((scope, base.id, target, expr))

        for node in ast.walk(source.tree):
            if node not in index.at:
                continue
            self.collect_node = node
            scope = index.at[node]
            if isinstance(node, DEFINITIONS):
                value = known(declaration_id(source, node))
                if getattr(node, "decorator_list", []):
                    value = value | unknown("OPAQUE_DECORATOR")
                if isinstance(node, ast.ClassDef) and node.keywords:
                    value = value | unknown("OPAQUE_METACLASS")
                if getattr(node, "type_params", []):
                    value = value | unknown("TYPE_PARAMETER_INTERPRETATION")
                if not isinstance(node, ast.Lambda):
                    self.add(scope, node.name, ("seed", value))
                if not isinstance(node, ast.ClassDef):
                    for arg, _ in parameters(node):
                        self.add(index.block[node], arg.arg, ("seed", known(c.entity_identity(source.record["id"], "PARAMETER", source.span(arg)))))
                else:
                    for ordinal, base in enumerate(node.bases):
                        self.bases.append((source, node, base, ordinal))
            elif isinstance(node, (ast.Assign, ast.AnnAssign, ast.NamedExpr)):
                for target in node.targets if isinstance(node, ast.Assign) else [node.target]:
                    bind(target, node.value, scope, node)
            elif isinstance(node, (ast.AugAssign, ast.Delete)):
                for target in node.targets if isinstance(node, ast.Delete) else [node.target]:
                    bind(target, None, scope, node)
            elif isinstance(node, (ast.Import, ast.ImportFrom)):
                for ordinal, alias in enumerate(node.names):
                    item = {"source": source, "node": node, "alias": alias, "ordinal": ordinal, "scope": scope}
                    item["provider"] = effective_name(scope, alias.name) if isinstance(node, ast.Import) else self.provider_name(source, node)
                    self.imports.append(item)
                    if alias.name != "*":
                        name = alias.asname or (alias.name.split(".")[0] if isinstance(node, ast.Import) else alias.name)
                        self.add(scope, name, ("import", item, effective_name(scope, alias.name)))
                    if isinstance(node, ast.Import) and "." in alias.name:
                        parts = alias.name.split(".")
                        for i in range(1, len(parts)):
                            self.children[".".join(parts[:i])].add(parts[i])
            elif isinstance(node, ast.Call):
                self.calls.append((source, node))
                if isinstance(node.func, ast.Name) and node.func.id == "exec":
                    scope.unknown.add("DYNAMIC_EXEC_NAMESPACE")
                    self.limits.add(source.record["path"] + f":{source.span(node)[0]}:DYNAMIC_EXEC_NAMESPACE")
            elif isinstance(node, ast.ExceptHandler) and node.name:
                self.add(scope, node.name, ("seed", unknown("EXCEPTION_BINDING_AND_DELETE")))
            elif isinstance(node, (ast.MatchAs, ast.MatchStar)) and node.name:
                self.add(scope, node.name, ("seed", unknown("PATTERN_BINDING")))
            elif isinstance(node, ast.MatchMapping) and node.rest:
                self.add(scope, node.rest, ("seed", unknown("PATTERN_BINDING")))
        for node, scope in index.at.items():
            self.collect_node = node
            if isinstance(node, ast.Name) and isinstance(node.ctx, (ast.Store, ast.Del)) and node not in handled:
                self.add(scope, node.id, ("seed", unknown("OPAQUE_LOCAL_WRITE")))
        if "__getattr__" in index.root.slots:
            index.root.unknown.add("DYNAMIC_MODULE_EXPORTS")
        self.dynamic_namespace_effects(index)
        # Module search metadata is an implicit module binding. Access/escape
        # may mutate it without a store (including __path__.insert and aliases).
        # Attribute/container execution is not inferred; keep descendants
        # uncertain. Explicit lexical parameters/locals with the same spelling
        # do not identify module search metadata.
        for node, scope in index.at.items():
            if isinstance(node, ast.Name) and node.id in {'__path__', '__spec__', '__loader__'}:
                binding = index.binding_scope(scope, node.id)
                if binding is None or binding is index.root:
                    self.package_path_effects.add(index.root.owner)

    def dynamic_namespace_effects(self, index):
        """Only evidenced builtin/current-module writes; no source execution."""
        def builtin(expr, name, scope):
            if not isinstance(expr, ast.Name) or expr.id != name:
                return False
            binding = index.binding_scope(scope, name)
            return binding is None or (binding is index.root and name not in binding.slots)

        def current_module(expr, scope):
            if not (isinstance(expr, ast.Subscript) and isinstance(expr.value, ast.Attribute)
                    and expr.value.attr == "modules" and isinstance(expr.value.value, ast.Name)
                    and builtin(expr.slice, "__name__", scope)):
                return False
            binding = index.binding_scope(scope, expr.value.value.id)
            slots = binding.slots.get(effective_name(scope, expr.value.value.id), []) if binding else []
            # The ordinary attribute-store collector itself adds this effect.
            # It is not a rebinding of the sys alias; actual writes still block.
            slots = [slot for slot in slots if not (slot[0] == 'seed' and
                     slot[1] == Value(causes=frozenset(['OPAQUE_NAMESPACE_WRITE'])))]
            return bool(slots) and all(slot[0] == "import" and isinstance(slot[1]["node"], ast.Import)
                and slot[1]["alias"].name == "sys" and not any(
                    (root, "sys") in self.modules or (root, "sys") in self.unavailable
                    for root in self.context["roots"]) for slot in slots)

        for node, scope in index.at.items():
            writes_globals = (isinstance(node, ast.Subscript) and isinstance(node.ctx, (ast.Store, ast.Del))
                and isinstance(node.value, ast.Call) and not node.value.args and not node.value.keywords
                and builtin(node.value.func, "globals", scope))
            writes_module = (isinstance(node, ast.Call) and builtin(node.func, "setattr", scope)
                and len(node.args) == 3 and not node.keywords and current_module(node.args[0], scope))
            writes_locals = (scope is index.root and isinstance(node, ast.Subscript)
                and isinstance(node.ctx, (ast.Store, ast.Del)) and isinstance(node.slice, ast.Constant)
                and isinstance(node.slice.value, str) and isinstance(node.value, ast.Call)
                and not node.value.args and not node.value.keywords and builtin(node.value.func, 'locals', scope))
            writes_attribute = (isinstance(node, ast.Attribute) and isinstance(node.ctx, (ast.Store, ast.Del))
                                and current_module(node.value, scope))
            if writes_globals or writes_module or writes_locals or writes_attribute:
                index.root.unknown.add("DYNAMIC_MODULE_NAMESPACE_WRITE")
                self.limits.add(index.source.record["path"] + ":DYNAMIC_MODULE_NAMESPACE_WRITE")
            if (isinstance(node, ast.Call) and builtin(node.func, 'setattr', scope)
                    and len(node.args) == 3 and not node.keywords and isinstance(node.args[0], ast.Name)
                    and isinstance(node.args[1], ast.Constant) and isinstance(node.args[1].value, str)):
                self.mark_imported_namespace(scope, node.args[0].id)

    def mark_imported_namespace(self, scope, name):
        index = self.scope_index[scope]
        name = effective_name(scope, name)
        binding = index.binding_scope(scope, name)
        slots = binding.slots.get(name, []) if binding else []
        slots = [s for s in slots if not (s[0] == 'seed' and
                 s[1] == Value(causes=frozenset(['OPAQUE_NAMESPACE_WRITE'])))]
        # Direct imported module aliases only. Other receivers/aliases are not
        # promoted to module namespace evidence by the new reflection forms.
        if slots and all(s[0] == 'import' and isinstance(s[1]['node'], ast.Import) for s in slots):
            for slot in slots:
                item = slot[1]
                path = item['provider'] if item['alias'].asname else item['provider'].split('.')[0]
                for mid in self.module(path).known:
                    if mid in self.module_scopes:
                        self.module_scopes[mid].unknown.add('OPAQUE_NAMESPACE_WRITE')
                    else:
                        self.namespace_provider_effects.add(mid)
                    self.limits.add(index.source.record['path'] + ':OPAQUE_NAMESPACE_WRITE')

    def provider_name(self, source, node):
        scope = self.indices[source.record['id']].at[node]
        module_name = effective_name(scope, node.module or '')
        if not node.level:
            return module_name
        module = c.rooted_module_name(source.record["path"], self.context)
        package = module if source.record["path"].endswith(("/__init__.py", "/__init__.pyi")) else module.rpartition(".")[0]
        parts = package.split(".") if package else []
        if node.level > len(parts):
            return ""
        return ".".join(parts[:len(parts) - node.level + 1] + ([module_name] if module_name else []))

    def namespace_value(self, name):
        portions = c.namespace_portions(name, [s.record for s in self.sources], self.context, self.build_id)
        c.check(bool(portions), 'namespace source/input portions absent')
        pid = c.identity('provider', input_id=self.build_id, name=name, kind='NAMESPACE', portions=portions)
        self.providers[pid] = {'id': pid, 'name': name, 'kind': 'NAMESPACE', 'locality': 'LOCAL',
            'availability': 'AVAILABLE', 'input_id': self.build_id, 'portions': portions}
        self.refs[pid] = c.target(pid, 'PROVIDER_SYMBOL')
        return known(pid)

    def module(self, name):
        roots, inherited = list(self.context["roots"]), Value()
        parts = name.split(".")
        for position in range(1, len(parts) + 1):
            prefix = ".".join(parts[:position])
            selected, namespaces = [], []
            for root in roots:
                rows = self.modules.get((root, prefix), [])
                missing = self.unavailable.get((root, prefix))
                if rows or missing:
                    selected.append((root, rows, missing))
                    if self.context["precedence"] == "ORDERED":
                        break
                elif (root, prefix) in self.module_prefixes:
                    namespaces.append(root)
            if not selected:
                if namespaces and position < len(parts):
                    if any(pid in self.namespace_provider_effects and p['kind'] == 'NAMESPACE' and p['name'] == prefix
                           for pid, p in self.providers.items()):
                        inherited = inherited | unknown('DYNAMIC_PACKAGE_PATH')
                    roots = namespaces
                    continue
                if namespaces:
                    return inherited | self.namespace_value(name)
                return inherited | unknown("MISSING_PROVIDER")
            values, next_roots = [], []
            for root, rows, missing in selected:
                if missing:
                    values.append(unknown("PRESENT_UNAVAILABLE_PROVIDER:" + missing))
                for source in rows:
                    if source.tree is None:
                        values.append(unknown("PRESENT_UNAVAILABLE_PROVIDER:" + source.record["cause"]))
                    elif position == len(parts):
                        values.append(known(declaration_id(source, source.tree)))
                    elif source.record["path"].endswith(("/__init__.py", "/__init__.pyi")):
                        next_roots.append(root)
                        parent = self.indices[source.record["id"]].root
                        if ("__path__" in parent.slots or parent.owner in self.package_path_effects
                                or parent.unknown & {'DYNAMIC_EXEC_NAMESPACE', 'DYNAMIC_MODULE_NAMESPACE_WRITE'}):
                            inherited = inherited | unknown("DYNAMIC_PACKAGE_PATH")
                    else:
                        values.append(unknown("NONPACKAGE_PARENT:" + prefix))
            if position == len(parts):
                if namespaces and self.context['precedence'] == 'UNKNOWN' and not any(rows for _, rows, _ in selected):
                    values.append(self.namespace_value(name))
                return inherited | joined(values)
            inherited = inherited | joined(values)
            if len(selected) > 1 or any(len(rows) > 1 for _, rows, _ in selected):
                inherited = inherited | unknown("AMBIGUOUS_PARENT:" + prefix)
            # Any evidenced regular parent masks namespace portions, even if
            # root order is unknown. Only unavailable-only parent choices keep
            # speculative portions, already carrying an unknown remainder.
            if self.context["precedence"] != "ORDERED" and not any(rows for _, rows, _ in selected):
                next_roots.extend(namespaces)
            roots = list(dict.fromkeys(next_roots))
            if not roots:
                return inherited | unknown("BLOCKED_PARENT:" + prefix)
        return unknown("MISSING_PROVIDER")

    @staticmethod
    def star_key(item):
        return (item["source"].record["id"], *item["source"].span(item["alias"]))

    def literal_exports(self, source):
        index = self.indices[source.record["id"]]
        assignments = defaultdict(list)
        safe_all_writes = set()
        mutated = False
        for node in ast.walk(source.tree):
            if index.at.get(node) is not index.root:
                continue
            if isinstance(node, ast.Assign):
                for target in node.targets:
                    if isinstance(target, ast.Name):
                        assignments[target.id].append(node.value)
                        if target.id == "__all__":
                            safe_all_writes.add(target)
            elif isinstance(node, ast.AnnAssign) and isinstance(node.target, ast.Name) and node.value:
                assignments[node.target.id].append(node.value)
                if node.target.id == "__all__":
                    safe_all_writes.add(node.target)
            elif isinstance(node, ast.AugAssign) and isinstance(node.target, ast.Name) and node.target.id == "__all__":
                if isinstance(node.op, ast.Add) and "__all__" in assignments:
                    assignments["__all__"].append(node.value)
                    safe_all_writes.add(node.target)
                else:
                    mutated = True
            elif isinstance(node, ast.Call) and isinstance(node.func, ast.Attribute) and isinstance(node.func.value, ast.Name) and node.func.value.id == "__all__":
                mutated = True
            elif isinstance(node, ast.Delete) and any(isinstance(t, ast.Name) and t.id == "__all__" for t in node.targets):
                mutated = True

        # Simple list aliases can expose __all__ to direct namespace mutation.
        # This is a bounded export rule, not a general object/points-to model.
        all_aliases = {"__all__"}
        for _ in range(len(assignments) + 1):
            added = {name for name, values in assignments.items()
                     if any(isinstance(v, ast.Name) and v.id in all_aliases for v in values)}
            added.update(v.id for name in all_aliases for v in assignments.get(name, [])
                         if isinstance(v, ast.Name))
            if added <= all_aliases:
                break
            all_aliases.update(added)
        for scope, name in self.namespace_writes:
            if self.scope_index[scope] is index and name in all_aliases and index.binding_scope(scope, name) is index.root:
                mutated = True
        for node, scope in index.at.items():
            if isinstance(node, ast.Name) and node.id == "__all__" and isinstance(node.ctx, (ast.Store, ast.Del)):
                if index.route(scope, node.id) is index.root and node not in safe_all_writes:
                    mutated = True
            if isinstance(node, ast.Call) and isinstance(node.func, ast.Attribute) and isinstance(node.func.value, ast.Name):
                receiver = node.func.value.id
                if receiver in all_aliases and index.binding_scope(scope, receiver) is index.root:
                    mutated = True
            if isinstance(node, ast.Call):
                exposed = [*node.args, *(k.value for k in node.keywords)]
                if any(isinstance(n, ast.Name) and n.id in all_aliases
                       and index.binding_scope(scope, n.id) is index.root
                       for expr in exposed for n in ast.walk(expr)):
                    mutated = True
            if isinstance(node, (ast.AugAssign, ast.Delete)):
                targets = node.targets if isinstance(node, ast.Delete) else [node.target]
                if any(isinstance(t, ast.Name) and t.id in all_aliases - {'__all__'}
                       and index.binding_scope(scope, t.id) is index.root for t in targets):
                    mutated = True
        for slot in index.root.slots.get("__all__", []):
            if slot[0] == "import" or (slot[0] == "seed" and (slot[1].causes or
                    any(eid in self.entities for eid in slot[1].known))):
                mutated = True

        def evaluate(expr, seen):
            if isinstance(expr, (ast.List, ast.Tuple)) and all(isinstance(e, ast.Constant) and isinstance(e.value, str) and e.value.isidentifier() for e in expr.elts):
                return {e.value for e in expr.elts}, False
            if isinstance(expr, ast.BinOp) and isinstance(expr.op, ast.Add):
                left, lu = evaluate(expr.left, seen)
                right, ru = evaluate(expr.right, seen)
                return left | right, lu or ru
            if isinstance(expr, ast.Name) and expr.id in assignments and expr.id not in seen:
                values = [evaluate(v, seen | {expr.id}) for v in assignments[expr.id]]
                return set().union(*(v[0] for v in values)), any(v[1] for v in values)
            return set(), True
        if "__all__" in assignments:
            values = [evaluate(v, {"__all__"}) for v in assignments["__all__"]]
            incomplete = mutated or bool(index.root.unknown) or any(v[1] for v in values)
            names = set().union(*(v[0] for v in values))
            if incomplete:
                names.update(name for name in index.root.slots if not name.startswith("_"))
            return names, incomplete, True
        if "__all__" in index.root.slots:
            return {name for name in index.root.slots if not name.startswith("_")}, True, True
        return {name for name in index.root.slots if not name.startswith("_")}, mutated or bool(index.root.unknown), False

    def export_inventory(self):
        names, unknowns, explicit = {}, {}, {}
        for mid, scope in self.module_scopes.items():
            names[mid], unknowns[mid], explicit[mid] = self.literal_exports(self.scope_index[scope].source)
        stars = [item for item in self.imports if item["alias"].name == "*"]
        def known_names(mid):
            # Authored imports supply useful names, never a directory-as-__all__
            # guarantee. Namespace export completeness remains unknown.
            return names.get(mid, set(self.children[self.providers[mid]['name']]) if mid in self.providers else set())
        for _ in range(self.capacity.solver_iterations):
            changed = False
            for item in stars:
                provider = self.module(item["provider"])
                ns = set().union(*(known_names(mid) for mid in provider.known)) if provider.known else set()
                u = bool(provider.causes) or any(unknowns.get(mid, True) for mid in provider.known)
                scope = item["scope"]
                if scope.kind == "MODULE":
                    before = (len(names[scope.owner]), unknowns[scope.owner])
                    if not explicit[scope.owner] or unknowns[scope.owner]:
                        names[scope.owner].update(name for name in ns if not name.startswith("_"))
                    unknowns[scope.owner] |= u
                    changed |= before != (len(names[scope.owner]), unknowns[scope.owner])
            if not changed:
                break
        else:
            unknowns = {mid: True for mid in names}
            self.limits.add("EXPORT_INVENTORY_WORK_BOUND")
        if sum(map(len, names.values())) > self.capacity.export_names:
            # Retain a deterministic finite prefix and report an incomplete
            # export inventory; a work bound must not manufacture completeness.
            remaining = self.capacity.export_names
            for mid in sorted(names):
                kept = sorted(names[mid])[:remaining]
                remaining -= len(kept)
                names[mid] = set(kept)
                unknowns[mid] = True
            self.limits.add("EXPORT_NAME_WORK_BOUND")
        inventory = {}
        for item in stars:
            provider = self.module(item["provider"])
            ns = set().union(*(known_names(mid) for mid in provider.known)) if provider.known else set()
            inventory[self.star_key(item)] = (sorted(ns), not provider.causes and not any(unknowns.get(mid, True) for mid in provider.known))
        return names, unknowns, inventory

    def get_export(self, provider, name, *, importing=None, allow_submodule=False):
        result = Value(causes=provider.causes, api_unknown=provider.api_unknown,
                       api_evidence=provider.api_evidence,
                       purposes=provider.purposes if not provider.known else frozenset())
        routes = set()
        for mid in provider.known:
            if mid in self.providers and self.providers[mid]['kind'] == 'NAMESPACE':
                module = self.providers[mid]
                value = (self.module(module['name'] + '.' + name)
                         if allow_submodule or name in self.children[module['name']]
                         else unknown('NO_LOCAL_EXPORT_IN_CAPTURED_NAMESPACE'))
                if mid in self.namespace_provider_effects:
                    value = value | unknown('OPAQUE_NAMESPACE_WRITE')
                routes.add('DIRECT_SUBMODULE' if allow_submodule and not value.causes else
                           'UNKNOWN' if allow_submodule else 'PROVIDER')
                value = Value(value.known, value.causes, value.apis, value.api_unknown,
                              value.api_evidence, dependent_purposes(provider.purposes, value.purposes))
                result = result | value
                continue
            scope = self.module_scopes[mid]
            slots = scope.slots.get(name, [])
            if importing:
                slots = [slot for slot in slots if not (slot[0] == "import" and slot[1] is importing)]
            module = self.entities[mid]
            if slots:
                # Read the previous solution. Never recurse through alias slots.
                value = self.values.get((scope, name), Value())
                routes.add("PROVIDER")
            else:
                path = self.by_file[module["file_id"]].record["path"]
                if (allow_submodule and path.endswith(("/__init__.py", "/__init__.pyi"))) or name in self.children[module["name"]]:
                    value = self.module(module["name"] + "." + name)
                    routes.add("DIRECT_SUBMODULE" if allow_submodule and not value.causes else "PROVIDER" if not allow_submodule else "UNKNOWN")
                else:
                    value = unknown("NO_LOCAL_EXPORT_IN_CAPTURED_PROVIDER")
                    routes.add("PROVIDER")
            if value.purposes or value.known or value.causes or value.apis:
                value = Value(value.known, value.causes, value.apis, value.api_unknown,
                              value.api_evidence, dependent_purposes(provider.purposes, value.purposes))
            result = result | value | Value(causes=frozenset(scope.unknown), api_unknown=bool(scope.unknown))
        return result, next(iter(routes)) if len(routes) == 1 else "UNKNOWN"

    def invalidate_reads(self):
        """Values, guards and namespace effects are immutable only per revision."""
        self.read_revision += 1
        self.read_memo.clear()
        self.member_memo.clear()

    def unshadowed_builtin(self, expr, name, scope):
        if not isinstance(expr, ast.Name) or expr.id != name:
            return False
        index = self.scope_index[scope]
        binding = index.binding_scope(scope, name)
        # Namespace holes, stars and dynamic execution can shadow builtins.
        current = scope
        while current:
            if current.unknown or current.policy_names:
                return False
            current = current.parent
        return binding is None or (binding is index.root and name not in binding.slots)

    def member_hierarchy(self):
        """Revision-local bounded C3 evidence; no runtime MRO assertion."""
        if self.member_revision == self.read_revision:
            return
        self.member_building = True
        parents, causes = {}, {}
        try:
            for cid, scope in self.class_scopes.items():
                order, unknowns = [], set(scope.unknown)
                for base in scope.node.bases:
                    if self.unshadowed_builtin(base, 'object', scope.parent):
                        if len(scope.node.bases) > 1:
                            unknowns.add('MEMBER_EXPLICIT_OBJECT_ORDER_UNSELECTED')
                        continue
                    value = self.expression(base, scope.parent)
                    local = sorted(value.known & self.class_scopes.keys())
                    unknowns.update(value.causes)
                    if len(local) != 1 or len(value.known) != 1:
                        unknowns.add('MEMBER_BASE_NOT_ESTABLISHED')
                    order.extend(local)
                if scope.node.keywords or scope.node.decorator_list:
                    unknowns.add('MEMBER_CLASS_TRANSFORMATION_UNMODELED')
                parents[cid], causes[cid] = order, unknowns
        finally:
            self.member_building = False
        orders = {}

        def linearize(cid, active):
            if cid in orders:
                return orders[cid]
            if cid in active or len(active) >= 64:
                return ((cid,), frozenset({'MEMBER_MRO_CYCLE_OR_BOUND'}))
            sequences, unknowns = [], set(causes[cid])
            fallback = [cid]
            for parent in parents[cid]:
                order, inherited = linearize(parent, active | {cid})
                sequences.append(list(order))
                fallback.extend(order)
                unknowns.update(inherited)
            sequences.append(list(parents[cid]))
            result = [cid]
            work = 0
            while any(sequences) and work < 4096:
                sequences = [s for s in sequences if s]
                head = next((s[0] for s in sequences if all(s[0] not in t[1:] for t in sequences)), None)
                if head is None:
                    unknowns.add('MEMBER_MRO_INCONSISTENT')
                    break
                result.append(head)
                for sequence in sequences:
                    if sequence[0] == head:
                        sequence.pop(0)
                work += 1
            if work >= 4096:
                unknowns.add('MEMBER_MRO_WORK_BOUND')
            if unknowns:
                result = list(dict.fromkeys(fallback))
            orders[cid] = (tuple(result), frozenset(unknowns))
            return orders[cid]

        for cid in sorted(parents):
            linearize(cid, set())
        descendants = defaultdict(set)
        for cid, (order, _) in orders.items():
            for ancestor in order:
                descendants[ancestor].add(cid)
        self.member_orders, self.member_descendants = orders, descendants
        self.member_revision = self.read_revision

    def member_candidates(self, cid, name, lexical=False):
        """Preserve attributable declarations without certifying dispatch.

        This selected capability deliberately keeps an unknown remainder for
        member stores/deletes, descriptors, hooks, escapes and construction.
        C3 narrows the supported static declaration route only. No call-return
        inference, super interpretation or closed-world receiver claim occurs.
        """
        if self.member_building:
            return unknown('MEMBER_HIERARCHY_DEPENDENCY')
        self.member_hierarchy()
        key = (cid, name, lexical)
        if key in self.member_memo:
            return self.member_memo[key]
        result = unknown('MEMBER_RUNTIME_DISPATCH_UNMODELED')
        if lexical:
            result = result | unknown('OPEN_LEXICAL_RECEIVER')
        alternatives = sorted(self.member_descendants.get(cid, {cid})) if lexical else [cid]
        remaining = 4096
        for receiver in alternatives:
            order, causes = self.member_orders[receiver]
            result = result | Value(causes=causes, api_unknown=bool(causes))
            for ancestor in order:
                remaining -= 1
                if remaining < 0:
                    result = result | unknown('MEMBER_LOOKUP_WORK_BOUND')
                    break
                scope = self.class_scopes[ancestor]
                if name not in scope.slots:
                    continue
                value = self.values.get((scope, name), Value())
                result = result | value | Value(causes=frozenset(scope.unknown))
                # A unique unconditional direct declaration establishes the
                # first static slot. Conditional/replaced slots retain bases.
                slots = scope.slots[name]
                nodes = [self.slot_nodes[id(slot)][1] for slot in slots]
                if not causes and len(nodes) == 1 and isinstance(nodes[0], DEFINITIONS) and nodes[0] in scope.node.body:
                    break
            if remaining < 0:
                break
        self.member_memo[key] = result
        return result

    def module_read(self, scope, name, use):
        index = self.scope_index[scope]
        value = self.values.get((index.root, name), unknown('UNBOUND_OR_EXTERNAL_NAME'))
        # No invocation schedule is inferred for functions or generator bodies.
        current = scope
        while current:
            if current.kind == 'FUNCTION' or isinstance(current.node, ast.GeneratorExp):
                return value
            current = current.parent
        if use is None:
            return value
        before = index.source.span(use)[0]
        preceding = [self.slot_nodes[id(slot)][1] for slot in index.root.slots.get(name, [])
                     if self.slot_nodes[id(slot)][1] is not None
                     and index.source.span(self.slot_nodes[id(slot)][1])[1] <= before]
        stores = [node for node in preceding if node in index.root.node.body
                  and not isinstance(node, (ast.Delete, ast.AugAssign))]
        last_store = max((index.source.span(n)[1] for n in stores), default=-1)
        deleted = any(isinstance(n, ast.Delete) and index.source.span(n)[1] > last_store for n in preceding)
        if (not stores or deleted) and (value.known or value.causes or value.apis):
            # Retain whole-block source candidates, but they are not proved
            # available at this eager read. Builtins have no invented IDs.
            # Do not turn provisional emptiness into runtime-purpose evidence
            # before the selected binding's purpose has reached this revision.
            # Native timing does not erase independently tracked lexical API
            # provenance or reinterpret its guard/type-purpose evidence.
            value = value | Value(causes=frozenset(['EAGER_MODULE_BINDING_UNCERTAIN']))
        return value

    def lookup(self, scope, name, use=None):
        index = self.scope_index[scope]
        name = effective_name(scope, name)
        binding = index.binding_scope(scope, name)
        value = self.values.get((binding, name), unknown("UNBOUND_OR_EXTERNAL_NAME"))
        if binding is index.root:
            value = self.module_read(scope, name, use)
        if use is not None and binding is scope and scope.kind == "CLASS":
            # Textual order proves straight-line stores, but a shared class
            # loop can carry a later write back to this read. Other block kinds
            # retain routing, including explicit global/nonlocal declarations.
            if self.class_read_depth == 0:
                self.read_remaining = self.read_budget
            read_key = (scope, scope.private_name, name, use, index.roles.get(use), self.read_revision)
            if read_key in self.read_memo:
                self.read_cache_hits += 1
                return self.read_memo[read_key][0]
            before = index.source.span(use)[0]
            preceding = [slot for slot in scope.slots.get(name, [])
                         if (node := self.slot_nodes[id(slot)][1]) is not None
                         and index.source.span(node)[1] <= before]
            repeated = [regions for regions in self.class_loop_regions.get(scope, [])
                        if any(start <= before < end for start, end in regions)]
            carried = [slot for slot in scope.slots.get(name, []) if slot not in preceding
                       and (node := self.slot_nodes[id(slot)][1]) is not None
                       and any(start <= index.source.span(node)[0]
                               and index.source.span(node)[1] <= end
                               for regions in repeated for start, end in regions)]
            if self.class_read_depth >= 100 or self.read_remaining <= 0:
                self.limits.add(index.source.record['path'] + ':CLASS_BINDING_WORK_BOUND')
                return value | self.module_read(scope, name, use) | unknown('CLASS_BINDING_WORK_BOUND')
            self.read_remaining -= 1
            self.read_work += 1
            if read_key in self.active_loop_reads:
                # An alias back edge is uncertainty, not recursive unrolling.
                value = unknown('CLASS_LOOP_CARRIED_BINDING')
            else:
                self.class_read_depth += 1
                self.active_loop_reads.add(read_key)
                try:
                    value = joined(self.slot(slot) for slot in preceding + carried)
                finally:
                    self.active_loop_reads.remove(read_key)
                    self.class_read_depth -= 1
            if carried:
                value = value | unknown('CLASS_LOOP_CARRIED_BINDING')
            certain = any(self.slot_nodes[id(slot)][1] in scope.node.body
                          and not isinstance(self.slot_nodes[id(slot)][1], (ast.Delete, ast.AugAssign))
                          for slot in preceding)
            # A possible delete invalidates the earlier availability proof.
            # Historical class candidates can survive, but never without the
            # module fallback and uncertainty after such a delete.
            deleted = any(isinstance(self.slot_nodes[id(slot)][1], ast.Delete) for slot in preceding + carried)
            certain = certain and not deleted
            if not certain:
                value = value | self.module_read(scope, name, use)
                if preceding:
                    value = value | unknown("CONDITIONAL_CLASS_BINDING")
        current, causes = scope, set()
        if binding is not None and name in binding.policy_names:
            causes.add('CONTENT_BOUNDARY_BINDING')
        while current:
            causes.update(current.unknown)
            if current is binding:
                break
            current = current.parent
        value = value | Value(causes=frozenset(causes), api_unknown=bool(causes))
        if use is not None and binding is scope and scope.kind == 'CLASS':
            # Empty is explicitly provisional, reusable only in this immutable
            # revision; solve never publishes that as a completed class answer.
            # Cycles and exhausted searches are not reused. Value is frozen.
            if not value.causes.intersection({'CLASS_LOOP_CARRIED_BINDING', 'CLASS_BINDING_WORK_BOUND'}):
                complete = bool(value.known or value.causes or value.apis)
                self.read_memo[read_key] = (value, complete)
        return value

    def expression(self, expr, scope):
        if isinstance(expr, ast.Name):
            return self.lookup(scope, expr.id, expr)
        if isinstance(expr, ast.Lambda):
            return known(declaration_id(self.scope_index[scope].source, expr))
        if isinstance(expr, ast.Attribute):
            name = effective_name(scope, expr.attr)
            base = self.expression(expr.value, scope)
            modules = frozenset(mid for mid in base.known if mid in self.module_scopes or
                                (mid in self.providers and self.providers[mid]['kind'] == 'NAMESPACE'))
            value = self.get_export(Value(modules, base.causes, api_unknown=base.api_unknown,
                                         api_evidence=base.api_evidence, purposes=base.purposes), name)[0]
            paths = {p + "." + name for p in base.apis}
            admitted = {p for p in paths if self.catalog_path(p) and self.catalog_provider_available(p)}
            value = value | Value(apis=frozenset(admitted), api_unknown=admitted != paths,
                                  purposes=base.purposes if admitted else frozenset())
            # Empty during propagation is provisional, not a dynamic receiver.
            # Only actual nonmodule evidence introduces this unknown effect.
            if len(modules) != len(base.known):
                value = value | unknown("DYNAMIC_RECEIVER")
            for identifier in sorted(base.known):
                if identifier in self.class_scopes:
                    value = value | self.member_candidates(identifier, name)
                elif identifier in self.receiver_parameters:
                    cid, _ = self.receiver_parameters[identifier]
                    value = value | self.member_candidates(cid, name, lexical=True)
            return value
        if isinstance(expr, ast.IfExp):
            return self.expression(expr.body, scope) | self.expression(expr.orelse, scope)
        if isinstance(expr, ast.NamedExpr):
            return self.expression(expr.value, scope)
        return unknown("OPAQUE_VALUE")

    def slot(self, slot):
        value = self.slot_value(slot)
        index, node = self.slot_nodes[id(slot)]
        purpose = index.guards.get(node, ("UNCONDITIONAL", "RUNTIME"))[1]
        purposes = value.purposes or (frozenset(["RUNTIME"]) if value.known or value.causes or value.apis else frozenset())
        if purpose != "RUNTIME":
            purposes = frozenset([purpose])
        return Value(value.known, value.causes, value.apis, value.api_unknown, value.api_evidence, purposes)

    def slot_value(self, slot):
        if slot[0] == "seed":
            return slot[1]
        if slot[0] == "expr":
            return self.expression(slot[1], slot[2])
        item, name = slot[1:]
        if isinstance(item["node"], ast.Import):
            alias = item["alias"]
            path = item['provider'] if alias.asname else item['provider'].split(".")[0]
            value = self.module(path)
        else:
            path = item["provider"] + "." + name
            value = self.get_export(self.module(item["provider"]), name, importing=item,
                                   allow_submodule=item["alias"].name != "*")[0]
        # Catalog interpretation is distinct from native import success. Every
        # project/unavailable provider at any prefix blocks the external catalog.
        if path.split(".")[0] in {"django", "typing"}:
            source = item["source"]
            evidence = (source.record["id"], *source.span(item["alias"]), path)
            if not self.catalog_path(path) or not self.catalog_provider_available(path):
                return value | Value(api_evidence=frozenset([evidence]))
            return Value(value.known, value.causes, frozenset([path]), False,
                         frozenset([evidence]), value.purposes)
        return value

    def catalog_path(self, path):
        return path in API_SYMBOLS or path in self.catalog_namespaces

    def catalog_provider_available(self, path):
        prefixes = {".".join(path.split(".")[:i]) for i in range(1, len(path.split(".")) + 1)}
        return not (prefixes & self.catalog_provider_names)

    def catalog_available(self, path):
        prefixes = {".".join(path.split(".")[:i]) for i in range(1, len(path.split(".")) + 1)}
        return not (prefixes & self.catalog_writes) and self.catalog_provider_available(path)

    def catalog_causes(self, value):
        """Source candidates survive effects; confidence never does so silently."""
        causes = set()
        if value.api_unknown or value.known or len(value.apis) != 1:
            causes.add("CATALOG_BINDING_UNCERTAIN")
            causes.update(value.causes - {"MISSING_PROVIDER"})
        for path in value.apis:
            causes.update("CATALOG_EFFECT:" + effect for effect in self.catalog_writes
                          if path == effect or path.startswith(effect + "."))
        return causes

    def api(self, expr, scope):
        value = self.expression(expr, scope)
        exact = next(iter(value.apis)) if len(value.apis) == 1 and not value.known and not value.api_unknown else ""
        return exact if exact in API_SYMBOLS and self.catalog_available(exact) else "", value

    def catalog_exposures(self, expr, scope):
        # Containers expose their evidenced contents, not an invented callable
        # value for the container. Call results remain outside points-to scope.
        if isinstance(expr, (ast.List, ast.Tuple, ast.Set)):
            return set().union(*(self.catalog_exposures(n, scope) for n in expr.elts))
        if isinstance(expr, ast.Dict):
            return set().union(*(self.catalog_exposures(n, scope) for n in [*expr.keys, *expr.values] if n is not None))
        if isinstance(expr, ast.Starred):
            return self.catalog_exposures(expr.value, scope)
        value = self.expression(expr, scope)
        if value.apis:
            return set(value.apis)
        # A directly passed imported alias with no proved structural path may
        # hide a catalog object. Unsupported receivers do not gain separation.
        if isinstance(expr, ast.Name):
            return {path.split(".")[0] for _, _, _, path in value.api_evidence}
        return set()

    def catalog_write_effect(self, scope, name, target):
        base = self.lookup(scope, name)
        if isinstance(target, ast.Attribute):
            receiver = self.expression(target.value, scope)
            if len(receiver.apis) == 1 and not receiver.known and not receiver.api_unknown:
                path = next(iter(receiver.apis))
                # Namespace member replacement affects that member/subtree;
                # writes on an API object affect that whole object's behavior.
                if path in API_SYMBOLS:
                    return {path}
                if path in self.catalog_namespaces and self.catalog_available(path):
                    return {path + "." + target.attr}
        # Ambiguous, dynamic and unsupported receivers retain root/alias effects.
        return set(base.apis) or {path.split(".")[0] for _, _, _, path in base.api_evidence}

    def propagate_catalog_effects(self):
        effects = set()
        for scope, name, target, expr in self.catalog_namespace_writes:
            effects.update(self.catalog_write_effect(scope, name, target))
            # Storing an evidenced object creates an untracked alias.
            if expr is not None:
                effects.update(self.catalog_exposures(expr, scope))
        for scope, name in self.values:
            for slot in scope.slots[name]:
                if slot[0] == "expr" and isinstance(slot[1], (ast.List, ast.Tuple, ast.Set, ast.Dict)):
                    effects.update(self.catalog_exposures(slot[1], slot[2]))
        self.catalog_writes.update(effects)
        calls = []
        for source, call in self.calls:
            scope = self.indices[source.record["id"]].at[call]
            exposed = set().union(*(self.catalog_exposures(expr, scope)
                                   for expr in [*call.args, *(k.value for k in call.keywords)]))
            if exposed:
                calls.append((self.api(call.func, scope)[0], exposed))
        # A newly affected constructor is also opaque. Close these finite
        # exposure effects independently of call/file order, with the same bound.
        for _ in range(self.capacity.solver_iterations):
            before = len(self.catalog_writes)
            for api, exposed in calls:
                if not api or not self.catalog_available(api):
                    self.catalog_writes.update(exposed)
            if len(self.catalog_writes) == before:
                break
        else:
            self.limits.add("CATALOG_EFFECT_WORK_BOUND")
            self.catalog_writes.update({"django", "typing"})

    def solve(self):
        # Monotone finite candidates/causes. Stable empty alias cycles are unknown.
        for phase in range(2):
            for _ in range(self.capacity.solver_iterations):
                self.invalidate_reads()
                updates = {}
                for key in self.values:
                    scope, name = key
                    updates[key] = self.values[key] | joined(self.slot(slot) for slot in scope.slots[name])
                if updates == self.values:
                    break
                self.values = updates
            else:
                self.limits.add("CANDIDATE_WORK_BOUND")
                self.values = {k: v | unknown("CANDIDATE_WORK_BOUND") for k, v in self.values.items()}
                break
            if phase == 0:
                # Only evidenced modules receive namespace effects; ordinary
                # receiver/type inference remains outside this native slice.
                for scope, name in self.namespace_writes:
                    for mid in self.lookup(scope, name).known:
                        if mid in self.module_scopes:
                            self.module_scopes[mid].unknown.add("OPAQUE_NAMESPACE_WRITE")
                            self.invalidate_reads()
                        elif mid in self.providers and self.providers[mid]['kind'] == 'NAMESPACE':
                            self.namespace_provider_effects.add(mid)
                            self.invalidate_reads()
                self.values = {key: value if value.known or value.causes else unknown("UNRESOLVED_ALIAS_CYCLE")
                               for key, value in self.values.items()}
        self.invalidate_reads()
        self.propagate_catalog_effects()
        self.invalidate_reads()

    def answer(self, value, kinds=None):
        if kinds:
            kept = frozenset(eid for eid in value.known if eid in self.entities and self.entities[eid]["kind"] in kinds)
            if kept != value.known:
                value = Value(kept, value.causes | {"NONQUALIFYING_OR_PARAMETER_VALUE"})
        return _answer([self.refs[eid] for eid in value.known], bool(value.causes), ";".join(sorted(value.causes)))


def analyze(repository: str, entries: list[tuple[str, str, bytes]], provider_context=None,
            *, framework_context=None, source_view=None, git_provenance=None, capacity=None, _operation_counts=None) -> tuple[dict, dict]:
    cap = c.capacity_config(capacity)
    context_input = c.provider_context(provider_context)
    framework = c.framework_context(framework_context)
    origin = "RAW_GIT" if git_provenance is not None else "CAPTURED_FILE"
    git = c.strict_json(git_provenance) if git_provenance is not None else None
    sources = capture(repository, entries, origin=origin, capacity=cap)
    from .source_view import apply as apply_source_view
    frozen_view = apply_source_view(sources, source_view)
    native = NativeIndex(repository, sources, context_input, cap)
    interpretation = {"frontend_policy": c.FRONTEND_POLICY,
        "call_member_policy": c.CALL_MEMBER_POLICY,
        "source_view": c.strict_json(frozen_view),
        "namespace_policy": c.NAMESPACE_POLICY,
        "catalog_effect_policy": c.CATALOG_EFFECT_POLICY,
        "annotation_policy": "PY314_DEFERRED_NOT_QUALIFIED", "future_annotations": sorted(
        s.record["id"] for s in sources if s.tree is not None and any(isinstance(n, ast.ImportFrom) and n.module == "__future__"
            and any(a.name == "annotations" for a in n.names) for n in s.tree.body)),
        "guard_policy": "PY314_USE_AND_BINDING_PURPOSE_V4_PRIVATE_EAGER_EXPORT", "framework_context": framework}
    census_maps = {}
    expectations = independent_expectations(sources, native.star_inventory, context_input, interpretation, _owner_maps=census_maps)
    native.solve()
    for _ in range(cap.solver_iterations):
        previous = {fid: dict(index.guards) for fid, index in native.indices.items()}
        classify_guards(native)
        if all(index.guards == previous[fid] for fid, index in native.indices.items()):
            break
        native.values = {key: Value() for key in native.values}
        native.solve()
    else:
        native.limits.add("SOURCE_PURPOSE_WORK_BOUND")
        for index in native.indices.values():
            index.guards = {node: ("TYPE_CONDITION_UNKNOWN", "UNKNOWN") for node in index.guards}
        native.values = {key: Value() for key in native.values}
        native.solve()
    relationships = RelationshipIndex(native, framework)
    expectations["git_provenance"] = git_provenance or b""
    bundle = {family: [] for family in c.FAMILIES}
    context = c.aggregate_context([s.record for s in sources], context_input, interpretation)
    bundle["analysis"] = {"contract": c.CONTRACT, "profile": c.PROFILE, "slice": c.SLICE,
        "language": "PYTHON", "identity_policy": c.IDENTITY, "implementation": c.IMPLEMENTATION,
        "repository": repository, "context_id": context, "source_mode": origin, "runtime": c.require_runtime(),
        "capacity": cap.record(), "grammar": "HOST_UNOPTIMIZED", "qualification": "WP3_BOUNDED_NOT_PROFILE_QUALIFIED",
        "optional_capabilities": {name: "NOT_SELECTED" for name in c.OPTIONAL},
        "provider_context": context_input, "interpretation": interpretation, "limitations": []}
    bundle["repository_snapshots"] = [{"repository": repository, "source_mode": origin, "input_basis": c.provider_basis([s.record for s in sources])}]
    if git is not None:
        bundle["repository_snapshots"][0]["git"] = git
    bundle["build_units"] = [{"id": native.build_id, "provider_symbols": sorted(native.providers.values(), key=lambda p: p["id"])}]
    roots = {path: c.identity("root", build_id=native.build_id, logical_root=path) for path in context_input["roots"]}
    bundle["source_roots"] = [{"id": roots[path], "build_unit_id": native.build_id, "path": path} for path in context_input["roots"]]
    for source in sources:
        f = source.record
        f["source_root_id"] = roots[c.file_root(f["path"], context_input)]
        f["membership_id"] = c.identity("membership", file_id=f["id"], context=context, role=f["role"])
        bundle["source_files"].append(f)
        bundle["scope_decisions"].append({"file_id": f["id"], "analysis": "ADMITTED", "projection": "ELIGIBLE_ROLE" if f["role"] == "APPLICATION" else "ROLE_EXCLUDED"})
    bundle["entities"] = sorted(native.entities.values(), key=lambda e: e["id"])
    parameters_by_owner = defaultdict(list)
    for parameter in sorted(bundle["entities"], key=lambda p: p["span"]):
        if parameter["kind"] == "PARAMETER":
            parameters_by_owner[parameter["owner_id"]].append(parameter["id"])
    for e in bundle["entities"]:
        if e["kind"] in {"TYPE", "EXECUTABLE"}:
            detail = {"entity_id": e["id"], "owner_id": e["owner_id"]}
            if e["kind"] == "EXECUTABLE":
                detail["parameter_ids"] = parameters_by_owner[e["id"]]
            bundle["types" if e["kind"] == "TYPE" else "executables"].append(detail)

    def site(source, node, kind, role, owner=None, erole=None):
        index = native.indices[source.record["id"]]
        scope = index.at[node]
        span = source.span(node)
        value = {"file_id": source.record["id"], "kind": kind, "span": span, "role": role,
                 "owner_id": owner or scope.owner, "evaluation_owner_id": scope.owner,
                 "evaluation_role": erole or index.roles[node], "text": source.raw[span[0]:span[1]].decode("utf-8")}
        value["id"] = c.site_identity(value)
        return value

    def relation(source, node, site_record, question, value, subrole="", export="", route="", complete=True, provider=""):
        kind = {"IMPORT_TARGET": "IMPORTS", "CALLABLE_DECLARATION": "INVOKES_DECLARED", "BASE_DECLARATION": "EXTENDS", "MODEL_RELATION_TARGET": "FRAMEWORK_RELATION"}[question]
        kinds = {"CALLABLE_DECLARATION": {"TYPE", "EXECUTABLE"}, "BASE_DECLARATION": {"TYPE"}, "MODEL_RELATION_TARGET": {"TYPE"}}.get(question)
        index = native.indices[source.record["id"]]
        guard, purpose = index.guards.get(node, ("UNCONDITIONAL", "RUNTIME"))
        # Use-site purpose dominates a supplying declaration. Only a runtime
        # use consults availability: pure runtime / pure type / mixed or unknown.
        if purpose == "RUNTIME" and value.purposes:
            purpose = next(iter(value.purposes)) if len(value.purposes) == 1 else "UNKNOWN"
        r = {"site": site_record, "kind": kind, "question": question, "subrole": subrole, "export_name": export,
             "context_id": context, "requested": True, "attempted": True, "guard": guard, "type_purpose": purpose,
             "route": route, "route_complete": complete, "provider_name": provider,
             "evidence_channel": {"IMPORT_TARGET": "SOURCE_IMPORT", "CALLABLE_DECLARATION": "STATIC_CALL_PROVENANCE", "BASE_DECLARATION": "SOURCE_BASE", "MODEL_RELATION_TARGET": "DJANGO_CATALOG_AND_SOURCE"}[question],
             **native.answer(value, kinds)}
        limit = native.indices[source.record["id"]].limits.get(node)
        if limit:
            r.pop("target", None)
            r.update(status="NOT_ATTEMPTED", candidates=[], attempted=False, unknown_remainder=True,
                     completeness="UNKNOWN", cause=limit, guard="UNSUPPORTED_CONTEXT", route_complete=False)
            if question == "IMPORT_TARGET":
                r["route"] = "UNKNOWN"
        r["id"] = c.relation_identity(r, context)
        bundle["relations"].append(r)
        return r

    for item in native.imports:
        source, node, alias = item["source"], item["node"], item["alias"]
        index = native.indices[source.record["id"]]
        index.at[alias], index.roles[alias] = item["scope"], index.roles[node]
        index.guards[alias] = index.guards.get(node, ("UNCONDITIONAL", "RUNTIME"))
        if node in index.limits:
            index.limits[alias] = index.limits[node]
        s = site(source, alias, "IMPORT", import_role(node, item["ordinal"]))
        provider = native.module(item["provider"])
        route, complete = "PROVIDER", not provider.causes
        exports = []
        if isinstance(node, ast.ImportFrom):
            names = native.star_inventory[native.star_key(item)][0] if alias.name == "*" else [alias.name]
            for name in names:
                effective = name if alias.name == '*' else effective_name(item['scope'], name)
                answer, selected_route = native.get_export(provider, effective, importing=item, allow_submodule=alias.name != "*")
                exports.append((name, answer))
                if alias.name != "*":
                    route = selected_route
                    complete = not provider.causes and route != "UNKNOWN"
                    if route == "DIRECT_SUBMODULE":
                        complete &= not answer.causes and len(answer.known) == len(provider.known) == 1
                        if not complete:
                            route = "UNKNOWN"
        selection = relation(source, alias, s, "IMPORT_TARGET", provider, "MODULE_SELECTION", route=route, complete=complete, provider=item["provider"])
        if alias.name == "*":
            selection["export_names"], selection["export_complete"] = native.star_inventory[native.star_key(item)]
        for name, value in exports:
            relation(source, alias, s, "IMPORT_TARGET", value, "EXPORT_LOOKUP", name, route, complete, item["provider"])
        if provider.causes:
            native.limits.add(source.record["path"] + ":" + ";".join(sorted(provider.causes)))
    for source, node in native.calls:
        index = native.indices[source.record["id"]]
        s = site(source, node, "CALL", "CALL")
        value = native.expression(node.func, index.at[node])
        r = relation(source, node, s, "CALLABLE_DECLARATION", value)
        found = [eid for eid in value.known if eid in native.entities and native.entities[eid]["kind"] == "PARAMETER"]
        # The optional binding span proves a direct lexical parameter use.
        # A propagated parameter value through an alias has a different written
        # name; retain its unknown callable assessment without forging that proof.
        binding_scope = index.binding_scope(index.at[node], node.func.id) if isinstance(node.func, ast.Name) else None
        if (isinstance(node.func, ast.Name) and len(found) == 1
                and node.func.id == native.entities[found[0]]["name"]
                and binding_scope is not None and binding_scope.owner == native.entities[found[0]]["owner_id"]):
            r["binding"] = native.refs[found[0]]
            r["binding_span"] = source.span(node.func)
            bundle["diagnostics"].append({"id": c.identity("diagnostic", site_id=s["id"], code="PARAMETER_CALLABLE_UNKNOWN"),
                "site_id": s["id"], "span": s["span"], "severity": "INFO", "code": "PARAMETER_CALLABLE_UNKNOWN",
                "message": "Parameter binding is source-backed; its callable declaration is unknown."})
        bundle["invocation_sites"].append({"site": s, "assessment_ids": [r["id"]], "callee_span": source.span(node.func)})
    for source, cls, base, ordinal in native.bases:
        index = native.indices[source.record["id"]]
        s = site(source, base, "BASE", f"BASE:{ordinal}", declaration_id(source, cls), "BASE")
        relation(source, base, s, "BASE_DECLARATION", native.expression(base, index.at[base]))
    for source in sources:
        if source.tree is None:
            continue
        census_source, census_tree, owners = census_maps[source.record['id']]
        c.check(source is census_source and source.tree is census_tree, 'source census snapshot changed')
        for call, owner in relationship_candidates(source, owners):
            s = site(source, call, "CALL", "CALL")
            classification, api, provenance, cause, provenance_record = relationships.classify(source, call, owner)
            candidate = {"site_id": s["id"], "declaring_class_id": owner, "classification": classification,
                "provenance": provenance_record,
                "catalog_symbol": api, "cause": cause, "assessment_ids": [], "catalog_imports": [
                    {"file_id": fid, "span": [start, end], "import_path": path}
                    for fid, start, end, path in sorted(provenance.api_evidence)]}
            roles = ["MAIN"] + (["THROUGH"] if any(k.arg == "through" for k in call.keywords) else [])
            for role in roles:
                if classification in {"RELATIONSHIP", "PARTIAL_RELATIONSHIP"}:
                    value, expr, raw = relationships.target(source, call, owner, role, api)
                    if classification == "PARTIAL_RELATIONSHIP":
                        value = value | Value(causes=frozenset(cause.split(";")), api_unknown=True)
                else:
                    expr = (relationships.target_expression(call, role)
                            if set(candidate["provenance"]["constructor_candidates"]) & RELATION_APIS.keys() else None)
                    value, raw = unknown(cause), source.raw[slice(*source.span(expr))].decode("utf-8") if expr is not None else ""
                value = Value(value.known, value.causes, value.apis, value.api_unknown, value.api_evidence,
                              dependent_purposes(value.purposes, provenance.purposes))
                r = relation(source, call, s, "MODEL_RELATION_TARGET", value, role)
                r["framework"] = {"declaring_model_id": owner, "relationship_kind": api.rsplit(".", 1)[-1] if classification in {"RELATIONSHIP", "PARTIAL_RELATIONSHIP"} else "",
                    "component_role": role, "target_span": source.span(expr) if expr is not None else [s["span"][0], s["span"][0]],
                    "raw_target": raw, "recognition": classification, "catalog_symbol": api}
                if classification == "NOT_APPLICABLE":
                    r.update(status="NOT_APPLICABLE", attempted=True, candidates=[], unknown_remainder=False,
                             completeness="COMPLETE_WITHIN_CONTEXT", cause=cause)
                elif classification == "UNKNOWN" or r["unknown_remainder"]:
                    native.limits.add(source.record["path"] + ":FRAMEWORK:" + (cause or r["cause"]))
                candidate["assessment_ids"].append(r["id"])
            bundle["framework_candidates"].append(candidate)
    bundle["analysis"]["limitations"] = sorted(native.limits)
    # Lazy provider selection may register a namespace during final questions.
    bundle['build_units'][0]['provider_symbols'] = sorted(native.providers.values(), key=lambda p: p['id'])
    for family in ("relations", "diagnostics"):
        bundle[family].sort(key=lambda row: row["id"])
    bundle["invocation_sites"].sort(key=lambda row: c.site_key(row["site"]))
    bundle["coverage"] = [{"calls": len(native.calls), "imports": len(native.imports), "bases": len(native.bases),
        "framework_candidates": len(bundle["framework_candidates"]),
        "framework_components": sum(r["question"] == "MODEL_RELATION_TARGET" for r in bundle["relations"]),
        "requests": len(bundle["relations"]), "parsed_files": len(native.indices), "input_files": len(sources),
        "status": "DEGRADED" if native.limits else c.COMPLETE_SCOPE}]
    if _operation_counts is not None:
        _operation_counts.update(class_expanded_reads=native.read_work, class_memo_hits=native.read_cache_hits,
            independent_owner_maps=len(census_maps), relationship_candidates=len(bundle['framework_candidates']))
    return bundle, expectations
