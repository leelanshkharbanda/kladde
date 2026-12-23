# AGENTS.md

Instructions for contributors and coding agents working in Kladde.

## Environment prerequisites

- JDK 17 (matches CI in `.github/workflows/ci.yml`).
- Android SDK at `ANDROID_HOME` with `platforms;android-37.0` and `build-tools;37.0.0` installed via `sdkmanager`:

```sh
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" "platforms;android-37.0" "build-tools;37.0.0"
```

## Build, test, and static APK verification

Run the same checks locally that `.github/workflows/ci.yml` executes on every push and pull request:

```sh
# 1. Verify the build preflight and Python unit tests
python3 -B -m unittest discover -s tools -p test_build.py
python3 -B -m unittest discover -s benchmark -p 'test_*.py'

# 2. Run Android lint, JVM unit tests, and assemble debug and release APKs
python3 tools/build.py --no-daemon :app:lintDebug :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease

# 3. Check packaged APK manifests (debug and release)
python3 tools/check_apk_manifests.py "$ANDROID_HOME/cmdline-tools/latest/bin/apkanalyzer"

# 4. Check release APK backup/transfer policy and cleartext setting (release APK only)
APK="app/build/outputs/apk/release/app-release-unsigned.apk"
SHA="$(sha256sum "$APK" | awk '{print $1}')"
python3 tools/check_apk_transfer_policy.py "$ANDROID_HOME/build-tools/37.0.0/aapt2" "$APK" "$SHA"

# 5. Verify 16 KB ELF LOAD alignment on libsqlcipher.so and APK ZIP alignment (debug and release)
ZIPALIGN="$ANDROID_HOME/build-tools/37.0.0/zipalign"
python3 tools/verify-k02-apk.py --zipalign "$ZIPALIGN" app/build/outputs/apk/debug/app-debug.apk
python3 tools/verify-k02-apk.py --zipalign "$ZIPALIGN" app/build/outputs/apk/release/app-release-unsigned.apk
```

## Notes

- `tools/check_apk_transfer_policy.py` verifies package `com.kladde.app` and must be run only against `app/build/outputs/apk/release/app-release-unsigned.apk` (not `app-debug.apk`).
- Both `tools/check_apk_transfer_policy.py` and `tools/verify-k02-apk.py` invoke tools from `$ANDROID_HOME/build-tools/37.0.0`. If `build-tools;37.0.0` is upgraded in `.github/workflows/ci.yml`, update the tool paths here and in `.github/workflows/ci.yml` together.
- After initial Gradle dependency resolution, pass `--offline` to `tools/build.py` to rebuild without network access.
- For instrumented tests on an isolated API 37 emulator, run `./gradlew :app:connectedDebugAndroidTest`.
