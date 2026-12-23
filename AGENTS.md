# Kladde Agent & Contributor Guidelines

## Strict Build, Lint, and Warning Policy

`app/build.gradle.kts` enforces strict static checks:

- **Kotlin compiler warnings**: `kotlin.compilerOptions.allWarningsAsErrors = true` — all Kotlin compiler warnings fail compilation.
- **Android Lint**: `android.lint.warningsAsErrors = true`, `abortOnError = true`, and `checkReleaseBuilds = true`, with pre-existing findings tracked in `app/lint-baseline.xml` — any new Android Lint warning or error fails the build. Do not disable lint checks or expand `app/lint-baseline.xml` to hide newly introduced warnings.

## Local Verification Commands

Before opening or updating a pull request, run the full Android CI verification suite locally (matching `.github/workflows/ci.yml`):

1. **Build preflight tests**:
   ```bash
   python3 -B -m unittest discover -s tools -p test_build.py
   ```

2. **Strict lint, unit tests, and debug + release APK assembly**:
   ```bash
   python3 tools/build.py --no-daemon :app:lintDebug :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease
   ```

3. **Packaged APK manifest verification**:
   ```bash
   python3 tools/check_apk_manifests.py "$ANDROID_HOME/cmdline-tools/latest/bin/apkanalyzer"
   ```

### Prerequisites

- JDK 17 (`libs.versions.jdk`)
- Android SDK with `platforms;android-37.0` and `build-tools;37.0.0` installed under `$ANDROID_HOME`
