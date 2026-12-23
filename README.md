<img src="assets/icon.svg" width="64" height="64" alt="Kladde">

# Kladde

A private, local-only Android journal built with Kotlin and Jetpack Compose for Android 17 (API 37). Capture a thought, mood, photo, or voice note, and revisit it by day, person, tag, or place—without accounts, cloud sync, or telemetry.

## Highlights

- **Encrypted local vault:** Biometric or device-credential unlock, immediate lock by default, hidden recents previews, configurable screenshot protection, SQLCipher-encrypted Room storage (schema v4), and encrypted local media attachments.
- **Fast capture & rich organization:** Floating composer with draft recovery, replies, bookmarks, moods (morning/midday/evening + daily rollups), private `@mentions` with person notes, emoji/hashtag tags, photos, places, and voice notes with offline speech transcription.
- **Day reconstruction:** Optional, independently consented on-device day sources (photos, calendar events, Health Connect steps/workouts/sleep, and recorded visits) plus optional network features (map tiles, historical weather, link previews, and per-clip online transcription)—all off by default.
- **Portable recovery & export:** Password-protected OpenPGP vault backups and staged restores, separate from readable Markdown/JSON/media ZIP exports.
- **Localized & accessible:** English, German, and Spanish (`en`, `de`, `es`), light/dark themes, reduced motion, and TalkBack support.

## Documentation

| Topic | Document |
| --- | --- |
| Product requirements | [docs/prd.md](docs/prd.md) |
| Screen and interaction spec | [docs/ui.md](docs/ui.md) |
| Android architecture | [docs/architecture.md](docs/architecture.md) |
| Database schema and invariants | [docs/data.md](docs/data.md) |
| Privacy, permission, and backup contracts | [docs/privacy.md](docs/privacy.md) |
| Verification and QA guide | [docs/qa.md](docs/qa.md) |

## Build and verify

Use JDK 17 and the Android SDK at `ANDROID_HOME` with `platforms;android-37.0` and `build-tools;37.0.0` installed via `sdkmanager`.

```sh
python3 tools/build.py :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease
python3 tools/check_apk_manifests.py "$ANDROID_HOME/cmdline-tools/latest/bin/apkanalyzer"
python3 -B -m unittest discover -s tools -p test_build.py
python3 -B -m unittest discover -s benchmark -p 'test_*.py'
```

After initial dependency resolution, pass `--offline` to rebuild without network access. You can also run `./gradlew` directly, and run `./gradlew :app:connectedDebugAndroidTest` on an isolated API 37 emulator. Release APKs assembled locally are unsigned unless configured with your own signing key outside Git.

## License

Licensed under the [Apache License, Version 2.0](LICENSE).
