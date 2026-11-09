"""Synchronous, captured-input CLI and same-filesystem no-replace publication."""

from __future__ import annotations

import argparse
import base64
import copy
import os
import sys
import tempfile
import time
from pathlib import Path

from . import common as c
from .native import analyze
from . import evidence
from .git_intake import load_git, validate_git_request, GitInputError

PROJECT_ROOT = Path(__file__).resolve().parents[2]
ARTIFACT_ROOT = PROJECT_ROOT / "wp1_artifacts"


def _output_path(destination):
    path = Path(destination).absolute()
    resolved = path.resolve()
    c.check(resolved.is_relative_to(ARTIFACT_ROOT.resolve()) and resolved != ARTIFACT_ROOT.resolve(),
            "WP1 output must be a new child of this project's wp1_artifacts directory")
    c.check(not ARTIFACT_ROOT.is_symlink(), "artifact root must not be a link")
    # This slice does not follow junctions/symlinks to another output volume.
    for ancestor in (path, *path.parents):
        if ancestor == PROJECT_ROOT:
            break
        c.check(not ancestor.is_symlink() and not ancestor.is_junction(), "output path contains a link/junction")
    return path


def publish(bundle, destination, expectations, *, allow_degraded=False, capacity=None, _receipt=None):
    """Leave every failed/interrupted staging directory intact and non-final."""
    c.check(type(bundle) is dict and type(bundle.get('analysis')) is dict and
            bundle['analysis'].get('implementation') == c.IMPLEMENTATION,
            'publication requires current producer descriptor: ' + c.IMPLEMENTATION)
    # A private success receipt is meaningful only with the supplied census.
    # Freeze/encode its deterministic inputs before any filesystem side effect.
    if _receipt is not None:
        c.check(type(_receipt) is dict and type(expectations) is dict and 'inputs' in expectations,
                'publication receipt requires an ordinary dict and supplied expectations')
    frozen_expectations = copy.deepcopy(expectations)
    receipt_digest = evidence.expectation_digest(frozen_expectations) if _receipt is not None else None
    cap = c.capacity_config(capacity)
    c.validator_identity()
    c.check(os.name == "nt", "no-replace directory promotion is selected only for Windows")
    destination = _output_path(destination)
    c.check(not destination.exists(), "publication destination already exists")
    destination.parent.mkdir(parents=True, exist_ok=True)
    stage = Path(tempfile.mkdtemp(prefix=".wp1-pending-", dir=destination.parent))
    # No finally-cleanup: failed/interrupted attempts are evidence, not success.
    raw = c.canonical(bundle)
    c.check(len(raw) <= cap.package_bytes, "serialized bundle exceeds explicit capacity")
    with (stage / "semantic-bundle.json").open("xb") as stream:
        stream.write(raw)
    validated_raw = (stage / "semantic-bundle.json").read_bytes()
    validation_token = c._validation_token()
    validated_bundle, report = c.read_neutral(validated_raw, frozen_expectations, capacity=cap)
    del validated_bundle
    c.check(allow_degraded or report["scope"] == c.COMPLETE_SCOPE,
            "required scope is incomplete; staged package remains non-final")
    report_raw = c.canonical(report)
    with (stage / "validation-report.json").open("xb") as stream:
        stream.write(report_raw)
    manifest = {"contract": c.CONTRACT, "members": sorted(c.MEMBERS),
                "artifacts": [{"name": name, "byte_length": len(blob), "sha256": c.digest(blob)}
                              for name, blob in (("semantic-bundle.json", raw),
                                                 ("validation-report.json", report_raw))]}
    with (stage / "manifest.json").open("xb") as stream:
        stream.write(c.canonical(manifest))
    # Invocation-local proof, never a serialized flag or public reader bypass.
    # Re-read the complete envelope and require the exact bytes already audited.
    # Identity includes implementation, schema, validator and selected runtime.
    verified_blobs = _verify_staged_publication(stage, validated_raw, report_raw, report['validator'], cap)
    c.check(expectations == frozen_expectations, 'publication expectations changed')
    c.check(c._validation_token() == validation_token, 'staged validation object identity changed')
    receipt_material = (dict(status='SERIALIZED_AUDIT_AND_FINAL_ENVELOPE_PASS',
        validator=report['validator'], report=report, capacity=cap.record(),
        expectations_sha256=receipt_digest, members=evidence.member_records(verified_blobs))
        if _receipt is not None else None)
    # Windows os.rename fails if destination exists, including an empty directory.
    # The precheck above is only diagnostic; this OS operation is the boundary.
    os.rename(stage, destination)
    if _receipt is not None:
        _receipt.update(receipt_material)
    return destination


def _verify_staged_publication(stage, validated_raw, report_raw, identity, cap):
    blobs = c._package_blobs(stage, cap)
    c.check(c.validator_identity() == identity, 'staged validation identity changed')
    c.check(blobs['semantic-bundle.json'] == validated_raw and
            blobs['validation-report.json'] == report_raw, 'stale staged validation proof')
    return blobs


