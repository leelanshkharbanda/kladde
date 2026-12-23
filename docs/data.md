# Journal data contract

This is the encrypted Room schema contract for Kladde (currently schema v4; exported snapshots `1.json`–`4.json` live under `app/schemas/com.kladde.app.database.KladdeDatabase/`). The release has one local journal and one author. The database has no account, sync cursor, or entitlement.

## Ownership and identifiers

The encrypted Room database owns published entries, private drafts, identity links, and the catalog of owned files. Other apps own automatic day items. The system photo library can lose a photo without removing the copy attached to a post.

| Convention | Meaning |
|---|---|
| `id` | Primary key unless a different key appears. Lowercase canonical UUID string, generated once. The database, navigation, export, and restore use the same value. |
| `*_id` | UUID reference to the named table, with exceptions for the singleton and transient operation IDs. References never depend on names, positions, file paths, or Android provider IDs. |
| `?` | Nullable column. All other columns are required. Text defaults to no implicit value. An explicitly empty body is valid for non-text posts. |
| `*_ms` | Signed 64-bit integer. Instants use UTC epoch milliseconds. Durations use elapsed milliseconds. |
| `audit` | Two columns, `created_ms` and `updated_ms`. Created time survives edits. Content revisions handle concurrent writes even if the device clock moves backwards. |
| `moment` | Five columns, `occurred_ms`, `zone_id`, `offset_sec`, `local_day`, and `minute`. Zone is an IANA ID or explicit fixed offset. Day is ISO `YYYY-MM-DD`. Minute is 0 through 1439 after local midnight. |
| Scalars | Flags use integer 0 or 1. Counts, moods, offsets, ranges, positions, and revisions use integers. Names, enum codes, and dates use text. Stored enum codes stay independent of UI translations. |
| Keys and indexes | All foreign keys have child-side indexes unless an existing index starts with those columns. Composite keys below follow the listed order. Foreign keys reject missing parents. |

Every write path, including restore and quick capture, enters the same transaction rules. Room declares keys, uniqueness, nullability, and foreign keys. The writer validates domain ranges, Unicode boundaries, relation cardinalities, and cross-table invariants before commit.

## Entries and edits

| Collection | Columns | Keys and rules |
|---|---|---|
| `entry` | `id, body, moment, mood?, parent_id?, bookmarked_ms?, manual_time, manual_place, revision, audit` | `parent_id` references another entry. A reply can point only to a root. Self-reference fails. Mood is 1 through 5. Revision starts at 1. |
| `entry_place` | `entry_id, lat_e7?, lon_e7?, label?, source, accuracy_m?` | Primary key `entry_id`. Coordinates are a pair. A place without coordinates needs a label and has no accuracy value. Source is manual, device, or photo. Deleting the post removes this snapshot. |
| `draft` | `id, slot, target_id?, base_revision?, parent_id?, payload_version, payload, revision, updated_ms` | Unique `slot` is new, edit plus target UUID, or reply plus root UUID. Edit requires a matching target and base revision. Only reply drafts have a parent. |
| `draft_media` | `draft_id, position, media_id` | Primary key on draft and position. Unique pair of draft and media. Draft deletion removes these links. |
| `capture_receipt` | `operation_id, committed_ms` | Primary key `operation_id`. Device-local retry protection for inbound saves. Excluded from backups. |

A published entry requires nonblank text, a mood, or at least one ready attachment. Tags, preview cards, and a location alone cannot publish. New text defaults to an empty string. Journal reads exclude drafts. Bookmark time is null until selected. A second bookmark action clears it.

The versioned draft payload contains the prospective body, mention and tag spans, pending names, mood, moment, location, manual placement flags, and selection. A selection uses UTF-16 offsets into that exact body. The payload omits binary content, provider credentials, and uncommitted keyboard composition. Draft media links pin existing and newly attached files. Drafts do not create people, affect counts, or enter full-text search.

### Transaction boundaries

1. Autosave writes only a newer draft revision. Publishing serializes against pending autosaves for that slot. A late callback cannot recreate a published or discarded draft.
2. A new post uses the draft UUID as the entry ID. Editing checks the target revision. If it changed, the draft survives and the UI offers a comparison or a new post. Bookmarks update independently and survive content edits.
3. One transaction writes the entry, people, tags, place, and media links. It updates the search document and removes the draft. The UI acknowledges success after commit. On failure the draft and its attachments remain available.
4. A redelivered quick capture carries the same operation UUID. Its receipt and post commit together. A duplicate stays ignored even if the owner later deletes that post. A receipt expires only after its source action and all retries are invalid.
5. Deleting a root clears its replies' parent references. Each reply survives as a standalone post with its own original time, tags, and media. Deleting a reply leaves the root intact. Confirmation discloses any affected draft before removal. Cancellation changes nothing.
6. Entry deletion removes entry-owned links, bookmarks, search rows, place, and previews. It leaves independent people, notes, tags, and visits intact. The file cleanup rule below applies after commit.

