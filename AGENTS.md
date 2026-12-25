# AGENTS.md

Guidance for coding agents and contributors working on **Kladde**.

## Toolchain and environment

- **JDK**: 17 (Temurin in CI).
- **Android SDK**: API 37 (`platforms;android-37.0`) and Build Tools `37.0.0` (`build-tools;37.0.0`) under `ANDROID_HOME`:
  ```sh
  "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" "platforms;android-37.0" "build-tools;37.0.0"
  ```
- **Gradle**: Always invoke builds via `python3 tools/build.py` (which verifies the pinned Gradle wrapper checksums and SDK prerequisites before running `./gradlew`).
- **Python 3**: Used for `tools/build.py`, manifest verification, and tool test suites.

## Install pre-commit hooks

Enable the tracked Git hooks once per clone:

```sh
git config core.hooksPath .githooks
```

The `.githooks/pre-commit` hook runs lightweight checks on staged files before each commit:
- Verifies the configured Git author and blocks third-party assets under `docs/reference/`.
- Blocks keystore/secret filenames, private key headers, common API tokens, and files larger than 5 MiB.
- Checks Python syntax (`py_compile`) for staged `.py` files and runs `tools/test_build.py` when `tools/` or `gradle/wrapper/` changes.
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

## Local verification commands

Run these local verification commands from the repository root to match `.github/workflows/ci.yml`:

### Python test suites

```sh
python3 -B tools/run_python_tests.py
```

This stdlib-only runner discovers and runs all `unittest` suites (`test_*.py`) under `tools/`, then executes the standalone Room v4 SQL verification scripts (`tools/test_export_paging.py` and `tools/test_backup_media_sql.py`) from the repository root.

- Keep any new `test_*.py` modules under `tools/` import-safe (guard CLI or `sys.stdin` execution behind `if __name__ == "__main__":`, as in `tools/test_search_sql.py`) so `unittest` discovery never blocks or mutates state at import time.
- Do not add APK-artifact or emulator-dependent scripts (such as `tools/verify-k02-apk.py`) to `tools/run_python_tests.py`.

### Android formatting, Gradle build, lint, and unit tests

Requires JDK 17 and `ANDROID_HOME` with `platforms;android-37.0` and `build-tools;37.0.0`:

```sh
python3 tools/build.py spotlessCheck :core-consent:test :core-network:test :core-domain:test :app:lintDebug :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease :app:assembleDebugAndroidTest
```

The build assembles the debug instrumentation APK without running device tests. For instrumented tests on an isolated API 37 emulator, run `./gradlew :app:connectedDebugAndroidTest`.

After initial dependency resolution, pass `--offline` to rebuild without network access.

### Packaged APK manifest, transfer policy, and alignment checks

```sh
# 1. Check packaged APK manifests (debug and release)
python3 tools/check_apk_manifests.py "$ANDROID_HOME/cmdline-tools/latest/bin/apkanalyzer"

# 2. Check release APK backup/transfer policy and cleartext setting (release APK only)
APK="app/build/outputs/apk/release/app-release-unsigned.apk"
SHA="$(sha256sum "$APK" | awk '{print $1}')"
python3 tools/check_apk_transfer_policy.py "$ANDROID_HOME/build-tools/37.0.0/aapt2" "$APK" "$SHA"

# 3. Verify 16 KB ELF LOAD alignment on libsqlcipher.so and APK ZIP alignment (debug and release)
ZIPALIGN="$ANDROID_HOME/build-tools/37.0.0/zipalign"
python3 tools/verify-k02-apk.py --zipalign "$ZIPALIGN" app/build/outputs/apk/debug/app-debug.apk
python3 tools/verify-k02-apk.py --zipalign "$ZIPALIGN" app/build/outputs/apk/release/app-release-unsigned.apk
```

- Do not weaken or remove any check in `.github/workflows/ci.yml`.
- Local and PR builds assemble an unsigned release APK (`app-release-unsigned.apk`) by default when release signing credentials are absent.
- `tools/check_apk_manifests.py` automatically verifies `app-release.apk` when signed output is present and falls back to `app-release-unsigned.apk` on unsigned builds.
- `tools/check_apk_transfer_policy.py` verifies package `com.kladde.app` and must be run only against the release APK (`app/build/outputs/apk/release/app-release-unsigned.apk`, not `app-debug.apk`).
- Both `tools/check_apk_transfer_policy.py` and `tools/verify-k02-apk.py` invoke tools from `$ANDROID_HOME/build-tools/37.0.0`. If `build-tools;37.0.0` is upgraded in `.github/workflows/ci.yml`, update the tool paths here and in `.github/workflows/ci.yml` together.

