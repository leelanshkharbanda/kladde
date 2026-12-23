# Android architecture and implementation boundaries

This is the implemented build contract for `:app` (Room schema v4, pinned libraries in `gradle/libs.versions.toml`, API 37).

## Runtime structure

Use a single Kotlin application module named `:app` and a single activity with [custom Compose styling](https://developer.android.com/develop/ui/compose/designsystems/custom). Start with package `com.kladde.app` and a separate debug identity. Compile and target [API 37](https://developer.android.com/about/versions/17/setup-sdk). Use API 37 as the initial minimum for this dedicated device unless compatibility work is separately approved. A benchmark module is isolated from the shipped application.

| Owner | Contract | Boundary |
| --- | --- | --- |
| Activity and navigation | One lock-aware destination stack. Serializable IDs and safe route names. System Back closes the topmost transient UI first. | No bodies, keys, URIs or names in deep links, saved state or task extras. |
| Feature UI | Stateless composables render immutable states and send actions. A route ViewModel owns the current selection, filters, transient effects and cancellable work. | Collect Flow with lifecycle awareness. Keep active [text composition and selection](https://developer.android.com/reference/kotlin/androidx/compose/foundation/text/input/TextFieldState) local to the editor. Persist a protected draft separately. |
| Journal | Feature-specific repositories transact on a scoped vault session. Room queries back feed, profiles, search, statistics and calendar. | Use [Room](https://developer.android.com/training/data-storage/room) over the encrypted driver. Keep transaction rules in [data.md](data.md). No network dependency on the write path. |
| Vault and files | A session owns the open database, media readers, temporary grants, inbox drain and caches. | Lock cancels readers and clears private UI. Follow [privacy.md](privacy.md) for key ownership, incoming writes and recovery. |
| Device sources | Each provider takes a time interval, source-specific settings and a revocable access check. It returns typed items and availability. | Query at view time. Never treat a denial as an empty successful read. |
| Network clients | Each integration declares its host policy, data fields, consent path, expiry and cancellation. | No generic background sync. A provider cannot enable another provider. Inspect SDK initialization for calls before consent. |
| Background work | Reconcile deferred housekeeping with unique, retry-safe WorkManager jobs. Use inexact Android alarms for wall-clock reminders. | Hold only opaque job identifiers. Defer vault-dependent operations until unlock. No persistent service for ordinary writing. |

The primary path on a ticket is a package or build area. Share existing infrastructure instead of creating a package per ticket when responsibilities overlap. Keep matching tests under `app/src/test` or `app/src/androidTest`. Start with constructor injection and a small composition root that supplies clocks, dispatchers, file adapters and provider clients. Use an injected fake only in tests or a synthetic debug build. Pinned dependency versions live in `gradle/libs.versions.toml`.

## Critical flows

### Save a post

1. Keep the active span and selection as the input method reports them. Apply a mention replacement only to the current token. Delay normalization of active composition.
2. Serialize draft revisions per slot on an I/O dispatcher. Persist after edits and flush on submission. Lock has priority over waiting indefinitely for a write. Recover the last durable revision.
3. Validate content and attachment readiness. Offer optional metadata sheets unless the owner chose **Save now**. Disable double submission.
4. Commit the entry, links, media ownership, search rows and draft removal together. A subsequent receipt with the same operation ID has no additional effect.
5. Let the database invalidate observing queries. Show feedback after commit. Preserve the visible anchor on remote-in-time changes. Keep the draft and show Retry on failure.

Use a stable, [lazy list](https://developer.android.com/develop/ui/compose/lists) keyed by entry ID and day. Fetch summaries without decoding full images or creating one query per row. Decode to display size off the main thread. Never let the default image loader write plaintext cache entries.

### Open a day

Start with the selected local date and a fixed zone for this read. Subscribe to local posts first. Request each enabled external source independently with a generation ID. Present no-access, partial, waiting, ready, empty, failed and unsupported states separately. One failed provider leaves local posts and other sections active.

Sort by displayed time, then source and stable identity. Keep all-day events in a separate group. Show saved post times as written and mark differing zones. Give each source its own count. A summary chip scrolls to or filters the corresponding items. Clearing the filter restores the prior position. Moving days or revoking access invalidates the request generation and cancels outstanding reads.

| Adapter | Implementation decision and proof required |
| --- | --- |
| Camera and library | Draft photo capture delegates to the stock Android camera via a temporary private output file (PR #146). Use the [photo picker](https://developer.android.com/training/data-storage/shared/photo-picker) for attachments. Query authorized MediaStore rows for automatic photos. Test [partial access](https://developer.android.com/about/versions/14/changes/partial-photo-video-access) independently. |
| Calendar and health | Read [calendar instances](https://developer.android.com/identity/providers/calendar-provider) and [Health Connect records](https://developer.android.com/health-and-fitness/health-connect/data-types). Prove deduplication, wake-date assignment and [older history access](https://developer.android.com/health-and-fitness/health-connect/read-data). No equivalent Apple mood record is assumed. |
| Visits | Use low-power [background location](https://developer.android.com/develop/sensors-and-location/location/background) only with independent consent. Test dwell detection with replayed traces and physical battery restrictions. Record sampling policy and error bounds. Show unknown gaps honestly. |
| Maps | Start with [MapLibre](https://maplibre.org/maplibre-compose/) on Android. Validate its Compose wrapper or embed the native view if necessary. Select an attributed tile source with documented terms. Prove that map startup makes no unauthorized requests. Cluster marker identities locally. |
| Weather | Choose a provider with historical data and documented permitted use. Record endpoint, cost, attribution, coordinate rounding and date coverage in K33. Use a selected place for ambiguous days. Omit weather if unavailable. |
| Audio | Record into protected storage. Offline recognition uses local Vosk 0.3.75 (`en-US`, `de-DE`) without bundled model weights. Online transcription stays strictly opt-in per clip. |
| Quick capture | Use [direct reply](https://developer.android.com/develop/ui/compose/notifications/create-notification), [Glance](https://developer.android.com/develop/ui/compose/glance), launcher shortcuts and a [Quick Settings tile](https://developer.android.com/develop/ui/views/quicksettings-tiles). The inbox is shared infrastructure. K31 implements sealed enqueue and replay for visits. K39 extends it for notification text. |

### Recover a journal

Keep the active vault available until the staged replacement verifies. Keep the backup format independent of Room. Route first run and Settings through one reader and one atomic replacement transaction. Use the [archive and key contract](privacy.md) and [record inventory](data.md). Restoring is a replacement. Never merge by title or timestamp.

## Why this stack

Compose gives the editor Android text input and direct platform access. The owner chose one Android device. Maintaining a second UI runtime or a Rust bridge has no established performance benefit here. [egui](https://github.com/emilk/egui/issues/5590) has a reported NativeActivity input problem. [GPUI Mobile](https://github.com/longbridge/gpui-mobile) describes incomplete mobile input and lifecycle support. Neither finding is a speed benchmark. Revisit only with a measured bottleneck and representative device evidence.

## Integration decisions still requiring device proof

Dependency pinning, [16 KB page alignment](https://developer.android.com/guide/practices/page-sizes), minification, SQLCipher FTS4, credential prompts, streaming OpenPGP restore, offline Vosk support, and transfer-exclusion rules are implemented with host and emulator verification. Physical-device checks for camera handoff, TalkBack, limited Photos access, live map traffic, 50 MP share memory, Macrobenchmark timings, and ≥2-hour screen-off visits should be run on target hardware before signing a release.
