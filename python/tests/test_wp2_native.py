"""Focused captured-source WP2 checks. Fixture programs are never executed."""

import base64
import copy
import io
import json
import unittest
from check_support import artifact_directory
from contextlib import redirect_stdout
from pathlib import Path
from unittest.mock import patch

from m2m_python_parser import common as c, cli
from m2m_python_parser.native import analyze


class NativeChecks(unittest.TestCase):
    from check_support import PACKAGE_GRAPH
    @classmethod
    def setUpClass(cls):
        cls.fixtures = json.loads((Path(__file__).parent / "fixtures/wp2_sources.json").read_text(encoding="utf-8"))
        cls.artifacts = artifact_directory(cls.__name__)
        cls.packages, cls.observations = [], []

    def fixture(self, name):
        fixture = self.fixtures[name]
        return fixture["repository"], [(f["path"], f["role"], f["text"].encode("utf-8")) for f in fixture["files"]]

    def read(self, label, repository, entries, context=None):
        bundle, expected = analyze(repository, entries, context)
        _, report, graph = c.read_common(c.canonical(bundle), expected)
        nodes = {n["id"]: n["path"] for n in graph["nodes"]}
        self.observations.append({"case": label, "counts": report["counts"],
            "input_inventory": report["independent_input_inventory"],
            "source_census": report["independent_source_census"],
            "nodes": list(nodes.values()), "edges": [dict(e, source_path=nodes[e["source"]], target_path=nodes[e["target"]]) for e in graph["edges"]],
            "limitations": bundle["analysis"]["limitations"],
            "assessments": [{k: r[k] for k in ("id", "question", "status", "unknown_remainder", "cause", "route")} |
                {"text": r["site"]["text"], "role": r["site"]["evaluation_role"], "candidates": r.get("candidates", []), "target": r.get("target", {})}
                for r in bundle["relations"]]})
        return bundle, expected, report, graph

    @staticmethod
    def answers(bundle, text, question="CALLABLE_DECLARATION"):
        return [r for r in bundle["relations"] if r["question"] == question and r["site"]["text"] == text]

    def test_bounded_member_candidates_and_open_receivers(self):
        raw = b'''class Base:
    def run(receiver):
        alias = receiver
        return alias.save()
    def save(receiver): pass
class Child(Base):
    def save(receiver): pass
Alias = Base
Alias.save(None)
saved = Alias.save
saved(None)
def unrelated(self):
    return self.save()
Base()
Base().save()
factory()()
'''
        b, _, _, _ = self.read('member-open-receiver', 'member-controls', [('a.py', 'APPLICATION', raw)])
        entities = {e['id']: e for e in b['entities']}
        save_ids = {e['id'] for e in entities.values() if e['name'] == 'save'}
        call, = self.answers(b, 'alias.save()')
        self.assertEqual(call['status'], 'AMBIGUOUS')
        self.assertEqual({r['id'] for r in call['candidates']}, save_ids)
        self.assertTrue(call['unknown_remainder'])
        self.assertIn('OPEN_LEXICAL_RECEIVER', call['cause'])
        for spelling in ('Alias.save(None)', 'saved(None)'):
            row, = self.answers(b, spelling)
            self.assertEqual(row['status'], 'RECOVERED_PARTIAL')
            target = entities[row['candidates'][0]['id']]
            self.assertEqual(entities[target['owner_id']]['name'], 'Base')
            self.assertEqual(raw[slice(*target['span'])], b'def save(receiver): pass')
            self.assertEqual(raw[slice(*row['site']['span'])], spelling.encode())
        self.assertEqual(self.answers(b, 'self.save()')[0]['candidates'], [])
        for row in self.answers(b, 'Base()'):
            self.assertEqual(entities[row['target']['id']]['kind'], 'TYPE')
        self.assertEqual(self.answers(b, 'Base().save()')[0]['status'], 'UNRESOLVED')
        self.assertEqual(len(self.answers(b, 'factory()')), 1)
        self.assertEqual(len(self.answers(b, 'factory()()')), 1)

    def test_member_c3_mutation_decorator_and_unknown_controls(self):
        raw = b'''class A:
    def work(self): pass
class B(A): pass
class C(A):
    def work(self): pass
class D(B, C):
    def run(self):
        self.other_data = 1
        return self.work()
D.work(None)
class External(missing.Base):
    def work(self): pass
    def run(self): return self.work()
External.work(None)
class Replaced:
    def work(self): pass
    def run(self):
        alias = self
        alias.work = unknown
        self = unknown
        return self.work()
Replaced.work(None)
class Decorated:
    @staticmethod
    def plain(self): return self.work()
    @classmethod
    def bound(cls): return cls.work()
    @other
    @classmethod
    def wrapped(cls): return cls.work()
    def work(self): pass
    def superroute(self): return super().work()
Decorated.plain(None)
'''
        b, _, _, _ = self.read('member-c3-effects', 'member-controls', [('a.py', 'APPLICATION', raw)])
        entities = {e['id']: e for e in b['entities']}
        row, = self.answers(b, 'D.work(None)')
        self.assertEqual(row['status'], 'RECOVERED_PARTIAL')
        self.assertEqual([entities[entities[r['id']]['owner_id']]['name'] for r in row['candidates']], ['C'])
        for spelling in ('External.work(None)', 'Replaced.work(None)', 'Decorated.plain(None)'):
            row, = self.answers(b, spelling)
            self.assertTrue(row['unknown_remainder'])
            self.assertTrue(row['candidates'])
        cls_calls = self.answers(b, 'cls.work()')
        self.assertEqual(sorted(len(r['candidates']) for r in cls_calls), [0, 1])
        plain = next(r for r in self.answers(b, 'self.work()') if entities[r['site']['owner_id']]['name'] == 'plain')
        self.assertEqual(plain['candidates'], [])
        self.assertEqual(self.answers(b, 'super().work()')[0]['candidates'], [])
        self.assertEqual(len(self.answers(b, 'super()')), 1)
        for suffix in (b'classmethod = unknown\n', b'from unavailable import *\n'):
            shadowed, _, _, _ = self.read('member-shadowed-decorator', 'member-controls', [('a.py', 'APPLICATION', suffix + raw)])
            self.assertTrue(all(not r['candidates'] for r in self.answers(shadowed, 'cls.work()')))

    def test_member_policy_and_legacy_view_reader(self):
        b, expected = analyze('member-policy', [('a.py', 'APPLICATION', b'class C:\n    def f(self): pass\nC.f(None)\n')])
        c.read_neutral(c.canonical(b), expected)
        for value in (None, 'FUTURE_MEMBER_RULE'):
            bad = copy.deepcopy(b)
            if value is None:
                del bad['analysis']['interpretation']['call_member_policy']
            else:
                bad['analysis']['interpretation']['call_member_policy'] = value
            with self.assertRaises(c.CoreError):
                c.read_neutral(c.canonical(bad))
        saved = json.loads((Path(__file__).parent / 'fixtures/wp0410_049_package_sources.json').read_bytes())
        old, report = c.read_neutral_members({name: base64.b64decode(value) for name, value in saved['members'].items()})
        self.assertEqual(old['analysis']['implementation'], c.VIEW_IMPLEMENTATION)
        self.assertEqual(report['status'], 'VALID')

    def test_member_source_view_private_and_mro_boundaries(self):
        raw = b'''class Base:
    def _private(self): pass
    def __hidden(self): pass
    def run(self): return self.__hidden()
class Child(Base):
    def __hidden(self): pass
class A: pass
class B: pass
class AB(A, B):
    def work(self): pass
class BA(B, A): pass
class Conflict(AB, BA): pass
Conflict.work(None)
'''
        b, _, _, _ = self.read('member-private-mro', 'member-controls', [('a.py', 'APPLICATION', raw)])
        entities = {e['id']: e for e in b['entities']}
        call, = self.answers(b, 'self.__hidden()')
        self.assertEqual(len(call['candidates']), 1)
        self.assertEqual(entities[entities[call['candidates'][0]['id']]['owner_id']]['name'], 'Base')
        conflict, = self.answers(b, 'Conflict.work(None)')
        self.assertIn('MEMBER_MRO_INCONSISTENT', conflict['cause'])
        self.assertTrue(conflict['candidates'])
        start = raw.index(b'def __hidden(self): pass')
        view = {'policy': c.SOURCE_VIEW_POLICY, 'exposure': c.SOURCE_VIEW_EXPOSURE,
                'authorities': [{'path': 'fixture-authority.txt', 'sha256': c.digest(b'Controlled exclusion'), 'byte_length': 20}],
                'files': [{'path': 'a.py', 'sha256': c.digest(raw), 'byte_length': len(raw),
                           'exclusions': [{'span': [start, start + len(b'def __hidden(self): pass')],
                                           'kind': 'DEFINITION', 'rule': 'fixture', 'reason': 'Controlled exclusion'}]}]}
        bounded, expected = analyze('member-controls', [('a.py', 'APPLICATION', raw)], source_view=view)
        c.read_neutral(c.canonical(bounded), expected)
        hidden, = self.answers(bounded, 'self.__hidden()')
        self.assertEqual(hidden['candidates'], [])
        self.assertIn('CONTENT_BOUNDARY', hidden['cause'])

    def test_source_s02_candidates_and_unknown_effects(self):
        repository, entries = self.fixture("s02")
        bundle, _, report, graph = self.read("S02-complete", repository, entries)
        call, = self.answers(bundle, "saved()")
        declarations = {e["id"] for e in bundle["entities"] if e["name"] == "step"}
        self.assertEqual(len(declarations), 2)
        self.assertEqual({r["id"] for r in call["candidates"]}, declarations)
        self.assertEqual(call["status"], "AMBIGUOUS")
        self.assertFalse(call["unknown_remainder"])
        self.assertEqual([(e["kind"], e["weight"]) for e in graph["edges"]], [("IMPORTS", 1), ("INVOKES_DECLARED", 1)])
        self.assertEqual(report["counts"], {"input_files": 2, "parsed_files": 2, "imports": 1, "calls": 1, "bases": 0, "requests": 3, "status": c.COMPLETE_SCOPE, "framework_candidates": 0, "framework_components": 0})
        for label, provider in [("opaque-write", entries[1][2] + b"step = opaque\n"),
                                 ("delete", entries[1][2] + b"del step\n"),
                                 ("decorator", b"@decorate\n" + entries[1][2])]:
            changed = [entries[0], ("provider.py", "APPLICATION", provider)]
            altered, _, _, projected = self.read("S02-" + label, repository, changed)
            call, = self.answers(altered, "saved()")
            self.assertEqual(len(call["candidates"]), 2)
            self.assertTrue(call["unknown_remainder"])
            self.assertEqual([(e["kind"], e["weight"]) for e in projected["edges"]], [("IMPORTS", 1)])

    def test_s08_qualified_names_and_provider_context(self):
        repository, entries = self.fixture("s08")
        bundle, _, _, graph = self.read("S08-direct-qualified", repository, entries)
        direct, = self.answers(bundle, "run()")
        qualified, = self.answers(bundle, "p.run()")
        self.assertEqual(direct["target"], qualified["target"])
        self.assertEqual(sorted((e["kind"], e["weight"]) for e in graph["edges"]), [("IMPORTS", 2), ("INVOKES_DECLARED", 2)])
        changed = [(entries[0][0], entries[0][1], entries[0][2] + b"p = opaque\n"), entries[1]]
        bundle, _, _, _ = self.read("S08-qualified-shadow", repository, changed)
        self.assertIn("target", self.answers(bundle, "run()")[0])
        qualified = self.answers(bundle, "p.run()")[0]
        self.assertEqual(len(qualified["candidates"]), 1)
        self.assertTrue(qualified["unknown_remainder"])
        aliased = [(entries[0][0], entries[0][1], entries[0][2] + b"saved = p.run\nsaved()\n"), entries[1]]
        bundle, _, _, _ = self.read("S08-qualified-alias", repository, aliased)
        self.assertEqual(self.answers(bundle, "saved()")[0]["target"], self.answers(bundle, "run()")[0]["target"])
        written = [(entries[0][0], entries[0][1], entries[0][2] + b"def modify():\n    p.run = opaque\n"), entries[1]]
        bundle, _, _, graph = self.read("S08-module-namespace-write", repository, written)
        for spelling in ("run()", "p.run()"):
            answer = self.answers(bundle, spelling)[0]
            self.assertEqual(len(answer["candidates"]), 1)
            self.assertTrue(answer["unknown_remainder"])
        self.assertEqual([(e["kind"], e["weight"]) for e in graph["edges"]], [("IMPORTS", 2)])
        context = {"roots": ["preferred", "fallback", "."], "precedence": "ORDERED", "unavailable": []}
        rooted = [entries[0], ("preferred/provider.py", "APPLICATION", entries[1][2]),
                  ("fallback/provider.py", "APPLICATION", entries[1][2])]
        bundle, expected, _, graph = self.read("S08-ordered", repository, rooted, context)
        files = {f["id"]: f["path"] for f in bundle["source_files"]}
        entities = {e["id"]: e for e in bundle["entities"]}
        target = self.answers(bundle, "run()")[0]["target"]["id"]
        self.assertEqual(files[entities[target]["file_id"]], "preferred/provider.py")
        wrong = copy.deepcopy(bundle)
        wrong["analysis"]["provider_context"]["roots"].reverse()
        with self.assertRaisesRegex(c.CoreError, "independent provider context mismatch"):
            c.read_common(c.canonical(wrong), expected)
        ambiguous = dict(context, precedence="UNKNOWN")
        bundle, _, _, graph = self.read("S08-unknown-precedence", repository, rooted, ambiguous)
        for spelling in ("run()", "p.run()"):
            answer = self.answers(bundle, spelling)[0]
            self.assertEqual(len(answer["candidates"]), 2)
            self.assertEqual({files[entities[r['id']]['file_id']] for r in answer['candidates']},
                             {'preferred/provider.py', 'fallback/provider.py'})
            self.assertFalse(answer["unknown_remainder"])
        self.assertEqual(graph["edges"], [])
        unavailable = dict(context, unavailable=[{"root": "preferred", "module": "provider", "cause": "UNREADABLE_CAPTURE"}])
        unknown_context = dict(unavailable, precedence="UNKNOWN")
        bundle, _, _, graph = self.read("S08-unknown-unavailable", repository, [rooted[0], rooted[2]], unknown_context)
        answer = self.answers(bundle, "p.run()")[0]
        self.assertEqual(len(answer["candidates"]), 1)
        self.assertEqual(files[entities[answer['candidates'][0]['id']]['file_id']], 'fallback/provider.py')
        self.assertTrue(answer["unknown_remainder"])
        self.assertEqual(graph["edges"], [])
        bundle, _, _, graph = self.read("S08-unreadable-preferred", repository, [rooted[0], rooted[2]], unavailable)
        for spelling in ('run()', 'p.run()'):
            answer = self.answers(bundle, spelling)[0]
            self.assertNotIn('target', answer)
            self.assertEqual(answer['candidates'], [])
            self.assertTrue(answer['unknown_remainder'])
            self.assertIn('PRESENT_UNAVAILABLE_PROVIDER', answer['cause'])
        self.assertEqual(graph["edges"], [])
        self.assertTrue(any("PRESENT_UNAVAILABLE_PROVIDER" in r["cause"] for r in bundle["relations"]))
        unsupported = [rooted[0], (rooted[1][0], rooted[1][1], b"# coding: latin-1\nVALUE = 1\n"), rooted[2]]
        bundle, _, report, graph = self.read("S08-unsupported-preferred", repository, unsupported, context)
        for spelling in ('run()', 'p.run()'):
            answer = self.answers(bundle, spelling)[0]
            self.assertNotIn('target', answer)
            self.assertEqual(answer['candidates'], [])
            self.assertTrue(answer['unknown_remainder'])
        self.assertEqual((report["counts"]["input_files"], report["counts"]["parsed_files"]), (3, 2))
        self.assertEqual(graph["edges"], [])

    def test_relative_exports_stars_cycles_and_accounting(self):
        repository, entries = self.fixture("package")
        bundle, expected, report, graph = self.read("package-complete", repository, entries)
        self.assertEqual(report["counts"], {"input_files": 4, "parsed_files": 4, "imports": 11, "calls": 2, "bases": 2, "requests": 28, "status": c.COMPLETE_SCOPE, "framework_candidates": 0, "framework_components": 0})
        nodes = {n["id"]: n["path"] for n in graph["nodes"]}
        actual = {(nodes[e["source"]], nodes[e["target"]], e["kind"]): e["weight"] for e in graph["edges"]}
        self.assertEqual(actual, self.PACKAGE_GRAPH)
        self.assertEqual([(p["kind"], p["name"]) for p in bundle["build_units"][0]["provider_symbols"]], [("DATA", "LIMIT")])
        stars = [r for r in bundle["relations"] if "export_names" in r]
        self.assertEqual(len(stars), 1)
        self.assertEqual(stars[0]["export_names"], ["Base", "LIMIT", "cycled", "step"])
        self.assertTrue(stars[0]["export_complete"])
        reversed_bundle, _ = analyze(repository, list(reversed(entries)))
        self.assertEqual(c.canonical(bundle), c.canonical(reversed_bundle))
        wrong = copy.deepcopy(bundle)
        lost = next(r for r in wrong["relations"] if r["site"]["role"].startswith("STAR_ITEM:") and r["subrole"] == "EXPORT_LOOKUP")
        wrong["relations"].remove(lost)
        wrong["coverage"][0]["requests"] -= 1
        with self.assertRaisesRegex(c.CoreError, "missing/extra star request"):
            c.read_common(c.canonical(wrong), expected)
        for label, suffix in [("mutated-all", b'__all__[0] = "changed"\n'),
                              ("nonsequence-all", b'__all__ = {"step"}\n')]:
            altered = [(p, role, raw + suffix if p == "pkg/__init__.py" else raw) for p, role, raw in entries]
            changed, _, _, _ = self.read(label, repository, altered)
            self.assertFalse(next(r for r in changed["relations"] if "export_names" in r)["export_complete"])
        unknown_entries = [(p, role, raw + b"__all__ = opaque\n" if p == "pkg/__init__.py" else raw) for p, role, raw in entries]
        unknown_bundle, _, _, unknown_graph = self.read("package-unknown-exports", repository, unknown_entries)
        self.assertFalse(next(r for r in unknown_bundle["relations"] if "export_names" in r)["export_complete"])
        self.assertTrue(all(r["unknown_remainder"] for r in unknown_bundle["relations"] if r["question"] == "CALLABLE_DECLARATION"))
        self.assertTrue(any(e["kind"] == "IMPORTS" for e in unknown_graph["edges"]))
        # A module-valued facade is not a direct-submodule route.
        facade = [("app.py", "APPLICATION", b"from pkg import facade\nfacade.run()\n"),
                  ("pkg/__init__.py", "APPLICATION", b"import provider as facade\n"),
                  ("provider.py", "APPLICATION", b"def run(): pass\n")]
        facade_bundle, _, _, _ = self.read("module-valued-facade", "wp2-facade", facade)
        answer = next(r for r in facade_bundle["relations"] if r["provider_name"] == "pkg")
        self.assertEqual(answer["route"], "PROVIDER")
        self.assertIn("target", self.answers(facade_bundle, "facade.run()")[0])
        empty_cycle = [("a.py", "APPLICATION", b"from b import step\nstep()\n"),
                       ("b.py", "APPLICATION", b"from a import step\n")]
        cycle, _, _, _ = self.read("unseeded-cycle", "wp2-empty-cycle", empty_cycle)
        self.assertTrue(self.answers(cycle, "step()")[0]["unknown_remainder"])
        self.assertIn("UNRESOLVED_ALIAS_CYCLE", self.answers(cycle, "step()")[0]["cause"])
        chain = [("app.py", "APPLICATION", b"import pkg.worker\npkg.worker.run()\n"),
                 ("pkg/__init__.py", "APPLICATION", b""),
                 ("pkg/worker.py", "APPLICATION", b"def run(): pass\n")]
        chained, _, _, _ = self.read("evidenced-module-chain", "wp2-chain", chain)
        self.assertIn("target", self.answers(chained, "pkg.worker.run()")[0])

    def test_native_scope_headers_parameters_and_bases(self):
        repository, entries = self.fixture("scope")
        bundle, expected, report, graph = self.read("native-scope", repository, entries)
        entities = {e["id"]: e for e in bundle["entities"]}
        outer = next(e for e in entities.values() if e["name"] == "outer")
        params = sorted((e for e in entities.values() if e.get("owner_id") == outer["id"] and e["kind"] == "PARAMETER"), key=lambda e: e["span"])
        self.assertEqual([(p["name"], p["parameter_kind"]) for p in params], [("a", "POSITIONAL_ONLY"), ("b", "POSITIONAL_OR_KEYWORD"), ("args", "VAR_POSITIONAL"), ("flag", "KEYWORD_ONLY"), ("kw", "VAR_KEYWORD")])
        lambdas = [e for e in entities.values() if e["native_kind"] == "LAMBDA"]
        self.assertEqual(len(lambdas), 1)
        self.assertEqual(lambdas[0]["name"], "")
        self.assertNotIn("name_span", lambdas[0])
        call = self.answers(bundle, "x()")[0]
        self.assertEqual(call["site"]["owner_id"], lambdas[0]["id"])
        self.assertIn("binding", call)
        runs = self.answers(bundle, "run()")
        defaults = [r for r in runs if r["site"]["evaluation_role"] == "DEFAULT"]
        self.assertEqual(len(defaults), 3)
        self.assertEqual(sum(r["site"]["owner_id"] == outer["id"] for r in defaults), 1)
        self.assertEqual(entities[self.answers(bundle, "factory()")[0]["site"]["owner_id"]]["name"], "outer")
        self.assertEqual(self.answers(bundle, "factory()")[0]["site"]["evaluation_role"], "FIRST_ITERABLE")
        comp = next(r for r in runs if r["site"]["evaluation_role"] == "COMPREHENSION")
        self.assertTrue(comp["unknown_remainder"])
        method = next(r for r in runs if entities[r["site"]["owner_id"]]["name"] == "method")
        self.assertIn("target", method)
        shadow = next(r for r in runs if entities[r["site"]["owner_id"]]["name"] == "shadow")
        self.assertTrue(shadow["unknown_remainder"])
        self.assertNotIn("target", shadow)
        self.assertIn("target", self.answers(bundle, "saved()")[0])
        # The only global store occurs in a deferred body. Source provenance
        # survives, but its execution before this eager use is not established.
        exported, = self.answers(bundle, "exported()")
        self.assertEqual((exported['status'],exported['unknown_remainder']),('RECOVERED_PARTIAL',True))
        self.assertEqual(exported['cause'],'EAGER_MODULE_BINDING_UNCERTAIN')
        provider_id=next(f['id'] for f in bundle['source_files'] if f['path']=='provider.py')
        self.assertEqual(exported['candidates'],[c.target(c.entity_identity(provider_id,'EXECUTABLE',[0,23]))])
        decorated = self.answers(bundle, "decorated()")[0]
        self.assertEqual(len(decorated["candidates"]), 1)
        self.assertTrue(decorated["unknown_remainder"])
        self.assertEqual(report["counts"]["bases"], 4)
        dynamic = self.answers(bundle, "make_base()", "BASE_DECLARATION")[0]
        self.assertTrue(dynamic["unknown_remainder"])
        self.assertEqual(len(self.answers(bundle, "make_base()")), 1)
        self.assertTrue(any(e["kind"] == "EXTENDS" for e in graph["edges"]))
        wrong = copy.deepcopy(bundle)
        next(e for e in wrong["entities"] if e["id"] == params[0]["id"])["parameter_kind"] = "KEYWORD_ONLY"
        with self.assertRaisesRegex(c.CoreError, "independent parameter kind census mismatch"):
            c.read_common(c.canonical(wrong), expected)
        wrong = copy.deepcopy(bundle)
        base = next(r for r in wrong["relations"] if r["question"] == "BASE_DECLARATION" and "target" in r)
        function = next(e for e in wrong["entities"] if e["kind"] == "EXECUTABLE")
        base["target"] = c.target(function["id"])
        with self.assertRaisesRegex(c.CoreError, "nonclass base target"):
            c.read_common(c.canonical(wrong), expected)

    def test_deferred_interpretation_and_dynamic_descendants(self):
        text = b'from __future__ import annotations\ndef ann(): pass\ndef f(x: ann()) -> ann():\n    return {"v": f"{ann()}"}\ntype Alias = ann()\n'
        bundle, _, report, _ = self.read("deferred-annotations-alias", "wp2-deferred", [("deferred.py", "APPLICATION", text)])
        calls = [r for r in bundle["relations"] if r["question"] == "CALLABLE_DECLARATION"]
        self.assertEqual(len(calls), 4)
        self.assertEqual(sum(r["status"] == "NOT_ATTEMPTED" for r in calls), 3)
        self.assertEqual(report["scope"], "DEGRADED")
        self.assertEqual(bundle["analysis"]["interpretation"]["future_annotations"], [bundle["source_files"][0]["id"]])
        self.assertEqual(next(e for e in bundle["entities"] if e["kind"] == "MODULE")["availability"], "AVAILABLE")
        body = next(r for r in calls if r["site"]["evaluation_role"] == "BODY" and r["attempted"])
        self.assertIn("target", body)

    def test_representative_cli_package_and_external_readback(self):
        fixture = self.fixtures["package"]
        request = {"repository": fixture["repository"], "files": [
            {"path": f["path"], "role": f["role"], "bytes_base64": base64.b64encode(f["text"].encode("utf-8")).decode("ascii")} for f in fixture["files"]]}
        request_path = self.artifacts / "wp2-capture.json"
        with request_path.open("xb") as stream:
            stream.write(c.canonical(request))
        destination = self.artifacts / "native-package"
        with redirect_stdout(io.StringIO()) as output:
            status = cli.main(["--input", str(request_path), "--output", str(destination)])
        self.assertEqual(status, 0, output.getvalue())
        self.assertEqual(json.loads(output.getvalue())['outcome'], 'PUBLISHED')
        self.packages.append(destination)
        with patch.object(c, 'project_validated', side_effect=AssertionError('neutral boundary invoked preview')):
            bundle, report = c.read_neutral_package(destination)
        graph = c.project_validated(bundle)
        neutral, neutral_report = bundle, report
        self.assertEqual(neutral['analysis']['provider_context'], c.provider_context())
        self.assertEqual(neutral_report['independent_source_census'], 'NOT_SUPPLIED')
        self.assertEqual(report["independent_input_inventory"], "NOT_SUPPLIED")
        self.assertEqual(report["independent_source_census"], "NOT_SUPPLIED")
        self.assertEqual(report["counts"]["bases"], 2)
        self.assertEqual(sum(e["weight"] for e in graph["edges"]), 15)
        _, expected = analyze(*self.fixture("package"))
        _, report, _ = c.read_package(destination, expected)
        self.assertEqual(report["independent_input_inventory"], "PASS")
