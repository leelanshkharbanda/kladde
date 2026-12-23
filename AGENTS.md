# Kladde Agent & Contributor Verification Guide

This file documents the local formatting, pre-commit, build, and test commands that match CI (`.github/workflows/ci.yml`).

## Prerequisites

- **JDK 17** (see `gradle/libs.versions.toml` and `.github/workflows/ci.yml`)
- **Android SDK** at `ANDROID_HOME` with `platforms;android-37.0` and `build-tools;37.0.0` installed:
  ```sh
  "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" "platforms;android-37.0" "build-tools;37.0.0"
  ```
- **Python 3** for `tools/build.py`, manifest verification, and tool unit tests.

## Install Pre-Commit Hooks

Enable the tracked Git hooks once per clone:

```sh
git config core.hooksPath .githooks
```

The `.githooks/pre-commit` hook runs lightweight checks on staged files before each commit:
- Blocks keystore/secret filenames, private key headers, common API tokens, and files larger than 5 MiB.
- Checks Python syntax (`py_compile`) for staged `.py` files and runs `tools/test_build.py` when `tools/` or `gradle/wrapper/` changes (and `benchmark/test_*.py` when `benchmark/` changes).
- Runs `spotlessCheck` when staged `.kt` or `.kts` files are modified.

## Formatting (Spotless + ktlint)

Kotlin (`.kt`) and Gradle Kotlin DSL (`.kts`) formatting is enforced using Spotless with `ktlint`, configured via `.editorconfig` and aligned with `kotlin.code.style=official` in `gradle.properties`.

- **Auto-format all Kotlin and Gradle Kotlin DSL files:**
  ```sh
  python3 tools/build.py --no-daemon spotlessApply
  ```
- **Check formatting in strict mode (matches CI):**
  ```sh
  python3 tools/build.py --no-daemon spotlessCheck
  ```

## Local Verification Commands (CI Parity)

Run these commands locally before opening or updating a pull request:

1. **Build preflight unit tests:**
   ```sh
   python3 -B -m unittest discover -s tools -p test_build.py
   ```
2. **Formatting check, Android Lint, unit tests, and debug/release APK assembly:**
   ```sh
   python3 tools/build.py --no-daemon spotlessCheck :app:lintDebug :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease
   ```
3. **Packaged APK manifest verification:**
   ```sh
   python3 tools/check_apk_manifests.py "$ANDROID_HOME/cmdline-tools/latest/bin/apkanalyzer"
   ```
4. **Benchmark harness unit tests (when modifying `benchmark/`):**
   ```sh
   python3 -B -m unittest discover -s benchmark -p 'test_*.py'
   ```
