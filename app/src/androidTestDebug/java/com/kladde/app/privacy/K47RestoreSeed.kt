package com.kladde.app.privacy

import androidx.room.withTransaction
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.VaultSourceConsentStore
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.EntryTagEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.MentionEntity
import com.kladde.app.database.PersonEntity
import com.kladde.app.database.PersonNoteEntity
import com.kladde.app.database.ReminderEntity
import com.kladde.app.database.TagEntity
import com.kladde.app.database.TagSpanEntity
import com.kladde.app.database.TranscriptEntity
import com.kladde.app.database.VaultPreferenceEntity
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.media.MediaOwner
import com.kladde.app.reminders.ReminderInlineCapture
import com.kladde.app.vault.VaultSession
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

internal suspend fun seedK47RestoreFixture(
    db: KladdeDatabase,
    vault: VaultSession,
): K47RestoreOracle.SourceIds {
    val fixture = K47RestoreOracle
    val zone = ZoneId.of(fixture.ZONE)
    val fixtureTime =
        LocalDate
            .parse(fixture.TODAY)
            .atTime(20, 0)
            .atZone(zone)
            .toInstant()
            .toEpochMilli()
    db.withTransaction {
        for (person in fixture.people) {
            db.peopleDao().insertPerson(
                PersonEntity(
                    person.id,
                    person.handle,
                    person.handle,
                    person.name,
                    createdMs = fixtureTime,
                    updatedMs = fixtureTime,
                ),
            )
        }
        for (row in fixture.entries) {
            val savedTime = LocalDate.parse(row.day).atStartOfDay(zone).plusMinutes(row.minute.toLong())
            check(savedTime.offset.totalSeconds == row.offset)
            val occurred = savedTime.toInstant().toEpochMilli()
            db.entryDao().insert(
                EntryEntity(
                    row.id,
                    row.body,
                    occurred,
                    row.zone,
                    row.offset,
                    row.day,
                    row.minute,
                    row.mood,
                    parentId = row.parent,
                    bookmarkedMs = fixtureTime.takeIf { row.bookmarked },
                    createdMs = fixtureTime,
                    updatedMs = fixtureTime,
                ),
            )
        }
        db.peopleDao().insertMentions(fixture.mentions.map { MentionEntity(it.entry, it.start, it.end, it.target) })
        for (row in fixture.notes) {
            db.peopleDao().insertNote(PersonNoteEntity(row.id, row.person, row.category, row.body, fixtureTime, fixtureTime))
        }
        for ((id, name) in fixture.tags) {
            db.tagDao().insertTag(TagEntity(id, name, name.lowercase(Locale.ROOT), createdMs = fixtureTime, updatedMs = fixtureTime))
        }
        db.tagDao().insertEntryTags(fixture.tagLinks.map { EntryTagEntity(it.entry, it.tag, it.position, it.picked) })
        db.tagDao().insertTagSpans(fixture.tagSpans.map { TagSpanEntity(it.entry, it.start, it.end, it.target) })
        db.daySourceDao().upsertReminder(ReminderEntity(fixture.reminder, 540, 0x7f, 1, 1, fixtureTime, fixtureTime))
        db.preferenceDao().put(VaultPreferenceEntity(ReminderInlineCapture.PREF_KEY, "on"))
    }
    val consent = VaultSourceConsentStore(db, vault)
    consent.write(JournalSource.CALENDAR, true)
    check(consent.enabled() == setOf(JournalSource.CALENDAR))

    val entries = EntriesRepository(db)
    val draft = checkNotNull(entries.begin(DraftSlot.New))
    val saved =
        checkNotNull(
            entries.autosave(
                draft.stamp.id,
                draft.stamp.revision + 1,
                draft.payload.copy(body = fixture.DRAFT),
            ),
        )
    val draftId = saved.stamp.id.value

    suspend fun photo(
        asset: K47RestoreOracle.Asset,
        owner: MediaOwner,
    ): String = asset.bytes().inputStream().use { db.media.importImage(owner, it, 1, 1, asset.mime).id }

    val audioAsset = K47RestoreOracle.Asset.C_AUDIO
    val audio =
        audioAsset.bytes().inputStream().use {
            db.media.importAudio(MediaOwner.Entry(fixture.c), it, 1, audioAsset.mime).id
        }
    db.mediaDao().upsertTranscript(
        TranscriptEntity(
            audio,
            "complete",
            locale = "en",
            engine = "offline",
            text = fixture.TRANSCRIPT,
            updatedMs = fixtureTime,
        ),
    )
    return K47RestoreOracle.SourceIds(
        draftId,
        mapOf(
            K47RestoreOracle.Asset.A_PHOTO to photo(K47RestoreOracle.Asset.A_PHOTO, MediaOwner.Entry(fixture.a)),
            audioAsset to audio,
            K47RestoreOracle.Asset.D_PHOTO to photo(K47RestoreOracle.Asset.D_PHOTO, MediaOwner.Entry(fixture.d)),
            K47RestoreOracle.Asset.F_PHOTO to photo(K47RestoreOracle.Asset.F_PHOTO, MediaOwner.Draft(draftId)),
        ),
    )
}
