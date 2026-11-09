"""Prepare an explicit captured-byte request without executing selected source."""

import argparse
import base64
import os
from pathlib import Path
import stat
import sys
import unicodedata

sys.dont_write_bytecode = True
ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'src'))

from m2m_python_parser import common as c
from m2m_python_parser.cli import _capture_request
from m2m_python_parser.intake import ROLES, capture
from m2m_python_parser.source_view import apply as apply_source_view


def no_links(path):
    """Check every existing component before resolving or opening a path."""
    path = Path(os.path.abspath(path))
    for part in reversed((path, *path.parents)):
        try:
            info = part.lstat()
        except FileNotFoundError:
            continue
        c.check(not stat.S_ISLNK(info.st_mode) and not
                (getattr(info, 'st_file_attributes', 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT),
                'path contains a link/reparse point: ' + str(part))
    return path


def read_regular(path, limit):
    path = no_links(path)
    before = path.stat()
    c.check(stat.S_ISREG(before.st_mode), 'selected input is not a regular file: ' + str(path))
    c.check(before.st_size <= limit, 'selected input exceeds byte capacity: ' + str(path))
    with path.open('rb') as stream:
        opened = os.fstat(stream.fileno())
        c.check((before.st_dev, before.st_ino) == (opened.st_dev, opened.st_ino),
                'selected input changed while opening: ' + str(path))
        raw = stream.read(limit + 1)
        after = os.fstat(stream.fileno())
    no_links(path)
    current = path.stat()
    signature = lambda s: (s.st_dev, s.st_ino, s.st_size, s.st_mtime_ns)
    c.check(signature(before) == signature(after) == signature(current) and len(raw) == before.st_size,
            'selected input changed while reading: ' + str(path))
    c.check(len(raw) <= limit, 'selected input exceeds byte capacity: ' + str(path))
    return raw, (before.st_dev, before.st_ino)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--source-root', required=True, type=Path,
                        help='physical source directory; relative to the caller directory')
    parser.add_argument('--repository', required=True, help='stable logical repository identity')
    parser.add_argument('--file', action='append', nargs=2, required=True, metavar=('ROLE', 'PATH'),
                        help='explicit role and forward-slash path relative to source-root; repeat per file')
    for name in ('provider-context', 'framework-context', 'source-view', 'capacity'):
        parser.add_argument('--' + name, type=Path, help='JSON object in the existing ' + name + ' contract')
    parser.add_argument('--output', required=True, type=Path, help='new request JSON; existing parent required')
    args = parser.parse_args(argv)
    try:
        c.require_runtime()
        request = {'repository': args.repository, 'files': []}
        cap = c.capacity_config()
        if args.capacity:
            request['capacity'] = c.strict_json(read_regular(args.capacity, cap.request_bytes)[0])
            cap = c.capacity_config(request['capacity'])
        for field in ('provider_context', 'framework_context', 'source_view'):
            path = getattr(args, field)
            if path:
                request[field] = c.strict_json(read_regular(path, cap.request_bytes)[0])
        context = c.provider_context(request.get('provider_context'))
        c.framework_context(request.get('framework_context'))
        c.source_view(request.get('source_view'))
        c.check(bool(args.repository), 'repository identity required')
        c.check(0 < len(args.file) <= cap.files, 'capture file count exceeds explicit capacity')
        source_root = no_links(args.source_root)
        c.check(source_root.is_dir(), 'source-root must be an existing directory')
        output = no_links(args.output)
        c.check(output.parent.is_dir() and not output.exists(), 'request output needs an existing parent and a new filename')
        paths, physical, total = set(), set(), 0
        # Explicit files only: no discovery, glob expansion, role inference or target imports.
        for role, logical in args.file:
            c.logical_path(logical)
            c.file_root(logical, context)
            c.check(role in ROLES, 'invalid source role: ' + role)
            key = unicodedata.normalize('NFC', logical).casefold()
            c.check(key not in paths, 'duplicate/colliding logical source path: ' + logical)
            paths.add(key)
            source = no_links(source_root.joinpath(*logical.split('/')))
            c.check(source.resolve().is_relative_to(source_root.resolve()), 'source path escapes source-root')
            raw, identity = read_regular(source, min(cap.file_bytes, cap.source_bytes - total))
            c.check(identity not in physical, 'multiple paths select the same physical file: ' + logical)
            physical.add(identity)
            total += len(raw)
            request['files'].append({'path': logical, 'role': role,
                                    'bytes_base64': base64.b64encode(raw).decode('ascii')})
        raw_request = c.canonical(request)
        c.check(len(raw_request) <= cap.request_bytes, 'captured request exceeds declared byte capacity')
        repository, entries, _, _, view = _capture_request(request, cap, include_view=True)
        sources = capture(repository, entries, capacity=cap)
        apply_source_view(sources, view)
        no_links(output)
        with output.open('xb') as stream:
            stream.write(raw_request)
        print(c.canonical({'outcome': 'CAPTURE_PREPARED', 'request': str(output),
            'repository': repository, 'input_files': len(entries), 'input_bytes': total,
            'files': [{k: s.record[k] for k in ('path', 'role', 'sha256', 'byte_length', 'parse_status', 'cause')}
                      for s in sources]}).decode('utf-8'))
        return 0
    except (c.CoreError, OSError) as error:
        print(f'FAILED: {error}', file=sys.stderr)
        return 1


if __name__ == '__main__':
    sys.stdout.reconfigure(encoding='utf-8')
    sys.stderr.reconfigure(encoding='utf-8')
    raise SystemExit(main())