The feed index is `(local_day, occurred_ms, id)`. The feed traverses it in descending order using the last tuple as a cursor. Day detail uses ascending time within the selected day. Other entry indexes cover `(parent_id, occurred_ms, id)`, `(bookmarked_ms, id)`, and `(mood, local_day, id)`. A day change or timestamp edit invalidates both affected groups. Equal timestamps resolve by ID even across page boundaries.

## People, tags, and private notes

| Collection | Columns | Keys and rules |
|---|---|---|
| `profile` | `singleton, name, avatar_id?, audit` | Exactly one row, with integer key 1. Avatar references owned image media. This is the author. |
| `person` | `id, handle, handle_key, display_name?, avatar_id?, audit` | Unique `handle_key`. Two people can share a display name. Avatars use the same file rules as the profile. |
| `mention` | `entry_id, start_u16, end_u16, person_id` | Primary key on entry and start. Index `(person_id, entry_id)` supports the person's history. Multiple occurrences can point to one person. |
| `note_category` | `id, name, name_key, position` | Unique `name_key`. A category belongs to the journal. Deleting one leaves its notes uncategorized. |
| `person_note` | `id, person_id, category_id?, body, audit` | Nonblank private text. Index `(person_id, category_id, updated_ms)`. No feed entry or search document. |
| `tag` | `id, name, name_key, emoji?, audit` | Unique `name_key`. Emoji is a presentation choice. Label alone identifies a tag for lookup. |
| `entry_tag` | `entry_id, tag_id, position, picked` | Primary key on entry and tag. Unique entry and position. Reverse index `(tag_id, entry_id)`. |
| `tag_span` | `entry_id, start_u16, end_u16, tag_id` | Primary key on entry and start. Pair `(entry_id, tag_id)` references `entry_tag` and follows its deletion. |

Keys trim surrounding whitespace, apply Unicode NFKC normalization, and fold case independently of the device locale. The persisted spelling remains intact. Handles exclude the leading @. Tag keys exclude the leading #. Empty keys fail. If two additions resolve to one key, creation reuses the existing identity. A rename collision leaves both originals intact and reports the conflict.

### Text ranges and membership

A span includes its prefix and uses the half-open interval `[start_u16, end_u16)` in the stored body. Bounds must fall on grapheme boundaries within the text. Spans cannot overlap. In `☕😀 @ana #tea`, the mention occupies `[4,8)` and the tag occupies `[9,13)`. The emoji before the mention uses two UTF-16 units.

The composer updates ranges after insertions and drops links whose token was overwritten. It resolves new tokens on explicit selection or completed syntax. Plain name suggestions create no link until accepted. Email addresses, URL fragments, and ambiguous display names cannot silently create a person or tag.

A tag selected in the picker sets `picked=1`. Inline occurrences share the same membership. Removing the last occurrence drops the membership only when `picked=0`. Explicit removal from **Edit tags** clears membership and its spans. The original text remains literal. Reopening an unchanged post never recreates removed links.

Person and tag detail views join by UUID. Renames update visible linked labels and search documents. The editor preserves original text until the user edits it. Rendered labels need an offset map back to the source. History counts use distinct entry IDs, even for repeated mentions. Deleting a person removes links and, after confirmation showing the count, private notes. Deleting a tag removes membership and spans. Both operations retain the body as plain text and invalidate related draft links.

## Owned media and voice

| Collection | Columns | Keys and rules |
|---|---|---|
| `media` | `id, kind, mime, byte_count, width_px?, height_px?, duration_ms?, created_ms` | Kind is image or audio. Positive byte count. Images require positive dimensions. Audio requires positive duration. The UUID addresses immutable encrypted bytes. |
| `entry_media` | `entry_id, position, media_id` | Primary key on entry and zero-based position. Unique pair of entry and media. Removal unlinks one attachment. |
| `transcript` | `media_id, state, locale?, engine?, text?, attempt_id?, error_code?, updated_ms` | Primary key references audio only. Media deletion removes its transcript. A complete transcript requires nonblank text. |

Import copies the selected content to private encrypted staging. The writer validates the type and length, closes the file, then publishes it under a fresh opaque UUID. Only a readable final file can enter a committed media link. Cancelling the picker or running out of space leaves the previous attachment list intact. Applying photo time or place writes independent entry fields. Removing the photo does not recompute them.

Reordering attachments commits a complete contiguous position set in one transaction. Replacing an avatar creates a new media ID. A file remains live while any entry, draft, avatar, or active backup references it. Cleanup serializes with imports and backup snapshots. It retries abandoned staging files and unreferenced final files after interruption. A missing referenced file shows an unavailable attachment and blocks a misleading successful full backup.

