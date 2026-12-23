# K45: run the remaining stock route checks

This is an operator checklist for end-to-end route verification, not a device receipt. Use [the A–F fixture and expected values](../../docs/qa.md).

## Before launch

- Use a separately authorized disposable profile, synthetic content, Android 37, and one pinned app build. Record the commit, APK SHA-256, fixture day/zone, locale and source capabilities. If the documented fixture clock cannot be provided, don't claim exact Today, streak or anniversary coverage.
- Use the launcher and visible controls. Keep protection in place. An authorized human enters disposable credentials in the stock prompt; don't pass them through test arguments or record them. Stop if the expected test profile is not frontmost.
- Walk A–F offline first. For the second pass use independently consented synthetic provider inputs on an approved test profile. Unsupported or unapproved providers stay **not run**. Don't contact a service merely to see whether a route opens.

## Route cards

| Visible origin | Operate and observe | UI |
| --- | --- | --- |
| Android launcher → Kladde | Observe Welcome and start a test journal normally. Profile → Settings → **Lock now**, then cancel the stock prompt once; no private frame. After normal unlock, verify the prior screen. The fresh Welcome **Restore backup** → stock Files → Back receipt proves no-file cancellation only. | 01–03, 32 |
| Journal → composer, or saved entry → **Reply** / **Edit** | On the same draft, exercise mention, Tags, Mood, date/time/place, Add → stock Photos and voice controls. Back from Photos; confirm draft and caret remain. In the combined interrupt lane, use Background, ordinary lock/cancel/reopen and verify one saved draft. Unavailable camera/microphone routes stay untested. | 04–12 |
| Journal avatar → Profile → **People** / **Tags** | Open Anna by handle, enter Notes and return, then open the other Anna. Rename only synthetic ana and verify A/B remain linked. Open **Tags** → Tea → A and Back to Tea. Home **Search** → **Filters** → person and Tea returns A; clearing both and searching the private marker returns no entries. | 13–18, 24 |
| Journal → **Calendar** → selected date | Open Day, its mood explanation and the previous day; Back retains selection. Profile → **Statistics**, **On this day**, and **Map**: open each and Back. Verify E remains in memories with library access off and the saved-place list works with online tiles off. | 19–25 |
| Profile → **Settings** | Open **Permissions and network**, **Reminders**, **Widgets and quick capture**, and **Licenses and credits** with visible rows; Back returns to Settings. In the second pass exercise only separately approved sources and verify withdrawal. Use the actual Android widget, launcher shortcut and Quick Settings tile, not injected route intents. | 26–29 |
| Settings → **Readable export** / **Encrypted backup** / **Restore backup** | Observe stock picker Back to the same form or preview. For an authorized positive export, select Oct 21, 2026; inspect A/B/C in a private local output, without note, draft, transient URI or E. A stock A–F restore still requires its own normal preview/confirmation on an approved target using the same generated archive; don't repeat the isolated storage fixture to fill this gate. | 30–32 |

After each system detour record the Back destination or the draft/scroll anchor. Capture only allowed synthetic screens, never credentials, protected content, private-note text, or whole accessibility trees. Use a redacted result if a screen is protected or unavailable. Keep separate observed-pass, failed and not-run entries. Timing and physical evidence are separate gates.

Record: **Pass mode; APK SHA; UI IDs; visible origin → destination → Back; expected / observed; redacted artifact or blocker.**
