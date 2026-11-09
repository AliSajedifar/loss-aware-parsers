#!/usr/bin/env python3
"""Run the existing authority-bound semantic checkpoint with identity postconditions.

This wrapper is operational evidence, not an authority, signer, parser validator,
or replacement for RealProjectAnalyzer's publication checks. It never selects the
fixture-backed ParserCli or the unrestricted decomposition route.
"""
from __future__ import annotations

import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import signal
import subprocess
import time

ENTRY_POINT = "org.mono2micro.parser.validation.harness.RealProjectAnalyzer"
CHECKPOINT = "VALIDATED_ANALYSIS_PACKAGE"


def sha256(path: Path) -> str:
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def require(condition: bool, message: str) -> None:
    if not condition:
        raise ValueError(message)


def pinned_file(value: dict) -> Path:
    path = Path(value["path"]).resolve(strict=True)
    require(path.is_file(), f"Expected regular file: {path}")
    require(sha256(path) == value["sha256"], f"Input digest mismatch: {path}")
    return path


def command(config: dict) -> list[str]:
    java = pinned_file(config["java"])
    authority = pinned_file(config["authority"])
    classpath = [pinned_file(row) for row in config["classpath"]]
    require(bool(classpath), "A verified packaged runtime classpath is required")
    require(len(set(classpath)) == len(classpath), "Duplicate runtime classpath entry")
    jvm = []
    if "temporary_directory" in config:
        temporary = Path(config["temporary_directory"]).resolve(strict=True)
        require(temporary.is_dir(), "Temporary directory must exist")
        jvm.append("-Djava.io.tmpdir=" + str(temporary))
    if "maximum_heap_bytes" in config:
        heap = int(config["maximum_heap_bytes"])
        require(heap > 0, "Maximum heap must be positive")
        jvm.append("-Xmx" + str(heap))
    return [str(java), *jvm, "-cp", os.pathsep.join(map(str, classpath)), ENTRY_POINT,
            str(authority), CHECKPOINT]


def verify_bundle(bundle: dict, expected: dict) -> dict:
    snapshots = bundle["repository_snapshots"]
    require(len(snapshots) == 1, "Expected exactly one repository snapshot")
    require(snapshots[0]["repository_key"] == expected["repository_key"], "Wrong repository")
    require(snapshots[0]["revision"] == expected["revision"], "Wrong revision")
    files = {row["id"]: row for row in bundle["source_files"]}
    source = [row for row in files.values() if row["path"] == expected["source_path"]]
    require(len(source) == 1, "Required admitted source is absent or duplicated")
    source = source[0]
    original = base64.b64decode(source["original_content_base64"], validate=True)
    require(hashlib.sha256(original).hexdigest() == source["original_hash"]
            == expected["source_original_sha256"], "Wrong source bytes")
    entities = {row["id"]: row for row in bundle["entities"]}
    witnesses = []
    for site in bundle["invocation_sites"]:
        if site["file_id"] != source["id"] or site["declared_target"]["status"] != "RESOLVED_LOCAL":
            continue
        caller = entities.get(site["caller_id"], {})
        target_id = site["declared_target"].get("target", {}).get("stable_id")
        target = entities.get(target_id, {})
        if (caller.get("kind") != "EXECUTABLE" or target.get("kind") != "EXECUTABLE"
                or caller.get("signature") != expected["caller_signature"]
                or target.get("signature") != expected["target_signature"]
                or files.get(target.get("file_id"), {}).get("path") != expected["target_source_path"]):
            continue
        require(caller.get("file_id") == source["id"], "Witness caller has wrong source owner")
        require(target["file_id"] != source["id"], "Witness must cross source files")
        span = site["span"]
        start, end = span["start_original_byte"], span["end_original_byte"]
        require(0 <= start < end <= len(original), "Invalid witness source span")
        require(original[start:end].decode(source.get("encoding", "UTF-8"))
                == site["exact_source_slice"] == expected["site_source_text"], "Wrong witness source occurrence")
        joined = [r for r in bundle["relations"] if r.get("site_id") == site["id"]
                  and r["kind"] == "INVOKES_DECLARED" and r.get("source_id") == caller["id"]
                  and r.get("target_reference", {}).get("stable_id") == target_id
                  and r.get("declared_target", {}).get("status") == "RESOLVED_LOCAL"]
        require(len(joined) == 1, "Witness must have one coherent INVOKES_DECLARED relation")
        witnesses.append({"site_id": site["id"], "caller_id": caller["id"],
                          "target_id": target_id, "relation_id": joined[0]["id"]})
    require(bool(witnesses), "Required cross-file local witness is absent")
    return {"repository_key": snapshots[0]["repository_key"], "revision": snapshots[0]["revision"],
            "source_original_sha256": source["original_hash"], "witnesses": witnesses}


