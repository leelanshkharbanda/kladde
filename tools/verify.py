#!/usr/bin/env python3
"""Fast, quiet local verification gate for Kladde edits."""

from pathlib import Path
import os
import subprocess
import sys
import tempfile
import time


ROOT = Path(__file__).resolve().parents[1]
SDK_CANDIDATES = (
    "/opt/homebrew/share/android-commandlinetools",
    str(Path.home() / "Library/Android/sdk"),
    "/usr/local/share/android-sdk",
)


def resolve_sdk(env: dict[str, str]) -> str | None:
    for var in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        val = env.get(var)
        if val and Path(val).is_dir():
            return val
    local_props = ROOT / "local.properties"
    if local_props.is_file():
        for line in local_props.read_text().splitlines():
            if line.startswith("sdk.dir="):
                candidate = line.split("=", 1)[1].strip()
                if Path(candidate).is_dir():
                    return candidate
    for candidate in SDK_CANDIDATES:
        if Path(candidate).is_dir():
            return candidate
    return None


def run_step(label: str, cmd: list[str], env: dict[str, str], log_dir: Path) -> int:
    t0 = time.monotonic()
    result = subprocess.run(cmd, cwd=ROOT, env=env, capture_output=True, text=True)
    elapsed = time.monotonic() - t0
    if result.returncode == 0:
        print(f"PASS {label} ({elapsed:.2f}s)")
        return 0
    log_path = log_dir / f"{label.replace(' ', '_').replace(':', '_')}.log"
    combined = (result.stdout or "") + "\n" + (result.stderr or "")
    log_path.write_text(combined)
    tail = "\n".join(combined.strip().splitlines()[-40:])
    print(f"FAIL {label} (rc={result.returncode}, {elapsed:.2f}s) -- full log: {log_path}", file=sys.stderr)
    print(tail, file=sys.stderr)
    return result.returncode


def main() -> int:
    args = sys.argv[1:]
    with_lint = "--lint" in args
    online = "--online" in args

    env = dict(os.environ)
    sdk = resolve_sdk(env)
    if sdk:
        env.setdefault("ANDROID_HOME", sdk)
        env.setdefault("ANDROID_SDK_ROOT", sdk)

    log_dir = Path(tempfile.gettempdir()) / "kladde-verify-logs"
    log_dir.mkdir(parents=True, exist_ok=True)

    python = sys.executable
    steps: list[tuple[str, list[str]]] = [
        ("python_tests", [python, "-B", "tools/run_python_tests.py"]),
    ]

    gradle_flags = ["--build-cache"]
    if not online:
        gradle_flags.append("--offline")
    gradle_tasks = [
        ":core-consent:test",
        ":core-network:test",
        ":core-domain:test",
        ":app:testDebugUnitTest",
        ":app:compileDebugAndroidTestKotlin",
    ]
    if with_lint:
        gradle_tasks.append(":app:lintDebug")
    steps.append(("gradle_verify", [str(ROOT / "gradlew"), *gradle_flags, *gradle_tasks]))

    for label, cmd in steps:
        rc = run_step(label, cmd, env, log_dir)
        if rc != 0:
            return rc
    return 0


if __name__ == "__main__":
    sys.exit(main())
