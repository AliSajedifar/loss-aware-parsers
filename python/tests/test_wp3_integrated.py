"""Bounded source witnesses and controlled Git protocol data; no target imports."""
import base64
import copy
import io
import json
import sys
import unittest
from check_support import artifact_directory
from contextlib import redirect_stdout
from pathlib import Path
from unittest.mock import patch

from m2m_python_parser import common as c, cli, git_intake as git
from m2m_python_parser.native import analyze


class IntegratedChecks(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.fixture = json.loads((Path(__file__).parent / "fixtures/wp3_sources.json").read_text())
        cls.artifacts = artifact_directory(cls.__name__)
        cls.packages, cls.observations = [], []

    def entries(self, replacements=()):
        entries = []
        for f in self.fixture["files"]:
            text = f["text"]
            for old, new in replacements:
                text = text.replace(old, new)
            entries.append((f["path"], f["role"], text.encode()))
        return entries

    def read(self, entries, **kwargs):
        b, e = analyze(self.fixture["repository"], entries, **kwargs)
        _, report, graph = c.read_common(c.canonical(b), e)
        return b, e, report, graph

    @staticmethod
    def rel(b, text, role="MAIN"):
        return next(r for r in b["relations"] if r["question"] == "MODEL_RELATION_TARGET" and
                    r["site"]["text"] == text and r["subrole"] == role)

    def test_relationship_targets_census_and_projection(self):
        b, e, report, graph = self.read(self.entries())
        self.assertEqual(report["counts"]["framework_candidates"], 8)
        self.assertEqual(report["counts"]["framework_components"], 9)
        self.assertEqual(report["counts"]["calls"], 8)
        classes = {x["id"]: x["name"] for x in b["entities"] if x["kind"] == "TYPE"}
        expected = {"Alias(DirectPerson)": "Person", "One('aCcOuNt')": "Account",
                    "dm.ForeignKey('self')": "Account", "FK('special.Override')": "Override",
                    "dm.ManyToManyField('people.pErSoN', through='ledger.Link')": "Person"}
        for spelling, name in expected.items():
            r = self.rel(b, spelling)
            self.assertEqual(r["status"], "RESOLVED_LOCAL")
            self.assertEqual(classes[r["target"]["id"]], name)
            target = next(e for e in b['entities'] if e['id'] == r['target']['id'])
            expected_path = 'project/beta/models.py' if name == 'Person' else 'project/alpha/models.py'
            raw = next(raw for path, _, raw in self.entries() if path == expected_path)
            start = raw.index(('class ' + name + '(').encode())
            end = raw.find(b'\nclass ', start + 1)
            declaration = raw[start:end if end >= 0 else len(raw)].rstrip(b'\n')
            self.assertEqual(target['file_id'], c.file_identity(self.fixture['repository'], expected_path, c.digest(raw)))
            self.assertEqual(target['span'], [start, start + len(declaration)])
            self.assertEqual((r['guard'], r['type_purpose'], r['cause']), ('UNCONDITIONAL', 'RUNTIME', ''))
        through = self.rel(b, "dm.ManyToManyField('people.pErSoN', through='ledger.Link')", "THROUGH")
        self.assertEqual(classes[through["target"]["id"]], "Link")
        self.assertEqual(self.rel(b, "dm.CharField(max_length=30)")["status"], "NOT_APPLICABLE")
        self.assertEqual(self.rel(b, "custom('people.Person')")["framework"]["recognition"], "UNKNOWN")
        abstract = self.rel(b, "FK('Account')")
        self.assertTrue(abstract["unknown_remainder"])
        self.assertIn("ABSTRACT_RELATIVE_TARGET", abstract["cause"])
        self.assertNotIn("target", abstract)
        self.assertEqual([(x["kind"], x["weight"]) for x in graph["edges"] if x["kind"] == "FRAMEWORK_RELATION"], [("FRAMEWORK_RELATION", 2)])
        self.assertEqual(sum(x["kind"] == "FRAMEWORK_RELATION" and x["disposition"] == "INTERNAL_SELF_LOOP" for x in graph["evidence"]), 3)
        self.assertTrue(any(r["question"] == "IMPORT_TARGET" and r["unknown_remainder"] for r in b["relations"]))
        # The relationship string alone supplies a model dependency without any
        # direct source import of the target module.
        removed = self.entries([("from project.beta.models import Person as DirectPerson\n", ""),
                                ("    direct = Alias(DirectPerson)\n", "")])
        _, _, _, string_graph = self.read(removed)
        self.assertEqual([(x["kind"], x["weight"]) for x in string_graph["edges"]], [("FRAMEWORK_RELATION", 1)])
        reverse, _ = analyze(self.fixture["repository"], list(reversed(self.entries())))
        self.assertEqual(c.canonical(b), c.canonical(reverse))
        wrong = copy.deepcopy(b)
        wrong["framework_candidates"].pop()
        with self.assertRaises(c.CoreError):
            c.read_common(c.canonical(wrong), e)
        wrong = copy.deepcopy(b)
        self.rel(wrong, "FK('Account')")["unknown_remainder"] = False
        with self.assertRaises(c.CoreError):
            c.read_common(c.canonical(wrong), e)
        self.observations.append({"case": "relationship-witness", "counts": report["counts"], "graph": graph})

    def test_relationship_shadowing_metadata_and_ambiguity(self):
        variants = [
            ([("Alias = FK", "Alias = FK\nAlias = custom")], "Alias(DirectPerson)"),
            ([("Alias = FK", "Alias = FK\ndef mutate():\n    dm.ForeignKey = custom")], "Alias(DirectPerson)"),
            ([("Alias = FK", "Alias = FK\nFK = custom")], "Alias(DirectPerson)"),
            ([("Alias = FK", "Alias = FK\nopaque(dm)")], "Alias(DirectPerson)"),
            ([("Alias = FK", "Alias = FK\nopaque(FK)")], "dm.ForeignKey('self')"),
        ]
        for replacements, spelling in variants:
            b, _, _, _ = self.read(self.entries(replacements))
            # The revised policy retains the evidenced relationship branch but
            # every shadow/mutation/exposure still forbids exact resolution.
            relation = self.rel(b, spelling)
            self.assertEqual(relation["framework"]["recognition"], "PARTIAL_RELATIONSHIP")
            self.assertTrue(relation["unknown_remainder"])
            self.assertNotIn("target", relation)
            self.assertTrue(relation["candidates"])
        context = {"roots": ["."], "precedence": "ORDERED", "unavailable": [
            {"root": ".", "module": "django.db.models", "cause": "UNREADABLE_CAPTURE"}]}
        b, _, _, _ = self.read(self.entries(), provider_context=context)
        self.assertTrue(all(x["classification"] == "UNKNOWN" for x in b["framework_candidates"]))
        # Same-spelled local provider is not a fake implementation of the API.
        local = self.entries() + [("django.py", "RESOLUTION_ONLY", b"value = 1\n")]
        b, _, _, _ = self.read(local)
        self.assertTrue(all(x["classification"] == "UNKNOWN" for x in b["framework_candidates"]))
        framework = {"catalog": "django-3.2-static-v1", "apps": [{"name": "other", "label": "people"}]}
        b, _, _, graph = self.read(self.entries(), framework_context=framework)
        cross = self.rel(b, "dm.ManyToManyField('people.pErSoN', through='ledger.Link')")
        self.assertTrue(cross["unknown_remainder"])
        self.assertIn("AMBIGUOUS_APP_LABEL", cross["cause"])
        self.assertEqual(len(cross["candidates"]), 1)
        self.assertEqual([x["weight"] for x in graph["edges"] if x["kind"] == "FRAMEWORK_RELATION"], [1])
        for old, new in [("label = 'people'", "label = dynamic"), ("label = 'people'", "label = 'humans'")]:
            b, _, _, _ = self.read(self.entries([(old, new)]))
            self.assertNotIn("target", self.rel(b, "dm.ManyToManyField('people.pErSoN', through='ledger.Link')"))
        # Removing all app config source cannot manufacture directory labels.
        b, _, _, _ = self.read(self.entries()[1:])
        self.assertNotIn("target", self.rel(b, "One('aCcOuNt')"))
        explicit = {"catalog": "django-3.2-static-v1", "apps": [
            {"name": "project.alpha", "label": "ledger"}, {"name": "project.beta", "label": "people"}]}
        b, _, _, _ = self.read(self.entries()[1:], framework_context=explicit)
        self.assertEqual(self.rel(b, "One('aCcOuNt')")["status"], "RESOLVED_LOCAL")
        for replacement in ("settings.AUTH_USER_MODEL", "dynamic_target()"):
            b, _, _, _ = self.read(self.entries([("Alias(DirectPerson)", "Alias(" + replacement + ")")]))
            self.assertTrue(self.rel(b, "Alias(" + replacement + ")")["unknown_remainder"])
        # Duplicate physical model candidates stay visible; filtering an
        # excluded alternative cannot turn ambiguity into a runtime edge.
        duplicate = self.entries() + [("other/models.py", "RESOLUTION_ONLY",
            b"from django.db import models\nclass Person(models.Model):\n    class Meta:\n        app_label = 'people'\n")]
        b, _, _, graph = self.read(duplicate)
        cross = self.rel(b, "dm.ManyToManyField('people.pErSoN', through='ledger.Link')")
        self.assertEqual(len(cross["candidates"]), 2)
        self.assertEqual(cross["status"], "AMBIGUOUS")
        self.assertTrue(any(x["kind"] == "FRAMEWORK_RELATION" and x["disposition"] == "TARGET_UNAVAILABLE_EXCLUDED_OR_UNMAPPED" for x in graph["evidence"]))

    def test_type_only_provenance_aliases_and_opposite_branches(self):
        text = b'''from typing import TYPE_CHECKING as TC
import typing as ty
FLAG = TC
if FLAG:
    from dep import run as typed
    typed()
else:
    from dep import run as real
    real()
saved = typed
saved()
if not ty.TYPE_CHECKING:
    real()
else:
    typed()
if TC and unknown:
    real()
if ordinary_condition:
    real()
'''
        b, _, _, graph = self.read([("app.py", "APPLICATION", text), ("dep.py", "APPLICATION", b"def run(): pass\n")])
        calls = [r for r in b["relations"] if r["question"] == "CALLABLE_DECLARATION"]
        self.assertEqual(len(calls), 7)
        self.assertEqual([(r['site']['text'], r['guard'], r['type_purpose'])
                          for r in sorted(calls, key=lambda r: r['site']['span'])], [
            ('typed()', 'TYPE_CHECKING', 'TYPE_ONLY'), ('real()', 'RUNTIME_BRANCH', 'RUNTIME'),
            ('saved()', 'UNCONDITIONAL', 'TYPE_ONLY'), ('real()', 'RUNTIME_BRANCH', 'RUNTIME'),
            ('typed()', 'TYPE_CHECKING', 'TYPE_ONLY'), ('real()', 'TYPE_CONDITION_UNKNOWN', 'UNKNOWN'),
            ('real()', 'CONDITIONAL', 'RUNTIME')])
        self.assertEqual(sum(r["type_purpose"] == "TYPE_ONLY" for r in calls), 3)
        self.assertEqual(sum(r["type_purpose"] == "UNKNOWN" for r in calls), 1)
        self.assertEqual(next(r for r in calls if r["site"]["text"] == "saved()")["guard"], "UNCONDITIONAL")
        # Conditional-only module stores now retain exact provenance without
        # asserting availability at eager reads. Purpose/guard assertions above
        # remain unchanged; the MODULE preview excludes these uncertain calls.
        dep_id=next(f['id'] for f in b['source_files'] if f['path']=='dep.py')
        expected=c.target(c.entity_identity(dep_id,'EXECUTABLE',[0,15]))
        for call in calls:
            self.assertEqual((call['status'],call['unknown_remainder'],call['candidates']),
                             ('RECOVERED_PARTIAL',True,[expected]))
            self.assertEqual(call['cause'],'EAGER_MODULE_BINDING_UNCERTAIN')
        self.assertEqual(sorted((x["kind"], x["weight"]) for x in graph["edges"]), [("IMPORTS", 1)])
        for prefix in (b"TYPE_CHECKING = True\n", b"from typing import TYPE_CHECKING\nTYPE_CHECKING = flag\n"):
            source = prefix + b"from dep import run\nif TYPE_CHECKING:\n    run()\n"
            b, _, _, g = self.read([("app.py", "APPLICATION", source), ("dep.py", "APPLICATION", b"def run(): pass\n")])
            call = next(r for r in b["relations"] if r["question"] == "CALLABLE_DECLARATION")
            self.assertEqual((call["guard"], call["type_purpose"]), ("CONDITIONAL", "RUNTIME"))
            self.assertEqual(len(g["edges"]), 2)
        # Provenance follows re-exports and qualified calls too.
        b, _, _, g = self.read([("facade.py", "APPLICATION", b"from typing import TYPE_CHECKING\nif TYPE_CHECKING:\n    from dep import run\n"),
            ("dep.py", "APPLICATION", b"def run(): pass\n"), ("user.py", "APPLICATION", b"import facade\nfacade.run()\n")])
        call = next(r for r in b["relations"] if r["question"] == "CALLABLE_DECLARATION")
        self.assertEqual(call["type_purpose"], "TYPE_ONLY")
        self.assertFalse(any(x["kind"] == "INVOKES_DECLARED" for x in g["edges"]))
        # Class model provenance also carries a type-only Model base into its
        # relationship even when the field constructor is imported at runtime.
        changed = self.entries([("from django.db import models as dm", "from typing import TYPE_CHECKING\nif TYPE_CHECKING:\n    from django.db import models as dm")])
        b, _, _, g = self.read(changed)
        self.assertEqual(self.rel(b, "Alias(DirectPerson)")["type_purpose"], "TYPE_ONLY")
        self.assertFalse(any(x["kind"] == "FRAMEWORK_RELATION" for x in g["edges"]))
        guarded_alias = b"from typing import TYPE_CHECKING as TC\nif TC:\n    FLAG = TC\nif not FLAG:\n    from dep import run\nrun()\n"
        b, _, _, g = self.read([("app.py", "APPLICATION", guarded_alias), ("dep.py", "APPLICATION", b"def run(): pass\n")])
        self.assertEqual(next(r for r in b["relations"] if r["question"] == "CALLABLE_DECLARATION")["type_purpose"], "UNKNOWN")
        self.assertEqual(g["edges"], [])

    def test_git_framing_negative_cases_and_controlled_pipeline(self):
        raw = b"# utf-8\n# \xc3\xa9\nvalue = 1\n"
        blob = c.git_object_id("blob", raw, 40)
        frame = f"{blob} blob {len(raw)}\n".encode() + raw + b"\n"
        self.assertEqual(git.parse_batch(frame, [(blob, "blob", len(raw))]), [raw])
        for bad in (frame[:-1], frame + b"extra", frame.replace(b"value", b"VALUE"), frame.replace(b" blob ", b" tree ")):
            with self.assertRaises(c.CoreError):
                git.parse_batch(bad, [(blob, "blob", len(raw))])
        nul = b"binary\0body\nwith newline"
        oid = c.git_object_id("blob", nul, 40)
        self.assertEqual(git.parse_batch(f"{oid} blob {len(nul)}\n".encode() + nul + b"\n", [(oid, "blob", len(nul))]), [nul])
        env = git.isolated_environment({"PATH": "retained", "GIT_DIR": "wrong", "GIT_OBJECT_DIRECTORY": "wrong", "git_config_count": "8"})
        self.assertNotIn("GIT_DIR", env)
        self.assertNotIn("GIT_OBJECT_DIRECTORY", env)
        self.assertNotIn("git_config_count", env)
        tree = "2" * 40
        commit_raw = b"tree " + tree.encode() + b"\n\ncontrolled framing witness\n"
        commit = c.git_object_id("commit", commit_raw, 40)
        request = {"object_store": str(self.artifacts), "commit": commit, "tree": tree,
                   "files": [{"path": "a.py", "role": "APPLICATION", "blob_id": blob, "sha256": c.digest(raw), "byte_length": len(raw)}]}
        def objects(reader, oids, kind, **kwargs):
            return [commit_raw] if kind == "commit" else [raw]
        def run(reader, args, data=None, **kwargs):
            if args == ["--version"]:
                return b"controlled-protocol-test\n"
            self.assertEqual(args, ["ls-tree", "-z", "--full-tree", tree, "--", "a.py"])
            return f"100644 blob {blob}\ta.py\0".encode()
        with patch.object(git.GitReader, "run", run), patch.object(git.GitReader, "objects", objects), patch.object(git.shutil, "which", return_value="controlled-git"):
            entries, custody, costs = git.load_git(request)
            b, e, report, _ = self.read(entries, git_provenance=custody)
            captured, _, _, _ = self.read(entries)
            self.assertEqual(b["source_files"][0]["id"], captured["source_files"][0]["id"])
            self.assertEqual(b["analysis"]["source_mode"], "RAW_GIT")
            self.assertEqual(b["source_files"][0]["origin"], "RAW_GIT")
            # Normal CLI route, still explicitly controlled protocol input.
            controlled_request = self.artifacts / "controlled-git-request.json"
            controlled_request.write_bytes(c.canonical({"repository": self.fixture["repository"], "git": request}))
            with redirect_stdout(io.StringIO()) as output:
                status = cli.main(["--input", str(controlled_request), "--output", str(self.artifacts / "controlled-git-package")])
            self.assertEqual(status, 0, output.getvalue())
            self.assertEqual(json.loads(output.getvalue())["source_mode"], "RAW_GIT")
            wrong = copy.deepcopy(b)
            wrong["repository_snapshots"][0]["git"]["entries"][0]["blob_id"] = "a" * 40
            with self.assertRaisesRegex(c.CoreError, "independent Git input inventory"):
                c.read_common(c.canonical(wrong), e)
            for mutation in ({"sha256": "0" * 64}, {"blob_id": "0" * 40}, {"byte_length": 1}, {"path": "../a.py"}):
                invalid = copy.deepcopy(request)
                invalid["files"][0].update(mutation)
                with self.assertRaises(git.GitInputError) as caught:
                    git.load_git(invalid)
                self.assertEqual(len(caught.exception.inventory), 1)
            invalid = copy.deepcopy(request)
            invalid["tree"] = "3" * 40
            with self.assertRaisesRegex(git.GitInputError, "commit/recorded tree mismatch"):
                git.load_git(invalid)
            for record in (b"", f"120000 blob {blob}\ta.py\0".encode(), f"160000 commit {blob}\ta.py\0".encode()):
                with patch.object(git.GitReader, "run", lambda reader, args, **kwargs: b"controlled\n" if args == ["--version"] else record):
                    with self.assertRaises(git.GitInputError):
                        git.load_git(request)
        for bad in (b"100644 blob invalid\ta.py\0", f"100644 blob {blob}\tb.py\0".encode(), f"100644 blob {blob}\ta.py".encode()):
            with self.assertRaises(c.CoreError):
                git.parse_tree(bad, {"a.py"}, 40)
        self.observations.append({"case": "CONTROLLED_GIT_PROTOCOL_NOT_REAL_OBJECT_READ", "counts": report["counts"], "costs": costs})
        # Actual size-delimited reader, with only its subprocess boundary
        # replaced. Missing/oversize objects stop before batch bytes are read.
        reader = object.__new__(git.GitReader)
        with patch.object(git.GitReader, "run", side_effect=[f"{blob} blob {len(raw)}\n".encode(), frame]) as mocked:
            self.assertEqual(reader.objects([blob], "blob", per_object_bound=1048576), [raw])
            self.assertEqual(mocked.call_count, 2)
        for header in (f"{blob} missing\n", f"{blob} blob 1048577\n", f"{blob} tree 20\n"):
            with patch.object(git.GitReader, "run", return_value=header.encode()) as mocked:
                with self.assertRaises(c.CoreError):
                    reader.objects([blob], "blob", per_object_bound=1048576)
                self.assertEqual(mocked.call_count, 1)
        for data, status in [(b'\xef\xbb\xbf# coding: utf-8\nvalue = "\xc3\xa9"\n', 'PARSED'),
                             (b'# coding: latin-1\nvalue = 1\n', 'UNSUPPORTED'), (b'def broken(:\n', 'FAILED')]:
            record = {"path": "a.py", "role": "APPLICATION", "blob_id": c.git_object_id("blob", data, 40),
                      "mode": "100644", "sha256": c.digest(data), "byte_length": len(data)}
            custody = c.canonical({"commit": commit, "tree": tree, "entries": [record]})
            b, _, report, _ = self.read([("a.py", "APPLICATION", data)], git_provenance=custody)
            self.assertEqual(b["source_files"][0]["parse_status"], status)
            self.assertEqual(report["counts"]["input_files"], 1)

    def test_relationship_cli_publication_and_readback(self):
        request = {"repository": self.fixture["repository"], "framework_context": self.fixture["framework_context"], "files": [
            {"path": p, "role": r, "bytes_base64": base64.b64encode(raw).decode()} for p, r, raw in self.entries()]}
        input_path = self.artifacts / "relationship-request.json"
        input_path.write_bytes(c.canonical(request))
        destination = self.artifacts / "relationship-package"
        with redirect_stdout(io.StringIO()) as output:
            status = cli.main(["--input", str(input_path), "--output", str(destination), "--allow-degraded"])
        self.assertEqual(status, 0, output.getvalue())
        self.packages.append(destination)
        _, expected = analyze(self.fixture["repository"], self.entries())
        b, report, graph = c.read_package(destination, expected)
        self.assertEqual(report["scope"], "DEGRADED")
        self.assertEqual(report["independent_source_census"], "PASS")
        self.assertEqual(report["counts"]["framework_candidates"], 8)
        self.observations.append({"case": "captured-relationship-cli", "costs": json.loads(output.getvalue())})
