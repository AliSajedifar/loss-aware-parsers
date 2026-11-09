"""Shared Parser assertions; importing this module never enters Adapter code."""
import ast
import base64
from collections import Counter
import json
import re
from pathlib import Path
import sys
from m2m_python_parser import common as c
from m2m_python_parser.native import analyze
from real_input_support import ROOT, fixture_store, recorded
from unittest.mock import patch
from check_support import PACKAGE_GRAPH

def assert_real_git(self):
    fixture = json.loads((ROOT / "tests/fixtures/wp2_sources.json").read_text())["package"]
    entries = [(f["path"], f["role"], f["text"].encode()) for f in fixture["files"]]
    if self.fixture_request:
        request = c.strict_json(Path(self.fixture_request).read_bytes())
        self.assertEqual(request["repository"], fixture["repository"])
        self.assertEqual({r["path"]:(r["role"],r["sha256"],r["byte_length"],r["blob_id"]) for r in request["git"]["files"]},
            {p:(role,c.digest(raw),len(raw),c.git_object_id("blob",raw,40)) for p,role,raw in entries})
    else:
        request = {"repository": fixture["repository"], "git": fixture_store(self.artifacts / "real Git fixture", entries)}
    request_path = self.artifacts / "real-git-request.json"
    request_path.write_bytes(c.canonical(request))
    package = self.artifacts / "real-git-package"
    result, command = recorded([sys.executable, "-I", "-B", str(ROOT / "wp1.py"), "--input", str(request_path),
                               "--output", str(package)], self.artifacts, "real-git-cli")
    self.assertEqual(result.returncode, 0, result.stderr.decode())
    self.packages.append(package)
    with patch.object(c, 'project_validated', side_effect=AssertionError('neutral boundary invoked preview')):
        git_bundle, report = c.read_neutral_package(package)
    graph = c.project_validated(git_bundle)
    captured, expected = analyze(fixture["repository"], entries)
    _, _, captured_graph = c.read_common(c.canonical(captured), expected)
    self.assertEqual(graph, captured_graph)
    nodes = {n["id"]: n["path"] for n in graph["nodes"]}
    self.assertEqual({(nodes[e["source"]], nodes[e["target"]], e["kind"]): e["weight"] for e in graph["edges"]}, PACKAGE_GRAPH)
    self.assertEqual(git_bundle["entities"], captured["entities"])
    self.assertEqual([r["site"] for r in git_bundle["invocation_sites"]], [r["site"] for r in captured["invocation_sites"]])
    self.assertEqual([(f["id"], f["bytes_base64"]) for f in git_bundle["source_files"]], [(f["id"], f["bytes_base64"]) for f in captured["source_files"]])
    self.assertTrue(all(f["origin"] == "RAW_GIT" for f in git_bundle["source_files"]))
    # Independent source census can be reused; immutable source provenance
    # comes from the original explicit request and fixture bytes.
    expected["inputs"] = tuple(tuple("RAW_GIT" if i == 5 else v for i, v in enumerate(row)) for row in expected["inputs"])
    expected["git_provenance"] = c.canonical({"commit": request["git"]["commit"], "tree": request["git"]["tree"],
        "entries": sorted([dict(row, mode="100644") for row in request["git"]["files"]], key=lambda r:r["path"].encode())})
    c.read_package(package, expected)
    return request, package, git_bundle, report, graph, result, command
