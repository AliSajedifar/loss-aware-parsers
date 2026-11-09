#!/usr/bin/env python3
"""Prepare a clean Maven Git checkout for run_validated_analysis.py; never run the application."""
from __future__ import annotations

import argparse
import email
import json
import os
from pathlib import Path
import subprocess
import urllib.parse
import zipfile

from run_validated_analysis import pinned_file, require, sha256, stop_owned_tree

PREPARE = "org.mono2micro.parser.validation.harness.PrepareRealProjectAnalysis"
VALIDATE = "org.mono2micro.parser.validation.harness.ValidateAnalysisPackage"


def pin(path: Path) -> dict:
    path = path.resolve(strict=True)
    require(path.is_file(), f"Expected a file: {path}")
    return {"path": str(path), "sha256": sha256(path)}


def packaged_runtime(project: Path) -> list[Path]:
    """Use the package's manifest, not wildcard libraries or installed SNAPSHOTs."""
    executable = project / "parser-real-project-analyzer/target/parser-real-project-analyzer-0.1.0-SNAPSHOT.jar"
    with zipfile.ZipFile(executable) as jar:
        manifest = jar.read("META-INF/MANIFEST.MF").decode("utf-8").replace("\r\n ", "").replace("\n ", "")
    entries = email.message_from_string(manifest).get("Class-Path", "").split()
    require(bool(entries), "Packaged runtime has no manifest Class-Path; run Maven package first")
    paths = [executable.resolve(strict=True)]
    for entry in entries:
        decoded = urllib.parse.unquote(entry)
        require(decoded.startswith("lib/") and ".." not in Path(decoded).parts,
                "Expected package-local lib/ runtime entry")
        path = (executable.parent / decoded).resolve(strict=True)
        require(path.is_file(), f"Runtime JAR is absent: {path}")
        paths.append(path)
    require(len(paths) == len(set(paths)), "Duplicate packaged runtime entry")
    return paths


def run_java(arguments: list[str], temporary: Path, timeout: float) -> None:
    env = os.environ.copy()
    for name in ("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS", "CLASSPATH", "PYTHONPATH"):
        env.pop(name, None)
    env["TEMP"] = env["TMP"] = str(temporary)
    process = subprocess.Popen(arguments, env=env, start_new_session=os.name != "nt",
                               creationflags=subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0,
                               stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                               text=True, encoding="utf-8", errors="replace")
    try:
        output, _ = process.communicate(timeout=timeout)
        print(output, end="", flush=True)
        if process.returncode:
            raise subprocess.CalledProcessError(process.returncode, arguments)
    finally:
        stop_owned_tree(process)
        process.stdout.close()


def root_spec(value: str) -> dict:
    path, separator, role = value.rpartition(":")
    if not separator or not path or role not in {"PRODUCTION", "TEST", "GENERATED"}:
        raise argparse.ArgumentTypeError("Use a repository-relative path:PRODUCTION|TEST|GENERATED")
    return {"path": path, "role": role}


