# Kladde screen and interaction reference

Kladde opens directly into a private journal after unlock. A person can post a sentence, a photo, a mood, or a voice note without entering a title or selecting a category. The first personal build targets the Nothing Phone (3) on Android 17.

**Scope.** This specification defines the layout, interaction contracts, and states for all 32 Kladde screens on Android.

**Interpretation.** Everything beyond the details labeled Current or Launch is a Kladde design decision or a proposed approximation. This includes measurements, copy, animations, hidden menus, restoration, dark colors, and Android adaptations. The screenshots show example content. Kladde uses original art, Android system chrome, and real journal data. The marketing backgrounds, phone frames, logos, and sample portraits stay out of the APK.

## Routes and entry points

| Starting point | Destinations |
| --- | --- |
| First run or external action | [Welcome](#ui-01), [lock](#ui-02), then the authorized destination |
| [Journal](#ui-03) | [Editor](#ui-04), [entry](#ui-11), [search](#ui-18), [calendar](#ui-19), [day](#ui-21), [profile](#ui-24) |
| Editor | [Media](#ui-05), [voice](#ui-06), [date and place](#ui-07), [mood](#ui-08), [tags](#ui-09), [mentions](#ui-10) |
| Entry and linked histories | [Replies, bookmarks, and sharing](#ui-12), [people](#ui-13), [person](#ui-14), [notes](#ui-15), [tags](#ui-16), [tag](#ui-17) |
| Calendar and profile | [Mood detail](#ui-20), [map](#ui-22), [statistics](#ui-23), [On This Day](#ui-25) |
| [Settings](#ui-26) | [Sources and network](#ui-27), [reminders](#ui-28), [widget and quick capture](#ui-29), [export](#ui-30), [backup](#ui-31), [restore](#ui-32) |

### Shared visual values

These are proposed Compose values for the first comparison. The reference unit is dp for geometry and sp for type. The type pairs below give font size and line height.

| Element | Proposed values |
| --- | --- |
| Frame | Edge-to-edge background, content clear of cutouts, system bars, and gesture areas. Center the journal at up to 560 dp. Side gutters 16, floating editor inset 12. |
| Spacing | 4 within compact labels, 8 between controls, 12 between avatar and text, 16 between row groups, 24 between sections, 40 before a new day. |
| Type | Android system sans. Hero 32/38 bold, section 24/30 bold, row title 16/22 semibold, body 16/23 regular, secondary 13/18, chip 12/16 medium. Tabular figures for clocks and counts. |
| Feed | 32 circular avatar, 18 inline portrait, 20 to 24 action glyphs, 1 divider aligned with the text column. Flat rows on one canvas. Only nested previews have an outline. |
| Shape | Image corner 14, nested preview 12, floating editor 26, sheet top corners 28, pills fully rounded. Floating controls use a 1 stroke and soft 4 elevation. |
| Floating material | 94% opaque panel over blurred content where practical. Solid panel when blur is costly, contrast drops, or transparency is disabled. System bars use contrasting icons. |
| Motion | Press feedback 90 ms, bar expansion 180 ms, sheet slide 260 ms, crossfade 140 ms. Respect the system animation scale. Reduced motion swaps states directly. |
| Feedback | One light confirmation on a successful save if haptics are enabled. No haptic on scroll or settings changes. Announce save and error outcomes once. |

| Role | Light | Dark |
| --- | --- | --- |
| Canvas | `#FFFFFF` | `#101014` |
| Raised panel | `#FFFFFF` | `#202027` |
| Chip and inactive cell | `#F2F2F6` | `#303039` |
| Hairline | `#E5E5EB` | `#42424C` |
| Main text | `#17171C` | `#F6F6FA` |
| Secondary text | `#60606C` | `#BDBDC9` |
| Accent and active link | `#5941D5` | `#BDB0FF` |
| Destructive action | `#B3261E` | `#FFB4AB` |

Filled accent controls use the canvas color for the glyph. Pale mood faces retain dark outlines in both modes. Tinted headers fade into the current canvas. An opaque backing keeps text legible above busy maps and photos.

### Interaction rules for every route

- Android Back dismisses the keyboard, then the topmost overlay, then the route. Canceling a predictive Back gesture leaves the route and selections intact. Closing a sheet returns focus to its opener.
- Lists retain the first visible item by stable ID and its offset. Deleting that item moves focus to its nearest surviving neighbor. Missing external targets return to the journal with a short explanation.
- Loading uses a neutral placeholder after unlock. An empty result offers one relevant action. Failure retains the last safe state and shows a local **Retry**. Revoked access immediately clears affected external content.
- All editable sheets distinguish **Apply**, **Cancel**, and **Delete**. Back or a swipe never silently commits a destructive action. A failed write keeps the input and shows **Retry**. Save controls reject duplicate taps while busy.
- Android owns authentication, permission prompts, the input method, system selection handles, file selection, the photo picker, and the share sheet. Returning from any external activity passes through the privacy rules in UI-02.
- Each control has a 48 × 48 dp target. Small inline links also appear as named actions on the row. Dense visualizations provide a date list with equivalent actions. Focus follows reading order. Decorative portraits, shadows, and background symbols have no accessibility focus.
- Text targets at least 4.5:1 contrast. Meaningful icons and outlines target 3:1 against adjacent colors. The proposal follows [Android accessibility guidance](https://developer.android.com/guide/topics/ui/accessibility/apps) and [WCAG non-text contrast](https://www.w3.org/WAI/WCAG22/Understanding/non-text-contrast.html).
- At 200% font size, labels wrap, chips flow onto new rows, and actions move into a labeled menu before clipping. The calendar offers a list when seven usable columns cannot fit. Every long press has a visible alternative.
- English, German, and Spanish use translated strings, plurals, dates, and numbers. The system clock setting controls 12-hour or 24-hour time. User text, handles, and custom tag names stay unchanged.

## Capture and protection

<a id="ui-01" name="ui-01"></a>

### UI-01. Welcome

A short introduction explains device-only storage and the need for a manual backup. **Start journal** requires device authentication and offers an optional display name and avatar. Skipping uses **Me** and a local initial. **Restore backup** opens UI-32. No sign-in, trial prompt, sample posts, or request for unrelated permissions appears. Returning users bypass welcome.

<a id="ui-02" name="ui-02"></a>

### UI-02. Lock and re-entry

The locked screen shows a Kladde mark, **Unlock**, and a generic error if authentication fails. No entry count, attachment, previous title, or keyboard appears. The system offers strong biometrics and device credentials. Cancellation keeps the journal covered. An unavailable device credential leads to device security settings without erasing the journal.

Backgrounding covers content immediately. The default timeout locks immediately. A configured grace period can skip reauthentication on a short return. Screen lock always ends that grace period. The recent-app thumbnail remains private even when screenshots are permitted. A user can block screenshots separately.

After unlock, a valid pending action resumes once. Switching away to pick a photo preserves the draft, selection, and intended target. Dismissing a failed external action returns to the preceding safe screen.

<a id="ui-03" name="ui-03"></a>

### UI-03. Journal

**Layout.** The journal feed shows a top-left profile button, a paired search and calendar control, a faint centered mark, a day pill, flat entries, and a floating editor.

- Place the small Kladde mark in the initial whitespace. It scrolls away with the feed. Top controls remain reachable. No permanent tab bar competes with the composer.
- Group posts by saved local date. Newest days and newest entries come first. The day pill shows a date, available counts, up to three overlapping people, and a chevron. A narrow window hides secondary counts first. The accessible label gives the full summary.
- Tapping the pill opens UI-21. Long press or **Day options** gives **Add on this day** and **View map**. At midnight, update **Today** and **Yesterday** in place without shifting older posts.
- Each row starts with the owner's avatar, name, time, and overflow. Body text wraps under the name. Linked people show a small portrait and accent text. The row can include media, mood and tag chips, and a nested reply reference.
- The body opens UI-11. An explicit link, chip, preview, or media target handles its own tap. The overflow exposes named actions from UI-11 and UI-12.
- The composer starts expanded. Scrolling toward older posts collapses it to one tappable line. Scrolling back or touching it restores the controls. A focused field stays open. Bottom padding tracks the actual bar and keyboard height so the last row can scroll fully above them.
- An empty journal has a single writing hint beside the ready editor. A backdated save offers **View entry** without forcing a jump. A current save at the top shows the new post and a brief confirmation.

<a id="ui-04" name="ui-04"></a>

### UI-04. Composer and edit mode

**Layout.** The bottom editor shows a prompt above plus, mood, tag, microphone, and send controls, with date, location, and mention tools accessible from the composer toolbar.

| State | Visible controls and outcome |
| --- | --- |
| Idle | **What's up?** opens the keyboard in one tap. **Add** offers camera, library, date and time, location, and mention. Mood, tags, and voice are direct actions. |
| Editing | The field grows to half the available height, then scrolls internally. Keep the caret and active suggestion in view. Return inserts a newline. An optional shortcut row inserts `@` or `#` at the selection. |
| With content | Thumbnails and chips have named remove actions. Nonblank text, a completed attachment, or a mood enables Save. Tags and place alone leave it disabled. Pending imports show progress. |
| Saving | Normal Save asks for any configured missing mood and tags, in that order. Each prompt offers **Skip**. Long press or **Save now** bypasses prompts. Canceling a prompt restores the draft. |
| Interrupted | Return to the encrypted draft after unlock. A competing new-entry action offers to resume the draft before replacing it. **Discard draft** requires confirmation. |
| Edit existing | The title reads **Edit entry**. **Save changes** updates the same item. Cancel leaves the original unchanged. Only an explicit date edit moves it between days. |
| Reply | A compact parent excerpt appears above the field. The parent stays visible through pickers. UI-12 defines the resulting thread. |

<a id="ui-05" name="ui-05"></a>

### UI-05. Photos, camera, and viewer

**Take photo** confirms the handoff and possible gallery copy, then opens the phone’s camera for its native capture, accept and cancel controls. Returning requires unlocking Kladde before importing into the same draft. **Choose photos** opens Android’s picker and remains available if the camera is unavailable or the handoff is declined. The draft supports reordering by drag or named move actions. It shows per-file progress and a retry or remove action for unreadable media. Canceling returns to the same cursor.

Attached photos remain available after the external original disappears. Pinch and double tap zoom in the viewer. Horizontal swipes change photos at base zoom. **Close** returns to the exact post. A missing original for an automatic photo shows **Photo unavailable** and leaves the post intact. **Attach** creates an owned copy only after an explicit choice.

<a id="ui-06" name="ui-06"></a>

### UI-06. Voice note and transcript

The microphone requests access on first use. Recording replaces the action row with elapsed time, **Stop**, and **Cancel**. An interruption ends recording and offers any playable result for review. A zero-length result cannot be attached. Playback shows play or pause, elapsed time, duration, seek, and remove.

The transcript area distinguishes pending, working, ready, unavailable, and failed. Failure never removes the recording or blocks saving it. An unavailable local model shows the reason and any supported download action. **Use cloud transcription** opens the separate consent flow in UI-27. A network failure offers retry without switching providers. Ready transcripts are readable in entry detail and searchable.

<a id="ui-07" name="ui-07"></a>

### UI-07. Date, time, and place

The draft displays the resolved date and time. Editing opens a date picker followed by a time picker. Cancel restores the previous pair. A custom place can be selected on the map or entered as coordinates with an optional label without location access. **Use current location** requests foreground access. An approximate result carries an **Approximate** label. **Remove location** clears the entry's place.

Photo date and location are separate suggestions. A remembered date preference can apply the first eligible photo time automatically. Manual edits take precedence. Further photos cannot silently move the entry. Missing metadata leaves the current values unchanged. The location switch records the user's choice independently of background place history.

<a id="ui-08" name="ui-08"></a>

### UI-08. Mood picker

**Layout.** State of Mind shows five circular faces with labels. The panel has a centered heading, top close control, and substantial whitespace around the faces.

| Row | Left | Right |
| --- | --- | --- |
| Upper pair | 1 Very bad, gray frown | 2 Bad, blue frown |
| Middle pair | 3 Okay, cyan neutral | 4 Good, green smile |
| Bottom center | 5 Very good, peach open smile | Spans both columns |

The face diameter starts at 84 dp. Each control includes its full text label. At large font sizes the choices become a vertical list. A selected face gains a check and outline. **Done** attaches the selection. **Clear** removes it. The optional save prompt has **Skip**. Mood-only posts show the face and label without placeholder text.

<a id="ui-09" name="ui-09"></a>

### UI-09. Tag selection

A searchable sheet shows emoji, tag name, selected state, and a create action for unmatched text. Toggling multiple tags stages one set. **Done** applies it. **Cancel** restores the prior set. Inline hashtags and selected chips resolve to the same IDs. The entry overflow's **Edit tags** opens this sheet directly. Removing a tag from one entry does not delete the global tag.

<a id="ui-10" name="ui-10"></a>

### UI-10. Mentions and suggestions

**Layout.** Mention suggestions appear above the keyboard. Kladde lists avatar, display name, and unique handle. Typing `@` filters the nearby suggestions. A new handle can create a private profile on save. The picker requires no contacts permission.

Dotted underlining marks a possible name match. A tap confirms the person or opens a choice when display names coincide. Selecting a suggestion replaces only the active token and places the caret after it. No extra newline appears at a wrap boundary. Canceling preserves plain text. Emoji before a mention, pasted email addresses, and unfinished keyboard composition must not shift a link onto another word.

## Revisit entries and relationships

<a id="ui-11" name="ui-11"></a>

### UI-11. Entry detail and actions

A full screen shows Back, the entry date, and overflow. A saved place gives the header a map that expands on pull and collapses on scroll when maps are enabled. Otherwise the header shows the place label. Body, attachments, transcript, mood, tags, and replies follow. A link displays its host and an optional rich card. A failed or disabled preview leaves a tappable URL. A browser opens only on an explicit tap.

**Edit** opens UI-04. A stale edit offers **Review changes** or **Save as new**. **Edit tags** opens UI-09. **Copy text** copies the entry text on demand and confirms without echoing it. **Delete** shows any affected drafts and explains which replies survive. Cancel keeps the current item. Confirm returns to the invoking list after the write succeeds. A deleted item cannot remain reachable through search, bookmarks, or history.

<a id="ui-12" name="ui-12"></a>

### UI-12. Replies, bookmarks, and sharing

**Layout.** Row actions include bookmark, share, and reply, with nested replies on wider layouts. Kladde places actions in overflow and uses one reply level.

- **Reply** opens UI-04 against the root. A reply also appears as its own post with a compact, tappable root preview. Root detail lists replies oldest first. Replying within a thread uses that root. Deleting the root promotes replies to independent posts.
- **Bookmark** toggles the icon and action label. **Bookmarks** in Profile opens saved posts by most recent bookmark. Removing one leaves the post intact. The empty list explains how to bookmark.
- **Share** opens a preview before Android's share sheet. Only explicitly selected content leaves the app. Private person notes, credentials, and automatic day context never accompany a post. Canceling preserves the original. Unavailable attachments cannot appear as successful shares.

<a id="ui-13" name="ui-13"></a>

### UI-13. People directory

Profile and Search link to a searchable list of private people. Each row includes avatar, display name, unique handle, and matching entry count. **Add person** opens an editor. A duplicate handle keeps the form open with an inline error and a route to the existing person. An empty directory shows how to type a mention. A name in an entry opens UI-14 directly.

<a id="ui-14" name="ui-14"></a>

### UI-14. Person detail

**Layout.** The person screen shows a rounded sheet, tinted hero, faint portraits and symbols, prominent avatar and name, activity grid, **Entries** and **Notes**, and a lower-right plus and pencil.

The hero uses a 104 dp portrait or initials. Decorative symbols stay behind it. A seven-row grid stacks weekdays vertically, advances weeks horizontally, and labels months beneath. Active days contain the portrait. A date list exposes counts and opens matching posts. Multiple mentions in one entry count once. Entries use full dates. Switching tabs preserves each scroll position.

**Add** starts a linked post or note according to the selected tab. **Edit** handles the unique username, optional display name, photo crop, rotation, removal, and replacement. A rename retains the avatar and history. Deletion names the person, shows the note count that will be lost, and explains that linked text remains in posts.

<a id="ui-15" name="ui-15"></a>

### UI-15. Private notes

The Notes tab groups text by category, with an uncategorized section. A note editor includes category selection, multiline text, Save, and Cancel. Whitespace alone cannot save. A menu allows editing, moving, and confirmed deletion. Category removal returns its notes to uncategorized. No private note appears in feed rows, journal search snippets, or notification previews.

<a id="ui-16" name="ui-16"></a>

### UI-16. Tag directory

Profile and Search expose a searchable list with optional emoji, label, and distinct post count. **Add tag** opens a sheet with a label and optional emoji. A matching label offers the existing tag. The empty state demonstrates hashtags and the picker. A tap opens UI-17.

<a id="ui-17" name="ui-17"></a>

### UI-17. Tag detail

**Layout.** The tag screen shows a tinted hero, large emoji, seven-row activity grid, matching posts, and floating overflow. Kladde reuses UI-14's grid with the tag symbol. A generic tag glyph replaces missing emoji. Overflow offers rename, change emoji, and delete. A rename collision leaves both tags unchanged. Deletion confirms removal from all entries and preserves original body text. Zero matches leave the header and management actions usable.

<a id="ui-18" name="ui-18"></a>

### UI-18. Search and filters

The search button opens an editable, focused field with Clear and Back. Search matches literal terms in local entry text, linked names, handles, tag names, and ready transcripts. Matching people and tags have direct routes. Results use feed order. A result shows its date and the matching excerpt with a text emphasis. A transcript hit identifies its recording.

The filter sheet shows selected dates, people, tags, and moods. Selections within a filter group match any selected value. Every active group must match. **Apply** updates results, **Clear filters** preserves the typed query, and Cancel reverts pending choices. Applied chips can be removed individually. Distinguish **No entries yet** from **No matches**. An empty query still applies filters. Punctuation alone does not match the entire journal. A slow earlier request cannot replace a newer result. Returning from detail restores query, filters, and position.

## Browse time and place

<a id="ui-19" name="ui-19"></a>

### UI-19. Calendar

**Layout.** Calendar shows a dismissible sheet with a year control, newest months first, monthly counts, weekday headers, three-part rings, a highlighted current day, and lower-right filter and list controls.

Every month uses seven columns with leading blanks aligned to the local week. A selected day opens UI-21. Today has a bold numeral and a second outline. Empty past dates can open for backdated capture. A day with posts and no moods still has an activity mark. Future empty days appear muted. List mode presents the same dates and counts with textual mood labels. Filter changes update both modes and monthly totals.

<a id="ui-20" name="ui-20"></a>

### UI-20. Mood detail and daily calculation

A mood chip opens its label, original time, and entry. A day indicator opens the three periods and the contributing entries. The ring starts at the top and reads clockwise. The three arcs represent morning before noon, midday from noon to before 18:00, and evening thereafter. Thin gaps separate arcs. Missing values use a neutral broken arc. Each day's accessible summary gives date, post count, and the named value or **No mood** for each period.

Kladde groups by saved local time. An explanation shows the arithmetic mean of recorded moods, rounded half up. The daily value uses individual ratings across the day. Missing ratings contribute nothing. Ratings of 2 and 3 in the morning and 5 at noon give morning 3, midday 5, evening empty, and day 3. Changing an entry updates all affected dates.

<a id="ui-21" name="ui-21"></a>

### UI-21. Day detail

**Layout.** Day Detail shows a map fading into the page, overlapping people, a date heading, colored counters, and a chronological timeline. Wide views place the map beside the timeline.

1. When authorized and available, a map occupies roughly the top third of the phone. Back floats above it. Distinct people overlap its lower edge. Tapping a person opens UI-14. Without map access, the date and people move up.
2. The heading uses **Today** or a localized full date. Chips wrap in source order. Weather shows low and high, followed by steps, entries, photos, calendar events, workouts, and moods. Each available source has a separate label. Missing data never becomes a false zero.
3. The timeline runs earliest first. Entries share the feed row. Sleep and wake, visits, events, workouts, and photos use distinct icons, time labels, and source descriptions. Long events show a span. External photos open UI-05. Disabled or revoked sources contribute no rows or retained thumbnails.
4. The bottom-left menu offers **Add on this day** and **View map**. Previous and next arrows navigate by calendar day. Next is disabled at Today. A blank day keeps navigation and capture available. Scrolling to the bottom leaves the final row above the floating controls.
5. In a wide window where two readable panes fit, the map and list share the date selection. On rotation the selected day and anchor entry survive. The first release targets phone layouts.

<a id="ui-22" name="ui-22"></a>

### UI-22. Map, clusters, and place history

**Layout.** The map shows photo clusters, numbered pins, and post snippets.

A full map scopes pins to one entry, a day, a month, or the whole journal according to the caller. Tapping a numbered cluster opens a list of all members with dates. Opening one item and returning preserves the camera position and active scope. A list alternative works without map gestures. No coordinates means a clear empty state. Tile failure leaves the local list available. Map attribution stays visible above controls.

Recorded visits are distinct from attached locations. Their controls expose whether collection is active, how to stop it, and how to clear collected history with confirmation. Clearing visits leaves locations saved on entries untouched.

<a id="ui-23" name="ui-23"></a>

### UI-23. Statistics

Month navigation changes counts, writing days, post frequency graph, mood distribution, tag and people totals, and the monthly map together. Each graph includes a readable numeric alternative. A selected date, person, tag, or mood opens its matching history. Replies count once as posts. An empty month shows zero posts and no recorded moods. The graph never invents a neutral rating.

<a id="ui-24" name="ui-24"></a>

### UI-24. Profile

**Layout.** Profile shows the owner portrait and name, entry and day counts, streak, line graph, edit pencil, and grouped navigation. Editing the owner changes the author identity across the journal without renaming any mentioned person.

Keep destination names and descriptions in one panel. Each row is one button, with a sentence-case title and a wrapping description; only Settings is set off by a divider. Pressing a row leaves its text in place.

A current streak counts consecutive posting days ending today, or yesterday when today is empty. Grouped links reach People, Tags, Bookmarks, Statistics, Map, On This Day, Export, and Settings. A first-time user sees zero totals and an invitation to write. No purchase, account, rating, or analytics controls appear.

<a id="ui-25" name="ui-25"></a>

### UI-25. On This Day

Profile opens matching month and day groups from prior years. Each group shows the year, posts, and authorized library photos. A photo-only year remains visible. February 29 matches leap years only. A missing source does not suppress posts. No matches shows a short explanation with **Open calendar**. Tapping the date opens that historical day.

## Preferences and Android integration

<a id="ui-26" name="ui-26"></a>

### UI-26. Settings

Profile opens grouped settings. Sentence-case headings mark each group. Each row presents its current value or state. In a single-choice sheet, the whole row selects its radio option; tapping the current value closes the sheet without making a change. Changes persist after relaunch. The [privacy contract](privacy.md) defines the security behavior and the [data contract](data.md) defines what survives restore.

| Group | Controls |
| --- | --- |
| Appearance | System, light, or dark theme. System language or English, German, or Spanish. Celsius or Fahrenheit. |
| Writing | Optional mood and tag prompts, keyboard shortcuts for mentions and tags, attach location preference, photo timestamp preference, and voice settings. |
| Privacy | Lock now, automatic lock interval, screenshot blocking on by default, and an explanation of local storage. Recent-app hiding stays on. |
| Sources | Automatic day items, location history, network services, and current permission state. |
| Reminders and shortcuts | Reminder schedules, inline capture preference, widget privacy, and quick capture instructions. |
| Data | Readable export, encrypted backup, last verified backup, and restore. |
| About | Kladde version, licenses, provider credits, and a concise description of what can leave the phone. |

<a id="ui-27" name="ui-27"></a>

### UI-27. Permissions, external data, and network controls

Each source has an independent switch, a description of what Kladde can read or send, and a status. The initial state is off. An explanation precedes any system request. A denial leaves a useful alternative. **Open settings** appears when Android requires an external change. Returning to the app refreshes each state.

| Source | Visible distinction or fallback |
| --- | --- |
| Library photos | **Selected photos** differs from **All photos**. Reselection remains available. The attachment picker works independently. |
| Calendar | Event access is read-only. Denial leaves journal rows intact. |
| Health | Steps, workouts, and sleep indicate their own availability. A restricted history range has a visible boundary. Moods remain local. |
| Place history | Foreground and background access appear separately. **Stop recording places** remains reachable. Manual place entry works independently. |
| Online maps | Explain the areas the tile service can infer. When off, hide remote tiles and preserve the local list. |
| Weather | Explain the location and date request. When off, omit weather. |
| Link previews | Warn about URL disclosure. Require confirmation for the specific URL. A declined request leaves the link usable. |
| Cloud transcription | Explain the destination, recording, and key exposure. Mask the owner-supplied session key. Confirm each upload. Locking clears the key. No automatic cloud retry. |

Turning off a source stops its activity. It hides referenced items without deleting attached photos or saved posts. Missing access never opens a system dialog merely because someone scrolled to a new day.

<a id="ui-28" name="ui-28"></a>

### UI-28. Reminders and direct entry

A list shows local time, recurrence, enabled state, and edit or delete controls for each reminder. **Add reminder** opens time and day selection with a schedule preview. Explain that delivery time can vary. Denied notifications show **Blocked** and a settings link. A generic reminder contains no previous text.

Tapping a reminder opens the protected editor. Optional inline capture requires device unlock. Its write-only submission dismisses the notification without repeating the text. Kladde applies the queued post once on journal unlock. A failure reports only a count outside the editor. No previous entries are exposed in the reply action.

<a id="ui-29" name="ui-29"></a>

### UI-29. Widget, app shortcut, and tile

**Recent entries** defaults to protected slots with generic labels. Tapping them opens the recent list after authentication. **New entry**, the launcher shortcut, and the Quick Settings tile open a focused composer after unlock. Canceling authentication creates nothing. Repeated launches must not overwrite an active draft or duplicate an entry. The widget's empty and locked presentations hide all journal content.

## Portability and recovery

<a id="ui-30" name="ui-30"></a>

### UI-30. Readable export

The form shows inclusive local start and end dates, matching post count, and optional fields for moods, attachments, and related private notes. Reversed dates show an inline error. Zero results disable export. The preview warns that the destination will contain readable data. A reply excerpt cannot include an unselected parent.

The system picker selects one destination. **Confirm export** writes only the previewed selection. A canceled or failed export leaves the journal unchanged. Completion explains that this file cannot restore Kladde.

<a id="ui-31" name="ui-31"></a>

### UI-31. Encrypted backup

**Create backup** shows what the archive contains, which external items it omits, and the last verified backup time. The system picker selects a new file. Warn that a document provider may upload the file. Two masked passphrase fields must match. The warning states that phone unlock cannot recover a forgotten backup passphrase.

The progress panel distinguishes preparing, writing, and verifying. Only a successful read-back shows **Verified backup** and updates the date. Cancellation, insufficient storage, and unavailable media preserve the previous successful backup. Identify an incomplete destination and offer cleanup. A new capture after the snapshot belongs to the next backup.

<a id="ui-32" name="ui-32"></a>

### UI-32. Restore and replacement

Welcome, recovery, and Settings open the same file selector. Entering a passphrase starts validation. The app displays archive date and counts only after verification. Bad passphrases, unsupported versions, missing media, insufficient storage, and corrupt archives leave existing data intact. The error offers a safe retry or a different file.

An existing journal requires **Replace journal**, a warning about changes since the archive, the option to back up first, and fresh authentication. There is no merge. A new pending write cancels replacement. The completion view reports restored counts after reopening the journal. It explains that reminders, network services, and external sources need fresh activation.

## Visual acceptance examples

These scenarios use synthetic data only. The current screenshots establish structure. The Android reference captures establish geometry once reviewed on the target device.

| Scenario | Required evidence |
| --- | --- |
| Three same-day posts, a mention, a nested reply, and a mood-only post | Initial and scrolled UI-03 frames. The controls remain reachable, the composer collapses, and the final row clears it. |
| Compose after an emoji, select a person, attach a photo, cancel a second picker, then unlock | A short recording shows a stable caret and a single intact draft. The locked interval exposes no private frame. |
| Two people named Anna, repeated mentions, and a renamed tag | UI-14 and UI-17 show the correct portrait or symbol per active day and one row per distinct matched post. |
| Morning ratings 2 and 3, a noon rating 5, no evening entry | UI-19 and UI-20 agree on both graphics and spoken labels. The missing arc is distinct from a Very bad rating. |
| Full day, then partial library access, then all sources off | UI-21 shows only authorized rows after each change. An explicitly attached photo persists. |
| Light and dark, large German labels, Spanish dates, TalkBack, keyboard visible, and landscape | No clipped primary action, unreachable overlay, silent chart, or obscured caret. The current destination survives resizing. |
| Lock enabled during editing and during restore | Recents, locked window, widget, and notification contain no journal material. Re-entry reaches one valid state. |

Where screen protection prevents test capture, use an isolated fixture build with synthetic content for layout evidence. Verify protection separately on the release build. A blank protected capture is evidence of privacy behavior only.
