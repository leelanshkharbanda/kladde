# Kladde product requirements

**Target.** One person using a Nothing Phone (3) on Android 17. The first personal APK includes every capability in this document. Milestones are engineering checkpoints. No partial build is a release. A disposable emulator or an isolated test device can run development builds.

**Purpose.** Capture a thought while it is happening. Find it later by remembering the day, a word, a person, a place, or a feeling. Writing a line must work with no internet, no optional permissions, and no setup beyond protecting the journal.

## Scope decisions

| Owner decision | Consequence for implementation |
| --- | --- |
| Personal installation, Android only | One local owner, one vault, one device. No server, public feed, account, subscription, trial, analytics, rating prompts, store launch or device sync. |
| Native Android experience | Follow [the screen contracts](ui.md) for app-owned views. Android owns navigation gestures, system bars, keyboard, authentication, pickers, permissions and sharing. Use original Kladde branding and illustrations. |
| Full functionality before delivery | All eight milestones are required. A denied permission is a supported state. A hardcoded denial, fixture, stub or disabled control cannot stand in for a working integration. |
| Prefer the best Android fit | Choose Kotlin and Jetpack Compose for Android integration and maintenance. There is no measured speed ranking. Reconsider Rust only with a demonstrated advantage. |
| One phone and manual recovery | Local reads and writes remain authoritative. Password-protected backup and restore replace iCloud. Sharing and readable export are deliberate disclosures. |
| Private by default | Biometric or device credential unlock, immediate lock by default, hidden task previews, configurable screenshot protection and encrypted local storage. |
| Automatic day sources are optional | Independent switches for library, events, health types and recorded visits. All start off. External photos, events and health records remain references. An attached copy belongs to the vault. |
| Network services are optional | Independent consent for maps, weather, rich previews and online transcription. No silent provider fallback. No blanket consent during setup. |
| Rich private journaling | Replies, sharing, bookmarks and streaks remain in scope alongside core entries, moods, people, tags, places, voice notes and day summaries. |

## Required outcomes

These identifiers connect the owner experience to [screen contracts](ui.md) and acceptance verification. Each row is required.

| ID | Owner outcome and acceptance boundary | Work |
| --- | --- | --- |
| R01 | Open a protected empty journal, restore an existing one, or unlock a familiar journal. Reject invalid credentials without deleting anything. Hide sensitive content on every exit path including system pickers. | K01 to K08, K44 |
| R02 | Browse the latest days first. Jump to a day from its summary. Read a full entry, return at the previous position, copy text, edit or confirm deletion. Refresh immediately at midnight. | K09 to K12, K26 |
| R03 | Focus the floating composer with one tap. Save without a title or mandatory metadata. Restore an interrupted draft. Long-press Save to bypass optional follow-up prompts. Preserve explicit choices. | K09, K11, K19, K21 |
| R04 | Reply privately, open the quoted root, bookmark and find it again. Preview the exact content before invoking Android sharing. No public profiles, follower counts or likes. | K13 |
| R05 | Take or choose photos, reorder, inspect, remove, attach and use optional photo time or location. Override the date or place and clear coordinates explicitly. A deleted gallery original cannot break a saved attachment. | K14, K15, K32 |
| R06 | Create a private person by mention. Resolve suggested names without guessing. Keep unique handles with nonunique display names. View and edit portraits, history and categorized private notes. | K16 to K18 |
| R07 | Select an emoji tag or type a hashtag. Edit tags directly, explore each tag by day and rename it without splitting history. | K19, K20 |
| R08 | Log a mood by itself or alongside content. Inspect a chip, three daily periods and the explanation of a daily value. Missing mood data stays distinct from a low score. | K21, K22 |
| R09 | Search bodies, people, tags and transcripts offline. Combine date, mood, bookmark and media filters. Switch calendar and list presentations without losing the subset. | K23, K24, K36 |
| R10 | Customize an owner profile. Inspect monthly summaries, counts, streaks, activity and maps. Revisit the same date across past years, including authorized photos predating the journal. | K25, K32, K34 |
| R11 | Reconstruct a day in time order with posts, people, weather, permitted photos, events, steps, workouts, sleep and visits. Travel by day. A missing source leaves all other sections usable. | K26 to K33 |
| R12 | Choose a location, explore a map at journal, month, day and post scope, and inspect every entry or photo under a numbered cluster. Navigation also works with tiles off. | K15, K31, K32 |
| R13 | Record and play voice notes. Search completed English and German transcripts. Keep the recording when recognition fails. A specific clip may go online only after the owner agrees. | K35 to K37 |
| R14 | Open links, optionally request a rich card, and revoke preview access without losing the original URL. | K38 |
| R15 | Configure multiple reminders, capture from a notification and open the editor from a launcher shortcut or Quick Settings. A protected recent entries widget opens private content after unlock. | K39, K40 |
| R16 | Export a chosen date range in readable form. Separately, back up a complete portable vault and restore it on a clean device. Wrong passphrases and bad archives preserve the prior vault. | K41 to K44 |
| R17 | Use English, German and Spanish UI, device clock conventions, light and dark themes, keyboard shortcuts, temperature units, accessible controls and reduced motion. No unfinished destinations. | K06, K08, K45, K46 |
| R18 | Install a signed, verified, updateable personal APK with recovery instructions and test evidence. Know about unresolved device limitations before installation. | K47 to K49 |

## Product rules for ambiguous behavior

The owner approved approximations where public references are silent. These defaults belong to Kladde. Change them with an explicit decision and a corresponding fixture update.

- A post contains text, a mood, a photo, audio or a combination. Metadata alone is insufficient. Show no invented character countdown. Use scrolling for long content and bounded resource handling with recoverable errors. Save after optional screens finish. Cancelling them keeps the draft available.
- Each reply belongs to one root and counts once as a post. Removing the root preserves its replies. A bookmarked entry has one bookmark. A post belongs to its saved local date even when traveling.
- Use the [data contract](data.md) for membership, streaks, search and arithmetic. Morning begins at 00:00, midday at 12:00 and evening at 18:00. Average the individual ratings present, round halves up, and leave empty periods blank. A daily result weights each rating once.
- External day rows disappear as access changes. Saved places, attachments and recorded visits are explicit local data. Stopping collection and deleting past visits are separate actions.
- A readable export is a UTF-8 ZIP containing Markdown, structured JSON and explicitly selected media. A backup is an independently encrypted archive. The two formats cannot substitute for each other.
- Store captions and menu labels in resources. The English labels in the [UI spec](ui.md) govern inconsistent wording in examples. Use the [privacy contract](privacy.md) for disclosure, lock and recovery behavior.

## Release decision

**Status.** Core capabilities (`R01–R17`) are implemented on `main`. Release signing, packaging, and physical-device acceptance are performed locally with an owner-controlled signing key outside Git.

The complete [acceptance journey](qa.md) runs with synthetic data. Every required outcome should be verified, including denial paths, recovery, and native integrations. A passed emulator run leaves physical-only checks open. Separate permission to install on a personal phone from producing a candidate.
