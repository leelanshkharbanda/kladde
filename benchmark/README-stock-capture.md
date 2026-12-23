# Collect supplemental K48 stock Android receipts

This host tool collects two Android Activity launch reports and one app-renderer
fling report per target and pair. The [existing analyzer](README-stock-receipts.md)
validates and summarizes them. It records Android's Activity-reported
`TotalTime`, not time to Kladde's first painted lock frame. It records HWUI
completion past the app deadline, not SurfaceFlinger frame presentation.
**Neither metric passes the K48 QA budgets. No device result is supplied here.**

## Prerequisites

- One explicitly leased, offline API 37 ranchu emulator in a named disposable
  nonzero secondary user. Use a private loopback ADB server, never a phone or
  personal profile. Keep the display mode, geometry, thermal range and power
  fixed. The collector checks these; it does not change them.
- Two independently verified, already installable, release-like, non-debuggable,
  shell-profileable APKs for `com.kladde.app.k48bench.trunk` and
  `com.kladde.app.k48bench.head`. Verify otherwise identical build settings from
  artifact provenance. A manifest check cannot establish that. Existing debug,
  compat and unsigned release artifacts do not meet these prerequisites.
  See [local synthetic target builds](README-isolated-targets.md).
- One successful [K48 seed](../tools/fixtures/k48-disposable-seed.md) and its
  corresponding archive. Restore the same archive bytes normally into each
  target. Observe 10,000 published posts separately in both. Use the same actual
  cache regime; archive v1 does not restore derived thumbnails. A seed receipt
  verifies source creation and archive read-back only; it is not the archive or
  a target restore receipt.
- Copy [the intentionally incomplete plan](k48-stock-plan.example.json) into a
  private synthetic-only receipt directory. Fill both revisions, APKs, the
  observed guest and conditions, and the feed anchor there. For each role supply
  a JSON restore receipt with `normal_restore_verified`, `observed_published_posts`,
  `package`, `archive_sha256`, `app_sha256`, `cache_regime` and `profile_id` (the
  named AVD). Set `normal_restore_verified` to true only after normal observed
  restore. The collector verifies consistency, not attestation of a restore that
  was not performed. Never include credentials, personal data, or private keys.

## Run

From the repository root, with `PLAN` set to the completed private plan and
`SDK` set to the installed Android SDK:

    python3 -B benchmark/k48_capture_stock.py "$PLAN" \
      --apkanalyzer "$SDK/cmdline-tools/latest/bin/apkanalyzer" \
      --role trunk --phase cold --pair 0 --check

This preflight never contacts a device. For each capture, replace `--check`
with `--leased --adb "$SDK/platform-tools/adb"` and select the next role, phase,
and pair. Capture `cold`, `warm` and `frames` for trunk, then for head. Pair 0
is warmup only; repeat in order for measured pairs 1–10.

Prepare the expected launch state using normal approved fixture steps outside
the capture: show the system launcher with the target process stopped for
`cold`, or kept alive for `warm`. The tool checks process/foreground state and
the Android-reported launch state. HOT or missing launches fail. For `frames`,
finish any normal authentication outside the sample, visibly verify the fixed
synthetic feed anchor, then add `--anchor-verified ANCHOR_ID` using the named
plan value. The tool resets only the target package's renderer stats, sends
one ordinary feed gesture, and preserves the raw output. It does not install,
provision, force-stop, handle credentials, read a journal, or capture screens.

After all 66 ordered phases, assemble offline:

    python3 -B benchmark/k48_capture_stock.py "$PLAN" \
      --apkanalyzer "$SDK/cmdline-tools/latest/bin/apkanalyzer" --assemble

Only actual ordered, hashed samples become the index and stock-only result.
A failed attempt does not emit a passing phase or overwrite evidence. Keep
raw diagnostics private; correct the setup before an authorized fresh run.

## Remaining K48 acceptance

1. Obtain the matched installable benchmark APKs and pinned offline
   [AndroidX Macrobenchmark](https://developer.android.com/topic/performance/benchmarking/macrobenchmark-overview)
   and [Perfetto FrameTimeline](https://perfetto.dev/docs/data-sources/frametimeline)
   tooling. Verify both normal restores and freeze a matched cache regime.
   This tool does not sign APKs, change profileability, or make the debug build
   qualify as release-like.
2. Run ten interleaved trunk/head pairs after warmup with the actual UI control:
   first painted lock, save to visible row, search after debounce, Day merge,
   and the fixed feed fling with actual presented deadlines. Measure typing
   p95 over at least 100 key events. Separate permission, credential and
   provider waits. Compare [the QA limits](../docs/qa.md#measure-user-visible-work),
   record lane 1 completion, and distinguish a missing baseline from a
   regression.
3. Execute the large-fixture recovery and stress checks
   for low storage, slow providers, disabled location, interrupted/repeated
   runs and private-marker exclusion. Check real memory and main-thread I/O.
   Screen-off battery, wakeups and location on the physical target need
   separately approved on/off windows.

Host regressions (test doubles only, not evidence of Android timing):

    python3 -B -m unittest discover -s benchmark -p 'test_k48_*.py'
