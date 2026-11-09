import json
import contextlib
import io
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import prepare_analysis as preparation
import run_validated_analysis as runner


class AnalysisWorkflowTest(unittest.TestCase):
    def test_preparation_retains_child_diagnostics_and_nonzero_exit(self):
        with tempfile.TemporaryDirectory() as directory:
            captured = io.StringIO()
            with contextlib.redirect_stdout(captured):
                with self.assertRaises(subprocess.CalledProcessError) as failure:
                    preparation.run_java([sys.executable, "-B", "-c",
                                          "import sys; print('specific metadata failure', file=sys.stderr); sys.exit(7)"],
                                         Path(directory), 10)
            self.assertEqual(failure.exception.returncode, 7)
            self.assertIn("specific metadata failure", captured.getvalue())

    def test_runtime_follows_packaged_manifest_and_requires_all_files(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            target = root / "parser-real-project-analyzer/target"
            (target / "lib").mkdir(parents=True)
            executable = target / "parser-real-project-analyzer-0.1.0-SNAPSHOT.jar"
            with zipfile.ZipFile(executable, "w") as jar:
                jar.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\nClass-Path: lib/first.jar\r\n lib/second.jar\r\n\r\n".replace("\r\n lib", " \r\n lib"))
            (target / "lib/first.jar").write_bytes(b"one")
            with self.assertRaises(FileNotFoundError):
                preparation.packaged_runtime(root)
            (target / "lib/second.jar").write_bytes(b"two")
            (target / "lib/unlisted-stale.jar").write_bytes(b"stale")
            self.assertEqual([p.name for p in preparation.packaged_runtime(root)],
                             [executable.name, "first.jar", "second.jar"])

    def test_witness_hash_is_derived_and_cannot_escape_subject(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            subject = root / "subject with spaces"
            subject.mkdir()
            (subject / "Caller.java").write_text("other.work()", encoding="utf-8")
            (subject / "Other.java").write_text("class Other {}", encoding="utf-8")
            spec = dict(source_path="Caller.java", target_source_path="Other.java",
                        caller_signature="call()", target_signature="work()", site_source_text="other.work()")
            witness = root / "witness.json"
            witness.write_text(json.dumps(spec), encoding="utf-8")
            result = preparation.witness_for(subject, witness, "user/example", "a" * 40)
            self.assertEqual(result["source_original_sha256"], runner.sha256(subject / "Caller.java"))
            spec["target_source_path"] = "../witness.json"
            witness.write_text(json.dumps(spec), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "inside the subject"):
                preparation.witness_for(subject, witness, "user/example", "a" * 40)

    def test_relative_paths_use_callers_working_directory_and_preserve_spaces(self):
        before = Path.cwd()
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            nested = root / "other working directory"
            nested.mkdir()
            for name in ("java.exe", "authority.json", "runtime.jar"):
                (root / name).write_bytes(name.encode())
            config = {"java": preparation.pin(root / "java.exe"),
                      "authority": preparation.pin(root / "authority.json"),
                      "classpath": [preparation.pin(root / "runtime.jar")]}
            expected = runner.command(config)
            for value in [config["java"], config["authority"], *config["classpath"]]:
                value["path"] = "../" + Path(value["path"]).name
            try:
                os.chdir(nested)
                self.assertEqual(runner.command(config), expected)
            finally:
                os.chdir(before)

    def test_failure_propagates_with_receipt_without_fallback(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            config = dict(output_root=str(root / "output"), timeout_seconds=10,
                          remaining_external_budget_seconds=10, authority={"sha256": "a" * 64})
            process = Mock()
            process.wait.return_value = 7
            process.poll.return_value = 7
            process.pid = 1234
            receipt = root / "receipt.json"
            with patch.object(runner, "command", return_value=["java", runner.ENTRY_POINT, runner.CHECKPOINT]), \
                    patch.object(runner.subprocess, "Popen", return_value=process) as launch, \
                    patch.object(runner, "verify_output") as verify:
                with self.assertRaisesRegex(ValueError, "RealProjectAnalyzer failed"):
                    runner.run(config, receipt)
                launch.assert_called_once()
                verify.assert_not_called()
            recorded = json.loads(receipt.read_text())
            self.assertEqual((recorded["status"], recorded["exit_code"]), ("FAILED", 7))
            with self.assertRaisesRegex(ValueError, "outside"):
                runner.run(config, root / "output/receipt.json")
            self.assertFalse((root / "output").exists())

    def test_help_and_missing_arguments_have_no_analysis_side_effects(self):
        scripts = Path(__file__).resolve().parents[1]
        with tempfile.TemporaryDirectory() as directory:
            for name in ("prepare_analysis.py", "run_validated_analysis.py", "validate_analysis.py"):
                result = subprocess.run([sys.executable, "-B", str(scripts / name), "--help"],
                                        cwd=directory, capture_output=True, text=True, timeout=10)
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertIn("usage:", result.stdout)
                missing = subprocess.run([sys.executable, "-B", str(scripts / name)],
                                         cwd=directory, capture_output=True, text=True, timeout=10)
                self.assertEqual(missing.returncode, 2)
            self.assertEqual(list(Path(directory).iterdir()), [])


if __name__ == "__main__":
    unittest.main()