def _load_request(path, capacity=None):
    cap = c.capacity_config(capacity)
    request_path = Path(path)
    c.check(request_path.stat().st_size <= cap.request_bytes, "captured request exceeds explicit capacity")
    raw = request_path.read_bytes()
    c.check(len(raw) <= cap.request_bytes, "captured request exceeds explicit capacity")
    request = c.strict_json(raw)
    c.check(type(request) is dict, "request must be an object")
    if 'capacity' in request:
        declared = c.capacity_config(request['capacity'])
        c.check(capacity is None or declared == cap, 'capture request/caller capacity mismatch')
        cap = declared
        c.check(len(raw) <= cap.request_bytes, 'captured request exceeds declared capacity')
    return raw, request, cap


def load_capture(path, *, include_context=False, include_framework=False, include_view=False, capacity=None):
    _, request, cap = _load_request(path, capacity)
    return _capture_request(request, cap, include_context=include_context, include_framework=include_framework, include_view=include_view)


def _capture_request(request, cap, *, include_context=False, include_framework=False, include_view=False):
    """Consume only the same private guarded snapshot from _load_request."""
    c.check(type(request) is dict and {"repository", "files"} <= set(request) <= {"repository", "files", "provider_context", "framework_context", "source_view", "capacity"}, "capture request fields")
    context = c.provider_context(request.get("provider_context"))
    c.check(type(request["repository"]) is str and bool(request["repository"]), "repository identity required")
    c.check(type(request["files"]) is list and 0 < len(request["files"]) <= cap.files, "capture file count exceeds explicit capacity")
    entries = []
    for item in request["files"]:
        c.check(type(item) is dict and set(item) == {"path", "role", "bytes_base64"}, "captured file fields")
        c.check(all(type(item[k]) is str for k in item), "captured file fields must be strings")
        try:
            raw = base64.b64decode(item["bytes_base64"], validate=True)
        except (ValueError, TypeError) as error:
            raise c.CoreError("invalid captured source base64") from error
        c.check(len(raw) <= cap.file_bytes, "captured file exceeds explicit capacity")
        entries.append((item["path"], item["role"], raw))
    c.check(sum(len(raw) for _, _, raw in entries) <= cap.source_bytes, "capture exceeds explicit capacity")
    framework = c.framework_context(request.get("framework_context"))
    view = c.source_view(request.get('source_view'))
    if include_view:
        return request['repository'], entries, context, framework, view
    c.check(view == c.source_view(), 'explicit source view requires include_view=True')
    if include_framework:
        return request["repository"], entries, context, framework
    c.check(framework == c.framework_context(), "explicit framework context requires include_framework=True")
    if include_context:
        return request["repository"], entries, context
    c.check(context == c.provider_context(), "explicit provider context requires include_context=True")
    return request["repository"], entries


