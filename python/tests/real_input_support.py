"""Attempt-owned Git plumbing and recorded subprocesses for bounded checks."""
import json
from pathlib import Path
import shutil
import subprocess
import sys
import time

from m2m_python_parser import common as c
from m2m_python_parser.git_intake import isolated_environment, SWITCHES

ROOT = Path(__file__).resolve().parents[1]


def recorded(command, directory, label, *, env=None, data=None, timeout=60):
    start = time.perf_counter_ns()
    try:
        result = subprocess.run(command, input=data, capture_output=True, cwd=ROOT,
                                env=env, timeout=timeout, check=False)
    except subprocess.TimeoutExpired as error:
        result = subprocess.CompletedProcess(command, 124, error.stdout or b"",
            (error.stderr or b"") + f"\nTIMEOUT after {timeout} seconds\n".encode())
    for kind in ("stdout", "stderr"):
        (directory / (label + "." + kind + ".log")).write_bytes(getattr(result, kind))
    record = {"command": command, "cwd": str(ROOT), "exit_code": result.returncode,
              "elapsed_microseconds": (time.perf_counter_ns() - start) // 1000,
              "stdin_byte_length": len(data or b""), "stdin_sha256": c.digest(data or b"")}
    (directory / (label + ".command.json")).write_bytes(c.canonical(record))
    return result, record


def fixture_store(directory, entries):
    """Use installed Git to write one new bare store, never an existing store."""
    directory.mkdir(exist_ok=False)
    store = directory / "inert store.git"
    template = directory / "empty template"
    template.mkdir(exist_ok=False)
    executable = shutil.which("git")
    c.check(bool(executable), "installed Git required for real fixture transport")
    env = isolated_environment()
    env.update(GIT_AUTHOR_NAME="Inert transport fixture", GIT_AUTHOR_EMAIL="fixture@example.invalid",
               GIT_COMMITTER_NAME="Inert transport fixture", GIT_COMMITTER_EMAIL="fixture@example.invalid",
               GIT_AUTHOR_DATE="2000-01-01T00:00:00Z", GIT_COMMITTER_DATE="2000-01-01T00:00:00Z")
    commands = []
    def run(args, data=None, *, initializing=False):
        argv = [executable, *SWITCHES, "-c", "core.hooksPath=" + str(template)]
        if not initializing:
            argv += ["--git-dir=" + str(store)]
        result, record = recorded(argv + args, directory, "setup-" + str(len(commands)), env=env, data=data)
        commands.append(record | {"stdout": result.stdout.decode("ascii").strip(),
                                  "stderr": result.stderr.decode("utf-8", "replace")})
        diagnostic = result.stderr.decode("utf-8", "replace")
        if "fatal: '$GIT_DIR' too big" in diagnostic:
            diagnostic += '\nUse a shorter module checkout and scratch path for this synthetic Git fixture.'
        c.check(result.returncode == 0, "fixture Git setup failed: " + diagnostic)
        return result.stdout.decode("ascii").strip()
    run(["init", "--bare", "--object-format=sha1", "--template=" + str(template), str(store)], initializing=True)
    hierarchy, manifest = {}, []
    # Existing Git plumbing batches inert bytes; no filters or worktree checkout.
    raw_paths = []
    for ordinal, (path, role, raw) in enumerate(entries):
        c.logical_path(path)
        raw_path = directory / ('source-' + str(ordinal) + '.raw')
        raw_path.write_bytes(raw)
        raw_paths.append(str(raw_path.resolve()))
    oids = run(["hash-object", "-w", "--no-filters", "--", *raw_paths]).splitlines()
    c.check(len(oids) == len(entries), "fixture Git batch count mismatch")
    for (path, role, raw), oid in zip(entries, oids):
        c.check(oid == c.git_object_id("blob", raw, 40), "fixture Git blob identity mismatch")
        node = hierarchy
        parts = path.split("/")
        for part in parts[:-1]:
            node = node.setdefault(part, {})
        node[parts[-1]] = oid
        manifest.append({"path": path, "role": role, "blob_id": oid,
                         "sha256": c.digest(raw), "byte_length": len(raw)})
    def write_tree(node):
        records = []
        for name, child in sorted(node.items()):
            if isinstance(child, dict):
                records.append(f"040000 tree {write_tree(child)}\t{name}\0".encode())
            else:
                records.append(f"100644 blob {child}\t{name}\0".encode())
        return run(["mktree", "-z"], b"".join(records))
    tree = write_tree(hierarchy)
    commit = run(["commit-tree", tree, "-m", "Inert bounded transport witness; no target execution"])
    request = {"object_store": str(store), "commit": commit, "tree": tree, "files": manifest}
    (directory / "setup-evidence.json").write_bytes(c.canonical({
        "status": "REAL_GIT_TRANSPORT_ON_SYNTHETIC_FIXTURE", "commands": commands,
        "identity": {k: env[k] for k in env if k.startswith(("GIT_AUTHOR_", "GIT_COMMITTER_"))},
        "request": request, "fixture_store_preserved": True}))
    return request