def witness_for(checkout: Path, file: Path, key: str, revision: str) -> dict:
    with file.open(encoding="utf-8-sig") as stream:
        expected = json.load(stream)
    fields = {"source_path", "caller_signature", "target_signature", "target_source_path", "site_source_text"}
    require(set(expected) == fields and all(isinstance(v, str) and v for v in expected.values()),
            "Witness must contain exactly five nonempty source/caller/target/site fields; hashes are derived")
    for name in ("source_path", "target_source_path"):
        path = (checkout / expected[name]).resolve(strict=True)
        require(path.is_relative_to(checkout) and path.is_file(), "Witness file must be inside the subject")
        expected[name] = path.relative_to(checkout).as_posix()
    require(expected["source_path"] != expected["target_source_path"], "Witness must cross source files")
    source = checkout / expected["source_path"]
    require(expected["site_source_text"] in source.read_text(encoding="utf-8"), "Witness text is absent from source")
    expected.update(repository_key=key, revision=revision, source_original_sha256=sha256(source))
    return expected


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--project-root", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--java", type=Path, required=True, help="Analyzer-host JDK 21 java executable")
    parser.add_argument("--subject-java-home", type=Path, required=True, help="JDK used by Maven metadata evaluation")
    parser.add_argument("--maven", type=Path, required=True, help="Explicit Maven bin/mvn or bin/mvn.cmd")
    parser.add_argument("--maven-distribution", type=Path, required=True, help="Original matching Maven binary ZIP")
    parser.add_argument("--maven-provenance", choices=["EXPLICIT_DIRECT", "WRAPPER_DECLARED"], default="EXPLICIT_DIRECT")
    parser.add_argument("--maven-repository", type=Path, required=True)
    parser.add_argument("--repository", type=Path, required=True, help="Existing clean Git checkout with root pom.xml")
    parser.add_argument("--repository-key", required=True, help="Stable identity chosen by the project owner")
    parser.add_argument("--commit", required=True, help="Exact expected 40-character Git commit")
    parser.add_argument("--prepare-dir", type=Path, required=True, help="New preparation directory outside subject")
    parser.add_argument("--output", type=Path, required=True, help="New analysis directory with existing parent")
    parser.add_argument("--temporary-directory", type=Path, required=True, help="Existing writable process-local temp")
    parser.add_argument("--witness", type=Path, required=True, help="Five-field JSON witness; see configs/examples")
    parser.add_argument("--source-root", type=root_spec, action="append", help="Repeat; default src/main/java:PRODUCTION")
    parser.add_argument("--exclude", type=root_spec, action="append", help="Repeat; replaces default test/generated exclusions")
    parser.add_argument("--offline", action="store_true", help="Reuse prepared dependencies; not fresh installation")
    parser.add_argument("--maximum-heap-bytes", type=int, default=1073741824)
    parser.add_argument("--timeout-seconds", type=int, default=900, help="Each bounded command, at most 900 seconds")
    options = parser.parse_args()
    require(0 < options.timeout_seconds <= 900 and options.maximum_heap_bytes > 0, "Invalid timeout or heap")
    checkout = options.repository.resolve(strict=True)
    temporary = options.temporary_directory.resolve(strict=True)
    require(temporary.is_dir(), "Temporary directory must exist")
    preparation = options.prepare_dir.resolve()
    output = options.output.resolve()
    require(not preparation.exists() and not output.exists(), "Preparation and output paths must be new")
    expected = witness_for(checkout, options.witness, options.repository_key, options.commit)
    runtime = packaged_runtime(options.project_root.resolve(strict=True))
    java = pinned_file(pin(options.java))
    roots = options.source_root or [{"path": "src/main/java", "role": "PRODUCTION"}]
    excluded = options.exclude if options.exclude is not None else [
        {"path": "src/test/java", "role": "TEST"}, {"path": "target/generated-sources", "role": "GENERATED"}]
    args = [str(java), "-Xmx" + str(options.maximum_heap_bytes), "-Djava.io.tmpdir=" + str(temporary),
            "-cp", os.pathsep.join(map(str, runtime)), PREPARE, str(checkout), options.repository_key,
            options.commit, str(options.subject_java_home.resolve(strict=True)), str(options.maven.resolve(strict=True)),
            str(options.maven_distribution.resolve(strict=True)), str(options.maven_repository.resolve()),
            str(preparation), str(output), str(options.offline).lower(), str(options.maximum_heap_bytes),
            str(options.timeout_seconds * 1000), options.maven_provenance, json.dumps(roots), json.dumps(excluded)]
    run_java(args, temporary, options.timeout_seconds)
    config = {"java": pin(java), "authority": pin(preparation / "subject-authority.json"),
              "classpath": [pin(p) for p in runtime], "output_root": str(output),
              "temporary_directory": str(temporary), "maximum_heap_bytes": options.maximum_heap_bytes,
              "timeout_seconds": options.timeout_seconds, "remaining_external_budget_seconds": options.timeout_seconds,
              "expected": expected}
    with (preparation / "launch.json").open("x", encoding="utf-8") as stream:
        json.dump(config, stream, indent=2)
        stream.write("\n")
    print("LAUNCH_CONFIG", preparation / "launch.json")


if __name__ == "__main__":
    try:
        main()
    except subprocess.CalledProcessError as error:
        raise SystemExit(f"Java preparation failed (exit {error.returncode}); see diagnostics above.") from None
    except subprocess.TimeoutExpired as error:
        raise SystemExit(f"Java preparation exceeded {error.timeout} seconds; owned processes stopped.") from None