def main(argv=None):
    parser = argparse.ArgumentParser(description="WP3 bounded captured/raw-Git source core; no target execution")
    parser.add_argument("--input", required=True, help="explicit captured or pinned raw-Git JSON request")
    parser.add_argument("--output", required=True, help="new package path under wp1_artifacts")
    parser.add_argument("--allow-degraded", action="store_true", help="explicitly accept valid incomplete source evidence")
    parser.add_argument("--prepare-snapshot", action="store_true", help="offline full-tree admission and frozen byte/proof preparation")
    parser.add_argument("--inventory-snapshot", action="store_true", help="enumerate one pinned tree without source reads")
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument('--debug-analyze', action='store_true', help='NON_RELEASE/NOT_VALIDATED diagnostic JSON only')
    modes.add_argument('--semantic-witness', action='store_true', help='non-deliverable semantic-byte repeatability witness only')
    parser.add_argument('--fact-id', action='append', default=[], help='diagnostic relation/site ID selection')
    parser.add_argument('--summary-limit', type=int, default=12, help='diagnostic fact limit, 0..1000')
    args = parser.parse_args(argv)
    started = time.perf_counter_ns()
    try:
        c.require_runtime()
        c.validator_identity()
        request_raw, request, cap = _load_request(args.input)
        c.check(not (args.prepare_snapshot and args.inventory_snapshot), "choose one intake operation")
        c.check(not ((args.debug_analyze or args.semantic_witness) and (args.prepare_snapshot or args.inventory_snapshot)),
                'diagnostic/witness mode cannot prepare or inventory')
        c.check(0 <= args.summary_limit <= 1000, 'diagnostic summary limit')
        c.check(args.debug_analyze or not args.fact_id, 'fact selection requires debug mode')
        if args.inventory_snapshot:
            from .snapshot import inventory_tree
            c.check('snapshot' in request, 'snapshot inventory requires a snapshot object')
            inventory_tree(request['snapshot'], _output_path(args.output), cap)
            print(c.canonical({'outcome':'TREE_INVENTORIED','output':args.output}).decode())
            return 0
        if args.prepare_snapshot:
            from .snapshot import prepare
            prepared = prepare(request, _output_path(args.output), cap)
            print(c.canonical({"outcome":"SNAPSHOT_PREPARED", "request":str(Path(args.output)/"request.json"), "inventory_sha256":prepared["prepared_snapshot"]["inventory_sha256"]}).decode())
            return 0
        production_before = evidence.production_binding()
        git_provenance, git_costs = None, {}
        if type(request) is dict and "prepared_snapshot" in request:
            c.check('source_view' not in request, 'source views require explicit captured or raw-Git intake')
            from .snapshot import load_prepared
            entries, git_provenance, context, framework, git_costs = load_prepared(request, cap)
            repository = request["repository"]
        elif type(request) is dict and "git" in request:
            c.check({"repository", "git"} <= set(request) <= {"repository", "git", "provider_context", "framework_context", "source_view", "capacity"}, "raw-Git request fields")
            repository = request["repository"]
            c.check(type(repository) is str and bool(repository), 'raw-Git repository must be a nonempty string')
            files = validate_git_request(request['git'], cap)
            context = c.provider_context(request.get("provider_context"))
            framework = c.framework_context(request.get("framework_context"))
            c.source_view(request.get('source_view'))
            for row in files:
                c.logical_path(row['path'])
                c.file_root(row["path"], context)
            entries, git_provenance, git_costs = load_git(request["git"], capacity=cap)
        else:
            repository, entries, context, framework, _ = _capture_request(request, cap, include_view=True)
        captured_at = time.perf_counter_ns()
        counters = {}
        bundle, expectations = analyze(repository, entries, context, framework_context=framework,
            source_view=request.get('source_view'), git_provenance=git_provenance, capacity=cap, _operation_counts=counters)
        analyzed_at = time.perf_counter_ns()
        binding = evidence.run_binding(production_before, request_raw, entries, git_provenance, bundle, expectations)
        if args.debug_analyze or args.semantic_witness:
            raw = c.canonical(bundle)
            c.check(len(raw) <= cap.package_bytes, 'serialized diagnostic/witness bundle exceeds capacity')
            record = {'kind': 'ANALYZE_DIAGNOSTIC' if args.debug_analyze else 'SEMANTIC_DIGEST_WITNESS',
                'release': 'NON_RELEASE', 'validation': 'NOT_VALIDATED', 'deliverable_package': False,
                'binding': binding, 'semantic': {'sha256': c.digest(raw), 'byte_length': len(raw)},
                'production_after': evidence.production_binding(), 'operation_counts': counters,
                'scope': bundle['coverage'][0]['status']}
            c.check(record['production_after'] == production_before, 'production changed during diagnostic/witness execution')
            if args.debug_analyze:
                selected = [r for r in bundle['relations'] if not args.fact_id or r['id'] in args.fact_id or r['site']['id'] in args.fact_id]
                c.check(set(args.fact_id) <= {key for r in selected for key in (r['id'], r['site']['id'])}, 'unknown diagnostic fact/site ID')
                record.update(coverage=bundle['coverage'][0], facts=selected[:args.summary_limit],
                              matching_facts=len(selected), summary_limit=args.summary_limit)
            destination = _output_path(args.output)
            c.check(destination.name not in c.MEMBERS, 'diagnostic/witness output cannot use a package member name')
            destination.parent.mkdir(parents=True, exist_ok=True)
            with destination.open('xb') as stream:
                stream.write(c.canonical(record))
            print(c.canonical(record).decode('utf-8'))
            return 0
        publication = {}
        path = publish(bundle, args.output, expectations, allow_degraded=args.allow_degraded, capacity=cap, _receipt=publication)
        production_after = evidence.production_binding()
        c.check(production_after == production_before, 'production changed during execution')
        # Operational measurements do not enter deterministic semantic bytes.
        print(c.canonical({"outcome": "PUBLISHED", "binding": binding, "production_after": production_after, "publication": publication, "scope": bundle["coverage"][0]["status"],
                           "package": str(path), "input_files": len(entries),
                           "input_bytes": sum(len(raw) for _, _, raw in entries),
                           "source_mode": bundle["analysis"]["source_mode"], "git_costs": git_costs,
                           "stages_microseconds": {"intake": (captured_at - started) // 1000,
                               "analysis": (analyzed_at - captured_at) // 1000,
                               "validation_publication": (time.perf_counter_ns() - analyzed_at) // 1000},
                           "output_bytes": sum(p.stat().st_size for p in path.iterdir()),
                           "elapsed_microseconds": (time.perf_counter_ns() - started) // 1000}).decode("utf-8"))
        return 0
    except KeyboardInterrupt:
        print("INTERRUPTED: any pending staging remains non-final; no automatic cleanup", file=sys.stderr)
        return 130
    except (c.CoreError, OSError) as error:
        if isinstance(error, GitInputError):
            try:
                destination = _output_path(args.output)
                destination.parent.mkdir(parents=True, exist_ok=True)
                failure = destination.with_name(destination.name + ".git-failure.json")
                with failure.open("xb") as stream:
                    stream.write(c.canonical({"outcome": "FAILED_GIT_INTAKE", "cause": str(error),
                        "input_inventory": [dict(row) for row in error.inventory]}))
            except (c.CoreError, OSError) as recording_error:
                print(f"FAILED: {error}; Git failure inventory could not be written: {recording_error}", file=sys.stderr)
                return 1
        print(f"FAILED: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