## Release tagging workflow

1. Update `versionCode` and `versionName` in `app/build.gradle.kts` and merge to `main`.
2. Optionally trigger `.github/workflows/release.yml` via `workflow_dispatch` to rehearse the build without creating a GitHub Release. The rehearsal uses signing only when all four secrets are configured.
3. Push a version tag matching `v*` (for example `git tag v0.1.0 && git push origin v0.1.0`).
4. `.github/workflows/release.yml` runs the `verify` job first (read-only permissions), then runs the `release` job in the `release` GitHub Environment (configure required reviewers in GitHub Environment settings for manual approval before secrets are accessed).
5. The `release` job builds signed `app-release.apk` (`:app:assembleRelease`) and `app-release.aab` (`:app:bundleRelease`), verifies manifests and `apksigner verify --verbose --print-certs`, generates `SHA256SUMS.txt`, emits build provenance attestations via `actions/attest-build-provenance`, and stages a **draft** GitHub Release with generated release notes and the verification summary.
6. Review the draft release artifacts and verification summary on GitHub before publishing.

## Required GitHub Actions secrets

Configure these secrets in the `release` GitHub Environment (or repository secrets):

- `KEYSTORE_BASE64`: Base64-encoded release keystore file.
- `KEYSTORE_PASSWORD`: Release keystore password.
- `KEY_ALIAS`: Key alias inside the keystore.
- `KEY_PASSWORD`: Password for the signing key.

For local opt-in signed builds (outside Git), `app/build.gradle.kts` accepts either Gradle properties (`kladde.releaseStoreFile`, `kladde.releaseStorePassword`, `kladde.releaseKeyAlias`, `kladde.releaseKeyPassword`) or environment variables (`KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`). All four must be set together; partial configuration fails the build.

## Local artifact verification

After downloading release assets from a draft or published GitHub Release:

```sh
sha256sum -c SHA256SUMS.txt
"$ANDROID_HOME/build-tools/37.0.0/apksigner" verify --verbose --print-certs app-release.apk
gh attestation verify app-release.apk --repo leelanshkharbanda/kladde
gh attestation verify app-release.aab --repo leelanshkharbanda/kladde
```

## Security guardrails

- Never commit keystores (`*.jks`, `*.keystore`, `*.p12`, `*.pepk`), private keys, or passwords to Git.
- Keep top-level workflow permissions read-only (`contents: read`) and scope write permissions (`contents: write`, `id-token: write`, `attestations: write`) strictly to the release publishing job.
- Never interpolate untrusted GitHub event payloads or ref names directly inside shell `run:` commands; pass values through step `env:` variables.
- Use distinct artifact names across workflow jobs so uploaded artifacts never overwrite each other.

## Mechanically enforced invariants

Run `python3 tools/verify.py` (add `--lint` before merge) for fast local verification.

| Rule | Enforcer |
|---|---|
| No direct `OkHttpClient` in `:app`; all HTTP confined to `:core-network` with host-key policy | Gradle module boundary (`:core-network`, `:core-consent`), `ArchitectureInvariantTest` |
| Canonical inbox, day-source, and opaque-ID route contracts stay Android-free | Gradle pure-JVM module (`:core-domain`), `ArchitectureInvariantTest` |
| No Android logging, cleartext HTTP, WebView, tracking deps, or unencrypted prefs | `ArchitectureInvariantTest`, `app/lint.xml` |
| No `@Insert(REPLACE)` on CASCADE-parent tables, leading-`WITH` CTEs, or new read-only `withTransaction` | `ArchitectureInvariantTest` |
| Coroutines propagate `CancellationException` and guard `continuation.resume` with `isActive` | `ArchitectureInvariantTest` |
| No nested `.verticalScroll()` in `KladdeChooserSheet`, non-`Unit` JUnit 4 `@Test` expressions, or new package 2-cycles (`<= 17`) | `ArchitectureInvariantTest` |
| `MainActivity.kt` stays below the size ratchet (`<= 1400` lines); screen wiring lives in `*RouteHosts.kt` | `ArchitectureInvariantTest` |
| No third-party reference assets under `docs/reference/` or `app/src/main` | `ArchitectureInvariantTest`, `.githooks/pre-commit` |
