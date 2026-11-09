"""The sole common contract, validation and MODULE projection authority.

Only standard libraries and the selected JSON Schema library are dependencies.
This leaf does not import the frontend, CLI, Adapter, or any analyzed source.
"""

from __future__ import annotations

import base64
import copy
import hashlib
import json
import platform
import re
import struct
import sys
import sysconfig
import unicodedata
from collections import Counter, defaultdict
from importlib.metadata import PackageNotFoundError, version
from functools import lru_cache
from pathlib import Path, PurePosixPath

from .capacity import capacity as capacity_config

CONTRACT = "m2m-common-semantic-1.1"
PROFILE = "python-dependencies-v1"
SLICE = "wp3-bounded-relationships-git-v1"
IDENTITY = "m2m-common-id-v1"
PROJECTION = "module-wp3-runtime-application-v1"
IMPLEMENTATION = "m2m-python-parser-0.4.10-bounded-call-provenance"
VIEW_IMPLEMENTATION = "m2m-python-parser-0.4.9-bounded-source-view"
VIEW_SCHEMA_SHA256 = "03f697c63127680f5dd9e760bf1df623e754f5c4efdadf9fcc21e649e6c7f487"
NAMESPACE_IMPLEMENTATION = "m2m-python-parser-0.4.8-namespace-receipt"
NAMESPACE_SCHEMA_SHA256 = "3e9e72cd8695e6293f42b27c3c2b11303658fb4ca06cea6960c97debedd72bd2"
EFFICIENCY_IMPLEMENTATION = "m2m-python-parser-0.4.7-efficiency"
EFFICIENCY_SCHEMA_SHA256 = "75059fffa9edb2978fcad161af60fa1c9ae0f1f078930bffa3b8ef922eefcd5a"
LEGACY_IMPLEMENTATION = "m2m-python-parser-0.4.6-semantic-review-fixes"
LEGACY_SCHEMA_SHA256 = "47dea801c0c24bc080e433ce8cb0e3960cb22112c50fffdf64b5331823fc23e8"
READER_POLICY = "QUALIFIED_DATA_READER_CPYTHON_3_14_2_FINAL_64_GIL_V1"
EFFICIENCY_READER_RULES = "WP3_046_NATIVE_STRUCTURE_SOURCE_REQUEST_RULES_EFFICIENCY_V1"
NAMESPACE_READER_RULES = "WP3_048_NATIVE_NAMESPACE_SOURCE_REQUEST_RULES_V1"
VIEW_READER_RULES = "WP3_049_BOUNDED_SOURCE_VIEW_RULES_V1"
READER_RULES = "WP3_0410_BOUNDED_CALL_CANDIDATE_RULES_V1"
CALL_MEMBER_POLICY = "SOURCE_MEMBER_CANDIDATES_C3_OPEN_RECEIVERS_NO_EXACT_DISPATCH_V1"
SOURCE_VIEW_POLICY = "ORIGINAL_UTF8_COMPLETE_SUBTREE_EXCLUSIONS_V1"
SOURCE_VIEW_EXPOSURE = "RAW_CUSTODY_NOT_FEATURE_PERMISSION_V1"
NAMESPACE_POLICY = "SOURCELESS_NAMESPACE_INPUT_PORTIONS_V1"
SUPPORTED_PRODUCERS = (LEGACY_IMPLEMENTATION, EFFICIENCY_IMPLEMENTATION, NAMESPACE_IMPLEMENTATION, VIEW_IMPLEMENTATION, IMPLEMENTATION)
FRONTEND_POLICY = "HOST_AST_EXEC_OPT0_NO_TYPE_COMMENTS_DEPTH_200_V2"
CATALOG_EFFECT_POLICY = "IMPORTED_ORDINARY_NAMESPACES_AND_PARTIAL_PROVENANCE_V1"
COMPLETE_SCOPE = "COMPLETE_WITHIN_WP3_SCOPE"
SELECTED_RUNTIME = (3, 14, 2)
HOST_POLICY = "OWNER_SELECTED_WP1_CPYTHON_3_14_2_ATTEMPT"
FAMILIES = ("repository_snapshots", "build_units", "source_roots", "scope_decisions",
            "source_files", "entities", "types", "executables", "fields",
            "annotation_facts", "lexical_facts", "comment_facts", "invocation_sites",
            "relations", "framework_candidates", "extensions", "diagnostics", "coverage")
OPTIONAL = ("fields", "annotation_facts", "lexical_facts", "comment_facts", "extensions")
MEMBERS = {"semantic-bundle.json", "validation-report.json", "manifest.json"}
INPUT_INVENTORY_FIELDS = ("id", "path", "sha256", "byte_length", "role", "origin",
                          "capture_status", "parse_status", "cause", "encoding")
SURROGATE = re.compile(r"[\ud800-\udfff]")


class CoreError(ValueError):
    """Invalid common data or an unsupported operational boundary."""


def check(condition, message):
    if not condition:
        raise CoreError(message)


def _require_host(policy):
    check(platform.python_implementation() == "CPython" and sys.version_info[:3] == SELECTED_RUNTIME
          and sys.version_info.releaselevel == "final" and struct.calcsize("P") == 8
          and not sysconfig.get_config_var("Py_GIL_DISABLED"),
          "this qualified policy requires CPython 3.14.2 final, 64-bit GIL")
    return dict(_runtime_material(platform.python_version(), sys.version, policy))


@lru_cache(maxsize=8)
def _runtime_material(version_text, build, policy):
    return (('implementation', 'CPython'), ('version', version_text), ('build', build), ('host_policy', policy))


def require_runtime() -> dict:
    """Selected producer/frontend qualification; no additional host is claimed."""
    return _require_host(HOST_POLICY)


def require_reader_runtime() -> dict:
    """Pure-data reader execution policy, qualified only on the selected host."""
    return _require_host(READER_POLICY)


@lru_cache(maxsize=8)
def _library_version(version_reader, validator_class):
    return version_reader('jsonschema')


_SCHEMA_MATERIAL = None


def _schema_material():
    global _SCHEMA_MATERIAL
    # Small schema equality guard detects in-place nested mutations as well as
    # object replacement. The cached snapshot is private and never returned.
    if _SCHEMA_MATERIAL is None or SCHEMA is not _SCHEMA_MATERIAL[0] or SCHEMA != _SCHEMA_MATERIAL[1]:
        raw = canonical(SCHEMA)
        _SCHEMA_MATERIAL = (SCHEMA, copy.deepcopy(SCHEMA), raw, digest(raw))
    return _SCHEMA_MATERIAL[2:]


def clear_identity_caches():
    """Explicit lifecycle reset for trusted in-process configuration changes."""
    global _SCHEMA_MATERIAL
    _SCHEMA_MATERIAL = None
    _runtime_material.cache_clear()
    _library_version.cache_clear()
    _checked_schema.cache_clear()


def validator_identity() -> dict:
    runtime = require_reader_runtime()
    try:
        from jsonschema import Draft202012Validator
        schema_version = _library_version(version, Draft202012Validator)
    except (ImportError, PackageNotFoundError) as error:
        raise CoreError("existing jsonschema with Draft202012Validator is required") from error
    return {"runtime": runtime, "library": "jsonschema", "version": schema_version,
            "validator": Draft202012Validator.__name__, "implementation": IMPLEMENTATION,
            "schema_sha256": _schema_material()[1]}


def _validation_token():
    """Invocation-local object guards; never serialized as a portable proof."""
    from jsonschema import Draft202012Validator
    return (id(SCHEMA), Draft202012Validator, Draft202012Validator.iter_errors,
            Draft202012Validator.check_schema, validator_identity())


