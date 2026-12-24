#!/usr/bin/env python3
"""Run all non-emulator Python unittest suites and standalone Room SQL checks."""

from pathlib import Path
import subprocess
import sys


ROOT = Path(__file__).resolve().parents[1]
UNITTEST_DIRS = ("tools", "benchmark")
STANDALONE_SCRIPTS = (
    "tools/test_export_paging.py",
    "tools/test_backup_media_sql.py",
)


def run_step(label, command):
    print(f"==> {label}", flush=True)
    result = subprocess.run(command, cwd=ROOT)
    return result.returncode


def main():
    for suite_dir in UNITTEST_DIRS:
        code = run_step(
            f"unittest discover -s {suite_dir} -p test_*.py",
            [
                sys.executable,
                "-B",
                "-m",
                "unittest",
                "discover",
                "-s",
                str(ROOT / suite_dir),
                "-p",
                "test_*.py",
            ],
        )
        if code != 0:
            return code

    for script in STANDALONE_SCRIPTS:
        code = run_step(
            script,
            [sys.executable, "-B", str(ROOT / script)],
        )
        if code != 0:
            return code

    return 0


if __name__ == "__main__":
    sys.exit(main())
