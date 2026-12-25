package com.kladde.app.privacy

import com.kladde.app.consent.VaultSourceConsentStore
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.media.MediaReadResult
import com.kladde.app.reminders.ReminderInlineCapture
import com.kladde.app.vault.VaultSession

internal suspend fun verifyK47ReopenedFixture(
    vault: VaultSession,
    db: KladdeDatabase,
    ids: K47RestoreOracle.SourceIds,
): String {
    check(vault.isOpen)
    val entries = db.entryDao().getAll()
    val drafts = db.draftDao().getAll()
    val media = db.mediaDao().getAll()
    check(entries.map { it.id }.toSet() == K47RestoreOracle.entries.map { it.id }.toSet())
    check(drafts.map { it.id } == listOf(ids.draft))
    check(media.map { it.id }.toSet() == ids.media.values.toSet())
    val draft = checkNotNull(EntriesRepository(db).recover(DraftSlot.New))
    val people = db.peopleDao()
    val tags = db.tagDao()

    val snapshot =
        K47RestoreOracle.Snapshot(
            entries =
                entries.map {
                    K47RestoreOracle.Entry(
                        it.id,
                        it.body,
                        it.localDay,
                        it.minute,
                        it.mood,
                        it.parentId,
                        it.bookmarkedMs != null,
                        it.zoneId,
                        it.offsetSec,
                    )
                },
            drafts = listOf(K47RestoreOracle.Draft(draft.stamp.id.value, draft.payload.body)),
            people = people.getAllPeople().map { K47RestoreOracle.Person(it.id, it.handle, it.displayName) },
            notes = people.getAllNotes().map { K47RestoreOracle.Note(it.id, it.personId, it.categoryId, it.body) },
            tags = tags.getAllTags().map { it.id to it.name },
            mentions = people.getAllMentions().map { K47RestoreOracle.Span(it.entryId, it.personId, it.startU16, it.endU16) },
            tagSpans = tags.getAllTagSpans().map { K47RestoreOracle.Span(it.entryId, it.tagId, it.startU16, it.endU16) },
            tagLinks = tags.getAllEntryTags().map { K47RestoreOracle.TagLink(it.entryId, it.tagId, it.position, it.picked) },
            mediaLinks =
                db.mediaDao().getAllEntryMedia().map {
                    K47RestoreOracle.MediaLink(it.entryId, it.mediaId, it.position, false)
                } +
                    db.draftDao().getAllDraftMedia().map {
                        K47RestoreOracle.MediaLink(it.draftId, it.mediaId, it.position, true)
                    },
            media =
                media.map {
                    val original =
                        db.media.openMedia(it.id) as? MediaReadResult.Ready
                            ?: error("A restored synthetic original is unavailable")
                    K47RestoreOracle.Media(it.id, it.mime, K47RestoreOracle.sha256(original.stream))
                },
            transcripts =
                db.mediaDao().getAllTranscripts().map {
                    K47RestoreOracle.Transcript(it.mediaId, it.state, it.text)
                },
            reminders =
                db.daySourceDao().getAllReminders().map {
                    K47RestoreOracle.Reminder(it.id, it.minute, it.weekdays, it.enabled)
                },
            enabledSources = VaultSourceConsentStore(db, vault).enabled().map { it.name }.toSet(),
            inlinePreferencePresent = db.preferenceDao().get(ReminderInlineCapture.PREF_KEY) != null,
        )
    K47RestoreOracle.assertReopened(ids, snapshot)
    check(vault.isOpen)
    return vault.generationId
}
