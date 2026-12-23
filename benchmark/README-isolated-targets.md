# Installable local K48 benchmark targets

The app adds a local `benchmark` build type only when
`kladde.k48BenchmarkRole` is exactly `trunk` or `head`. It inherits release
minification and resource shrinking, uses Android Gradle Plugin's ordinary
debug signing config in a fresh synthetic Android user home, and is not
debuggable. Only the benchmark manifest enables shell profiling. Its launcher
does not advertise the hardcoded production-package shortcut. It retains the
normal main activity, credentials, vault, backup restriction, provider gates,
and shared-file authority scoped to its own package. Never install it on a
phone or make it available to a user's journal.

## Prepare matched APKs

Use one authorized local build slot. Use clean pinned source for each actual
comparison role and exactly the same benchmark scaffold, JDK/SDK/Gradle flags,
offline dependencies, signing identity and R8 configuration for both. If an
older trunk predates the scaffold, apply only this benchmark configuration as
an isolated overlay and record the original source plus the overlay/tree IDs.
If underlying production source is identical, report a harness calibration,
not a measured regression or performance improvement.

Point `ANDROID_USER_HOME` at a fresh private Android-tool directory dedicated
to this session; create it with `mktemp -d` and a basename starting with
`kladde-k48-android-home.`. Do not reuse any personal signer files. Use the same
directory for both role builds so Gradle creates one ordinary synthetic debug signer;
do not archive or commit the signer itself. Verify the isolated debug
certificate exists there and its public digest matches the APKs. Leave the
SDK path, production signing and distribution settings unchanged.

Build each role separately, preserving the outputs before building the other:

    ANDROID_USER_HOME="$SYNTHETIC_ANDROID_HOME" \
      python3 -B tools/build.py --no-daemon --offline --max-workers=2 \
        -Pkladde.k48BenchmarkRole=trunk :app:assembleBenchmark :app:assembleRelease

For the head use `...Role=head`. Output role APK is `app/build/outputs/apk/benchmark/app-benchmark.apk`;
the unsigned normal release APK is for same-source manifest comparison only.
Keep both outside Git. Once both roles are present, run:

    python3 -B benchmark/k48_verify_targets.py \
      --apkanalyzer "$ANDROID_HOME/cmdline-tools/latest/bin/apkanalyzer" \
      --apksigner "$ANDROID_HOME/build-tools/37.0.0/apksigner" \
      --trunk-release "$TRUNK_RELEASE" --trunk-benchmark "$TRUNK_BENCHMARK" \
      --head-release "$HEAD_RELEASE" --head-benchmark "$HEAD_BENCHMARK"

Retain the output with the artifact hashes. This compares each packaged
manifest with its respective normal release, rejects production/debug aliases
and extra privilege, checks ordinary identical synthetic debug signing,
and proves only **host artifact preflight**. It does not install a package,
restore a fixture, or collect a trace.

Before any approved device run, follow the [seed procedure](../tools/fixtures/k48-disposable-seed.md)
and normal system Downloads picker/restore paths. The same sealed fixture
bytes must produce matching verified counts in both targets. Follow the
[stock runbook](README-stock-capture.md) only within its separate exclusive
guest lease, and keep its numbers labeled as preliminary stock reports.
Full K48 remains open until actual UI and trace gates pass. Android's
[Macrobenchmark documentation](https://developer.android.com/topic/performance/benchmarking/macrobenchmark-overview)
also calls for ProfileInstaller support. This change adds no dependency or
tracing infrastructure, and does not substitute for offline Macrobenchmark
and Perfetto preflight.

Android describes this setup in
[Inspect app performance with Macrobenchmark](https://developer.android.com/codelabs/android-macrobenchmark-inspect)
and documents the [isolated Android tool home](https://developer.android.com/tools/variables).
