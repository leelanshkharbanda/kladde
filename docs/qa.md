# How to verify a Kladde change

Record one immutable build ID, the fixture revision and the test environment. Keep any signed release candidate separate from synthetic screenshot builds. All budgets here are acceptance targets.

## Prepare evidence

1. Use an isolated Android 17 emulator with a test credential. Use a disposable physical profile for vendor-specific tests. Never clear, reset or uninstall a personal journal. Keep keys, real entries and health records out of captures, logs and Git.
2. Run the [local verification suite](#local-verification) from a clean checkout. Run `python3 tools/build.py :app:connectedDebugAndroidTest` against one identified disposable target. Save the task summary, test results and device serial alias.
3. Add deterministic tests for that ticket's listed predicates. Exercise real UI through Compose tests and UI Automator for system sheets. Use instrumented activities and Android test reports for nonvisual storage cases. A debug fixture must use the same production repository or adapter path. Fakes cannot establish device compatibility.
4. Capture only synthetic content. For example run `adb exec-out screencap -p > K11-caret.png` against the fixture device. Show the before state, action and actual outcome. Keep screen protection enabled for the independent privacy run. Capture a redacted device test summary when a protected or nonvisual result cannot be shown directly.
5. Place evidence under a private artifact directory named by task and commit. Include the commands, expected result, observed result, pass or fail, skipped checks and cause, screenshots, clips, trace files and test logs. Link the artifacts from the implementation PR. A screenshot of a blank secure window does not verify the layout.

## Use reproducible synthetic data

Set the test clock to 2026-10-21 at 20:00 in Asia/Kolkata. Keep the locale variable. Use different UUIDs, including for duplicate names. Fixture times are local.

| ID | Date and time | Data |
| --- | --- | --- |
| A | Oct 21 at 08:00 | `☕😀 @ana #tea`, mood 2, one attached image. Anna has handle ana. |
| B | Oct 21 at 11:59 | Reply to A with mood 3, two mentions of ana, tag Walk, bookmarked. |
| C | Oct 21 at 12:00 | Voice note, transcript containing station, mood 5, tag Tea, mention ann2. The second Anna has handle ann2. |
| D | Oct 20 at 23:59 | One photo without a mood. |
| E | Oct 21, 2025 at 18:00 | A text memory and no links. |
| F | Oct 21, 2026 | Unpublished draft with a different photo. Private note on ana containing a unique test marker. |

Create a separate provider fixture with two library photos, one recurring meeting, one all-day event, one overnight sleep, overlapping step providers, one workout and one consented visit. Include one image that is also an explicit attachment. Record two sample voice clips with known English and German words. Use a fake endpoint with request logs for allowed and denied integrations. Use no production credential in CI.

## Complete the acceptance journey

| Step | Action | Expected result |
| --- | --- | --- |
| 1 | Start clean offline. Decline every optional source. Write, save, relaunch and remove a temporary line. | No network request or optional prompt before a related action. The post persists once. Deletion returns to the empty feed. |
| 2 | Create A through F. Open Home, Today, the calendar and profile. | Home shows C, B, A for today. Day shows A, B, C. Today has three posts. The journal has five posts, three populated dates and a current streak of two. |
| 3 | Open the daily mood explanation and filter by person or tag. | Morning 3, midday 5, evening missing, daily 3. Anna with handle ana has A and B. Tea has A and C. Their intersection is A. |
| 4 | Search station, bookmark B, rename ana and inspect notes. | Only C matches station. B is already bookmarked. Renaming keeps both posts linked. The private marker never appears in global search. |
| 5 | Enable each day source alone, then together. Revoke library access and delete the source image. | Counts follow current access. A's attachment survives. Each source presents unavailable and empty distinctly. E is visible in On This Day without library access. |
| 6 | Compose after emoji, attach a photo, leave for a picker, lock, rotate, cancel auth, unlock, then force process recreation after autosave. | Selection resolves to the correct token, one durable draft survives and no intermediate private frame appears. A failed save never announces success. |
| 7 | Confirm and decline separate online actions. Exercise a reminder twice with the same operation ID. Open a shortcut and a widget. | Only confirmed requests leave the app. Replays create one private entry. Return to the original fixture before the export check. |
| 8 | Export Oct 21, 2026 only, without private notes. Inspect files offline. Back up the full fixture independently. | Export has A through C only. No note marker, draft, transient URI or other-year entry appears. Backup includes the draft, notes and owned media. |
| 9 | Try a bad passphrase, an invalid archive and a valid restore on an isolated fresh device. Restore again. | Failures preserve existing data. Each success yields the same IDs, five posts, one draft, relationships and media digests. All provider switches and schedules start disabled. |
| 10 | Delete A on the test copy and inspect B. Move C to the previous day. | B survives as a bookmarked root. Today's sole rating is now 3. Yesterday includes C. Searching station still opens C. |

Repeat critical flows at midnight, leap day, DST transition and after a zone change. Use a real camera, microphone, keyboard, system settings, reboot, notification action and Health Connect provider on suitable hardware. Record manufacturer, OS build, available models, and missing capabilities. The target is the Nothing Phone (3). A different device gives preliminary evidence only.

## Compare the UI

Use [the 32 screen descriptions](ui.md) to verify UI states. Capture filled, empty, denied and interrupted states where applicable. Compare layout inside the app content area. Exclude hardware chrome and Android-owned dialogs. Check text baselines, gutter, chip wrapping, bottom inset, keyboard height, focus return and scroll position. Keep reviewed Android baselines with the tests.

Use English, German and Spanish. Test both themes, standard and 200% font sizes, TalkBack, high contrast, reduced motion, gesture and button navigation, portrait and compact landscape. Confirm that mood is understandable without color, interactive targets are reachable, the last post clears the composer, and no text truncates a destructive warning.

## Measure user-visible work

Use a release-like build, a fixed refresh mode, the same fixture, charging state and thermal range. Seed 10,000 synthetic posts across years, 1,000 local thumbnails, repeated people, mixed transcripts and long Unicode entries. Record the seed, sizes and distribution. For ordinary tickets use the smaller A to F fixture for focused probes.

- Start with trunk. Alternate trunk and head for ten pairs after warmup. Preserve raw samples. Use medians for a run-level timing, and p95 over at least 100 individual input events for typing. Compare only like operations. If the base lacks the feature, record a common control such as unlock to feed and time the new action separately. (Historically, K01 had no app baseline.)
- Use Macrobenchmark startup and frame timing, Perfetto sections for save and search, and process memory during media and archive I/O. Keep device authentication time outside app timings. Separate local rendering from remote latency and model download. Wait for an actual frame or a durable result.
- Initial target budgets on the target device are cold process to lock UI within 2 seconds, local save to visible row within 300 ms, search after debounce within 300 ms and typing p95 within 50 ms. Aim for fewer than 5% missed frame deadlines on the fixed feed fling. A new background operation should acknowledge progress within 500 ms. An archive larger than heap must finish without loading the archive into memory.
- Investigate a median slowdown above 10% on comparable work. Repeat if temperatures, caching or provider timing changed. Document uncertainty and the suspected bottleneck before declaring a regression. Never use a faster result to waive a failed security or data-integrity test.
- Compare two equivalent screen-off windows of at least two hours with visits off and on. Repeat in reversed order. Record charge change, wakeups, location requests and missing samples. Any location request after disabling collection fails. Set the battery budget only after observing variance on the physical phone.

## Sign off

Require the [privacy tests](privacy.md), [schema invariants](data.md), visual checklist and release ticket. Verify the candidate with `apksigner verify --verbose --print-certs` using the APK path, record SHA-256, version, signer fingerprint and supported OS, and rehearse an update with the same signing identity. A private key never enters Git. Before any downgrade, preserve a verified backup readable by the intended build. Never assume an older binary can open a newer schema.

### Automated release workflow

Tagged releases are built, verified, signed, attested, and staged as draft GitHub Releases by `.github/workflows/release.yml`.

1. Bump `versionCode` and `versionName` in `app/build.gradle.kts`, merge to `main`, and verify `.github/workflows/ci.yml` passes.
2. Optionally run the **Android Release** workflow manually (`workflow_dispatch`) to rehearse the build without creating a GitHub Release. The rehearsal uses signing only when all four secrets are configured.
3. Create and push an annotated or lightweight tag matching `v*` (for example `git tag v0.1.0 && git push origin v0.1.0`).
4. The `verify` job runs the [local verification suite](#local-verification) with read-only permissions.
5. The `release` job targets the `release` GitHub Environment (configure required reviewers in repository settings to enforce manual approval before secrets are exposed), signs `:app:assembleRelease` and `:app:bundleRelease`, runs `tools/check_apk_manifests.py` and `apksigner verify --verbose --print-certs`, generates `SHA256SUMS.txt`, emits build provenance attestations via `actions/attest-build-provenance`, and creates a **draft** GitHub Release with generated release notes and the verification summary.
6. Review the draft release notes, signer fingerprint, checksums, and update rehearsal before publishing.

### Required GitHub Actions secrets

Configure these secrets on the `release` GitHub Environment (or repository secrets) and never commit any keystore or password to Git:

- `KEYSTORE_BASE64`: Base64-encoded JKS/PKCS12 release keystore (`base64 -w 0 release.jks`).
- `KEYSTORE_PASSWORD`: Password for the release keystore.
- `KEY_ALIAS`: Signing key alias inside the keystore.
- `KEY_PASSWORD`: Password for the signing key alias.

### Local verification

During iteration, run focused unit tests first (`python3 tools/build.py --offline :app:testDebugUnitTest --tests "<Class>"` once caches are warm). Before commit or sign-off, run the full local build and manifest verification suite without signing keys (produces `app-release-unsigned.apk`):

```sh
python3 -B tools/run_python_tests.py
python3 tools/build.py :app:lintDebug :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease
python3 tools/check_apk_manifests.py "$ANDROID_HOME/cmdline-tools/latest/bin/apkanalyzer"
```

Verify a downloaded release candidate before publishing or installing:

```sh
sha256sum -c SHA256SUMS.txt
"$ANDROID_HOME/build-tools/37.0.0/apksigner" verify --verbose --print-certs app-release.apk
gh attestation verify app-release.apk --repo leelanshkharbanda/kladde
gh attestation verify app-release.aab --repo leelanshkharbanda/kladde
```

