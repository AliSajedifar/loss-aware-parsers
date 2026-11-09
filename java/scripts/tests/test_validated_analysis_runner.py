import base64
import copy
import hashlib
import sys
import tempfile
from pathlib import Path
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from run_validated_analysis import CHECKPOINT, ENTRY_POINT, command, verify_bundle


class ValidatedAnalysisRunnerTest(unittest.TestCase):
    def setUp(self):
        source = b"other.work()"
        digest = hashlib.sha256(source).hexdigest()
        self.expected = dict(repository_key="fixture/repository", revision="a" * 40,
                             source_path="src/Caller.java", source_original_sha256=digest,
                             caller_signature="call()", target_signature="work()",
                             target_source_path="src/Other.java", site_source_text="other.work()")
        resolution = {"status": "RESOLVED_LOCAL", "target": {"stable_id": "target"}}
        self.bundle = dict(repository_snapshots=[dict(repository_key="fixture/repository", revision="a" * 40)],
            source_files=[dict(id="f1", path="src/Caller.java", original_hash=digest,
                               original_content_base64=base64.b64encode(source).decode()), dict(id="f2", path="src/Other.java")],
            entities=[dict(id="caller", kind="EXECUTABLE", file_id="f1", signature="call()"),
                      dict(id="target", kind="EXECUTABLE", file_id="f2", signature="work()")],
            invocation_sites=[dict(id="site", file_id="f1", caller_id="caller", declared_target=resolution,
                                   span=dict(start_original_byte=0, end_original_byte=len(source)), exact_source_slice="other.work()")],
            relations=[dict(id="relation", site_id="site", source_id="caller", kind="INVOKES_DECLARED",
                            target_reference={"stable_id": "target"}, declared_target=resolution)])

    def test_requires_real_repository_revision_source_and_cross_file_witness(self):
        self.assertEqual(verify_bundle(self.bundle, self.expected)["witnesses"][0]["site_id"], "site")
        mutations = [
            (lambda b: b["repository_snapshots"][0].update(repository_key="fixture/demo"), "Wrong repository"),
            (lambda b: b["repository_snapshots"][0].update(revision="b" * 40), "Wrong revision"),
            (lambda b: b["source_files"][0].update(original_hash="0" * 64), "Wrong source bytes"),
            (lambda b: b["invocation_sites"][0].update(exact_source_slice="wrong()"), "Wrong witness"),
            (lambda b: b["relations"].clear(), "coherent INVOKES_DECLARED"),
            (lambda b: b["entities"][1].update(kind="TYPE"), "witness is absent"),
            (lambda b: b["invocation_sites"][0]["declared_target"].update(status="UNRESOLVED"), "witness is absent"),
        ]
        for mutate, message in mutations:
            with self.subTest(message=message):
                bundle = copy.deepcopy(self.bundle); mutate(bundle)
                with self.assertRaisesRegex(ValueError, message): verify_bundle(bundle, self.expected)

    def test_launch_can_only_select_real_semantic_checkpoint_and_pinned_inputs(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            def pin(name):
                path = root / name; path.write_bytes(name.encode())
                return {"path": str(path), "sha256": hashlib.sha256(name.encode()).hexdigest()}
            config = dict(java=pin("java.exe"), authority=pin("authority.yaml"), classpath=[pin("runtime.jar")])
            args = command(config)
            self.assertEqual(args[-3:], [ENTRY_POINT, config["authority"]["path"], CHECKPOINT])
            self.assertNotIn("org.mono2micro.parser.cli.ParserCli", args)
            config.update(temporary_directory=str(root), maximum_heap_bytes=536870912)
            controlled = command(config)
            self.assertIn("-Djava.io.tmpdir=" + str(root.resolve()), controlled)
            self.assertIn("-Xmx536870912", controlled)
            config["temporary_directory"] = str(root / "absent")
            with self.assertRaises(FileNotFoundError): command(config)
            config["temporary_directory"] = str(root)
            config["maximum_heap_bytes"] = 0
            with self.assertRaisesRegex(ValueError, "heap must be positive"): command(config)
            config["maximum_heap_bytes"] = 536870912
            config["classpath"][0]["sha256"] = "0" * 64
            with self.assertRaisesRegex(ValueError, "digest mismatch"): command(config)


if __name__ == "__main__":
    unittest.main()
