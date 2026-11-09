"""Explicit captured bytes only; no repository enumeration or target imports."""

from __future__ import annotations

import ast
import base64
import codecs
import io
import re
import tokenize
import unicodedata
from dataclasses import dataclass
from functools import cached_property
from bisect import bisect_left
from itertools import islice

from .common import CoreError, digest, file_identity, logical_path, require_runtime

ROLES = {"APPLICATION", "TEST", "CONFIGURATION", "MANAGEMENT", "MIGRATION",
         "GENERATED", "RESOLUTION_ONLY"}


@dataclass
class CapturedSource:
    record: dict
    raw: bytes
    input_key: tuple = ()
    input_expectation: tuple = ()
    text: str = ""
    tree: ast.Module | None = None
    original_tree: ast.Module | None = None
    excluded_nodes: frozenset = frozenset()
    boundary_effects: tuple = ()
    bom: int = 0

    def byte_offset(self, line: int, utf8_column: int) -> int:
        # AST columns are UTF-8 byte columns, including on a Unicode source line.
        return self._line_index[1][line - 1] + utf8_column

    def lines(self):
        return self._line_index[0]

    @cached_property
    def _line_index(self):
        # Only Python universal newlines split lines; U+2028 and form-feed do not.
        parts = re.split(b"(\r\n|\r|\n)", self.raw[self.bom:])
        lines = tuple(parts[i] + (parts[i + 1] if i + 1 < len(parts) else b"")
                      for i in range(0, len(parts), 2))
        starts, offset = [], self.bom
        for line in lines:
            starts.append(offset)
            offset += len(line)
        return lines, tuple(starts), tuple(line.decode("utf-8") for line in lines)

    def span(self, node: ast.AST) -> list[int]:
        if not all(hasattr(node, k) for k in
                   ("lineno", "col_offset", "end_lineno", "end_col_offset")):
            raise CoreError("required AST end anchor unavailable")
        return [self.byte_offset(node.lineno, node.col_offset),
                self.byte_offset(node.end_lineno, node.end_col_offset)]

    def token_offset(self, position: tuple[int, int]) -> int:
        line, column = position
        text_line = self._line_index[2][line - 1]
        return self.byte_offset(line, len(text_line[:column].encode("utf-8")))

    def tokens(self):
        token_text = self.text.replace("\r\n", "\n").replace("\r", "\n")
        return tokenize.generate_tokens(io.StringIO(token_text).readline)

    @cached_property
    def _token_index(self):
        # Attempt-local source cache only. No decoded source or anchor changes.
        rows = []
        for token in self.tokens():
            start = self.token_offset(token.start) if token.start[0] <= len(self.lines()) else len(self.raw)
            end = self.token_offset(token.end) if token.end[0] <= len(self.lines()) else len(self.raw)
            rows.append((token, start, end))
        return tuple(row[1] for row in rows), tuple(rows)

    def parameter_name(self, node):
        start, end = self.span(node)
        offsets, rows = self._token_index
        for token, offset, finish in islice(rows, bisect_left(offsets, start), None):
            if offset > start:
                break
            if token.type != tokenize.NAME:
                continue
            if offset == start and unicodedata.normalize("NFKC", token.string) == node.arg:
                if finish <= end:
                    return [start, finish]
        raise CoreError("parameter name has no exact token anchor")

    def declaration_name(self, node: ast.AST) -> list[int]:
        start, end = self.span(node)
        pending = False
        # Token use is limited to the declaration-name component AST omits.
        offsets, rows = self._token_index
        for token, offset, finish in islice(rows, bisect_left(offsets, start), None):
            if offset >= end:
                break
            if pending and token.type == tokenize.NAME:
                if unicodedata.normalize("NFKC", token.string) != node.name:
                    raise CoreError("declaration-name/token disagreement")
                return [offset, finish]
            if token.string in {"def", "class"}:
                pending = True
        raise CoreError("declaration name has no exact token anchor")


