"""Explicit local core checks. Fixture .py paths are JSON data, never imports."""

import base64
import copy
import hashlib
import io
import json
import os
import subprocess
import sys
import unittest
from check_support import ROOT, artifact_directory
from contextlib import redirect_stdout
from pathlib import Path
from unittest.mock import patch

from m2m_python_parser import common as c
from m2m_python_parser import cli
from m2m_python_parser.native import analyze


class CoreChecks(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        c.validator_identity()
        cls.fixtures = json.loads((Path(__file__).parent / "fixtures" / "wp1_sources.json").read_text(encoding="utf-8"))
        cls.artifacts = artifact_directory(cls.__name__)
        cls.packages = []
        cls._base_ready = False

    def __getattr__(self, name):
        if name not in {'base', 'expected', 'base_raw', 'base_validated', 'base_report', 'base_graph'}:
            raise AttributeError(name)
        cls = type(self)
        if not cls._base_ready:
            cls.base, cls.expected = cls.fixture('base')
            cls.base_raw = c.canonical(cls.base)
            cls.base_validated, cls.base_report, cls.base_graph = c.read_common(cls.base_raw, cls.expected)
            cls._base_ready = True
        return getattr(cls, name)

    @classmethod
    def fixture(cls, name):
        fixture = cls.fixtures[name]
        return analyze(fixture["repository"], [(f["path"], f["role"], f["text"].encode("utf-8")) for f in fixture["files"]])

    def test_native_s01_and_exact_base_graph(self):
        s01, expected = self.fixture("s01")
        _, report, graph = c.read_common(c.canonical(s01), expected)
        self.assertEqual(s01["source_files"][0]["byte_length"], 112)
        self.assertEqual(report["independent_source_census"], "PASS")
        self.assertEqual(report["independent_input_inventory"], "PASS")
        declarations = {(e["kind"], e["name"]): e for e in s01["entities"]}
        relay = declarations["EXECUTABLE", "relay"]
        callback = declarations["PARAMETER", "callback"]
        worker = declarations["TYPE", "Worker"]
        run = declarations["EXECUTABLE", "run"]
        self.assertEqual(callback["owner_id"], relay["id"])
        self.assertEqual(run["owner_id"], worker["id"])
        self.assertEqual(relay["name_span"], [4, 9])
        self.assertEqual(callback["name_span"], [10, 18])
        self.assertEqual(worker["name_span"], [50, 56])
        self.assertEqual(run["name_span"], [66, 69])
        calls = {r["site"]["text"]: r for r in s01["relations"]}
        unknown = calls["callback()"]
        self.assertEqual(unknown["site"]["span"], [32, 42])
        self.assertEqual(unknown["binding"], c.target(callback["id"]))
        self.assertEqual(unknown["binding_span"], [32, 40])
        self.assertEqual(unknown["status"], "UNRESOLVED")
        self.assertTrue(unknown["unknown_remainder"])
        self.assertNotIn("target", unknown)
        self.assertEqual(calls["relay(self.handler)"]["site"]["span"], [92, 111])
        self.assertEqual(calls["relay(self.handler)"]["target"], c.target(relay["id"]))
        self.assertEqual(graph["edges"], [])
        self.assertIn("INTERNAL_SELF_LOOP", [e["disposition"] for e in graph["evidence"]])
        nodes = {n["id"]: n["name"] for n in self.base_graph["nodes"]}
        self.assertEqual(set(nodes.values()), {"caller", "provider", "limits", "second", "isolated"})
        actual = {(nodes[e["source"]], nodes[e["target"]], e["kind"]): e["weight"] for e in self.base_graph["edges"]}
        self.assertEqual(actual, {("caller", "provider", "IMPORTS"): 1,
                                  ("caller", "provider", "INVOKES_DECLARED"): 2,
                                  ("caller", "limits", "IMPORTS"): 1,
                                  ("second", "limits", "IMPORTS"): 1})
        self.assertEqual(self.base_report["counts"], {"calls": 5, "imports": 4, "bases": 0, "requests": 12,
            "parsed_files": 6, "input_files": 6, "status": c.COMPLETE_SCOPE, "framework_candidates": 0, "framework_components": 0})
        self.assertEqual(sum(e["disposition"] == "SOURCE_ROLE_OR_AVAILABILITY_EXCLUDED" for e in self.base_graph["evidence"]), 2)
        data = self.base["build_units"][0]["provider_symbols"]
        self.assertEqual([(p["kind"], p["name"]) for p in data], [("DATA", "LIMIT")])
        export = next(r for r in self.base["relations"] if r["subrole"] == "EXPORT_LOOKUP" and r["export_name"] == "LIMIT")
        self.assertEqual(export["target"], c.target(data[0]["id"], "PROVIDER_SYMBOL"))
        # Independent common intake is not Adapter integration.
        _, intake_report, intake_graph = c.read_common(self.base_raw)
        self.assertEqual(intake_report["independent_source_census"], "NOT_SUPPLIED")
        self.assertEqual(intake_report["independent_input_inventory"], "NOT_SUPPLIED")
        self.assertEqual(intake_graph, self.base_graph)
        again, _ = self.fixture("base")
        self.assertEqual(c.canonical(again), self.base_raw)

    def test_separate_direct_submodule_route(self):
        bundle, expected = self.fixture("submodule")
        _, report, graph = c.read_common(c.canonical(bundle), expected)
        self.assertEqual((report["counts"]["imports"], report["counts"]["requests"], report["counts"]["calls"]), (1, 2, 0))
        nodes = {n["id"]: n["path"] for n in graph["nodes"]}
        self.assertEqual(set(nodes.values()), {"pkg/__init__.py", "pkg/worker.py"})
        self.assertEqual([(nodes[e["source"]], nodes[e["target"]], e["kind"], e["weight"]) for e in graph["edges"]],
                         [("pkg/__init__.py", "pkg/worker.py", "IMPORTS", 1)])
        self.assertEqual({r["route"] for r in bundle["relations"]}, {"DIRECT_SUBMODULE"})
        rows = {r["subrole"]: r for r in bundle["relations"]}
        self.assertEqual(len(graph["evidence"][0]["assessment_ids"]), 2)
        self.assertEqual(graph["evidence"][0]["selected_assessment_id"], rows["EXPORT_LOOKUP"]["id"])
        self.assertNotEqual(rows["MODULE_SELECTION"]["target"], rows["EXPORT_LOOKUP"]["target"])
        # Route ambiguity cannot be repaired by suppressing the package self-loop.
        for r in bundle["relations"]:
            r["route_complete"] = False
            r["route"] = "UNKNOWN"
        _, _, uncertain = c.read_common(c.canonical(bundle), expected)
        self.assertEqual(uncertain["edges"], [])
        self.assertEqual(uncertain["evidence"][0]["disposition"], "UNPROVEN_IMPORT_ROUTE")

    def test_exact_census_and_reference_guards(self):
        mutations = []
        wrong = copy.deepcopy(self.base)
        wrong["invocation_sites"][0] = copy.deepcopy(wrong["invocation_sites"][1])
        mutations.append(("equal-count missing/duplicate call", wrong, "duplicate call site"))
        wrong = copy.deepcopy(self.base)
        parameter = next(e for e in wrong["entities"] if e["kind"] == "PARAMETER")
        parameter["owner_id"] = next(e["id"] for e in wrong["entities"] if e["kind"] == "MODULE" and e["file_id"] == parameter["file_id"])
        mutations.append(("illegal native owner", wrong, "illegal native owner kind"))
        wrong = copy.deepcopy(self.base)
        resolved = next(r for r in wrong["relations"] if r["question"] == "CALLABLE_DECLARATION" and "target" in r)
        resolved["target"] = c.target(wrong["build_units"][0]["provider_symbols"][0]["id"], "PROVIDER_SYMBOL")
        mutations.append(("DATA is not callable", wrong, "noncallable target"))
        wrong = copy.deepcopy(self.base)
        missing = next(r for r in wrong["relations"] if r["subrole"] == "EXPORT_LOOKUP")
        wrong["relations"].remove(missing)
        wrong["coverage"][0]["requests"] -= 1
        mutations.append(("missing terminal despite adjusted totals", wrong, "missing/extra import request"))
        wrong = copy.deepcopy(self.base)
        duplicate = copy.deepcopy(wrong["entities"][0])
        duplicate["name"] += "_conflict"
        wrong["entities"].append(duplicate)
        mutations.append(("conflicting identity", wrong, "conflicting equal identity"))
        wrong = copy.deepcopy(self.base)
        content = base64.b64decode(wrong["source_files"][0]["bytes_base64"])
        # Keep expected input identity/length intact so this variant reaches
        # the byte-custody guard, beyond the earlier independent inventory guard.
        wrong["source_files"][0]["bytes_base64"] = base64.b64encode(b"#" + content[1:]).decode("ascii")
        mutations.append(("corrupt source custody", wrong, "source byte custody"))
        for name, bundle, message in mutations:
            with self.subTest(name=name), self.assertRaisesRegex(c.CoreError, message):
                c.read_common(c.canonical(bundle), self.expected)
        # Bypass simple containment to reach the independent owner census.
        wrong = copy.deepcopy(self.base)
        call = next(i for i in wrong["invocation_sites"] if i["site"]["text"] == "run()")
        module = next(e for e in wrong["entities"] if e["kind"] == "MODULE" and e["file_id"] == call["site"]["file_id"])
        call["site"]["owner_id"] = call["site"]["evaluation_owner_id"] = module["id"]
        # deepcopy retains the producer's shared site object across its two views.
        with self.assertRaisesRegex(c.CoreError, "independent site owner census mismatch"):
            c.read_common(c.canonical(wrong), self.expected)

    def test_whole_candidate_projection_policy(self):
        # Carrier-only policy variant; this is not S02 resolver qualification.
        bundle = copy.deepcopy(self.base)
        assessment = next(r for r in bundle["relations"] if r["site"]["text"] == "run()" and r["question"] == "CALLABLE_DECLARATION")
        targets = [e for e in bundle["entities"] if e["kind"] == "EXECUTABLE" and e["name"] in {"relay", "drive"}]
        self.assertEqual(len(targets), 2)
        assessment.pop("target")
        assessment.update(status="AMBIGUOUS", candidates=[c.target(e["id"]) for e in targets])
        _, _, graph = c.read_common(c.canonical(bundle), self.expected)
        evidence = next(e for e in graph["evidence"] if e["site_id"] == assessment["site"]["id"])
        self.assertEqual(evidence["basis"], "COMPLETE_CANDIDATES_ONE_UNIT")
        self.assertEqual(evidence["disposition"], "INTERNAL_SELF_LOOP")
        assessment.update(unknown_remainder=True, completeness="PARTIAL", cause="OPAQUE_ASSIGNMENT")
        _, _, partial = c.read_common(c.canonical(bundle), self.expected)
        self.assertEqual(next(e["disposition"] for e in partial["evidence"] if e["site_id"] == assessment["site"]["id"]), "INCOMPLETE_OR_UNKNOWN_TARGET")
        assessment.update(unknown_remainder=False, completeness="COMPLETE_WITHIN_CONTEXT", cause="")
        assessment["candidates"][1] = c.target(next(e["id"] for e in bundle["entities"] if e["kind"] == "EXECUTABLE" and e["name"] == "alone"))
        _, _, separate = c.read_common(c.canonical(bundle), self.expected)
        self.assertEqual(next(e["disposition"] for e in separate["evidence"] if e["site_id"] == assessment["site"]["id"]), "ALTERNATIVE_UNITS")

    def test_byte_anchors_and_nested_calls(self):
        text = self.fixtures["s01"]["files"][0]["text"]
        raw = b"\xef\xbb\xbf" + ("# caf\u00e9\r\n" + text.replace("\n", "\r\n")).encode("utf-8")
        bundle, expected = analyze("wp1-byte-variant", [("unicode.py", "APPLICATION", raw)])
        c.read_common(c.canonical(bundle), expected)
        self.assertEqual(base64.b64decode(bundle["source_files"][0]["bytes_base64"]), raw)
        for item in bundle["invocation_sites"]:
            spelling = item["site"]["text"].encode("utf-8")
            begin = raw.index(spelling)
            self.assertEqual(item["site"]["span"], [begin, begin + len(spelling)])
        nested, expected = analyze("wp1-nested-anchors", [("nested.py", "APPLICATION", b"f()()\n")])
        _, report, _ = c.read_common(c.canonical(nested), expected)
        # Higher-order targets stay unknown, but the written nested-call rule is
        # now supported; unknown precision is separate from unsupported source.
        self.assertEqual(report["scope"], c.COMPLETE_SCOPE)
        self.assertEqual(sorted(i["site"]["span"] for i in nested["invocation_sites"]), [[0, 3], [0, 5]])
        missing = copy.deepcopy(expected)
        missing["sites"][0] = missing["sites"][1]
        with self.assertRaisesRegex(c.CoreError, "independent selected-site census mismatch"):
            c.read_common(c.canonical(nested), missing)

    def test_guarded_json_and_visible_input_failures(self):
        for raw in (b'{"x":1,"x":2}', b'{"x":NaN}', b'{"x":1.0}', b'{"x":9007199254740992}', b'{"x":null}', b'{"x":"\\ud800"}'):
            with self.subTest(raw=raw), self.assertRaises(c.CoreError):
                c.strict_json(raw)
        bundle, expected = analyze("wp1-input-limits", [
            ("latin.py", "APPLICATION", b"# coding: latin-1\nvalue = '\xe9'\n"),
            ("broken.py", "APPLICATION", b"def broken(:\n"),
            ("conflict.py", "APPLICATION", b"\xef\xbb\xbf# coding: latin-1\n"),
            ("valid.py", "APPLICATION", b"VALUE = 1\n")])
        _, report, graph = c.read_common(c.canonical(bundle), expected)
        self.assertEqual(report["scope"], "DEGRADED")
        self.assertEqual(report["counts"]["input_files"], 4)
        self.assertEqual(report["counts"]["parsed_files"], 1)
        self.assertEqual([n["name"] for n in graph["nodes"]], ["valid"])
        self.assertEqual(report["independent_input_inventory"], "PASS")
        self.assertIsInstance(expected["inputs"], tuple)
        self.assertTrue(all(isinstance(item, tuple) for item in expected["inputs"]))
        self.assertEqual(len(expected["inputs"]), 4)
        # Mutating an actual output record cannot change its capture expectation.
        frozen_inputs = copy.deepcopy(expected["inputs"])
        original_cause = bundle["source_files"][0]["cause"]
        bundle["source_files"][0]["cause"] = "OUTPUT_MUTATION"
        self.assertEqual(expected["inputs"], frozen_inputs)
        with self.assertRaisesRegex(c.CoreError, "independent input inventory mismatch"):
            c.read_common(c.canonical(bundle), expected)
        bundle["source_files"][0]["cause"] = original_cause
        # A stale context must not mask the missing input: inventory runs first.
        omitted = copy.deepcopy(bundle)
        omitted["source_files"].pop(0)
        with self.assertRaisesRegex(c.CoreError, "independent input inventory mismatch"):
            c.read_common(c.canonical(omitted), expected)
        # Reproduce a coherent omission, not merely a stale-context failure.
        # The omitted input has no AST facts, so site/declaration census alone
        # cannot distinguish the reduced, internally consistent bundle.
        lost = copy.deepcopy(bundle)
        removed = next(f for f in lost["source_files"] if f["path"] == "latin.py")
        lost["source_files"].remove(removed)
        lost["scope_decisions"] = [d for d in lost["scope_decisions"] if d["file_id"] != removed["id"]]
        context = c.aggregate_context(lost["source_files"], lost["analysis"]["provider_context"], lost["analysis"]["interpretation"])
        lost["analysis"]["context_id"] = context
        lost["analysis"]["limitations"] = [s for s in lost["analysis"]["limitations"] if not s.startswith("latin.py:")]
        lost["repository_snapshots"][0]["input_basis"] = c.provider_basis(lost["source_files"])
        for f in lost["source_files"]:
            f["membership_id"] = c.identity("membership", file_id=f["id"], context=context, role=f["role"])
        lost["coverage"][0]["input_files"] -= 1
        with self.assertRaisesRegex(c.CoreError, "independent input inventory mismatch"):
            c.read_common(c.canonical(lost), expected)
        # Without request/capture evidence, internal consistency is still valid,
        # but neither input completeness nor source census is independently proved.
        _, external_report, _ = c.read_common(c.canonical(lost))
        self.assertEqual(external_report["independent_input_inventory"], "NOT_SUPPLIED")
        self.assertEqual(external_report["independent_source_census"], "NOT_SUPPLIED")
        with self.assertRaisesRegex(c.CoreError, "required scope is incomplete"):
            cli.publish(bundle, self.artifacts / "not-final-degraded", expected)
        self.assertFalse((self.artifacts / "not-final-degraded").exists())

    def test_package_no_clobber_corruption_and_interruption(self):
        destination = cli.publish(self.base, self.artifacts / "base-package", self.expected)
        self.packages.append(destination)
        _, report, graph = c.read_package(destination, self.expected)
        self.assertEqual(report["status"], "VALID")
        self.assertEqual(graph, self.base_graph)
        self.assertEqual({p.name for p in destination.iterdir()}, c.MEMBERS)
        before = {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in destination.iterdir()}
        with self.assertRaisesRegex(c.CoreError, "already exists"):
            cli.publish(self.base, destination, self.expected)
        self.assertEqual({p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in destination.iterdir()}, before)
        corrupt = self.artifacts / "corrupt-package"
        corrupt.mkdir()
        for name in c.MEMBERS:
            with (corrupt / name).open("xb") as stream:
                stream.write((destination / name).read_bytes() + (b" " if name == "semantic-bundle.json" else b""))
        with self.assertRaisesRegex(c.CoreError, "manifest mismatch"):
            c.read_package(corrupt)
        interrupted = self.artifacts / "interrupted-not-final"
        prior = set(self.artifacts.glob(".wp1-pending-*"))
        with patch.object(cli.os, "rename", side_effect=KeyboardInterrupt), self.assertRaises(KeyboardInterrupt):
            cli.publish(self.base, interrupted, self.expected)
        self.assertFalse(interrupted.exists())
        self.assertEqual(len(set(self.artifacts.glob(".wp1-pending-*")) - prior), 1)
        # Race the preliminary existence check: the OS rename must still refuse
        # an empty destination that appears at the completion boundary.
        real_rename = os.rename
        raced = self.artifacts / "raced-destination"
        def create_destination_then_rename(source, destination):
            Path(destination).mkdir()
            return real_rename(source, destination)
        with patch.object(cli.os, "rename", side_effect=create_destination_then_rename), self.assertRaises(OSError):
            cli.publish(self.base, raced, self.expected)
        self.assertEqual(list(raced.iterdir()), [])
        for label, expected_error in [('extra', 'membership'), ('report', 'report binding'), ('validator', 'validator identity'),
                ('independent_input_inventory', 'source-audit claim'), ('independent_source_census', 'source-audit claim')]:
            altered = self.artifacts / ('altered-' + label)
            altered.mkdir()
            blobs = {n: (destination/n).read_bytes() for n in c.MEMBERS}
            if label != 'extra':
                recorded = c.strict_json(blobs['validation-report.json'])
                if label == 'report': recorded['counts']['calls'] += 1
                elif label.startswith('independent_'): recorded[label] = [] if label.endswith('inventory') else {}
                else: recorded['validator']['implementation'] = 'wrong-reader'
                blobs['validation-report.json'] = c.canonical(recorded)
                manifest = c.strict_json(blobs['manifest.json'])
                for item in manifest['artifacts']:
                    item.update(byte_length=len(blobs[item['name']]), sha256=c.digest(blobs[item['name']]))
                blobs['manifest.json'] = c.canonical(manifest)
            for name, raw in blobs.items(): (altered/name).write_bytes(raw)
            if label == 'extra': (altered/'extra.txt').write_text('unexpected', encoding='utf-8')
            with self.assertRaisesRegex(c.CoreError, expected_error): c.read_neutral_package(altered)
            if label.startswith('independent_'):
                result = subprocess.run([sys.executable, '-I', '-B', str(ROOT / 'scripts/read_package.py'),
                    '--input', str(altered)], capture_output=True, timeout=30)
                self.assertEqual(result.returncode, 1)
                self.assertIn(b'FAILED: recorded source-audit claim', result.stderr)
                self.assertNotIn(b'Traceback', result.stderr)
                self.assertEqual({p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in destination.iterdir()}, before)
        verifier = cli._verify_staged_publication
        def mutate_after_validation(stage, validated_raw, report_raw, identity, cap):
            # Even a self-consistent replacement envelope cannot reuse a proof.
            wrong = copy.deepcopy(self.base)
            wrong['invocation_sites'][0]['callee_span'][1] = wrong['invocation_sites'][0]['callee_span'][0]
            (stage/'semantic-bundle.json').write_bytes(c.canonical(wrong))
            manifest = c.strict_json((stage/'manifest.json').read_bytes())
            for row in manifest['artifacts']:
                blob = (stage/row['name']).read_bytes()
                row.update(byte_length=len(blob), sha256=c.digest(blob))
            (stage/'manifest.json').write_bytes(c.canonical(manifest))
            return verifier(stage, validated_raw, report_raw, identity, cap)
        stale = self.artifacts/'stale-proof-not-final'
        with patch.object(cli, '_verify_staged_publication', side_effect=mutate_after_validation), self.assertRaisesRegex(c.CoreError, 'stale staged'):
            cli.publish(self.base, stale, self.expected)
        self.assertFalse(stale.exists())
        # One full serialized validation in publication; external readers always
        # perform their own full pass on independently received bytes.
        with patch.object(c, 'validate_bundle', wraps=c.validate_bundle) as validation:
            fresh = cli.publish(self.base, self.artifacts/'one-validation', self.expected)
            self.assertEqual(validation.call_count, 1)
            c.read_neutral_package(fresh)
            self.assertEqual(validation.call_count, 2)

