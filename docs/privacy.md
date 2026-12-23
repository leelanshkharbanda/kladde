# Privacy, permissions, and recovery

Kladde is a single-owner local journal for Android 17. This document specifies the privacy, permission, and recovery controls implemented for `com.kladde.app`. The [data reference](data.md) defines the records. These rules govern every way those records enter or leave the app.

## Threats and limits

| Exposure | Required protection | Remaining limit |
| --- | --- | --- |
| Someone borrows the unlocked phone | Fresh journal unlock, hidden task preview, protected widgets, automatic lock | Someone who knows the device credential can unlock the journal. |
| Someone obtains app files or an exported backup | Separate device-bound and portable encryption, no plaintext staging | File sizes, change times and the existence of a journal can remain visible. |
| A provider, library or log receives private information | Local processing by default, narrowly scoped requests, no analytics or crash uploads | The owner controls their keyboard, accessibility services, network and chosen recipients. |
| A backup is corrupt, hostile or incomplete | Authenticate, validate and stage before replacing any live data | Only an existing good backup restores a lost device. There is no server recovery. |

The design assumes an intact Android security boundary. It cannot protect an unlocked session on a compromised OS, erase copies another app already received, or prevent someone photographing the screen. No advertising, tracking identifiers, accounts, subscriptions, remote configuration or journal sync are part of this build.

## Vault state and key ownership

| State | Allowed work | Transition |
| --- | --- | --- |
| New | Explain local storage, screen lock and recovery. Offer **Start journal** or **Restore backup**. Ask for no content permissions. | A secure device credential and successful authentication precede key creation. |
| Locked | Render an opaque unlock screen. Accept a sanitized pending destination and the two write-only inputs below. | A fresh successful system prompt permits opening the selected vault generation. Cancellation stays locked. |
| Opening | Unwrap the database secret, open the encrypted database, validate the schema, then obtain media keys. | Failure closes partial handles. Only a complete open publishes any journal state. |
| Open | Show the selected destination, reconcile pending captures and serve authorized requests. | Manual lock, screen lock or the background timeout ends the session. |
| Recovery required | Explain whether authentication, a key or a data file failed. Offer retry and independent backup restore. | A failed open never creates an empty database over the existing one. |

