"""Read only explicitly pinned Git objects; never working-tree content."""
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess
import time

from . import common as c
from .intake import ROLES

OID = re.compile(r"[0-9a-f]{40}|[0-9a-f]{64}")
SWITCHES = ["--no-replace-objects", "--no-lazy-fetch", "--no-optional-locks", "--literal-pathspecs"]


class GitInputError(c.CoreError):
    def __init__(self, message, inventory):
        super().__init__(message)
        self.inventory = tuple(tuple(sorted(row.items())) for row in inventory)


def isolated_environment(environ=None):
    env = {k: v for k, v in (os.environ if environ is None else environ).items()
           if not k.upper().startswith("GIT_")}
    env.update(GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=os.devnull,
               GIT_TERMINAL_PROMPT="0", GIT_NO_REPLACE_OBJECTS="1",
               GIT_NO_LAZY_FETCH="1", GIT_OPTIONAL_LOCKS="0",
               GIT_ATTR_NOSYSTEM="1")
    return env


def parse_batch(raw, specifications):
    """Exact OID/type/length framing, including embedded NULs and newlines."""
    offset, result = 0, []
    for oid, kind, size in specifications:
        end = raw.find(b"\n", offset)
        c.check(end >= 0, "truncated Git batch header")
        expected = f"{oid} {kind} {size}".encode("ascii")
        c.check(raw[offset:end] == expected, "Git batch header/OID/type/size mismatch")
        offset = end + 1
        body = raw[offset:offset + size]
        c.check(len(body) == size and raw[offset + size:offset + size + 1] == b"\n", "truncated Git batch body")
        c.check(c.git_object_id(kind, body, len(oid)) == oid, "Git object integrity mismatch")
        result.append(body)
        offset += size + 1
    c.check(offset == len(raw), "unexpected trailing Git batch bytes")
    return result


def parse_tree(raw, paths, oid_length):
    c.check(not raw or raw.endswith(b"\0"), "Git tree output lacks NUL terminator")
    rows = {}
    for record in raw.split(b"\0")[:-1]:
        head, sep, name = record.partition(b"\t")
        c.check(bool(sep), "invalid Git tree framing")
        try:
            mode, kind, oid = head.decode("ascii").split(" ")
            path = name.decode("utf-8", errors="strict")
        except (UnicodeError, ValueError) as error:
            raise c.CoreError("unsupported Git tree name/record") from error
        c.check(path in paths and path not in rows, "unexpected/duplicate selected Git tree entry")
        c.check(OID.fullmatch(oid) is not None and len(oid) == oid_length, "invalid Git tree OID")
        rows[path] = (mode, kind, oid)
    return rows


