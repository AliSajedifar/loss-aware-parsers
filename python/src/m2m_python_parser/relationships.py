"""Finite Django relationship interpretation over the native binding index."""
import ast
from collections import defaultdict

from . import common as c
from .catalog import API_SYMBOLS, CATALOG, ORDINARY_APIS, RELATION_APIS
from .scopes import declaration_id


def candidates(source, owners):
    """Source census, independent of constructor recognition/target success."""
    classes = {declaration_id(source, n) for n in ast.walk(source.tree) if isinstance(n, ast.ClassDef)}
    for node in ast.walk(source.tree):
        if isinstance(node, (ast.Assign, ast.AnnAssign)) and isinstance(node.value, ast.Call):
            owner = owners[node][0]
            if owner in classes:
                yield node.value, owner


def literal_metadata(native, source, cls, name, default):
    index = native.indices[source.record["id"]]
    scope = index.block[cls]
    if scope.unknown or cls.decorator_list or cls.keywords or cls.bases:
        # AppConfig has its one explicitly recognized framework base; its
        # ordinary literal attributes are handled below by the caller.
        if scope.unknown or cls.decorator_list or cls.keywords or cls.name == "Meta":
            return default, "OPAQUE_METADATA_CLASS:" + name
    slots = scope.slots.get(name, [])
    if not slots:
        return default, ""
    if len(slots) == 1 and slots[0][0] == "expr":
        expr = slots[0][1]
        _, node = native.slot_nodes[id(slots[0])]
        if isinstance(expr, ast.Constant) and index.guards.get(node, ("", ""))[0] == "UNCONDITIONAL":
            return expr.value, ""
    return default, "DYNAMIC_OR_REBOUND_METADATA:" + name


