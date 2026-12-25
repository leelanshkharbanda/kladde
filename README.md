<img src="assets/pocket-press.png" width="64" height="64" alt="Kladde">

# Kladde

A private, local-only Android journal built with Kotlin and Jetpack Compose for Android 17 (API 37). Capture a thought, mood, photo, or voice note, and revisit it by day, person, tag, or place—without accounts, cloud sync, or telemetry.

## Highlights

- **Encrypted local vault:** Biometric or device-credential unlock, immediate lock by default, hidden recents previews, configurable screenshot protection, SQLCipher-encrypted Room storage (schema v4), and encrypted local media attachments.
- **Fast capture & rich organization:** Floating composer with a grouped Add sheet and draft recovery, replies, bookmarks, tactile mood tracking (morning, midday, evening, and daily rollups), private `@mentions` with person notes, emoji/hashtag tags, photos with focal-point zoom, places, and voice notes (in new entries, edits, and replies) with offline speech transcription.
- **Day reconstruction & recall:** Calendar and Day detail views, full-text offline search with composable recall filters, Statistics, On this day, and Map views. Optional, independently consented on-device day sources (photos, calendar events, Health Connect steps/workouts/sleep, and recorded visits) plus optional network features (map tiles, historical weather, link previews, and per-clip online transcription)—all off by default.
- **Portable recovery & export:** Password-protected OpenPGP vault backups and staged restores, separate from readable Markdown/JSON/media ZIP exports.
- **Localized & accessible:** English, German, and Spanish (`en`, `de`, `es`), light and dark themes, reduced motion, and TalkBack support.

## Install & verify

Signed builds (`app-release.apk` and `app-release.aab`) for Android 17 (API 37, package `com.kladde.app`) are published on [GitHub Releases](https://github.com/leelanshkharbanda/kladde/releases) alongside `SHA256SUMS.txt`, `release-verification.md`, and GitHub build provenance attestations.

Verify downloaded release assets before installing:

```sh
sha256sum -c SHA256SUMS.txt
"$ANDROID_HOME/build-tools/37.0.0/apksigner" verify --verbose --print-certs app-release.apk
gh attestation verify app-release.apk --repo leelanshkharbanda/kladde
gh attestation verify app-release.aab --repo leelanshkharbanda/kladde
```

Release signing certificate SHA-256 fingerprint (`CN=Kladde Release`):

```text
16fd951900b091776201ac038edf654998997bf884bb6dd1fe30f95c87664a4f
```

## Documentation

| Topic | Document |
| --- | --- |
| Product requirements | [docs/prd.md](docs/prd.md) |
| Screen and interaction spec | [docs/ui.md](docs/ui.md) |
| Android architecture | [docs/architecture.md](docs/architecture.md) |
| Database schema and invariants | [docs/data.md](docs/data.md) |
| Privacy, permission, and backup contracts | [docs/privacy.md](docs/privacy.md) |
| Verification and QA guide | [docs/qa.md](docs/qa.md) |
| Contributor & CI verification commands | [AGENTS.md](AGENTS.md) |

## Build and verify

Use JDK 17, Python 3, and Android SDK Command-line Tools with `ANDROID_HOME` set to your SDK directory. See [AGENTS.md](AGENTS.md#local-verification-commands) for the full CI verification suite (including transfer-policy and 16 KB alignment checks) and release workflow.

```sh
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" "platforms;android-37.0" "build-tools;37.0.0"
python3 -B tools/run_python_tests.py
python3 tools/build.py :app:lintDebug :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease :app:assembleDebugAndroidTest
python3 tools/check_apk_manifests.py "$ANDROID_HOME/cmdline-tools/latest/bin/apkanalyzer"
```

After initial dependency resolution, pass `--offline` to rebuild without network access. Run `python3 tools/build.py :app:connectedDebugAndroidTest` against an isolated API 37 emulator. Locally assembled release APKs are unsigned unless configured with your own signing key outside Git.

## License

Licensed under the [Apache License, Version 2.0](LICENSE).