class GitReader:
    def __init__(self, object_store, capacity=None):
        self.capacity = c.capacity_config(capacity)
        locator = Path(object_store)
        c.check(locator.is_absolute() and locator.is_dir(), "explicit local Git object-store directory unavailable")
        self.git = shutil.which("git")
        c.check(bool(self.git), "existing Git executable unavailable")
        self.env = isolated_environment()
        self.locator = str(locator)
        self.commands = []
        # Unsupported switches fail closed before any repository read.
        self.version = self.run(["--version"], repository=False).decode("ascii").strip()

    def run(self, args, data=None, *, repository=True):
        command = [self.git, *SWITCHES]
        if repository:
            command += ["--git-dir=" + self.locator]
        command += args
        started = time.perf_counter_ns()
        try:
            result = subprocess.run(command, input=data, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                    env=self.env, timeout=self.capacity.git_timeout_seconds, check=False)
        except (OSError, subprocess.TimeoutExpired) as error:
            raise c.CoreError("Git object read unavailable: " + type(error).__name__) from error
        self.commands.append({"arguments": args, "exit_code": result.returncode,
            "input_bytes": len(data or b""), "output_bytes": len(result.stdout),
            "elapsed_microseconds": (time.perf_counter_ns() - started) // 1000})
        c.check(result.returncode == 0, "Git read failed: " + result.stderr.decode("utf-8", "replace")[:1000])
        return result.stdout

    def objects(self, oids, kind, per_object_bound=None, total_bound=None):
        cap = getattr(self, "capacity", c.capacity_config())
        per_object_bound = cap.file_bytes if per_object_bound is None else per_object_bound
        total_bound = cap.source_bytes if total_bound is None else total_bound
        data = ("\n".join(oids) + "\n").encode("ascii")
        headers = self.run(["cat-file", "--batch-check"], data).splitlines()
        c.check(len(headers) == len(oids), "Git batch-check population mismatch")
        specs = []
        for oid, header in zip(oids, headers):
            parts = header.decode("ascii").split(" ")
            c.check(len(parts) == 3 and parts[:2] == [oid, kind] and parts[2].isdigit(),
                    "missing or wrong-kind Git object: " + oid)
            size = int(parts[2])
            c.check(size <= per_object_bound, "Git object exceeds bounded input")
            specs.append((oid, kind, size))
        c.check(sum(s for _, _, s in specs) <= total_bound, "Git selected objects exceed explicit capacity")
        bodies = []
        for start in range(0, len(specs), cap.git_batch_objects):
            chunk = specs[start:start + cap.git_batch_objects]
            payload = ("\n".join(row[0] for row in chunk) + "\n").encode("ascii")
            bodies.extend(parse_batch(self.run(["cat-file", "--batch"], payload), chunk))
        return bodies


def validate_git_request(request, capacity=None):
    """Validate request shape before file-root lookup or Git/source operations."""
    c.check(type(request) is dict and set(request) == {"object_store", "commit", "tree", "files"},
            "raw-Git git requires object_store, commit, tree, and files")
    cap = c.capacity_config(capacity)
    c.check(type(request['object_store']) is str and bool(request['object_store']),
            'raw-Git git.object_store must be a nonempty path string')
    c.check(all(type(request[k]) is str and OID.fullmatch(request[k]) for k in ('commit', 'tree'))
            and len(request['commit']) == len(request['tree']), 'raw-Git git.commit/tree require full equal-length OIDs')
    files = request['files']
    c.check(type(files) is list and 0 < len(files) <= cap.files, 'raw-Git git.files must be a nonempty array within capacity')
    for row in files:
        c.check(type(row) is dict and {'path', 'role'} <= set(row) <= {'path', 'role', 'blob_id', 'sha256', 'byte_length'},
                'raw-Git git.files[] requires path and role; only blob_id, sha256, byte_length are optional')
        c.check(type(row['path']) is str and bool(row['path']), 'raw-Git git.files[].path must be a nonempty string')
        c.check(type(row['role']) is str and row['role'] in ROLES, 'raw-Git git.files[].role must be a supported role string')
        for key in ('blob_id', 'sha256'):
            c.check(key not in row or type(row[key]) is str, 'raw-Git git.files[].' + key + ' must be a string')
        c.check('byte_length' not in row or type(row['byte_length']) is int and row['byte_length'] >= 0,
                'raw-Git git.files[].byte_length must be a nonnegative integer')
    return files


def load_git(request, capacity=None):
    """Return explicit bytes, immutable provenance, and operational measurements.

    Failures retain every requested path in their inventory. No partial success
    package is produced for unavailable/nonregular objects or integrity errors.
    """
    cap = c.capacity_config(capacity)
    files = validate_git_request(request, cap)
    inventory = [{"path": f["path"], "role": f["role"], "disposition": "REQUESTED"} for f in files]
    try:
        commit, tree = request["commit"], request["tree"]
        c.check(all(type(x) is str and OID.fullmatch(x) for x in (commit, tree)) and len(commit) == len(tree), "full adopted commit/tree OIDs required")
        paths = set()
        for f in files:
            c.logical_path(f["path"])
            c.check(f["path"] not in paths and f["role"] in ROLES, "duplicate Git path or invalid role")
            paths.add(f["path"])
        reader = GitReader(request["object_store"], cap)
        commit_bytes, = reader.objects([commit], "commit")
        first = commit_bytes.split(b"\n", 1)[0]
        c.check(first == b"tree " + tree.encode("ascii"), "adopted commit/recorded tree mismatch")
        records = parse_tree(reader.run(["ls-tree", "-z", "--full-tree", tree, "--", *sorted(paths)]), paths, len(tree))
        for row in inventory:
            record = records.get(row["path"])
            row["disposition"] = "MISSING_TREE_ENTRY" if record is None else "REGULAR_BLOB" if record[:2] in {
                ("100644", "blob"), ("100755", "blob")} else "NONREGULAR_TREE_ENTRY"
            if record:
                row.update(mode=record[0], object_kind=record[1], blob_id=record[2])
        c.check(all(r["disposition"] == "REGULAR_BLOB" for r in inventory), "selected Git entry missing/nonregular; no source parsing attempted")
        blobs = reader.objects([records[f["path"]][2] for f in files], "blob")
        entries, provenance = [], []
        for f, row, raw in zip(files, inventory, blobs):
            mode, _, oid = records[f["path"]]
            record = {"path": f["path"], "role": f["role"], "blob_id": oid,
                      "mode": mode, "sha256": c.digest(raw), "byte_length": len(raw)}
            for key in ("blob_id", "sha256", "byte_length"):
                c.check(key not in f or f[key] == record[key], "inherited Git input integrity mismatch: " + f["path"] + ":" + key)
            row.update(disposition="RAW_BYTES_READ", sha256=record["sha256"], byte_length=len(raw))
            entries.append((f["path"], f["role"], raw))
            provenance.append(record)
        custody = {"commit": commit, "tree": tree, "entries": sorted(provenance, key=lambda r: r["path"].encode("utf-8"))}
        # Freeze all requested entry metadata before the frontend can run.
        frozen = c.canonical(custody)
        return entries, frozen, {"git_version": reader.version, "commands": reader.commands,
                                 "input_inventory": inventory}
    except (c.CoreError, OSError, TypeError, ValueError) as error:
        raise GitInputError(str(error), inventory) from error