No transcript row means no attempt. Allowed states are queued, running, complete, failed, and cancelled. Each retry gets a new attempt UUID. A local attempt and a cloud attempt cannot both publish a result for one file. Results commit only while the attempt is current, the file still exists, and the operation remains authorized. Completion reindexes all linked posts. A failed transcription never discards audio. A stopped cloud attempt waits for a fresh authorized retry.

## Day sources and reminders

| Collection | Columns | Keys and rules |
|---|---|---|
| `visit` | `id, start_ms, end_ms, zone_id, lat_e7, lon_e7, accuracy_m, label?` | Coarse opt-in visit with positive elapsed duration. Index `(start_ms, end_ms)`. Display each local day that intersects the interval. |
| `reminder` | `id, minute, weekdays, enabled, revision, audit` | Minute in local time. Seven-bit weekday mask with Monday at bit zero. At least one selected day. Schedule identity uses reminder ID and revision. |

Coordinates use signed integer degrees times ten million. Latitude lies within ±90 degrees and longitude within ±180. The unit does not imply that level of sensor accuracy. Accuracy is nonnegative. A permission downgrade never produces simulated precision.

Background capture commits a coarse visit and receipt before discarding the raw samples. Replay skips already consumed operation IDs, then removes their residual inbox files. Turning tracking off stops collection and removes pending samples. Saved visits persist until explicit deletion. Hiding a source hides its automatic items. Deleting visits leaves manually attached places intact.

| Day source | Query and retention |
|---|---|
| Media library | Accessible items taken within the day. The source URI is temporary. Selecting an attachment creates an owned copy. |
| Calendar | Occurrences overlapping the day, including recurrences. All-day items retain their calendar date. |
| Health | Provider aggregate for steps. Workouts overlap the day. The wake date owns the prior sleep summary. No sum across duplicate device totals. |
| Weather, map tiles, and URL previews | Separate network choices. Disposable caches stay outside the journal archive. Revocation cancels requests and clears the relevant cache. |
| Reminder delivery | Scheduled using the current device zone. Time changes, reboot, and edits recalculate the next occurrence. A repeated hour produces one notification. A skipped time advances to the next valid instant. |

Calendar reads query Android's [expanded Instances table](https://developer.android.com/reference/android/provider/CalendarContract.Instances) for the calendars the owner selects and that the provider still marks visible. An empty selection reads no event rows. The query covers both the displayed local window and that date's UTC window, then filters timed occurrences by half-open overlap and all-day occurrences by UTC civil dates. Recurrence exceptions use the original occurrence ID and start for identity. Cancelled or deleted occurrences are omitted. Android may report an empty result separately from loss of permission or a provider error. Calendar titles are temporary day data, not journal entries or search terms. Opening an event rechecks the selected occurrence and uses Android's [read-only view action](https://developer.android.com/identity/providers/calendar-provider#intents) with only the event ID and occurrence times.

Provider reads use the selected date and the current device zone for the entire displayed day. Bounds include the start of the day and exclude the next local midnight. A daylight-saving day can span 23 or 25 hours. Permission loss clears that provider's visible data and caches. A missing step total stays unknown. Zero requires an actual zero result.

## Calendar, search, and derived counts

Saved moments keep the date and minute from the recorded offset even after travel. Editing time recomputes the five moment columns together. Ambiguous wall times retain the chosen offset. A skipped local time requires a visible adjustment before save. Photo timestamps without a zone use the displayed zone after confirmation. A manually chosen time, place, or explicit place removal takes precedence over photo suggestions, including when editing a published entry. Older entries and drafts without time provenance retain their filed time.

| Read | Deterministic result |
|---|---|
| Day counts | Distinct entries by saved date. A mood-only post, a reply, and a photo-only post each count once. A draft or automatic item adds zero. |
| Mood rings | Morning covers minutes 0 through 719, midday 720 through 1079, evening 1080 through 1439. Each segment rounds the mean of its recorded moods half up. Missing segments stay empty. |
| Daily mood | The same rounding across individual moods for that day. Unequal segment sizes retain their actual weights. No moods means no daily value. |
| Activity grids and monthly totals | Count distinct entries per saved date after the selected filters. Person and tag filters apply by ID. Counting starts from entries to prevent multiplication by media joins. |
| Current streak | Count consecutive populated dates ending today, or yesterday if today is still empty. A gap before yesterday yields zero when neither date has a post. Future dates never extend the streak. |
| On This Day | Match month and day in earlier years. February 29 matches leap years only. Library photos follow current access and keep a separate source label. |
| Full-text search | One document per entry. Indexed text includes the body, current linked names and handles, tag names, and completed transcripts. Exclude private person notes, drafts, remote previews, and external day data. |

