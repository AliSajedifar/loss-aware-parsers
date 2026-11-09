"""Compatibility entry point for the canonical Parser check runner."""
import runpy
from pathlib import Path


def main(argv=None):
    runner = runpy.run_path(str(Path(__file__).resolve().parent / 'scripts/run_wp1_checks.py'))
    return runner['main'](argv)


if __name__ == '__main__':
    raise SystemExit(main())
