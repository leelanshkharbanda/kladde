# Agent Verification Guide

Run these local verification commands from the repository root to match `.github/workflows/ci.yml`:

## Python test suites

```sh
python3 -B tools/run_python_tests.py
```

This stdlib-only runner discovers and runs all `unittest` suites (`test_*.py`) under `tools/` and `benchmark/`, then executes the standalone Room v4 SQL verification scripts (`tools/test_export_paging.py` and `tools/test_backup_media_sql.py`) from the repository root.

- Keep any new `test_*.py` modules under `tools/` or `benchmark/` import-safe (guard CLI or `sys.stdin` execution behind `if __name__ == "__main__":`, as in `tools/test_search_sql.py`) so `unittest` discovery never blocks or mutates state at import time.
- Do not add emulator-dependent scripts (such as `tools/run-k02-emulator.sh`, `tools/run-k04-emulator.sh`, or `tools/verify-k02-apk.py`) to `tools/run_python_tests.py`.

## Android Gradle build, lint, and unit tests

Requires JDK 17 and `ANDROID_HOME` with `platforms;android-37.0` and `build-tools;37.0.0`:

```sh
python3 tools/build.py --no-daemon :app:lintDebug :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease
```

After initial dependency resolution, pass `--offline` to rebuild without network access.

## Packaged APK manifest checks

```sh
python3 tools/check_apk_manifests.py "$ANDROID_HOME/cmdline-tools/latest/bin/apkanalyzer"
```