def digest(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def git_object_id(kind, data, oid_length):
    check(oid_length in {40, 64}, "unsupported Git object ID format")
    return hashlib.new("sha1" if oid_length == 40 else "sha256",
                       kind.encode("ascii") + b" " + str(len(data)).encode("ascii") + b"\0" + data).hexdigest()


def value_guard(value):
    if isinstance(value, str):
        check(value.isascii() or SURROGATE.search(value) is None, "surrogate scalar")
    elif type(value) is bool:
        return
    elif type(value) is int:
        check(abs(value) <= 2**53 - 1, "unsafe integer")
    elif type(value) is list:
        for item in value:
            value_guard(item)
    elif type(value) is dict:
        for key, item in value.items():
            check(isinstance(key, str) and key.isascii(), "non-ASCII object key")
            value_guard(key)
            value_guard(item)
    else:
        raise CoreError("null, floating point, or unsupported JSON value")


def canonical(value) -> bytes:
    value_guard(value)
    return _canonical_guarded(value)


def _canonical_guarded(value):
    """Private encoder: caller owns a just-guarded, unmodified JSON tree."""
    return json.dumps(value, ensure_ascii=False, sort_keys=True,
                      separators=(",", ":"), allow_nan=False).encode("utf-8")


def strict_json(raw: bytes):
    def pairs(items):
        result = {}
        for key, value in items:
            check(key not in result, "duplicate JSON key")
            result[key] = value
        return result

    def invalid_number(_):
        raise CoreError("floating point/nonfinite JSON value")

    try:
        result = json.loads(raw.decode("utf-8"), object_pairs_hook=pairs,
                            parse_float=invalid_number, parse_constant=invalid_number)
        value_guard(result)
        return result
    except CoreError:
        raise
    except (UnicodeError, ValueError, RecursionError) as error:
        raise CoreError("invalid UTF-8 JSON: " + type(error).__name__ + ": " + str(error)) from error


def _frame(value) -> bytes:
    # Typed, length-framed ingredients; never stringify an object for an ID.
    if type(value) is dict:
        body = b"".join(_frame(k) + _frame(value[k]) for k in sorted(value))
        tag = b"o"
    elif type(value) is list:
        body = b"".join(_frame(v) for v in value)
        tag = b"a"
    elif type(value) is str:
        body, tag = value.encode("utf-8"), b"s"
    elif type(value) is bool:
        body, tag = (b"1" if value else b"0"), b"b"
    elif type(value) is int:
        body, tag = str(value).encode("ascii"), b"i"
    else:
        raise CoreError("invalid identity ingredient")
    return tag + str(len(body)).encode("ascii") + b":" + body


def identity(category: str, **ingredients) -> str:
    value_guard(ingredients)
    return category + ":" + digest(_frame([IDENTITY, category, ingredients]))


def file_identity(repository, path, sha):
    return identity("file", repository=repository, path=path, sha256=sha)


def entity_identity(file_id, kind, span):
    return identity("entity", file_id=file_id, kind=kind, span=span)


def site_identity(site):
    return identity("site", **{k: site[k] for k in ("file_id", "kind", "span", "role")})


def relation_identity(relation, context):
    return identity("assessment", site_id=relation["site"]["id"],
                    question=relation["question"], subrole=relation["subrole"],
                    export_name=relation["export_name"], context=context, profile=PROFILE)


def logical_path(path):
    check(type(path) is str and bool(path) and "\\" not in path and ":" not in path,
          "unsafe logical source path")
    check(not PurePosixPath(path).is_absolute() and
          all(p not in {"", ".", ".."} for p in path.split("/")), "unsafe logical source path")
    check(path.endswith((".py", ".pyi")), "captured source path must end in .py or .pyi")
    check(not any(ord(ch) < 32 or ord(ch) == 127 for ch in path), "control character in logical path")


def module_name(path):
    parts = path[:-(4 if path.endswith(".pyi") else 3)].split("/")
    if parts[-1] == "__init__":
        parts.pop()
    return ".".join(parts)


def provider_basis(files):
    return [{k: f[k] for k in ("id", "path", "role", "parse_status")} for f in
            sorted(files, key=lambda f: f["path"].encode("utf-8"))]


def provider_context(value=None):
    """Normalize explicit capture metadata, without probing any filesystem."""
    if value is None:
        value = {"roots": ["."], "precedence": "ORDERED", "unavailable": []}
    check(type(value) is dict and set(value) == {"roots", "precedence", "unavailable"}, "provider context fields")
    roots = value["roots"]
    check(type(roots) is list and 0 < len(roots) <= 64 and all(type(r) is str for r in roots), "provider roots")
    check(len(set(roots)) == len(roots) and type(value["precedence"]) is str and
          value["precedence"] in {"ORDERED", "UNKNOWN"}, "provider precedence")
    for root in roots:
        check(root == "." or (root and not root.startswith("/") and "\\" not in root and ":" not in root
              and all(p not in {"", ".", ".."} for p in root.split("/"))), "unsafe captured root")
    unavailable = value["unavailable"]
    check(type(unavailable) is list and len(unavailable) <= 64, "unavailable provider bound")
    seen = set()
    for row in unavailable:
        check(type(row) is dict and set(row) == {"root", "module", "cause"} and
              all(type(v) is str for v in row.values()), "unavailable provider fields")
        check(row["root"] in roots and row["module"] and all(s.isidentifier() for s in row["module"].split("."))
              and row["cause"] in {"UNREADABLE_CAPTURE", "UNSUPPORTED_CAPTURE", "EXCLUDED_CAPTURE"}, "unavailable provider evidence")
        key = (row["root"], row["module"])
        check(key not in seen, "duplicate unavailable provider")
        seen.add(key)
    return {"roots": list(roots), "precedence": value["precedence"],
            "unavailable": sorted((dict(r) for r in unavailable), key=lambda r: (r["root"], r["module"]))}


def source_view(value=None):
    """Pure-data view validation; syntax alignment belongs to producer/census.

    Authority hashes are custody links, not authorization signatures. Empty
    input selects the original whole-file interpretation under this producer.
    """
    if value is None or value == {}:
        value = dict(policy=SOURCE_VIEW_POLICY, exposure=SOURCE_VIEW_EXPOSURE, authorities=[], files=[])
    check(type(value) is dict and set(value) == {'policy', 'exposure', 'authorities', 'files'}, 'source view fields')
    check(value['policy'] == SOURCE_VIEW_POLICY and value['exposure'] == SOURCE_VIEW_EXPOSURE, 'source view policy')
    check(type(value['authorities']) is list and len(value['authorities']) <= 64 and
          type(value['files']) is list and len(value['files']) <= 4096, 'source view population')
    def original(row, keys):
        check(type(row) is dict and set(row) == keys, 'source view original identity fields')
        if 'exclusions' in keys:
            logical_path(row['path'])
        else:
            path = row['path']
            check(type(path) is str and path and not path.startswith('/') and '\\' not in path and ':' not in path
                  and all(p not in {'', '.', '..'} for p in path.split('/')) and not any(ord(ch) < 32 for ch in path),
                  'source view authority path')
        check(type(row['sha256']) is str and re.fullmatch('[0-9a-f]{64}', row['sha256']) and
              type(row['byte_length']) is int and row['byte_length'] > 0, 'source view original identity')
    for row in value['authorities']:
        original(row, {'path', 'sha256', 'byte_length'})
    total = 0
    for row in value['files']:
        original(row, {'path', 'sha256', 'byte_length', 'exclusions'})
        check(type(row['exclusions']) is list and bool(row['exclusions']), 'empty file view must be omitted')
        previous = -1
        for exclusion in row['exclusions']:
            check(type(exclusion) is dict and set(exclusion) == {'span', 'kind', 'rule', 'reason'}, 'source view exclusion fields')
            span = exclusion['span']
            check(type(span) is list and len(span) == 2 and all(type(n) is int for n in span)
                  and 0 <= span[0] < span[1] <= row['byte_length'], 'source view range bounds')
            check(span[0] >= previous, 'source view duplicate, overlap or noncanonical order')
            previous = span[1]
            check(type(exclusion['kind']) is str and exclusion['kind'] in {'STATEMENT', 'DEFINITION'} and
                  all(type(exclusion[k]) is str and 0 < len(exclusion[k]) <= 1024 for k in ('rule', 'reason')),
                  'source view selector/rule')
            total += 1
    check(total <= 16384, 'source view exclusion capacity')
    for rows in (value['authorities'], value['files']):
        paths = [row['path'] for row in rows]
        check(paths == sorted(set(paths)) and len({p.casefold() for p in paths}) == len(paths),
              'source view duplicate/colliding paths or noncanonical order')
    check(not value['files'] or bool(value['authorities']), 'source view authority required')
    return copy.deepcopy(value)


def source_view_ranges(view, files, raw_files):
    """Validate raw identities/scalars and return ranges by physical file ID."""
    by_path = {f['path']: f for f in files}
    ranges = {}
    for row in source_view(view)['files']:
        check(row['path'] in by_path, 'source view file outside captured input')
        f = by_path[row['path']]
        check(f['parse_status'] == 'PARSED' and all(row[k] == f[k] for k in ('sha256', 'byte_length')),
              'source view raw identity/parse mismatch')
        ranges[f['id']] = [r['span'] for r in row['exclusions']]
        for extent in ranges[f['id']]:
            _span(raw_files[f['id']], extent)
    return ranges


def admitted_segments(extent, exclusions):
    """Original-byte complement only; this does not authorize text features."""
    start, end = extent
    result = []
    for left, right in exclusions:
        if right <= start or left >= end:
            continue
        if start < left:
            result.append([start, left])
        start = max(start, right)
    if start < end:
        result.append([start, end])
    return result


def file_root(path, context):
    matches = [r for r in context["roots"] if r == "." or path.startswith(r + "/")]
    check(bool(matches), "captured file outside declared roots")
    return max(matches, key=lambda r: 0 if r == "." else len(r))


def rooted_module_name(path, context):
    root = file_root(path, context)
    return module_name(path if root == "." else path[len(root) + 1:])


def namespace_portions(name, files, context, build_id):
    """Attributable source-less portions, subject to structural parent selection.

    No source parsing or filesystem lookup. Dynamic effects stay on assessments;
    this helper supplies source/input joins, not an independent resolution oracle.
    """
    check(name and all(p.isidentifier() for p in name.split('.')), 'namespace logical name')
    available, descendants = defaultdict(list), defaultdict(list)
    for f in files:
        root, module = file_root(f['path'], context), rooted_module_name(f['path'], context)
        available[(root, module)].append(f)
        for i in range(1, len(module.split('.'))):
            descendants[(root, '.'.join(module.split('.')[:i]))].append(f['id'])
    missing = {(r['root'], r['module']): r for r in context['unavailable']}
    prefixes = set(descendants)
    for root, module in missing:
        prefixes.update((root, '.'.join(module.split('.')[:i])) for i in range(1, len(module.split('.'))))
    roots = list(context['roots'])
    parts = name.split('.')
    for i in range(1, len(parts) + 1):
        prefix = '.'.join(parts[:i]); selected = []; namespaces = []
        for root in roots:
            rows = available.get((root, prefix), [])
            absent = (root, prefix) in missing
            if rows or absent:
                selected.append((root, rows, absent))
                if context['precedence'] == 'ORDERED': break
            elif (root, prefix) in prefixes:
                namespaces.append(root)
        if i == len(parts):
            if selected and (context['precedence'] == 'ORDERED' or any(rows for _, rows, _ in selected)):
                return []
            return [{'root': root, 'source_root_id': identity('root', build_id=build_id, logical_root=root),
                     'file_ids': sorted(descendants.get((root, name), [])),
                     'unavailable': sorted([{'module': r['module'], 'cause': r['cause']}
                         for r in context['unavailable'] if r['root'] == root and r['module'].startswith(name + '.')], key=canonical)}
                    for root in sorted(set(namespaces))]
        if selected:
            roots = [root for root, rows, _ in selected for f in rows
                     if f['parse_status'] == 'PARSED' and f['path'].endswith(('/__init__.py', '/__init__.pyi'))]
            if context['precedence'] == 'UNKNOWN' and not any(rows for _, rows, _ in selected):
                roots.extend(namespaces)
            roots = list(dict.fromkeys(roots))
        else:
            roots = namespaces
        if not roots: return []
    return []


def framework_context(value=None):
    value = {"catalog": "django-3.2-static-v1", "apps": []} if value is None else value
    check(type(value) is dict and set(value) == {"catalog", "apps"} and
          value["catalog"] == "django-3.2-static-v1" and type(value["apps"]) is list and len(value["apps"]) <= 64,
          "bounded framework context")
    for app in value["apps"]:
        check(type(app) is dict and set(app) == {"name", "label"} and all(type(v) is str for v in app.values())
              and app["label"].isidentifier() and all(p.isidentifier() for p in app["name"].split(".")), "explicit app metadata")
    check(len({canonical(a) for a in value["apps"]}) == len(value["apps"]), "duplicate app metadata")
    return {"catalog": value["catalog"], "apps": sorted(value["apps"], key=canonical)}


def aggregate_context(files, context=None, interpretation=None):
    return identity("context", basis=provider_basis(files), provider_context=provider_context(context),
                    interpretation=interpretation or {}, profile=PROFILE, slice=SLICE)


def target(entity_id, address_kind="ENTITY", locality="LOCAL"):
    return {"address_kind": address_kind, "locality": locality, "id": entity_id}


def site_key(site):
    return (site["file_id"], site["kind"], *site["span"], site["role"])


def request_key(relation):
    return (*site_key(relation["site"]), relation["question"],
            relation["subrole"], relation["export_name"])


def object_schema(properties, optional=()):
    return {"type": "object", "properties": properties,
            "required": [k for k in properties if k not in optional], "additionalProperties": False}


S = {"type": "string"}
B = {"type": "boolean"}
N = {"type": "integer", "minimum": 0}
SPAN = {"type": "array", "items": N, "minItems": 2, "maxItems": 2}
STRINGS = {"type": "array", "items": S}
REF = object_schema({"id": S, "address_kind": {"enum": ["ENTITY", "PROVIDER_SYMBOL"]},
                     "locality": {"enum": ["LOCAL", "PROJECT_EXCLUDED", "EXTERNAL"]}})
SITE = object_schema({"id": S, "file_id": S, "kind": {"enum": ["CALL", "IMPORT", "BASE"]},
                      "span": SPAN, "role": {"type": "string", "pattern": "^(CALL|(?:IMPORT_ITEM|FROM_ITEM|STAR_ITEM|BASE):[0-9]+)$"}, "owner_id": S, "evaluation_owner_id": S,
                      "evaluation_role": {"enum": ["BODY", "DEFAULT", "DECORATOR", "BASE", "CLASS_KEYWORD", "COMPREHENSION", "FIRST_ITERABLE", "DEFERRED_ANNOTATION", "DEFERRED_TYPE_PARAMETER", "DEFERRED_TYPE_ALIAS"]}, "text": S})
ENTITY = object_schema({"id": S, "file_id": S, "kind": {"enum": ["MODULE", "TYPE", "EXECUTABLE", "PARAMETER"]},
                        "native_kind": S, "name": S, "span": SPAN, "name_span": SPAN,
                        "owner_id": S, "availability": {"enum": ["AVAILABLE", "PRESENT_UNAVAILABLE"]},
                        "parameter_kind": {"enum": ["POSITIONAL_ONLY", "POSITIONAL_OR_KEYWORD", "VAR_POSITIONAL", "KEYWORD_ONLY", "VAR_KEYWORD"]}},
                       optional=("owner_id", "name_span", "parameter_kind"))
RELATION = object_schema({
    "id": S, "site": SITE, "kind": {"enum": ["IMPORTS", "INVOKES_DECLARED", "EXTENDS", "FRAMEWORK_RELATION"]},
    "question": {"enum": ["IMPORT_TARGET", "CALLABLE_DECLARATION", "BASE_DECLARATION", "MODEL_RELATION_TARGET"]},
    "subrole": S, "export_name": S, "context_id": S, "requested": B, "attempted": B,
    "status": {"enum": ["RESOLVED_LOCAL", "RESOLVED_EXTERNAL", "RESOLVED_PROJECT_EXCLUDED",
                          "AMBIGUOUS", "RECOVERED_PARTIAL", "UNRESOLVED", "NOT_ATTEMPTED", "NOT_APPLICABLE"]},
    "completeness": {"enum": ["COMPLETE_WITHIN_CONTEXT", "PARTIAL", "UNKNOWN"]},
    "unknown_remainder": B, "candidates": {"type": "array", "items": REF}, "target": REF,
    "cause": S, "guard": {"enum": ["UNCONDITIONAL", "UNSUPPORTED_CONTEXT", "CONDITIONAL", "TYPE_CHECKING", "RUNTIME_BRANCH", "TYPE_CONDITION_UNKNOWN"]},
    "type_purpose": {"enum": ["RUNTIME", "TYPE_ONLY", "UNKNOWN"]}, "route": {"enum": ["", "PROVIDER", "DIRECT_SUBMODULE", "UNKNOWN"]}, "route_complete": B,
    "provider_name": S, "binding": REF, "binding_span": SPAN,
    "export_names": STRINGS, "export_complete": B,
    "evidence_channel": S, "framework": object_schema({"declaring_model_id": S, "relationship_kind": S,
        "component_role": {"enum": ["MAIN", "THROUGH"]}, "target_span": SPAN, "raw_target": S,
        "recognition": {"enum": ["RELATIONSHIP", "PARTIAL_RELATIONSHIP", "UNKNOWN", "NOT_APPLICABLE"]}, "catalog_symbol": S})},
    optional=("target", "binding", "binding_span", "export_names", "export_complete", "framework"))
FILE = object_schema({"id": S, "path": S, "role": S, "origin": {"enum": ["CAPTURED_FILE", "RAW_GIT"]},
                      "sha256": S, "byte_length": N, "bytes_base64": S,
                      "capture_status": {"const": "CAPTURED"}, "parse_status": {"enum": ["PARSED", "FAILED", "UNSUPPORTED"]},
                      "cause": S, "encoding": S, "source_root_id": S, "membership_id": S})
DATA_PROVIDER = object_schema({"id": S, "file_id": S, "module_id": S, "name": S,
                          "kind": {"const": "DATA"}, "locality": {"const": "LOCAL"},
                          "availability": {"const": "AVAILABLE"}, "span": SPAN,
                          "name_span": SPAN, "input_id": S})
NAMESPACE_PROVIDER = object_schema({"id": S, "name": S, "kind": {"const": "NAMESPACE"},
    "locality": {"const": "LOCAL"}, "availability": {"const": "AVAILABLE"}, "input_id": S,
    "portions": {"type": "array", "minItems": 1, "items": object_schema({"root": S,
        "source_root_id": S, "file_ids": STRINGS,
        "unavailable": {"type": "array", "items": object_schema({"module": S, "cause": S})}})}})
PROVIDER = {"oneOf": [DATA_PROVIDER, NAMESPACE_PROVIDER]}

SCHEMA = {"$schema": "https://json-schema.org/draft/2020-12/schema",
          **object_schema({
              "analysis": object_schema({"contract": {"const": CONTRACT}, "profile": {"const": PROFILE},
                  "slice": {"const": SLICE}, "language": {"const": "PYTHON"}, "identity_policy": {"const": IDENTITY},
                  "implementation": {"enum": list(SUPPORTED_PRODUCERS)}, "repository": S, "context_id": S,
                  "source_mode": {"enum": ["CAPTURED_FILE", "RAW_GIT"]}, "runtime": {"type": "object"},
                  "grammar": {"const": "HOST_UNOPTIMIZED"}, "qualification": {"const": "WP3_BOUNDED_NOT_PROFILE_QUALIFIED"},
                  "provider_context": {"type": "object"}, "interpretation": {"type": "object"},
                  "capacity": object_schema({k: {"type": "integer", "minimum": 1, "maximum": v} for k, v in capacity_config().record().items()}),
                  "optional_capabilities": {"type": "object"}, "limitations": STRINGS}),
              **{family: {"type": "array", "items": {"type": "object"}} for family in FAMILIES}})}
SCHEMA["properties"]["source_files"]["items"] = FILE
SCHEMA["properties"]["entities"]["items"] = ENTITY
SCHEMA["properties"]["relations"]["items"] = RELATION
SCHEMA["properties"]["invocation_sites"]["items"] = object_schema({"site": SITE, "assessment_ids": STRINGS, "callee_span": SPAN})
SCHEMA["properties"]["analysis"]["properties"]["runtime"] = object_schema({"implementation": {"const": "CPython"}, "version": {"const": ".".join(map(str, SELECTED_RUNTIME))}, "build": S, "host_policy": {"const": HOST_POLICY}})
SCHEMA["properties"]["analysis"]["properties"]["optional_capabilities"] = object_schema({name: {"const": "NOT_SELECTED"} for name in OPTIONAL})
SCHEMA["properties"]["analysis"]["properties"]["provider_context"] = object_schema({
    "roots": STRINGS, "precedence": {"enum": ["ORDERED", "UNKNOWN"]},
    "unavailable": {"type": "array", "items": object_schema({"root": S, "module": S,
        "cause": {"enum": ["UNREADABLE_CAPTURE", "UNSUPPORTED_CAPTURE", "EXCLUDED_CAPTURE"]}})}})
SCHEMA["properties"]["analysis"]["properties"]["interpretation"] = object_schema({
    "call_member_policy": {"const": CALL_MEMBER_POLICY},
    "namespace_policy": {"const": NAMESPACE_POLICY},
    "source_view": object_schema({"policy": {"const": SOURCE_VIEW_POLICY},
        "exposure": {"const": SOURCE_VIEW_EXPOSURE},
        "authorities": {"type": "array", "items": object_schema({"path": S, "sha256": S, "byte_length": N})},
        "files": {"type": "array", "items": object_schema({"path": S, "sha256": S, "byte_length": N,
            "exclusions": {"type": "array", "minItems": 1, "items": object_schema({"span": SPAN,
                "kind": {"enum": ["STATEMENT", "DEFINITION"]}, "rule": S, "reason": S})}})}}),
    "frontend_policy": {"const": FRONTEND_POLICY},
    "catalog_effect_policy": {"const": CATALOG_EFFECT_POLICY},
    "annotation_policy": {"const": "PY314_DEFERRED_NOT_QUALIFIED"}, "future_annotations": STRINGS,
    "guard_policy": {"const": "PY314_USE_AND_BINDING_PURPOSE_V4_PRIVATE_EAGER_EXPORT"}, "framework_context": object_schema({
        "catalog": {"const": "django-3.2-static-v1"}, "apps": {"type": "array", "items": object_schema({"name": S, "label": S})}})}, optional=("namespace_policy", "source_view", "call_member_policy"))
_DETAIL_SCHEMAS = {
    "repository_snapshots": object_schema({"repository": S, "source_mode": {"enum": ["CAPTURED_FILE", "RAW_GIT"]},
        "input_basis": {"type": "array", "items": object_schema({"id": S, "path": S, "role": S, "parse_status": S})},
        "git": object_schema({"commit": S, "tree": S, "entries": {"type": "array", "items": object_schema({
            "path": S, "role": S, "blob_id": S, "mode": {"enum": ["100644", "100755"]}, "sha256": S, "byte_length": N})}})}, optional=("git",)),
    "framework_candidates": object_schema({"site_id": S, "declaring_class_id": S,
        "classification": {"enum": ["RELATIONSHIP", "PARTIAL_RELATIONSHIP", "UNKNOWN", "NOT_APPLICABLE"]}, "catalog_symbol": S,
        "provenance": object_schema({"constructor_candidates": STRINGS, "constructor_causes": STRINGS,
            "owner_status": {"enum": ["SOURCE_BACKED", "PARTIAL", "UNPROVEN"]}, "owner_causes": STRINGS}),
        "cause": S, "assessment_ids": STRINGS, "catalog_imports": {"type": "array", "items": object_schema({
            "file_id": S, "span": SPAN, "import_path": S})}}),
    "build_units": object_schema({"id": S, "provider_symbols": {"type": "array", "items": PROVIDER}}),
    "source_roots": object_schema({"id": S, "build_unit_id": S, "path": S}),
    "scope_decisions": object_schema({"file_id": S, "analysis": {"const": "ADMITTED"}, "projection": {"enum": ["ELIGIBLE_ROLE", "ROLE_EXCLUDED"]}}),
    "types": object_schema({"entity_id": S, "owner_id": S}),
    "executables": object_schema({"entity_id": S, "owner_id": S, "parameter_ids": STRINGS}),
    "diagnostics": object_schema({"id": S, "site_id": S, "span": SPAN, "severity": {"const": "INFO"}, "code": S, "message": S}),
    "coverage": object_schema({"calls": N, "imports": N, "bases": N, "requests": N, "parsed_files": N, "input_files": N,
        "framework_candidates": N, "framework_components": N,
        "status": {"enum": ["DEGRADED", COMPLETE_SCOPE]}}),
}
for _family, _schema in _DETAIL_SCHEMAS.items():
    SCHEMA["properties"][_family]["items"] = _schema
for _family in OPTIONAL:
    SCHEMA["properties"][_family]["maxItems"] = 0
SCHEMA['allOf'] = [{'if': {'properties': {'analysis': {'properties': {
    'implementation': {'enum': [NAMESPACE_IMPLEMENTATION, VIEW_IMPLEMENTATION, IMPLEMENTATION]}}}}},
    'then': {'properties': {'analysis': {'properties': {'interpretation': {'required': ['namespace_policy']}}}}},
    'else': {'properties': {
        'analysis': {'properties': {'interpretation': {'properties': {'namespace_policy': False}}}},
        'build_units': {'items': {'properties': {'provider_symbols': {'items': DATA_PROVIDER}}}}}}},
    {'if': {'properties': {'analysis': {'properties': {'implementation': {'enum': [VIEW_IMPLEMENTATION, IMPLEMENTATION]}}}}},
     'then': {'properties': {'analysis': {'properties': {'interpretation': {'required': ['source_view']}}}}},
     'else': {'properties': {'analysis': {'properties': {'interpretation': {'properties': {'source_view': False}}}}}}},
    {'if': {'properties': {'analysis': {'properties': {'implementation': {'const': IMPLEMENTATION}}}}},
     'then': {'properties': {'analysis': {'properties': {'interpretation': {'required': ['call_member_policy']}}}}},
     'else': {'properties': {'analysis': {'properties': {'interpretation': {'properties': {'call_member_policy': False}}}}}}}]


def _index(records, key="id"):
    result = {}
    for record in records:
        identifier = record[key]
        if identifier in result:
            check(canonical(result[identifier]) == canonical(record), "conflicting equal identity")
            raise CoreError("duplicate record identity")
        result[identifier] = record
    return result


def _span(raw, span):
    start, end = span
    check(type(start) is int and type(end) is int and 0 <= start <= end <= len(raw), "invalid byte span")
    try:
        # validate_bundle already checks each parsed source's full UTF-8 once.
        # Continuation bytes cannot be scalar boundaries; no prefix copy/cache.
        check(all(offset == len(raw) or raw[offset] & 0xC0 != 0x80 for offset in (start, end)),
              "span does not lie on original UTF-8 scalar boundaries")
        return raw[start:end].decode("utf-8")
    except UnicodeError as error:
        raise CoreError("span does not lie on original UTF-8 scalar boundaries") from error


@lru_cache(maxsize=4)
def _checked_schema(schema_bytes, validator_class, identity_bytes):
    """Cache metaschema checks only, keyed by immutable exact bytes and class."""
    validator_class.check_schema(json.loads(schema_bytes))


def validate_bundle(raw: bytes, expectations=None, *, capacity=None) -> tuple[dict, dict]:
    """Validate independently read bytes; source census is optional explicit input.

    Without independently supplied expectations, no source-completeness claim is
    made. Embedded coverage is reconciled, but is not an independent oracle.
    """
    cap = capacity_config(capacity)
    check(len(raw) <= cap.package_bytes, "semantic bundle exceeds explicit capacity")
    validator = validator_identity()
    from jsonschema import Draft202012Validator
    bundle = strict_json(raw)
    guarded_bytes = _canonical_guarded(bundle)
    _checked_schema(_schema_material()[0], Draft202012Validator, canonical(validator))
    error = next(Draft202012Validator(SCHEMA).iter_errors(bundle), None)
    check(error is None, "common schema: " + (error.message if error is not None else ""))
    check(raw == guarded_bytes, "bundle bytes are not canonical")
    del guarded_bytes
    descriptor = _producer_descriptor(bundle['analysis'])
    a = bundle["analysis"]
    declared_cap = capacity_config(a["capacity"])
    check(len(bundle["source_files"]) <= min(cap.files, declared_cap.files), "source count exceeds capacity")
    check(sum(f["byte_length"] for f in bundle["source_files"]) <= min(cap.source_bytes, declared_cap.source_bytes), "source bytes exceed capacity")
    check(all(f["byte_length"] <= min(cap.file_bytes, declared_cap.file_bytes) for f in bundle["source_files"]), "source file exceeds capacity")
    check(len(raw) <= declared_cap.package_bytes, "bundle exceeds declared capacity")
    context = provider_context(a["provider_context"])
    check(a["provider_context"] == context, "noncanonical provider context")
    interpretation = a["interpretation"]
    current_namespace = a['implementation'] in {NAMESPACE_IMPLEMENTATION, VIEW_IMPLEMENTATION, IMPLEMENTATION}
    current_view = a['implementation'] in {VIEW_IMPLEMENTATION, IMPLEMENTATION}
    current_members = a['implementation'] == IMPLEMENTATION
    check(set(interpretation) == {"frontend_policy", "catalog_effect_policy", "annotation_policy", "future_annotations", "guard_policy", "framework_context"} | ({'namespace_policy'} if current_namespace else set()) | ({'source_view'} if current_view else set()) | ({'call_member_policy'} if current_members else set()) and
          interpretation["frontend_policy"] == FRONTEND_POLICY and
          interpretation["catalog_effect_policy"] == CATALOG_EFFECT_POLICY and
          interpretation["annotation_policy"] == "PY314_DEFERRED_NOT_QUALIFIED" and
          type(interpretation["future_annotations"]) is list, "native interpretation record")
    check(not current_namespace or interpretation['namespace_policy'] == NAMESPACE_POLICY, 'namespace interpretation policy')
    check(not current_members or interpretation['call_member_policy'] == CALL_MEMBER_POLICY, 'call member interpretation policy')
    check(current_namespace or all(r['cause'] != 'EXCLUDED_CAPTURE' for r in context['unavailable']),
          'excluded provider evidence requires namespace producer')
    check(interpretation["framework_context"] == framework_context(interpretation["framework_context"]), "framework interpretation context")
    check(a["runtime"]["implementation"] == "CPython" and
          a["runtime"]["version"] == ".".join(map(str, SELECTED_RUNTIME)) and
          a["runtime"]["host_policy"] == HOST_POLICY, "unsupported producer runtime")
    check(a["optional_capabilities"] == {name: "NOT_SELECTED" for name in OPTIONAL}, "optional capability state")
    for family in OPTIONAL:
        check(not bundle[family], "unselected optional family contains facts")
    if expectations is not None:
        check("inputs" in expectations, "independent input inventory not supplied")
        check(Counter(tuple(f[k] for k in INPUT_INVENTORY_FIELDS) for f in bundle["source_files"])
              == Counter(expectations["inputs"]), "independent input inventory mismatch")
        check(expectations.get("provider_context") == canonical(context), "independent provider context mismatch")
        check(expectations.get("interpretation") == canonical(interpretation), "independent interpretation mismatch")
    files = _index(bundle["source_files"])
    check(bool(files), "no captured inputs")
    check(bundle["scope_decisions"] == [{"file_id": f["id"], "analysis": "ADMITTED",
          "projection": "ELIGIBLE_ROLE" if f["role"] == "APPLICATION" else "ROLE_EXCLUDED"}
          for f in files.values()], "source role/scope decision mismatch")
    check(a["context_id"] == aggregate_context(list(files.values()), context, interpretation), "context basis mismatch")
    check(interpretation["future_annotations"] == sorted(set(interpretation["future_annotations"])) and
          all(fid in files for fid in interpretation["future_annotations"]), "future interpretation source join")
    repository = a["repository"]
    build_id = identity("build", repository=repository, source_mode=a["source_mode"])
    roots = {path: identity("root", build_id=build_id, logical_root=path) for path in context["roots"]}
    check(len(bundle["build_units"]) == 1 and bundle["build_units"][0]["id"] == build_id, "build join")
    check(bundle["source_roots"] == [{"id": roots[path], "build_unit_id": build_id, "path": path}
                                    for path in context["roots"]], "root join")
    snapshots = bundle["repository_snapshots"]
    check(len(snapshots) == 1, "repository snapshot population")
    snapshot = snapshots[0]
    check({k: v for k, v in snapshot.items() if k != "git"} == {
        "repository": repository, "source_mode": a["source_mode"],
        "input_basis": provider_basis(list(files.values()))}, "capture basis mismatch")
    check(("git" in snapshot) == (a["source_mode"] == "RAW_GIT"), "Git source provenance shape")
    if expectations is not None:
        check(expectations.get("git_provenance", b"") == (canonical(snapshot["git"]) if "git" in snapshot else b""),
              "independent Git input inventory mismatch")
    raw_files = {}
    seen_paths = set()
    for f in files.values():
        logical_path(f["path"])
        check(f["origin"] == a["source_mode"], "source origin mismatch")
        check(f["path"] not in seen_paths, "duplicate source path")
        seen_paths.add(f["path"])
        check(f["role"] in {"APPLICATION", "TEST", "CONFIGURATION", "MANAGEMENT", "MIGRATION", "GENERATED", "RESOLUTION_ONLY"}, "source role")
        check(f["source_root_id"] == roots[file_root(f["path"], context)], "file/root mismatch")
        check(f["membership_id"] == identity("membership", file_id=f["id"], context=a["context_id"], role=f["role"]), "membership identity")
        try:
            content = base64.b64decode(f["bytes_base64"], validate=True)
        except ValueError as error:
            raise CoreError("source base64") from error
        check(digest(content) == f["sha256"] and len(content) == f["byte_length"], "source byte custody")
        check(f["id"] == file_identity(repository, f["path"], f["sha256"]), "file identity")
        if f["parse_status"] != "PARSED":
            check(bool(f["cause"]), "failed input lacks cause")
        else:
            try:
                content.decode("utf-8")
            except UnicodeError as error:
                raise CoreError("parsed source is not original UTF-8") from error
        raw_files[f["id"]] = content
    if "git" in snapshot:
        git = snapshot["git"]
        import re
        check(all(re.fullmatch(r"[0-9a-f]{40}|[0-9a-f]{64}", git[k]) for k in ("commit", "tree"))
              and len(git["commit"]) == len(git["tree"]), "adopted Git commit/tree IDs")
        entries = _index(git["entries"], "path")
        check(set(entries) == seen_paths, "Git selected path inventory mismatch")
        for f in files.values():
            entry = entries[f["path"]]
            check(all(entry[k] == f[k] for k in ("path", "role", "sha256", "byte_length")), "Git source custody join")
            check(entry["blob_id"] == git_object_id("blob", raw_files[f["id"]], len(git["commit"])), "Git raw blob identity")
    view_ranges = source_view_ranges(interpretation['source_view'], list(files.values()), raw_files) if current_view else {}

    def admitted_anchor(fid, extent, *, enclosing=False):
        for left, right in view_ranges.get(fid, []):
            if extent[0] < right and left < extent[1]:
                check(enclosing and extent[0] <= left and right <= extent[1] and
                      (extent != [left, right] or enclosing == 'MODULE'),
                      'authored fact intersects excluded source subtree')

    entities = _index(bundle["entities"])
    modules = {}
    for e in entities.values():
        check(e["file_id"] in files and files[e["file_id"]]["parse_status"] == "PARSED", "entity source join")
        raw_source = raw_files[e["file_id"]]
        _span(raw_source, e["span"])
        admitted_anchor(e['file_id'], e['span'], enclosing='MODULE' if e['kind'] == 'MODULE' else e['kind'] in {'TYPE', 'EXECUTABLE'})
        if 'name_span' in e:
            admitted_anchor(e['file_id'], e['name_span'])
        check(e["id"] == entity_identity(e["file_id"], e["kind"], e["span"]), "entity identity")
        check(e["native_kind"] in {"MODULE": {"MODULE"}, "TYPE": {"CLASS"},
              "EXECUTABLE": {"FUNCTION", "ASYNC_FUNCTION", "LAMBDA"}, "PARAMETER": {"PARAMETER"}}[e["kind"]], "native declaration kind")
        check(("parameter_kind" in e) == (e["kind"] == "PARAMETER"), "parameter kind evidence")
        if e["kind"] == "MODULE":
            check("owner_id" not in e and e["span"] == [0, len(raw_source)] and
                  e["native_kind"] == "MODULE" and e["name"] == rooted_module_name(files[e["file_id"]]["path"], context), "physical MODULE shape")
            check(e["file_id"] not in modules, "duplicate physical MODULE")
            modules[e["file_id"]] = e["id"]
        else:
            anonymous = e["native_kind"] == "LAMBDA"
            check("owner_id" in e and e["owner_id"] in entities and
                  ((not e["name"] and "name_span" not in e) if anonymous else "name_span" in e), "missing native owner/name")
            owner = entities[e["owner_id"]]
            check(owner["file_id"] == e["file_id"] and owner["span"][0] <= e["span"][0] <= e["span"][1] <= owner["span"][1], "owner source containment")
            allowed = {"PARAMETER": {"EXECUTABLE"}, "EXECUTABLE": {"MODULE", "TYPE", "EXECUTABLE"}, "TYPE": {"MODULE", "TYPE", "EXECUTABLE"}}
            check(owner["kind"] in allowed[e["kind"]], "illegal native owner kind")
            if not anonymous:
                check(e["span"][0] <= e["name_span"][0] <= e["name_span"][1] <= e["span"][1], "name extent")
                check(unicodedata.normalize("NFKC", _span(raw_source, e["name_span"])) == e["name"], "declaration name/source disagreement")
        seen = {e["id"]}
        parent = e
        while "owner_id" in parent:
            check(parent["owner_id"] in entities and parent["owner_id"] not in seen, "cyclic/missing native owner")
            seen.add(parent["owner_id"])
            parent = entities[parent["owner_id"]]
        check(parent["kind"] == "MODULE", "native ownership has no module root")
    check(set(modules) == {f["id"] for f in files.values() if f["parse_status"] == "PARSED"}, "missing/extra physical modules")
    types = _index(bundle["types"], "entity_id")
    functions = _index(bundle["executables"], "entity_id")
    check(set(types) == {e["id"] for e in entities.values() if e["kind"] == "TYPE"}, "type detail join")
    check(set(functions) == {e["id"] for e in entities.values() if e["kind"] == "EXECUTABLE"}, "function detail join")
    for details in (types, functions):
        for eid, d in details.items():
            check(d["owner_id"] == entities[eid]["owner_id"], "entity/detail owner disagreement")
    parameters_by_owner = defaultdict(list)
    for e in entities.values():
        if e['kind'] == 'PARAMETER':
            parameters_by_owner[e['owner_id']].append(e)
    for eid, d in functions.items():
        parameters = sorted(parameters_by_owner[eid], key=lambda e: e["span"])
        check(d["parameter_ids"] == [p["id"] for p in parameters], "parameter order/join")
    providers = _index(bundle["build_units"][0]["provider_symbols"])
    for p in providers.values():
        if p['kind'] == 'NAMESPACE':
            check(current_namespace, 'namespace provider requires current descriptor')
            check(p['input_id'] == build_id, 'namespace input join')
            portions = namespace_portions(p['name'], list(files.values()), context, build_id)
            check(bool(portions) and p['portions'] == portions, 'namespace portion/source/root selection join')
            check(p['id'] == identity('provider', input_id=build_id, name=p['name'], kind='NAMESPACE',
                                     portions=portions), 'namespace provider identity')
            continue
        check(p["file_id"] in modules and p["module_id"] == modules[p["file_id"]] and p["input_id"] == build_id, "provider source/input join")
        check(p["span"][0] <= p["name_span"][0] <= p["name_span"][1] <= p["span"][1], "provider name extent")
        _span(raw_files[p["file_id"]], p["span"])
        admitted_anchor(p['file_id'], p['span'])
        check(unicodedata.normalize("NFKC", _span(raw_files[p["file_id"]], p["name_span"])) == p["name"], "DATA source anchor")
        check(p["id"] == identity("provider", input_id=build_id, file_id=p["file_id"], name=p["name"], kind=p["kind"], span=p["span"]), "provider identity")

    def reference(ref, question):
        index = entities if ref["address_kind"] == "ENTITY" else providers
        check(ref["id"] in index, "dangling target reference")
        item = index[ref["id"]]
        check(ref["locality"] == (item.get("locality", "LOCAL")), "target locality disagreement")
        kind = item["kind"]
        check(question != "CALLABLE_DECLARATION" or kind in {"EXECUTABLE", "TYPE"}, "noncallable target")
        check(question != "BASE_DECLARATION" or kind == "TYPE", "nonclass base target")
        check(question not in {"MODEL_RELATION_TARGET", "MAIN", "THROUGH"} or kind == "TYPE", "nonmodel target kind")
        check(question != "MODULE_SELECTION" or kind in {"MODULE", "NAMESPACE"}, "nonmodule provider selection")
        return item

    sites = {}
    def audit_site(site):
        if site['id'] in sites:
            check(sites[site['id']] == site, "conflicting source site")
            return
        check(site["file_id"] in files, "site/file join")
        check(site["id"] == site_identity(site), "site identity")
        check((site["role"] == "CALL") == (site["kind"] == "CALL"), "site role/kind mismatch")
        check(site["role"].startswith("BASE:") == (site["kind"] == "BASE"), "base role/kind mismatch")
        check(_span(raw_files[site["file_id"]], site["span"]) == site["text"], "site/source slice disagreement")
        admitted_anchor(site['file_id'], site['span'])
        for key in ("owner_id", "evaluation_owner_id"):
            check(site[key] in entities, "missing site owner")
            owner = entities[site[key]]
            check(owner["kind"] in {"MODULE", "TYPE", "EXECUTABLE"} and owner["file_id"] == site["file_id"] and
                  owner["span"][0] <= site["span"][0] <= site["span"][1] <= owner["span"][1], "site owner/source disagreement")
        sites[site["id"]] = site

    relations = _index(bundle["relations"])
    requests = Counter()
    for r in relations.values():
        audit_site(r["site"])
        check(r["context_id"] == a["context_id"] and r["id"] == relation_identity(r, a["context_id"]), "assessment context/identity")
        requests[request_key(r)] += 1
        check(r["requested"] is True, "missing request obligation")
        if r["question"] == "IMPORT_TARGET":
            check(r["site"]["kind"] == "IMPORT" and r["kind"] == "IMPORTS" and r["subrole"] in {"MODULE_SELECTION", "EXPORT_LOOKUP"}, "import question/kind")
            check(bool(r["export_name"]) == (r["subrole"] == "EXPORT_LOOKUP"), "import export-name key")
            check(bool(r["route"]) and r["evidence_channel"] == "SOURCE_IMPORT", "import evidence channel/route")
        elif r["question"] == "CALLABLE_DECLARATION":
            check(r["site"]["kind"] == "CALL" and r["kind"] == "INVOKES_DECLARED" and not r["subrole"] and not r["export_name"], "call question/kind")
            check(not r["route"] and r["evidence_channel"] == "STATIC_CALL_PROVENANCE", "call evidence channel/route")
        elif r["question"] == "BASE_DECLARATION":
            check(r["site"]["kind"] == "BASE" and r["kind"] == "EXTENDS" and
                  not r["subrole"] and not r["export_name"] and not r["route"] and
                  r["evidence_channel"] == "SOURCE_BASE", "base question/kind/channel")
            check(entities[r["site"]["owner_id"]]["kind"] == "TYPE" and
                  entities[r["site"]["owner_id"]]["owner_id"] == r["site"]["evaluation_owner_id"] and
                  r["site"]["evaluation_role"] == "BASE", "base class/evaluation owner")
        else:
            check(r["site"]["kind"] == "CALL" and r["kind"] == "FRAMEWORK_RELATION" and
                  r["subrole"] in {"MAIN", "THROUGH"} and not r["export_name"] and not r["route"] and
                  r["evidence_channel"] == "DJANGO_CATALOG_AND_SOURCE" and "framework" in r, "framework question/kind/channel")
            f = r["framework"]
            check(f["declaring_model_id"] == r["site"]["owner_id"] and
                  entities[f["declaring_model_id"]]["kind"] == "TYPE" and
                  f["component_role"] == r["subrole"], "framework declaring class/component join")
            check(r["site"]["span"][0] <= f["target_span"][0] <= f["target_span"][1] <= r["site"]["span"][1]
                  and _span(raw_files[r["site"]["file_id"]], f["target_span"]) == f["raw_target"], "framework target source anchor")
            check((f["recognition"] in {"RELATIONSHIP", "PARTIAL_RELATIONSHIP"}) == bool(f["relationship_kind"]), "framework recognition kind")
            if f["recognition"] in {"RELATIONSHIP", "PARTIAL_RELATIONSHIP"}:
                check(f["relationship_kind"] in {"ForeignKey", "OneToOneField", "ManyToManyField"} and
                      f["catalog_symbol"] == "django.db.models." + f["relationship_kind"], "relationship catalog symbol")
        check(("framework" in r) == (r["question"] == "MODEL_RELATION_TARGET"), "framework evidence shape")
        check(r["guard"] != "TYPE_CHECKING" or r["type_purpose"] == "TYPE_ONLY", "type-only guard purpose mismatch")
        check(r["guard"] != "TYPE_CONDITION_UNKNOWN" or r["type_purpose"] == "UNKNOWN", "unknown guard purpose mismatch")
        if r["status"] == "NOT_APPLICABLE":
            check(r["question"] == "MODEL_RELATION_TARGET" and r["framework"]["recognition"] == "NOT_APPLICABLE"
                  and not r["unknown_remainder"], "invalid not-applicable classification")
        is_star_selection = r["site"]["role"].startswith("STAR_ITEM:") and r["subrole"] == "MODULE_SELECTION"
        check(("export_names" in r) == is_star_selection and ("export_complete" in r) == is_star_selection,
              "star export inventory shape")
        refs = ([r["target"]] if "target" in r else r["candidates"])
        for ref in refs:
            reference(ref, r["subrole"] or r["question"])
        check(len({canonical(t) for t in refs}) == len(refs), "duplicate candidate")
        if r["status"].startswith("RESOLVED_"):
            check("target" in r and not r["candidates"] and not r["unknown_remainder"] and
                  r["completeness"] == "COMPLETE_WITHIN_CONTEXT" and r["attempted"] and
                  r["status"] == "RESOLVED_" + r["target"]["locality"], "invalid resolved carrier")
        else:
            check("target" not in r, "target on nonresolved carrier")
            count = len(r["candidates"])
            if r["status"] == "AMBIGUOUS":
                check(count >= 2 and r["attempted"], "invalid ambiguous carrier")
            elif r["status"] == "RECOVERED_PARTIAL":
                check(count == 1 and r["unknown_remainder"] and r["attempted"], "invalid partial carrier")
            else:
                check(count == 0 and bool(r["cause"]), "unknown/unattempted carrier")
                check(r["attempted"] == (r["status"] != "NOT_ATTEMPTED"), "attempted flag")
                if r["status"] == "NOT_ATTEMPTED":
                    check(r["unknown_remainder"] and r["completeness"] == "UNKNOWN", "unattempted completeness")
            if r["unknown_remainder"]:
                check(r["completeness"] in {"UNKNOWN", "PARTIAL"} and bool(r["cause"]), "unknown/completeness")
            else:
                check(r["completeness"] == "COMPLETE_WITHIN_CONTEXT", "complete carrier")
        check(("binding" in r) == ("binding_span" in r), "binding evidence shape")
        if "binding" in r:
            binding = r["binding"]
            check(binding["address_kind"] == "ENTITY" and binding["locality"] == "LOCAL" and
                  binding["id"] in entities and entities[binding["id"]]["kind"] == "PARAMETER", "parameter binding reference")
            scope = entities[r["site"]["evaluation_owner_id"]]
            ancestors = {scope["id"]}
            while "owner_id" in scope:
                scope = entities[scope["owner_id"]]
                ancestors.add(scope["id"])
            check(entities[binding["id"]]["owner_id"] in ancestors, "parameter binding scope")
            check("binding_span" in r and unicodedata.normalize("NFKC", _span(raw_files[r["site"]["file_id"]], r["binding_span"])) == entities[binding["id"]]["name"], "binding source evidence")
    check(all(n == 1 for n in requests.values()), "duplicate terminal request")
    invocations = bundle["invocation_sites"]
    call_ids = set()
    for call in invocations:
        site = call["site"]
        audit_site(site)
        check(site["kind"] == "CALL" and len(call["assessment_ids"]) == 1, "call/assessment shape")
        rid = call["assessment_ids"][0]
        check(rid in relations and relations[rid]["site"] == site and relations[rid]["question"] == "CALLABLE_DECLARATION", "call assessment join")
        check(site["span"][0] <= call["callee_span"][0] < call["callee_span"][1] <= site["span"][1], "callee extent")
        _span(raw_files[site["file_id"]], call["callee_span"])
        check(site["id"] not in call_ids, "duplicate call site")
        call_ids.add(site["id"])
    check(call_ids == {r["site"]["id"] for r in relations.values() if r["question"] == "CALLABLE_DECLARATION"}, "call site population")
    framework_candidates = _index(bundle["framework_candidates"], "site_id")
    framework_relations = {r["id"]: r for r in relations.values() if r["question"] == "MODEL_RELATION_TARGET"}
    imports_by_anchor = defaultdict(list)
    for r in relations.values():
        if r['question'] == 'IMPORT_TARGET':
            imports_by_anchor[(r['site']['file_id'], *r['site']['span'])].append(r)
    component_ids = []
    for sid, candidate in framework_candidates.items():
        check(sid in call_ids and sites[sid]["owner_id"] == candidate["declaring_class_id"] and
              entities[candidate["declaring_class_id"]]["kind"] == "TYPE", "framework candidate source join")
        rows = [framework_relations.get(rid) for rid in candidate["assessment_ids"]]
        check(bool(rows) and all(row is not None and row["site"]["id"] == sid for row in rows), "framework component join")
        check([r["subrole"] for r in rows] in [["MAIN"], ["MAIN", "THROUGH"]], "framework component roles")
        provenance = candidate["provenance"]
        apis, constructor_causes = provenance["constructor_candidates"], provenance["constructor_causes"]
        owner_status, owner_causes = provenance["owner_status"], provenance["owner_causes"]
        for values in (apis, constructor_causes, owner_causes):
            check(values == sorted(set(values)) and all(values), "framework provenance set")
        allowed = {"django.db.models." + name for name in ("Model", "ForeignKey", "OneToOneField", "ManyToManyField",
                   "CharField", "IntegerField", "BooleanField", "DateTimeField", "TextField")} | {"django.apps.AppConfig", "typing.TYPE_CHECKING"}
        check(set(apis) <= allowed and candidate["catalog_symbol"] == (apis[0] if len(apis) == 1 else ""), "catalog candidate/symbol join")
        check(bool(constructor_causes) or len(apis) == 1, "exact constructor candidate cardinality")
        check((owner_status == "SOURCE_BACKED") == (not owner_causes), "model owner provenance causes")
        if candidate["classification"] == "RELATIONSHIP":
            check(not constructor_causes and owner_status == "SOURCE_BACKED", "exact relationship provenance")
        if candidate["classification"] == "PARTIAL_RELATIONSHIP":
            check(owner_status != "UNPROVEN" and bool(constructor_causes or owner_causes), "partial relationship provenance")
            check(candidate["cause"] == ";".join(sorted(set(constructor_causes + owner_causes))), "partial blocking causes")
        for r in rows:
            check(r["framework"]["recognition"] == candidate["classification"] and
                  r["framework"]["catalog_symbol"] == candidate["catalog_symbol"], "framework classification join")
            if candidate["classification"] not in {"RELATIONSHIP", "PARTIAL_RELATIONSHIP"}:
                check("target" not in r and not r["candidates"], "unrecognized framework target")
            if candidate["classification"] == "PARTIAL_RELATIONSHIP":
                check(r["unknown_remainder"] and "target" not in r and not r["status"].startswith("RESOLVED_"), "partial provenance promoted to exact target")
                check(not r["attempted"] or set(constructor_causes + owner_causes) <= set(r["cause"].split(";")), "partial relation lost blocking cause")
        if candidate["classification"] != "UNKNOWN":
            check(bool(candidate["catalog_imports"]) and bool(candidate["catalog_symbol"]), "missing constructor provenance")
        for evidence in candidate["catalog_imports"]:
            check(evidence["file_id"] in files, "catalog source join")
            imports_at_anchor = imports_by_anchor[(evidence['file_id'], *evidence['span'])]
            check(bool(imports_at_anchor), "catalog import anchor join")
            paths = {r["provider_name"] + "." + r["export_name"] for r in imports_at_anchor if r["subrole"] == "EXPORT_LOOKUP"}
            for r in imports_at_anchor:
                if r["site"]["role"].startswith("IMPORT_ITEM:"):
                    paths.update([r["provider_name"], r["provider_name"].split(".")[0]])
            check(evidence["import_path"] in paths, "catalog/import binding provenance join")
        check(all(any(api == evidence["import_path"] or api.startswith(evidence["import_path"] + ".")
                      for evidence in candidate["catalog_imports"]) for api in apis), "catalog candidate lacks import provenance")
        component_ids.extend(candidate["assessment_ids"])
    check(Counter(component_ids) == Counter(framework_relations.keys()), "framework component population")
    imports = defaultdict(list)
    for r in relations.values():
        if r["question"] == "IMPORT_TARGET":
            imports[r["site"]["id"]].append(r)
    for group in imports.values():
        check(sum(r["subrole"] == "MODULE_SELECTION" for r in group) == 1, "missing/duplicate MODULE_SELECTION")
        role = group[0]["site"]["role"]
        if role.startswith("STAR_ITEM:"):
            selection = next(r for r in group if r["subrole"] == "MODULE_SELECTION")
            names = selection["export_names"]
            check(names == sorted(set(names)) and all(name.isidentifier() for name in names), "star export inventory")
            check(sorted(r["export_name"] for r in group if r["subrole"] == "EXPORT_LOOKUP") == names,
                  "missing/extra star request")
        else:
            check(len(group) == (2 if role.startswith("FROM_ITEM:") else 1), "missing/extra import request")
        check(len({(r["route"], r["route_complete"], r["provider_name"]) for r in group}) == 1, "import route disagreement")
        if group[0]["route"] == "DIRECT_SUBMODULE":
            module = next(r for r in group if r["subrole"] == "MODULE_SELECTION")
            export = next(r for r in group if r["subrole"] == "EXPORT_LOOKUP")
            check(module["route_complete"] and module["status"] == export["status"] == "RESOLVED_LOCAL", "incomplete submodule route")
            provider = reference(module["target"], "MODULE_SELECTION")
            submodule = reference(export["target"], "MODULE_SELECTION")
            check((provider['kind'] == 'NAMESPACE' or files[provider["file_id"]]["path"].endswith(("/__init__.py", "/__init__.pyi"))) and
                  submodule["name"] == provider["name"] + "." + export["export_name"] and
                  provider["name"] == module["provider_name"], "submodule/package source route")
    bases = [r for r in relations.values() if r["question"] == "BASE_DECLARATION"]
    base_groups = defaultdict(list)
    for r in bases:
        base_groups[r["site"]["owner_id"]].append(r["site"])
    for group in base_groups.values():
        group.sort(key=lambda s: s["span"])
        check([s["role"] for s in group] == [f"BASE:{i}" for i in range(len(group))], "base source order")
    expected_coverage = {"calls": len(call_ids), "imports": len(imports), "bases": len(bases), "requests": len(relations),
                         "framework_candidates": len(framework_candidates), "framework_components": len(framework_relations),
                         "parsed_files": len(modules), "input_files": len(files),
                         "status": "DEGRADED" if a["limitations"] or len(modules) != len(files) else COMPLETE_SCOPE}
    check(bundle["coverage"] == [expected_coverage], "coverage/record mismatch")
    declarations = Counter((e["file_id"], e["kind"], *e["span"], e.get("owner_id", "")) for e in entities.values())
    if expectations is not None:
        check(Counter((*site_key(call["site"]), *call["callee_span"]) for call in invocations)
              == Counter(expectations["callees"]), "independent callee component mismatch")
        check(Counter((*site_key(sites[sid]), row["declaring_class_id"]) for sid, row in framework_candidates.items())
              == Counter(expectations["framework_candidates"]), "independent framework candidate census mismatch")
        check(Counter(site_key(s) for s in sites.values()) == Counter(expectations["sites"]), "independent selected-site census mismatch")
        check(Counter((*site_key(s), s["owner_id"], s["evaluation_owner_id"]) for s in sites.values()) == Counter(expectations["site_owners"]), "independent site owner census mismatch")
        check(Counter((*site_key(s), s["evaluation_role"]) for s in sites.values()) == Counter(expectations["site_roles"]), "independent evaluation-role census mismatch")
        check(requests == Counter(expectations["requests"]), "independent request census mismatch")
        check(declarations == Counter(expectations["declarations"]), "independent declaration/owner census mismatch")
        check(Counter((e["id"], e["parameter_kind"]) for e in entities.values() if e["kind"] == "PARAMETER")
              == Counter(expectations["parameters"]), "independent parameter kind census mismatch")
        check(Counter((*site_key(r["site"]), tuple(r["export_names"]), r["export_complete"])
                      for r in relations.values() if "export_names" in r) == Counter(expectations["stars"]),
              "independent star inventory mismatch")
    # A readable provenance diagnostic is optional, but cannot refer to fake sites.
    for d in bundle["diagnostics"]:
        check(d["site_id"] in sites and d["span"] == sites[d["site_id"]]["span"], "diagnostic anchor")
        check(d["id"] == identity("diagnostic", site_id=d["site_id"], code=d["code"]), "diagnostic identity")
    report = {"status": "VALID", "bundle_sha256": digest(raw), "contract": CONTRACT,
              "profile": PROFILE, "slice": SLICE, "validator": validator,
              "reader_rules": READER_RULES, "producer_descriptor": descriptor,
              "schema": "PASS", "identity_reference_source_request_joins": "PASS",
              "independent_input_inventory": "PASS" if expectations is not None else "NOT_SUPPLIED",
              "independent_source_census": "PASS" if expectations is not None else "NOT_SUPPLIED",
              "shared_frontend_limit": "Census and mapper share CPython AST; neither proves runtime behavior.",
              "scope": expected_coverage["status"], "counts": expected_coverage}
    return bundle, report


def project_validated(bundle: dict) -> dict:
    """In-memory projection after validate_bundle; no second serialized graph.

    Public untrusted-byte callers should use read_common, not this typed helper.
    """
    entities = {e["id"]: e for e in bundle["entities"]}
    files = {f["id"]: f for f in bundle["source_files"]}
    providers = {p["id"]: p for p in bundle["build_units"][0]["provider_symbols"]}
    modules = {e["file_id"]: e for e in entities.values() if e["kind"] == "MODULE"}
    nodes = [{"id": identity("unit", module_id=e["id"], policy=PROJECTION),
              "module_id": e["id"], "path": files[fid]["path"], "name": e["name"]}
             for fid, e in modules.items() if files[fid]["role"] == "APPLICATION" and e["availability"] == "AVAILABLE"]
    nodes.sort(key=lambda n: n["path"].encode("utf-8"))
    units = {n["module_id"]: n["id"] for n in nodes}
    def map_target(ref):
        record = (entities if ref["address_kind"] == "ENTITY" else providers).get(ref["id"])
        if ref["locality"] != "LOCAL" or record is None or record["availability"] != "AVAILABLE":
            return None
        module = modules.get(record.get("file_id"))
        return units.get(module["id"]) if module else None
    grouped = defaultdict(list)
    for r in bundle["relations"]:
        grouped[(r["site"]["id"], r["kind"])].append(r)
    edges = defaultdict(set)
    evidence = []
    for (sid, kind), rows in sorted(grouped.items()):
        selected = rows[0]
        disposition = ""
        if kind == "IMPORTS":
            route = selected["route"]
            if not selected["route_complete"] or route not in {"DIRECT_SUBMODULE", "PROVIDER"}:
                disposition = "UNPROVEN_IMPORT_ROUTE"
            subrole = "EXPORT_LOOKUP" if route == "DIRECT_SUBMODULE" else "MODULE_SELECTION"
            selected = next(r for r in rows if r["subrole"] == subrole)
        elif kind == "FRAMEWORK_RELATION":
            selected = next(r for r in rows if r["subrole"] == "MAIN")
            if selected["status"] == "NOT_APPLICABLE":
                disposition = "NOT_APPLICABLE"
        source = map_target(target(selected["site"]["owner_id"]))
        targets = [selected["target"]] if "target" in selected else selected["candidates"]
        destination = ""
        if not disposition:
            if not source:
                disposition = "SOURCE_ROLE_OR_AVAILABILITY_EXCLUDED"
            elif selected["guard"] not in {"UNCONDITIONAL", "CONDITIONAL", "RUNTIME_BRANCH"} or selected["type_purpose"] != "RUNTIME":
                disposition = "GUARD_OR_PURPOSE_UNSUPPORTED"
            elif selected["unknown_remainder"] or selected["completeness"] != "COMPLETE_WITHIN_CONTEXT" or not targets:
                disposition = "INCOMPLETE_OR_UNKNOWN_TARGET"
            else:
                mapped = [map_target(ref) for ref in targets]
                if any(unit is None for unit in mapped):
                    disposition = "TARGET_UNAVAILABLE_EXCLUDED_OR_UNMAPPED"
                elif len(set(mapped)) != 1:
                    disposition = "ALTERNATIVE_UNITS"
                else:
                    destination = mapped[0]
                    disposition = "INTERNAL_SELF_LOOP" if source == destination else "CONTRIBUTED"
        if disposition == "CONTRIBUTED":
            edges[(source, destination, kind)].add(sid)
        evidence.append({"site_id": sid, "assessment_ids": sorted(r["id"] for r in rows),
                         "selected_assessment_id": selected["id"], "kind": kind,
                         "route": selected["route"], "basis": "COMPLETE_CANDIDATES_ONE_UNIT" if len(targets) > 1 else "SINGLE_TARGET",
                         "disposition": disposition, "source_unit": source or "", "target_unit": destination})
    return {"policy": PROJECTION, "nodes": nodes,
            "edges": [{"source": s, "target": t, "kind": k, "weight": len(ids), "site_ids": sorted(ids)}
                      for (s, t, k), ids in sorted(edges.items())], "evidence": evidence}


def read_neutral(raw: bytes, expectations=None, *, capacity=None) -> tuple[dict, dict]:
    """Authoritative method-neutral facts and fresh validation; no projection."""
    return validate_bundle(raw, expectations, capacity=capacity)


def read_common(raw: bytes, expectations=None, *, capacity=None) -> tuple[dict, dict, dict]:
    bundle, report = read_neutral(raw, expectations, capacity=capacity)
    return bundle, report, project_validated(bundle)


def _producer_descriptor(analysis):
    # Finite dispatch; producer provenance does not select arbitrary schemas.
    implementation = analysis.get('implementation')
    check(implementation in SUPPORTED_PRODUCERS, 'unsupported producer descriptor')
    check((analysis.get('contract'), analysis.get('profile'), analysis.get('slice')) ==
          (CONTRACT, PROFILE, SLICE), 'unsupported format descriptor')
    return {LEGACY_IMPLEMENTATION: '046-native-facts', EFFICIENCY_IMPLEMENTATION: '047-equivalent-native-facts',
            NAMESPACE_IMPLEMENTATION: '048-namespace-provider-facts',
            VIEW_IMPLEMENTATION: '049-bounded-source-view-facts',
            IMPLEMENTATION: '0410-bounded-call-candidate-facts'}[implementation]


def _checked_package_blobs(blobs, cap):
    check(type(blobs) is dict and set(blobs) == MEMBERS, "package membership mismatch")
    check(all(type(raw) is bytes and len(raw) <= cap.package_bytes for raw in blobs.values()),
          'non-byte or oversized package member')
    manifest = strict_json(blobs["manifest.json"])
    check(blobs["manifest.json"] == _canonical_guarded(manifest), "noncanonical manifest")
    check(manifest == {"contract": CONTRACT, "members": sorted(MEMBERS),
                       "artifacts": [{"name": n, "byte_length": len(blobs[n]), "sha256": digest(blobs[n])}
                                     for n in sorted(MEMBERS - {"manifest.json"})]}, "package length/hash/manifest mismatch")
    return blobs


def _package_blobs(directory, capacity=None):
    """Envelope/custody only: never a semantic validation result."""
    cap = capacity_config(capacity)
    root = Path(directory)
    check(root.is_dir() and not root.is_symlink() and not root.is_junction(), "package directory unavailable/link")
    check({p.name for p in root.iterdir()} == MEMBERS, "package membership mismatch")
    blobs = {}
    for name in sorted(MEMBERS):
        p = root / name
        check(p.is_file() and not p.is_symlink() and not p.is_junction(), "nonregular package member")
        check(p.stat().st_size <= cap.package_bytes, "package member exceeds capacity")
        blobs[name] = p.read_bytes()
    return _checked_package_blobs(blobs, cap)


def _read_neutral_members(blobs, expectations, cap):
    bundle, current = read_neutral(blobs["semantic-bundle.json"], expectations, capacity=cap)
    recorded = strict_json(blobs["validation-report.json"])
    legacy = bundle['analysis']['implementation'] == LEGACY_IMPLEMENTATION
    fields = set(current) - ({'reader_rules', 'producer_descriptor'} if legacy else set())
    check(type(recorded) is dict and set(recorded) == fields and
          blobs["validation-report.json"] == _canonical_guarded(recorded), "validation report shape/canonical bytes")
    recorded_validator = recorded["validator"]
    check(type(recorded_validator) is dict and set(recorded_validator) == set(current["validator"]), "validator identity shape")
    efficiency = bundle['analysis']['implementation'] == EFFICIENCY_IMPLEMENTATION
    namespace = bundle['analysis']['implementation'] == NAMESPACE_IMPLEMENTATION
    view = bundle['analysis']['implementation'] == VIEW_IMPLEMENTATION
    expected_schema = (LEGACY_SCHEMA_SHA256 if legacy else EFFICIENCY_SCHEMA_SHA256 if efficiency
                       else NAMESPACE_SCHEMA_SHA256 if namespace else VIEW_SCHEMA_SHA256 if view else current['validator']['schema_sha256'])
    check(recorded_validator["library"] == "jsonschema" and recorded_validator["validator"] == "Draft202012Validator" and
          recorded_validator["implementation"] == bundle['analysis']['implementation'] and
          recorded_validator["schema_sha256"] == expected_schema and
          type(recorded_validator["version"]) is str and bool(recorded_validator["version"]), "recorded validator identity")
    runtime = recorded_validator['runtime']
    check(type(runtime) is dict and set(runtime) == {'implementation', 'version', 'build', 'host_policy'} and
          runtime['implementation'] == 'CPython' and runtime['version'] == '3.14.2' and
          runtime['host_policy'] == (HOST_POLICY if legacy else READER_POLICY) and
          type(runtime['build']) is str and bool(runtime['build']), 'recorded validator runtime identity')
    if not legacy:
        check(recorded['reader_rules'] == (EFFICIENCY_READER_RULES if efficiency else NAMESPACE_READER_RULES if namespace else VIEW_READER_RULES if view else READER_RULES) and recorded['producer_descriptor'] == current['producer_descriptor'],
              'recorded reader rule descriptor')
    check(all(type(recorded[k]) is str for k in ('independent_input_inventory', 'independent_source_census')) and
          recorded["independent_input_inventory"] in {"PASS", "NOT_SUPPLIED"} and
          recorded["independent_source_census"] in {"PASS", "NOT_SUPPLIED"} and
          recorded["shared_frontend_limit"] == current["shared_frontend_limit"], "recorded source-audit claim")
    check(recorded["status"] == "VALID" and recorded["bundle_sha256"] == current["bundle_sha256"] and
          recorded["contract"] == CONTRACT and recorded["profile"] == PROFILE and recorded["slice"] == SLICE and
          recorded["schema"] == "PASS" and recorded["identity_reference_source_request_joins"] == "PASS" and
          recorded["scope"] == current["scope"] and recorded["counts"] == current["counts"], "validation report binding")
    # Fresh current validation is returned; recorded producer/report bytes survive.
    return bundle, current


def read_neutral_members(blobs, expectations=None, *, capacity=None):
    """Full receiving audit for exact three-member bytes from an inert archive.

    The caller owns safe archive membership/CRC transport. This entry point still
    checks exact package membership, lengths, hashes, canonical bytes and all
    schema, identity, reference, source and optional independent census rules.
    """
    cap = capacity_config(capacity)
    check(type(blobs) is dict, 'package members must be a dictionary')
    return _read_neutral_members(_checked_package_blobs(dict(blobs), cap), expectations, cap)


def read_neutral_package(directory: str | Path, expectations=None, *, capacity=None) -> tuple[dict, dict]:
    cap = capacity_config(capacity)
    return _read_neutral_members(_package_blobs(directory, cap), expectations, cap)


def read_package(directory: str | Path, expectations=None, *, capacity=None) -> tuple[dict, dict, dict]:
    """Historical optional MODULE preview; consumers can use the neutral reader."""
    bundle, report = read_neutral_package(directory, expectations, capacity=capacity)
    return bundle, report, project_validated(bundle)