The encrypted database contains a derived `search_map(rowid, entry_id)` with an integer primary key and unique entry reference. Its paired `entry_fts(rowid, content)` uses [Room FTS4 with Unicode61](https://developer.android.com/training/data-storage/room/defining-data). The explicit mapping keeps the virtual table's integer key independent of portable UUIDs. Both tables rebuild from the journal. A database-driver test must exercise the tokenizer inside the encrypted build.

Entry saves, transcript changes, link removals, and renames refresh affected documents in their transaction. Deletion removes both derived rows. Query tokens bind as escaped literal terms. An empty query with active filters uses the entry query alone. Search joins filter IDs against membership tables, intersects different filter groups, and orders matches like the feed. Within one filter group a match on any selected value qualifies. A query with only punctuation cannot become an FTS operator or match every post.

### Query fixtures

A contains two mentions of Ana with the tag Tea. B links to Ana with the tag Walk. C has the tag Tea and a complete transcript containing "station".

| Query | Expected IDs |
|---|---|
| Person Ana and tag Tea | A exactly once. |
| Person Ana and either Tea or Walk | A and B sorted by feed order. |
| Text station | C until its only matching transcript is removed. |
| Tag Tea after removing Ana's profile | A and C. A retains the original literal text. |

## Backup, restore, and export

The [privacy contract](privacy.md) defines archive protection, key handling, and the behavior of the locked app. Backup version and Room version advance independently. The logical contract below permits restore on a new phone.

- Each collection above except `capture_receipt` appears in `records/<collection>.jsonl`. The JSON keys expand `moment` and `audit` to individual fields. UTF-8 JSON uses explicit nulls, integer timestamps, stable enum codes, and one object per line. Empty collections have empty files.
- `records/preferences.jsonl` contains one allowlisted settings record. Examples include theme, language, temperature units, and optional post prompts. It excludes credentials, permission grants, network authorizations, and settings that weaken the lock.
- `media/<uuid>` contains each referenced file once inside the protected archive. The manifest names the schema version, counts, and expected files. Durable drafts include their owned media. Temporary files, caches, external source data, search tables, and pending work never enter the archive.
- One consistent read pins the media set for the lifetime of the export. Failure releases the pins. Backup is complete only after the destination stream closes and verifies.
- Restore validates the archive into a separate encrypted store. Unknown future versions, repeated IDs, invalid spans, broken references, missing files, and invalid counts fail before replacement. The importer loads parents before links, checks all invariants, and rebuilds search.
- The restored journal replaces the active journal after confirmation. The previous generation stays recoverable until the replacement opens successfully. A second restore produces the same IDs and counts. There is no merge. Reminders return disabled. External access requires fresh consent. Running transcription attempts return cancelled.
- A reader export is separate. Inclusive start and end dates select saved local days. Export preserves mood, text, relationships, and selected media. Private notes require explicit selection. A reply outside its parent's range cannot disclose that parent's text. A reader export cannot restore a journal.

## Migration and acceptance fixtures

Each Room version has a checked-in schema under `app/schemas/`. Every released version has a tested path to the current version. The [Room migration suite](https://developer.android.com/training/data-storage/room/migrating-db-versions) checks schema shape. Tests against the encrypted driver also verify contents, foreign keys, indexes, and search results after reopen. A failed migration preserves the source and reports a recovery action. Destructive fallback is disabled.

| Fixture | Required observation |
|---|---|
| Save twice from one draft. Retry notification delivery after deleting its post. | One draft publication. The deleted quick capture stays deleted. |
| Save at 23:59 in Kolkata, then change the phone to Tokyo. | The journal day remains unchanged. An explicit edit to the next day updates both groups and counts. |
| Record moods 1 and 2 before noon, 5 at noon, then no evening mood. | Segments show 2, 5, and empty. Daily mood is 3. |
| Mention the same person twice, add two photos and three tags, then rename the person. | One profile entry, one day count, two valid spans, and a hit for the new handle. |
| Remove one inline occurrence of a picked tag, then remove the final occurrence. | The picked membership remains until explicitly removed. |
| Delete a root with a bookmarked reply and a shared image. | The reply becomes independent. The bookmark and remaining media survive. |
| Kill the process after staging a file and again after publishing its links. | First run cleans the orphan. Second run restores a readable post. |
| Withdraw calendar, photo, and health permissions mid-query. | No stale automatic items remain. Explicit attachments and entries still open. |
| Restore an archive with one missing avatar, then restore a valid archive twice. | First restore leaves active data intact. Both valid restores return identical counts and search results. |
| Upgrade the oldest fixture containing an emoji mention, a voice note, and a saved draft. | The span selects the original token, the transcript is searchable, and the draft remains unpublished. |