def verify_output(root: Path, config: dict) -> dict:
    with (root / "analysis-package.json").open(encoding="utf-8") as stream:
        descriptor = json.load(stream)
    require(descriptor["checkpoint"] == CHECKPOINT and descriptor["overall_status"] == "PASS",
            "No successful semantic checkpoint descriptor")
    require(descriptor["authority_file_sha256"] == config["authority"]["sha256"], "Wrong authority")
    require(descriptor["repository_key"] == config["expected"]["repository_key"]
            and descriptor["subject_commit"] == config["expected"]["revision"], "Wrong package subject")
    canonical = root / "run-1/canonical-bundle.json"
    require(descriptor["canonical_bundle_sha256"] == sha256(canonical), "Published canonical digest mismatch")
    require((root / "SHA256SUMS").is_file(), "Publication checksum manifest is absent")
    # This is a bounded postcondition check after the production Java validators.
    # It does not assert independent whole-project schema/RI or accuracy validation.
    with canonical.open(encoding="utf-8") as stream:
        witness = verify_bundle(json.load(stream), config["expected"])
    return {"canonical_bundle_sha256": sha256(canonical), "witness": witness}


def stop_owned_tree(process: subprocess.Popen) -> None:
    if process.poll() is not None:
        return
    if os.name == "nt":
        subprocess.run(["taskkill", "/PID", str(process.pid), "/T", "/F"],
                       check=True, capture_output=True, timeout=30)
    else:
        os.killpg(process.pid, signal.SIGKILL)
    process.wait(timeout=30)


def run(config: dict, receipt: Path) -> dict:
    root = Path(config["output_root"]).resolve()
    require(not root.exists(), "Output root already exists; never reuse a scientific attempt")
    receipt = receipt.resolve()
    require(not receipt.is_relative_to(root), "Receipt must be outside the create-once output root")
    cap = min(float(config["timeout_seconds"]), float(config["remaining_external_budget_seconds"]), 900)
    require(cap > 0, "No external-command budget remains")
    args = command(config)
    receipt.parent.mkdir(parents=True, exist_ok=True)
    with receipt.open("x", encoding="utf-8") as stream:
        stream.write("{}\n")
    started = time.monotonic()
    result = {"command": args, "checkpoint": CHECKPOINT, "timeout_seconds": cap,
              "output_root": str(root), "status": "FAILED", "authority_sha256": config["authority"]["sha256"]}
    process = None
    try:
        env = os.environ.copy()
        for name in ("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS", "CLASSPATH", "PYTHONPATH"):
            env.pop(name, None)
        if "temporary_directory" in config:
            env["TEMP"] = env["TMP"] = str(Path(config["temporary_directory"]).resolve(strict=True))
        with receipt.with_suffix(".stdout.log").open("xb") as stdout, receipt.with_suffix(".stderr.log").open("xb") as stderr:
            process = subprocess.Popen(args, stdout=stdout, stderr=stderr, env=env,
                                       start_new_session=os.name != "nt",
                                       creationflags=subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0)
            result["pid"] = process.pid
            result["exit_code"] = process.wait(timeout=cap)
        require(result["exit_code"] == 0, "RealProjectAnalyzer failed; preserve output and logs")
        result["output_check"] = verify_output(root, config)
        result["status"] = "PASS_SEMANTIC_CHECKPOINT_AND_WITNESS"
    except BaseException as error:
        result["error"] = f"{type(error).__name__}: {error}"
        raise
    finally:
        if process is not None:
            stop_owned_tree(process)
        result["elapsed_seconds"] = time.monotonic() - started
        receipt.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("config", type=Path, help="Data-only launch config; does not authorize or sign an authority")
    parser.add_argument("receipt", type=Path, help="Create-once receipt outside the authority output root")
    options = parser.parse_args()
    with options.config.open(encoding="utf-8") as stream:
        run(json.load(stream), options.receipt)