**Credential policy.** Use [BiometricPrompt](https://developer.android.com/identity/sign-in/biometric-auth) with strong biometrics or the device PIN, pattern or password. If no device credential exists, offer the Android setup screen. Never substitute a hardcoded PIN. The proposed wrap policy uses a non-exportable [Android Keystore](https://developer.android.com/privacy-and-security/keystore) key with a short authentication validity window for credential fallback. Require a successful prompt for each app unlock even within that window. A time-bound key uses the prompt without a `CryptoObject`. The validity window covers opening the vault, independently of the app lock timer.

**Secrets.** Generate a fresh random database secret per vault generation. Wrap it with the Keystore key through the platform's authenticated encryption API. Keep only the wrapped value, required public parameters and generation identifier in credential-protected private storage. Use [SQLCipher for Android with Room](https://github.com/sqlcipher/sqlcipher-android#sqlcipher-for-android-room-integration). Keep drafts, search indexes, place history, notes, sensitive settings and keysets inside the encrypted database. Never log queries, key material or bound values. Verify the selected native build against [Android's page-size requirements](https://developer.android.com/guide/practices/page-sizes).

**Media.** Stream owned photos, avatars, recordings and persistent thumbnails through [Tink Streaming AEAD](https://developers.google.com/tink/streaming-aead). Bind each stream to the vault generation, object ID and purpose as associated data. Create a new immutable object on edit. Private filenames contain only opaque identifiers. Use encrypted staging and a committed reference before discarding the prior object. Disable plaintext image caches and decoder spill files. For an explicit handoff to the phone camera only, expose one temporary private output file; revoke its grant and unlink it on return or abandonment. Read the returned descriptor only after re-authentication and close it on discard or import. The camera app may retain its own copy; disclose this before launch. Cover camera capture, cropped avatars, playback, transcode, recorder failure and canceled drafts. An unreadable attachment displays **Unavailable** without dropping its entry.

**Lock behavior.** Default to immediate lock on leaving the app. An optional grace period only applies while the device remains unlocked. Obscure content immediately even during grace. Use elapsed time and recheck on resume. Screen lock, process death and explicit lock always require fresh authentication. Persist draft edits incrementally. On lock, stop recording and cancel sensitive jobs. Close database and media handles, clear UI state and decoded caches, and release session secrets. Clear mutable buffers where possible. Do not promise complete memory erasure on a managed runtime. On return from a system picker, authenticate before processing the result. Preserve only the pending operation and temporary capability needed to resume. Never place content in task state, navigation arguments, saved instance state, work inputs or filenames.

**Loss and rotation.** Keystore invalidation, credential removal or missing files fail closed. Never silently regenerate a key for an existing vault. Rotation creates a new wrapped secret or generation, verifies access and preserves the old generation until commit. Uninstalling or clearing app data can destroy access. The backup passphrase is independent of phone unlock. The app cannot recover it.

### Captures while locked

Background visits and inline reminders must work without reopening the journal. A dedicated [Tink Hybrid Encryption](https://developers.google.com/tink/hybrid) keypair permits encryption with a public key. The private half stays inside the vault. A public key does not authenticate the sender. Accept only internal callbacks through narrowly scoped pending intents. Check the source, active grant, generation, one-time capture ID and size before accepting input.

- Keep only the current public key, opaque routing IDs, minimum reminder schedule and opt-in flags needed by background work outside the vault. Use private credential-protected storage. Do not run before first device unlock.
- Encrypt each incoming payload immediately in memory. Persist only ciphertext in a bounded private inbox, with separate quotas for replies and samples. Never put payloads in WorkManager or logs. Show **Queued** only after a durable write. Reject a full reply inbox visibly. Pause sampling on storage failure.
- At unlock, decrypt, validate and apply each capture once by ID. Commit before deleting the queued item. Replaying a callback or crashing during consumption cannot duplicate a post. Keep invalid payloads out of search and the feed. Surface a count of failures without content.
- Discard raw location samples after committing visits. Disable sampling and purge pending location samples on opt-out. Stop pending callbacks for obsolete generations. Preserve intentional queued replies across restarts. Resolve them before backup or replacement. Pending captures never silently migrate between journals.

## Permissions on Android 17

All optional switches start off. The explanation appears when the owner activates the specific feature. An OS grant alone never activates a switch. Recheck access on resume and at the point of use. Denial, partial access and mid-read revocation affect only that source. Hide unavailable rows, clear cached results, and offer **Manage access** without a repeated prompt. Explicitly attached items remain readable after revocation.

| Trigger | Minimum access | Denied or disabled |
| --- | --- | --- |
| Select a photo or avatar | [System photo picker](https://developer.android.com/training/data-storage/shared/photo-picker) for selected items only. Copy confirmed items into the vault. | Keep text, draft and prior attachments. |
| Take a photo | The system camera receives access to one temporary output file after confirmation. Kladde needs neither direct camera nor library write permission. | Offer the picker. |
| Day photos and anniversaries | [MediaStore image access](https://developer.android.com/about/versions/14/changes/partial-photo-video-access) with `READ_MEDIA_IMAGES` and `READ_MEDIA_VISUAL_USER_SELECTED`. Label limited results and offer reselection. | Hide automatic photos. Never infer an empty library. |
| Use photo time or coordinates | Separate user choices. Request [`ACCESS_MEDIA_LOCATION`](https://developer.android.com/training/data-storage/shared/media) only when original location metadata is necessary. | Preserve the chosen time and location. Never silently overwrite either on a later attachment. |
| Record audio | `RECORD_AUDIO` only for a visible recording. | Existing voice notes remain playable. |
| Show events | [Calendar Provider](https://developer.android.com/identity/providers/calendar-provider) with `READ_CALENDAR` only. | Omit events. Never copy event titles to the journal index. |
| Show activity | Separate [Health Connect](https://developer.android.com/health-and-fitness/health-connect/data-types) read grants for steps, sleep and exercise. Request [history access](https://developer.android.com/health-and-fitness/health-connect/read-data) separately for older dates where available. | Keep remaining sources. Missing data is unknown, never zero. No health writes or background health reads. Moods remain local. |
| Attach current position | `ACCESS_COARSE_LOCATION`. If precise location is requested, ask for fine and coarse together. Respect approximate results. | Manual entry remains available. |
| Record visits | Independent opt-in after foreground access. Explain sampling, retention and battery effects before [background location settings](https://developer.android.com/develop/sensors-and-location/location/permissions/background). Request `ACCESS_BACKGROUND_LOCATION` separately. | Stop updates. Preserve existing visits until explicit deletion. Never infer movement during a gap. |
| Schedule reminders | `POST_NOTIFICATIONS` when enabling reminders. Use a generic message, an inexact schedule and a clear settings link. | Keep the schedule disabled or visibly blocked. Journal capture remains available. |
| Backup, restore or export | [Storage Access Framework](https://developer.android.com/training/data-storage/shared/documents-files) with one selected document. No broad file access. | Cancel without altering the vault or a previous backup. |

People are private journal profiles. No contacts permission is necessary. The app has no reason to request [local network access](https://developer.android.com/about/versions/17/behavior-changes-17). No health, calendar or library import runs as a side effect of enabling a different source.

## Surfaces outside the journal

- **Task switcher.** Disable [recent screenshots](https://developer.android.com/reference/android/app/Activity#setRecentsScreenshotEnabled(boolean)) even when manual screenshots are allowed. Use an opaque splash screen. Default [screen protection](https://developer.android.com/security/fraud-prevention/activities) to on, including dialogs. Keep credential and recovery screens protected when the owner enables ordinary screenshots.
- **Reminders.** Use generic private notifications without snippets. Require [device unlock for inline actions](https://developer.android.com/reference/android/app/Notification.Action.Builder#setAuthenticationRequired(boolean)). An explicit mutable pending intent is limited to the remote input receiver. Other intents are immutable. Cancel submitted notifications without echoing text. Android and the keyboard handle the reply before Kladde receives it.
- **Widget, shortcuts and tile.** The launcher receives no journal text, avatars, places or images by default. Protected recent-entry slots open the authenticated list. Capture actions route through unlock. Never put secrets or unrestricted file paths in deep links.
- **Copy and share.** Copy only on explicit action. Mark clipboard data [sensitive](https://developer.android.com/privacy-and-security/risks/secure-clipboard-handling). Preview the exact outgoing material. Default to text only. Strip location metadata from shared photos and grant temporary read access solely for selected content. Explain that recipients can retain copies.
- **Diagnostics.** No content, searches, coordinates, URLs, API headers, audio, identifiers or keys in logs, crash traces, analytics or test receipts. Use synthetic fixtures. Disable keyboard personalized learning where supported. The keyboard remains outside the app's control.

## Outbound requests

Each provider switch is independent. The Android `INTERNET` permission does not represent consent. Before enabling a provider, show its name, endpoint, data sent, expected cost and privacy link. Changes to destination or purpose require new consent. Disable telemetry, speculative requests and SDK initialization that phones home. Use HTTPS with standard certificate checks. Recheck consent immediately before dispatch and before storing results. Cancel outstanding calls on revocation. Discard late responses. Revocation cannot recall prior disclosures.

| Separate action | Information exposed | Local fallback |
| --- | --- | --- |
| Enable map tiles | Tile provider receives viewport requests, zoom, network address and timing. Load markers locally. Remote geocoding requires a separate disclosure for query text or coordinates. | Place labels and saved positions. No remote tile prefetch. |
| Enable weather | Weather provider receives a coarse area and date. Never send the full route, exact journal time or people. | Hide unavailable weather. |
| Enable link previews | The destination sees a request for a URL, which may include private tokens. Confirm per URL before fetching. Remove fragments. Skip credential-bearing or sensitive links. | Display the tappable URL. Opening the browser is a separate action. |
| Transcribe a selected recording online | [OpenAI transcription](https://developers.openai.com/api/reference/resources/audio/subresources/transcriptions/methods/create) receives that audio, a generic filename, the chosen model, optional language and authorization. Confirm the clip and provider every time. | Retain playable audio. Offer local retry. No automatic upload after a local failure. |

A preview fetch uses an isolated client without session cookies, authentication or referrer. Limit response size, timeout and redirects. Recheck each destination, including resolved addresses, and reject nonpublic or local destinations. Treat metadata as text. No active web content or unsolicited third-party image loads.

[OpenAI advises against shipping API keys in mobile clients](https://help.openai.com/en/articles/5112595-best-practices-for-api-key-safety). Never embed a shared credential. A private owner-supplied key remains exposed to a compromised client. Explain that risk before accepting a session-only key and discard it on lock. Exclude keys from backups, logs and saved UI state. Do not add a required Kladde service. Model downloads require a separate visible action. OS document providers, keyboards and other apps can use their own network access independently.

## Recovery format and restore transaction

### Full backup

The owner chooses a new document and confirms a distinct long passphrase twice. Warn that a cloud document provider can upload the selected file. Finish pending writes and take a consistent snapshot that pins its immutable attachments. Record the cutoff. Captures after that cutoff belong to the next backup. Keep the previous good archive untouched.

The proposed v1 format uses a binary password-encrypted [OpenPGP message through PGPainless](https://pgpainless.readthedocs.io/en/latest/quickstart.html) enclosing a ZIP stream. Use a reviewed, integrity-protected, password-based library profile and fresh randomness. No custom cipher, password derivation or plaintext extraction directory. Pin the compatible library versions and record the selected profile in a compatibility fixture before freezing v1. Verify on Android and a separate JVM. Unsupported profiles fail closed.

| Encrypted member | Contents |
| --- | --- |
| `manifest.json` | Format and schema versions, UTC snapshot time, logical collection counts, and the names, byte lengths and SHA-256 digests of all other members. |
| `records/<collection>.jsonl` | UTF-8 logical records with stable IDs, saved zone and time, relationships, accepted drafts and an allowlist of portable preferences. Each line contains one object. |
| `media/<uuid>` | Each referenced, owned original once. An encrypted media record provides its type and owner. No source paths or device URIs. |

The manifest stays inside the encrypted stream. Digests check completeness. The encryption library authenticates the stream. Exclude raw keys, API credentials, grants, device-specific security settings, indexes, thumbnails, transient samples, external library items, calendar events and health records. Never copy a live SQLite file. Close the stream, reopen the destination and verify it before reporting **Verified backup**. On cancellation or write failure, identify the incomplete destination and offer cleanup. Display the last verified backup time separately.

Exclude all journal data from [Android cloud, device and cross-platform transfers](https://developer.android.com/identity/data/autobackup) using explicit extraction rules for every applicable mode. Include databases, preferences, files, media, wrapped keys, inbox and staging. Use no-backup storage where available. Test the merged release manifest and resulting transfers.

### Restore

1. Request a document and passphrase. Reject unsupported formats and unauthenticated streams. Bound input, processing time and disk use. Stage decrypted bytes only inside a temporary encrypted generation with fresh device keys. Authenticate through the end of the stream before trusting the contents.
2. Accept only known member names and collections. Reject [path traversal](https://developer.android.com/privacy-and-security/risks/zip-path-traversal), duplicate paths or IDs, links, nested archives, excess bytes, invalid record shapes, missing media, dangling relationships and unsupported versions. Enforce finite size and count limits while streaming even when headers lie. Report the offending category without content.
3. Migrate supported records in isolation. Rebuild derived indexes. Reconcile counts and digests. Reopen the staged database, verify referential integrity and read its media. Show the backup date and replacement counts. A wrong password, insufficient space or invalid file leaves the live generation selected.
4. For an existing journal, require explicit replacement confirmation and fresh authentication. Warn about unsaved arrivals and offer a new backup first. Quiesce writers and recheck pending captures before the switch. Cancel on change. No automatic merge.
5. Atomically replace the active generation pointer. Reopen and verify the selected generation before retiring old keys or files. On interruption, recover exactly one complete generation. Restore reminders disabled, reset grants and network opt-ins inside the app, and retain strict lock defaults. Reconcile scheduled jobs and widgets. Confirm a successful cold reopen before cleanup.

### Date-range export

**Export** is a separate, readable file. Show inclusive local date bounds, entry count, selected fields, destination and a plaintext warning. Scope related notes, mood data and attachments explicitly. Exclude unrelated personal notes, raw location history and externally supplied day data. Do not include access keys. Require confirmation before writing. A readable export cannot be selected as a recovery archive.

## Release checks

| Scenario | Passing evidence |
| --- | --- |
| Fresh install with all optional permissions refused | Post, find and reopen text offline. Network capture shows no app requests. No provider-specific prompts appear until invoked. |
| Synthetic unique text, photo and audio in a release-equivalent test vault | Inspect app files, logs, saved state, database sidecars, caches and backup output. No readable marker or decoded thumbnails survive lock. Normal unlock recovers each original. |
| Lock during typing, recording, file selection and cloud transcription | Protected task preview, canceled work, no stale callback updates, no disclosure before authentication and a recoverable committed draft. |
| Cancel biometric prompt, use device fallback, remove credentials on an isolated test device | Cancellation stays locked. Fallback opens once. Key failure preserves existing data and exposes recovery. |
| Revoke one source while Day is open | Only that source disappears. Attached items remain. Sampling stops on revocation. No background callback opens the vault. |
| Replay an inline reply after a process kill | One queued capture becomes one entry after unlock. No public preview or content in logs. |
| Enable one online service at a time against synthetic fixtures | Only the disclosed endpoint and fields appear. Redirect refusal, timeout, denied consent and canceled upload leave local data intact. |
| Restore a known archive to a fresh sandbox without original device keys | Entries, dates, replies, moods, people, drafts, search and attachment bytes match. No automatic jobs, network consents or credentials return. |
| Wrong password, truncated stream, tampered media, oversized archive, full disk, cancel or simulated kill at each restore boundary | No mixed journal, false success or destructive fallback. A cold launch opens the expected intact generation. |
| Run cloud and device transfer tests with synthetic data | Automatic transfers contain no recoverable vault or keys. A manual backup still restores independently. |

Use only generated test data in attachments to issues. Record build commit, device, OS, steps and observed result. A blocked device check remains open.