class RelationshipIndex:
    def __init__(self, native, framework):
        self.native = native
        self.models = {}
        self.by_label = defaultdict(list)
        self.apps = [dict(a, basis="SUPPLIED_APP_METADATA") for a in framework["apps"]]
        self.app_unknown = False
        classes = [(s, n) for s in native.sources if s.tree is not None
                   for n in ast.walk(s.tree) if isinstance(n, ast.ClassDef)]
        for source, cls in classes:
            scope = native.indices[source.record["id"]].at[cls]
            bases = [native.api(b, scope)[0] for b in cls.bases]
            values = [native.expression(b, scope) for b in cls.bases]
            if any("django.apps.AppConfig" in v.apis for v in values):
                # API spelling alone is insufficient: all supplying import
                # anchors and the class itself must have runtime guard proof.
                anchors = set().union(*(v.api_evidence for v in values))
                imports = [item for item in native.imports if
                    (item['source'].record['id'], *item['source'].span(item['alias'])) in
                    {a[:3] for a in anchors}]
                guarded = any(native.indices[item['source'].record['id']].guards.get(item['node'])
                              != ('UNCONDITIONAL', 'RUNTIME') for item in imports)
                if bases != ["django.apps.AppConfig"] or guarded or any(v.purposes != {'RUNTIME'} for v in values) or cls.decorator_list or cls.keywords or native.indices[source.record["id"]].guards.get(cls, ("", ""))[0] != "UNCONDITIONAL":
                    self.app_unknown = True
                    continue
                name, nc = literal_metadata(native, source, cls, "name", "")
                label, lc = literal_metadata(native, source, cls, "label", "")
                if nc or lc or type(name) is not str or not name or type(label) is not str:
                    self.app_unknown = True
                    continue
                label = label or name.rsplit(".", 1)[-1]
                if not label.isidentifier() or not all(p.isidentifier() for p in name.split(".")):
                    self.app_unknown = True
                    continue
                self.apps.append({"name": name, "label": label,
                                  "basis": declaration_id(source, cls)})
        # Model inheritance uses the existing declaration answers, never runtime
        # inheritance materialization. Opaque bases preserve an unknown remainder.
        pending = list(classes)
        for _ in range(len(classes) + 1):
            changed = False
            for source, cls in pending:
                eid = declaration_id(source, cls)
                if eid in self.models:
                    continue
                index = native.indices[source.record["id"]]
                values = [native.expression(b, index.at[cls]) for b in cls.bases]
                apis = [native.api(b, index.at[cls])[0] for b in cls.bases]
                evidenced = any("django.db.models.Model" in v.apis for v in values) or any(
                    any(k in self.models for k in v.known) for v in values)
                if not evidenced:
                    continue
                causes = []
                for api, value in zip(apis, values):
                    if "django.db.models.Model" in value.apis:
                        if api != "django.db.models.Model":
                            causes.append("MODEL_BASE_PROVENANCE_PARTIAL")
                            causes.extend(native.catalog_causes(value))
                    elif value.causes or not value.known or any(k not in self.models for k in value.known):
                        causes.append("UNPROVEN_MODEL_BASE")
                    for k in value.known & self.models.keys():
                        causes.extend(self.models[k]["causes"])
                if cls.decorator_list or cls.keywords or index.block[cls].unknown:
                    causes.append("OPAQUE_MODEL_CLASS")
                module = c.rooted_module_name(source.record["path"], native.context)
                matches = [a for a in self.apps if module == a["name"] or module.startswith(a["name"] + ".")]
                if matches:
                    longest = max(len(a["name"]) for a in matches)
                    matches = [a for a in matches if len(a["name"]) == longest]
                labels = {a["label"] for a in matches}
                label = next(iter(labels)) if len(labels) == 1 else ""
                abstract = False
                metas = [n for n in cls.body if isinstance(n, ast.ClassDef) and n.name == "Meta"]
                if len(metas) > 1:
                    causes.append("AMBIGUOUS_MODEL_META")
                elif metas:
                    meta = metas[0]
                    override, oc = literal_metadata(native, source, meta, "app_label", "")
                    abstract, ac = literal_metadata(native, source, meta, "abstract", False)
                    swapped, sc = literal_metadata(native, source, meta, "swappable", False)
                    if override and type(override) is str and override.isidentifier():
                        label = override
                    elif override or oc:
                        label = ""
                        causes.append(oc or "INVALID_APP_LABEL")
                    if type(abstract) is not bool or ac:
                        abstract = True
                        causes.append(ac or "DYNAMIC_ABSTRACT")
                    if swapped or sc:
                        causes.append("SWAPPABLE_MODEL")
                if not label:
                    causes.append("APP_CONTEXT_UNKNOWN_OR_AMBIGUOUS")
                if index.guards.get(cls, ("UNCONDITIONAL", "RUNTIME"))[0] not in {"UNCONDITIONAL", "RUNTIME_BRANCH"}:
                    causes.append("CONDITIONAL_MODEL_DECLARATION")
                purposes = set().union(*(v.purposes for v in values))
                if index.guards.get(cls, ("UNCONDITIONAL", "RUNTIME"))[1] != "RUNTIME":
                    purposes.add(index.guards[cls][1])
                self.models[eid] = {"class": cls, "source": source, "label": label,
                    "abstract": abstract, "causes": sorted(set(causes)),
                    "purposes": frozenset(purposes)}
                self.by_label[(label, cls.name.lower())].append(eid)
                changed = True
            if not changed:
                break

    def provenance(self, source, call, owner):
        index = self.native.indices[source.record["id"]]
        api, value = self.native.api(call.func, index.at[call])
        candidates = sorted(value.apis & API_SYMBOLS)
        model = self.models.get(owner)
        owner_causes = model["causes"] if model else ["MODEL_CLASS_UNPROVEN"]
        return api, value, {"constructor_candidates": candidates,
            "constructor_causes": sorted(self.native.catalog_causes(value)) if candidates else ["CONSTRUCTOR_PROVENANCE_UNKNOWN"],
            "owner_status": ("PARTIAL" if owner_causes else "SOURCE_BACKED") if model else "UNPROVEN",
            "owner_causes": owner_causes}

    def classify(self, source, call, owner):
        api, value, provenance = self.provenance(source, call, owner)
        if api in ORDINARY_APIS:
            return "NOT_APPLICABLE", api, value, "CATALOG_NONRELATION_CONSTRUCTOR", provenance
        candidates = provenance["constructor_candidates"]
        candidate = candidates[0] if len(candidates) == 1 else ""
        if candidate in RELATION_APIS and owner in self.models:
            causes = sorted(set(provenance["constructor_causes"] + provenance["owner_causes"]))
            return ("PARTIAL_RELATIONSHIP" if causes else "RELATIONSHIP"), candidate, value, ";".join(causes), provenance
        cause = "MODEL_CLASS_UNPROVEN" if candidate in RELATION_APIS else "CONSTRUCTOR_PROVENANCE_UNKNOWN"
        return "UNKNOWN", candidate, value, cause, provenance

    @staticmethod
    def target_expression(call, role):
        keys = [k.value for k in call.keywords if k.arg == ("to" if role == "MAIN" else "through")]
        expressions = (list(call.args[:1]) if role == "MAIN" else []) + keys
        return expressions[0] if len(expressions) == 1 else None

    def target(self, source, call, owner, role, api):
        from .native import Value, known, joined, unknown
        index = self.native.indices[source.record["id"]]
        expr = self.target_expression(call, role)
        if expr is None or any(k.arg is None for k in call.keywords) or any(isinstance(a, ast.Starred) for a in call.args):
            return unknown("DYNAMIC_OR_CONFLICTING_RELATION_ARGUMENT"), None, ""
        if role == "THROUGH" and api != "django.db.models.ManyToManyField":
            return unknown("THROUGH_UNSUPPORTED_FOR_CONSTRUCTOR"), expr, source.raw[slice(*source.span(expr))].decode("utf-8")
        model = self.models[owner]
        causes = list(model["causes"])
        raw = source.raw[slice(*source.span(expr))].decode("utf-8")
        if isinstance(expr, ast.Constant) and type(expr.value) is str:
            spelling = expr.value
            if spelling == "self":
                value = known(owner)
                if model["abstract"]:
                    causes.append("ABSTRACT_RELATIVE_TARGET")
            else:
                parts = spelling.split(".")
                if len(parts) == 1:
                    label, name = model["label"], parts[0]
                    if model["abstract"]:
                        causes.append("ABSTRACT_RELATIVE_TARGET")
                elif len(parts) == 2:
                    label, name = parts
                else:
                    return unknown("UNSUPPORTED_MODEL_STRING"), expr, raw
                ids = self.by_label.get((label, name.lower()), []) if label else []
                value = joined(known(eid) for eid in ids)
                if not ids:
                    causes.append("MODEL_NOT_IN_FINITE_APP_INDEX")
                for eid in ids:
                    causes.extend(self.models[eid]["causes"])
                    if self.models[eid]["abstract"]:
                        causes.append("ABSTRACT_TARGET")
                    value = value | Value(purposes=self.models[eid]["purposes"])
                # Conflicting labels remain ambiguous even if only one of the
                # competing apps has a captured model of the requested name.
                if len({a["name"] for a in self.apps if a["label"] == label}) > 1:
                    causes.append("AMBIGUOUS_APP_LABEL")
                if self.app_unknown:
                    causes.append("DYNAMIC_APP_METADATA")
        else:
            original = self.native.expression(expr, index.at[call])
            ids = original.known & self.models.keys()
            value = Value(frozenset(ids), original.causes, purposes=original.purposes)
            if ids != original.known or not ids:
                causes.append("DIRECT_MODEL_TARGET_UNPROVEN")
            for eid in ids:
                causes.extend(self.models[eid]["causes"])
                value = value | Value(purposes=self.models[eid]["purposes"])
                if self.models[eid]["abstract"]:
                    causes.append("ABSTRACT_TARGET")
        for cause in causes:
            value = value | unknown(cause)
        from .native import dependent_purposes
        value = Value(value.known, value.causes, value.apis, value.api_unknown,
                      value.api_evidence, dependent_purposes(value.purposes, model["purposes"]))
        return value, expr, raw
