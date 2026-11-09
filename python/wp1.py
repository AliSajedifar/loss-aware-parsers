"""Run the local WP1 CLI without installation. Does not load legacy code."""

import sys
from pathlib import Path

sys.dont_write_bytecode = True
sys.path.insert(0, str(Path(__file__).resolve().parent / "src"))

if __name__ == "__main__":
    # Keep redirected JSON and diagnostics usable for Unicode source paths.
    sys.stdout.reconfigure(encoding='utf-8')
    sys.stderr.reconfigure(encoding='utf-8')
    from m2m_python_parser.cli import main
    raise SystemExit(main())
