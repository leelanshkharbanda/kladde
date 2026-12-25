<img src="assets/pocket-press.png" width="64" height="64" alt="Kladde">

# Kladde

A private, offline-first journal for Android 17. No accounts, no cloud sync, no tracking—everything stays encrypted on your phone.

## What it does

- **Capture anything quickly:** Write a line, log a mood, attach photos or a place, or record a voice note with offline transcription. Organize with `@people`, tags, replies, and bookmarks.
- **Revisit by day, person, tag, or place:** Browse your timeline or calendar, search everything offline, see *On this day*, or view entries on a map.
- **Optional context, off by default:** Pull in local photos, calendar events, Health Connect stats, visits, weather, map tiles, or link previews only for the sources you explicitly enable.
- **Private & portable:** Protected by biometrics/device lock and SQLCipher encryption. Back up your entire vault as a password-protected OpenPGP archive, or export readable Markdown, JSON, and media.
- **Built for daily use:** English, German, and Spanish (`en`, `de`, `es`), light/dark themes, TalkBack, and reduced motion.

## Install

Download `app-release.apk` from [GitHub Releases](https://github.com/leelanshkharbanda/kladde/releases) (requires Android 17 / API 37).

<details>
<summary>Verify release signature and provenance</summary>

```sh
sha256sum -c SHA256SUMS.txt
"$ANDROID_HOME/build-tools/37.0.0/apksigner" verify --verbose --print-certs app-release.apk
gh attestation verify app-release.apk --repo leelanshkharbanda/kladde
```

Signing certificate SHA-256 (`CN=Kladde Release`):
`16fd951900b091776201ac038edf654998997bf884bb6dd1fe30f95c87664a4f`

</details>

## Build from source

Requires JDK 17, Python 3, and Android SDK (`ANDROID_HOME` with `platforms;android-37.0` and `build-tools;37.0.0`).

```sh
python3 -B tools/run_python_tests.py
python3 tools/build.py :app:lintDebug :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease
python3 tools/check_apk_manifests.py "$ANDROID_HOME/cmdline-tools/latest/bin/apkanalyzer"
```

Pass `--offline` after the first build. Local release APKs are unsigned unless configured outside Git. Full CI checks, release signing, and specs live in [AGENTS.md](AGENTS.md) and [docs/](docs/).

## License

[Apache 2.0](LICENSE)
