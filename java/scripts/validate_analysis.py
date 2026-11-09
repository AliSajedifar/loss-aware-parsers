#!/usr/bin/env python3
"""Read an existing native analysis package using the pinned Java validator; never analyze."""
import argparse
import json
from pathlib import Path
import subprocess

from prepare_analysis import VALIDATE, run_java
from run_validated_analysis import command, require, verify_output


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("config", type=Path, help="Prepared launch.json used for this package")
    options = parser.parse_args()
    with options.config.open(encoding="utf-8") as stream:
        config = json.load(stream)
    args = command(config)[:-3] + [VALIDATE, str(Path(config["output_root"]).resolve())]
    cap = min(float(config["timeout_seconds"]), float(config["remaining_external_budget_seconds"]), 900)
    require(cap > 0, "No validation command budget remains")
    run_java(args, Path(config["temporary_directory"]).resolve(strict=True), cap)
    print(json.dumps(verify_output(Path(config["output_root"]), config), indent=2))


if __name__ == "__main__":
    try:
        main()
    except subprocess.CalledProcessError as error:
        raise SystemExit(f"Native validation failed (exit {error.returncode}); see diagnostics above.") from None
    except subprocess.TimeoutExpired as error:
        raise SystemExit(f"Native validation exceeded {error.timeout} seconds; owned processes stopped.") from None
