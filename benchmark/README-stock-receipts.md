# K48 stock Android receipts, not the Macrobenchmark gate

This tool checks and summarizes **already captured** Android output. It never
uses ADB, installs an APK, opens an app, handles authentication, or alters device
settings. Its startup metric is Android's Activity-reported `TotalTime`, **not**
time to the painted Kladde lock UI. Its frame metric is HWUI app completion
against the listed frame deadline, **not** SurfaceFlinger FrameTimeline's
actual presentation deadline. Neither result is K48 sign-off.

For new stock-only captures, see the [collector runbook](README-stock-capture.md).

Current tooling has SDK `apkanalyzer`, but not the offline AndroidX Benchmark
artifacts/trace processor or a Kladde profileable benchmark target. Existing
debug/compat/release APKs are not substitutes. After K45 there must be two
independently verified, release-like, shell-profileable, non-debuggable
benchmark APKs with otherwise equivalent build settings. The dedicated,
synthetic-only package names for this tool are `com.kladde.app.k48bench.trunk`
and `com.kladde.app.k48bench.head`. No production manifest/profile change is
implied. K48 still needs the actual Macrobenchmark/Perfetto setup and target
hardware for the prescribed metrics.

## Capture contract (future independent authorized verifier)

1. One already authorized isolated API 37 synthetic emulator, fixed refresh,
   Android build and thermal/power conditions. No owner or real data. Seed both
   targets by the normal stock restore workflow using one verified
   `K48-SYNTH-<CASE>.pgp` and the same SHA. Record the installed APK hash on
   each side of a sample. The verifier must establish the actual APKs'
   release-like build settings independently; a manifest can prove
   debuggability/profileability, not the compiler configuration.
2. Record raw stock `am start -W` output for the actual named main activity.
   Keep one positive `LaunchState: COLD` and one positive `LaunchState: WARM`
   for each sample. A HOT launch, unknown state, or missing report is not a
   replacement. Separate preparation and any ordinary authorization from
   timed work, and do not automate or suppress stock credentials.
3. For each role verify the same synthetic feed anchor outside the timed
   operation, reset only that package's HWUI statistics using the stock
   developer interface, then use one fixed short fling with the same
   coordinates/duration at the same refresh. Preserve only the app's one
   `dumpsys gfxinfo <package> framestats` window. These are actual
   app-renderer timestamps, not screen recordings or estimated rendering.
   Keep the capture shorter than the retained history; the parser rejects
   long/full histories, missing/other-package captures and unstable frame
   intervals. Do not select a subset of frames after viewing the result.
4. Alternate trunk then head for warmup pair 0, then for measured pairs 1–10.
   At each sample record corroborated actual refresh, thermal status, battery
   temperature and power source immediately before and after; if conditions
   change, keep the raw result but do not label that set comparable.

Store all inputs beneath a dedicated private receipt directory; use no personal
archive, stock-screen dumps, trace logs containing user text, or actual
credentials. Index shape below is abbreviated and deliberately not runnable:

    {
      "scenario": "k48-fixed-feed-fling-v1",
      "environment": {
        "api": 37, "synthetic_isolated_emulator": true, "avd": "kladde-k48-fixture",
        "android_build": "<build fingerprint>", "refresh_millihz": 60000,
        "thermal_status": 0, "power": "USB", "battery_temp_tenths_c": [310, 330]
      },
      "fixture": {"file": "K48-SYNTH-CASE01.pgp", "sha256": "<actual archive SHA-256>",
        "recipe_sha256": "9f3322f2c10b70498b7cc4a754e8e835d6430043e07c9d1ee149ced2656886df"},
      "targets": {
        "trunk": {"apk": "trunk.apk", "sha256": "<exact APK SHA-256>", "revision": "<full Git SHA>",
          "package": "com.kladde.app.k48bench.trunk", "build_kind": "release-like-benchmark"},
        "head": {"apk": "head.apk", "sha256": "<exact APK SHA-256>", "revision": "<full Git SHA>",
          "package": "com.kladde.app.k48bench.head", "build_kind": "release-like-benchmark"}
      },
      "samples": [
        {"pair": 0, "warmup": true, "role": "trunk", "fixture_sha256": "<same fixture SHA>",
          "installed_apk_before": "<device APK SHA>", "installed_apk_after": "<device APK SHA>",
          "feed_anchor_confirmed": true,
          "before": {"refresh_millihz": 60000, "thermal_status": 0, "power": "USB", "battery_temp_tenths_c": 320},
          "after": {"refresh_millihz": 60000, "thermal_status": 0, "power": "USB", "battery_temp_tenths_c": 322},
          "cold": "00-trunk-cold.txt", "warm": "00-trunk-warm.txt", "frames": "00-trunk-gfxinfo.txt"}
      ]
    }

Complete all 22 entries with distinct raw files. Then run locally:

    python3 -B benchmark/k48_stock_receipts.py /private/authorized/receipt.json \
      --apkanalyzer /path/to/installed/sdk/cmdline-tools/latest/bin/apkanalyzer

The tool emits a receipt with source, fixture, APK and raw hashes, recorded
conditions, raw-derived measurements, and descriptive medians excluding pair
0 only when validation succeeds. No measurement label is emitted on refusal.
Pure host tests with fabricated records only:

    python3 -B -m unittest discover -s benchmark -p test_k48_stock_receipts.py

Primary references: [Android gfxinfo](https://developer.android.com/tools/dumpsys),
[AOSP frame fields](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/libs/hwui/FrameInfo.cpp),
[Android Macrobenchmark requirements](https://developer.android.com/topic/performance/benchmarking/macrobenchmark-overview).