def capture(repository: str, entries: list[tuple[str, str, bytes]], *, origin="CAPTURED_FILE", capacity=None) -> list[CapturedSource]:
    """Capture explicit (logical path, role, original bytes), then decode/parse.

    All inventory records precede frontend work. Invalid/unsupported source is
    retained as a failed disposition, never replaced with an empty module.
    """
    from .capacity import capacity as capacity_config
    cap = capacity_config(capacity)
    require_runtime()
    if origin not in {"CAPTURED_FILE", "RAW_GIT"}:
        raise CoreError("unsupported source origin")
    if type(repository) is not str or not repository or not entries:
        raise CoreError("repository identity and at least one captured file required")
    if any(type(raw) is not bytes for _, _, raw in entries):
        raise CoreError("captured source must contain original bytes")
    if len(entries) > cap.files or sum(len(raw) for _, _, raw in entries) > cap.source_bytes:
        raise CoreError("captured input exceeds explicit capacity")
    sources = []
    paths = set()
    for path, role, raw in entries:
        logical_path(path)
        if path in paths or type(role) is not str or role not in ROLES:
            raise CoreError("duplicate path, invalid source role, or non-byte input")
        if len(raw) > cap.file_bytes:
            raise CoreError("captured file exceeds explicit capacity")
        paths.add(path)
        sha = digest(raw)
        source_id = file_identity(repository, path, sha)
        # Request/capture identity is retained separately from mutable output
        # records. Only immutable scalars enter the independent expectation.
        input_key = (source_id, path, sha, len(raw), role, origin, "CAPTURED")
        record = {"id": source_id, "path": path,
                  "role": role, "origin": origin, "sha256": sha,
                  "byte_length": len(raw), "bytes_base64": base64.b64encode(raw).decode("ascii"),
                  "capture_status": "CAPTURED", "parse_status": "NOT_ATTEMPTED",
                  "cause": "", "encoding": "UNKNOWN"}
        sources.append(CapturedSource(record, raw, input_key=input_key))
    sources.sort(key=lambda s: s.record["path"].encode("utf-8"))
    for source in sources:
        try:
            encoding, _ = tokenize.detect_encoding(io.BytesIO(source.raw).readline)
            source.record["encoding"] = encoding
            if codecs.lookup(encoding).name not in {"utf-8", "utf-8-sig"}:
                source.record.update(parse_status="UNSUPPORTED", cause="UNSUPPORTED_ENCODING")
                continue
            source.bom = 3 if source.raw.startswith(codecs.BOM_UTF8) else 0
            source.text = source.raw[source.bom:].decode("utf-8", errors="strict")
            # The dependency profile does not select optional type comments.
            # Preserve them in raw bytes without gating ordinary core syntax;
            # actual annotation expressions remain part of the normal AST.
            source.tree = ast.parse(source.text, filename=source.record["path"],
                                    mode="exec", type_comments=False, optimize=0)
            # Iterative preflight bounds every subsequent recursive AST visitor.
            # Parsing succeeded, but analysis is unsupported above depth 200;
            # preserve the complete byte inventory and continue other files.
            pending = [(source.tree, 0)]
            while pending:
                node, depth = pending.pop()
                if depth > 200:
                    source.tree = None
                    source.record.update(parse_status="UNSUPPORTED", cause="PARSED_AST_ANALYSIS_DEPTH_200")
                    break
                pending.extend((child, depth + 1) for child in ast.iter_child_nodes(node))
            if source.tree is None:
                continue
            source.record["parse_status"] = "PARSED"
        except (SyntaxError, UnicodeError, LookupError, ValueError, RecursionError) as error:
            source.tree = None
            source.record.update(parse_status="FAILED", cause=type(error).__name__)
        finally:
            # This runs for unsupported encodings and failed parses as well.
            # Freeze the attributable frontend disposition before native mapping
            # can mutate or omit any output dictionaries.
            source.input_expectation = source.input_key + (
                source.record["parse_status"], source.record["cause"], source.record["encoding"])
    return sources
