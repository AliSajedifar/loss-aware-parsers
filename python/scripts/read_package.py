"""Validate a native package with the independent reader and print bounded facts."""

import argparse
from pathlib import Path
import sys

sys.dont_write_bytecode = True
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'src'))

from m2m_python_parser import common as c


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--input', required=True, type=Path, help='three-member package directory')
    parser.add_argument('--limit', type=int, default=12, help='rows per fact family, 0..1000 (default: 12)')
    args = parser.parse_args(argv)
    try:
        c.check(0 <= args.limit <= 1000, 'inspection limit must be between 0 and 1000')
        bundle, report = c.read_neutral_package(args.input)
        print(c.canonical({'report': report, 'repository': bundle['analysis']['repository'],
            'source_files': [{k: row[k] for k in ('path', 'role', 'sha256', 'byte_length', 'parse_status', 'cause')}
                             for row in bundle['source_files'][:args.limit]],
            'entities': bundle['entities'][:args.limit], 'relations': bundle['relations'][:args.limit],
            'limit_per_family': args.limit}).decode('utf-8'))
        return 0
    except (c.CoreError, OSError) as error:
        print(f'FAILED: {error}', file=sys.stderr)
        return 1


if __name__ == '__main__':
    sys.stdout.reconfigure(encoding='utf-8')
    sys.stderr.reconfigure(encoding='utf-8')
    raise SystemExit(main())
